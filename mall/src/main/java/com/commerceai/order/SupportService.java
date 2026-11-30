package com.commerceai.order;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 店铺人工客服领域服务，管理顾客与商家之间的多会话消息收发、业务卡片引用、双端独立软删除与未读计数，并承接智能客服转人工桥接。
 *
 * <p>核心状态机与隔离边界：
 * <ul>
 *   <li>会话状态：{@code waiting}（待商家回复） <-> {@code replied}（商家已回复） -> {@code closed}（商家结束会话，不可再发新消息）。</li>
 *   <li>双端独立水位线：顾客与商家各自维护已读游标（{@code customer_seen}/{@code merchant_seen}）与软删除水位线
 *       （{@code customer_deleted_through}/{@code merchant_deleted_through}）；单方删除仅隐藏历史消息，当新消息到达使 {@code last_message > deleted_through} 时会话自动重新浮现，且仅展示水位线之后的新消息。</li>
 *   <li>防骚扰与隐私保护（{@link #recipients} / {@link #merchantStart}）：商家仅能联系在本店有过订单或历史会话的顾客，且仅对实际下过单的顾客暴露登录用户名 {@code username}，纯咨询顾客仅展示昵称。</li>
 *   <li>幂等重放：所有发消息与智能客服转人工接口均绑定 {@code requestId}，即使原会话后续已被商家关闭，相同请求重试仍可安全重放原消息。</li>
 * </ul>
 */
@Service
public class SupportService {
    private static final int PAGE_SIZE = 50;
    private static final int MESSAGE_LIMIT = 500;
    private static final String SHOP_ORDER = "EXISTS (SELECT 1 FROM mall_order o WHERE o.shop_id = ? AND o.customer_id = c.id)";
    private static final String SHOP_CONVERSATION = "EXISTS (SELECT 1 FROM support_thread t WHERE t.shop_id = ? AND t.customer_id = c.id)";
    private static final String THREAD = """
            SELECT t.id, t.shop_id, t.status, t.last_message, s.name AS shop_name, s.enabled,
                   c.nickname, latest.body AS excerpt, latest.sent_at,
                   COALESCE(%s, 0) AS history_after,
                   (SELECT COUNT(*) FROM support_message unread WHERE unread.thread_id = t.id
                    AND unread.id > %s AND unread.sender <> ?) AS unread_count
            FROM support_thread t JOIN platform_shop s ON s.id = t.shop_id
            LEFT JOIN customer_account c ON c.id = t.customer_id
            LEFT JOIN support_message latest ON latest.id = t.last_message
            """;

    private final JdbcTemplate jdbc;
    private final CartService accounts;
    private final OrderService orders;
    private final Optional<CustomerUnreadCache> unreadCache;
    private final ApplicationEventPublisher events;

    public SupportService(JdbcTemplate jdbc, CartService accounts, OrderService orders, Optional<CustomerUnreadCache> unreadCache,
                          ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.orders = orders;
        this.unreadCache = unreadCache;
        this.events = events;
    }

    List<ThreadView> list(Viewer viewer) {
        return jdbc.query(threadSql(viewer) + " WHERE " + viewer.scope() + " = ? AND " + viewer.visible() + " ORDER BY t.last_message DESC",
                SupportService::thread, viewer.sender(), viewer.owner());
    }

    long customerUnread(String customer) {
        return unreadCache.map(cache -> cache.get(customer, () -> countCustomerUnread(customer)))
                .orElseGet(() -> countCustomerUnread(customer));
    }

    private long countCustomerUnread(String customer) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM support_thread t JOIN support_message m ON m.thread_id = t.id
                WHERE t.customer_id = ? AND m.id > t.customer_seen AND m.sender <> 'customer'
                """, Long.class, customer);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page history(Viewer viewer, String id, Long before, Long after) {
        if ((before != null && before <= 0) || (after != null && after < 0) || (before != null && after != null)) {
            throw bad("消息位置无效。");
        }
        ThreadView thread = view(viewer, id);
        String history = "SELECT m.* FROM support_message m JOIN support_thread t ON t.id = m.thread_id"
                + " WHERE m.thread_id = ? AND m.id > COALESCE(t." + viewer.deletedThrough() + ", 0)";
        if (after != null) {
            var rows = jdbc.query(history + " AND m.id > ? ORDER BY m.id LIMIT ?",
                    SupportService::message, id, after, PAGE_SIZE);
            return new Page(thread, rows, false);
        }
        var rows = before == null
                ? jdbc.query(history + " ORDER BY m.id DESC LIMIT ?", SupportService::message, id, PAGE_SIZE + 1)
                : jdbc.query(history + " AND m.id < ? ORDER BY m.id DESC LIMIT ?", SupportService::message, id, before, PAGE_SIZE + 1);
        boolean older = rows.size() > PAGE_SIZE;
        if (older) rows.removeLast();
        Collections.reverse(rows);
        return new Page(thread, rows, older);
    }

    /**
     * 顾客发送人工客服消息：
     * 1. 锁定顾客账户并优先按 {@code (customer_id, shop_id, request_id)} 执行跨会话幂等重放检查；
     * 2. 校验目标店铺营业状态与商品/订单/售后工单引用的本店及本顾客归属权；
     * 3. 若未指定 {@code threadId} 且未要求新建会话，则自动复用该店铺下最近一条可见且未关闭的会话，否则新建 {@code waiting} 会话。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Sent customerSend(String customer, CustomerSend input) {
        String requestId = OrderService.uuid(input.requestId(), "消息请求编号无效。");
        String text = content(input.text());
        var viewer = new Viewer(false, customer);
        accounts.lockCustomer(customer);
        if (input.threadId() != null) {
            if (input.startsNewThread()) throw bad("新增对话不能指定已有会话。");
            var chosen = view(viewer, input.threadId());
            if (!chosen.shopId().equals(input.shopId())) throw notFound();
        }
        // The request can be retried after the original conversation has already been closed.
        var existing = jdbc.query("""
                SELECT m.* FROM support_thread t JOIN support_message m ON m.thread_id = t.id
                WHERE t.customer_id = ? AND t.shop_id = ? AND m.sender = 'customer' AND m.request_id = ?
                """, SupportService::message, customer, input.shopId(), requestId);
        if (!existing.isEmpty()) return replay(viewer, existing.getFirst(), text);

        lockEnabledShop(input.shopId());
        ReferenceView reference = resolveReference(customer, input.shopId(), input.reference());
        String id = input.threadId();
        if (id == null && !input.startsNewThread()) {
            id = jdbc.query("""
                    SELECT t.id FROM support_thread t WHERE t.customer_id = ? AND t.shop_id = ? AND t.status <> 'closed'
                    AND
                    """ + viewer.visible() + " ORDER BY t.last_message DESC LIMIT 1",
                    (row, index) -> row.getString(1), customer, input.shopId()).stream().findFirst().orElse(null);
        }
        if (id == null) id = createThread(customer, input.shopId());
        requireOpen(lock(viewer, id));
        Sent sent = send(viewer, id, requestId, text, reference);
        notify(new Viewer(true, input.shopId()));
        if (input.startsNewThread()) notify(viewer);
        return sent;
    }

    ThreadView customerThread(String customer, String id) {
        return view(new Viewer(false, customer), id);
    }

    Optional<ThreadView> findCustomerThread(String customer, String id) {
        return findView(new Viewer(false, customer), id);
    }

    /**
     * 承接智能客服（{@link AssistantService}）转人工桥接请求：
     * 校验订单与店铺一致性后生成带【智能客服转接】前缀、截断后的顾客原始提问及订单商品摘要的首条消息，复用 {@link #customerSend} 幂等投递至人工客服会话。
     */
    ThreadView handoffFromAssistant(String customer, String shop, String request, String orderNumber, String productId, String question) {
        Reference reference = productId == null ? null : new Reference("product", productId);
        String summary = "";
        if (orderNumber != null) {
            OrderService.Order order = orders.forCustomer(customer, orderNumber);
            if (!order.shopId().equals(shop)) throw missingReference();
            reference = new Reference("order", order.number());
            summary = "\n\n订单信息：" + orderSummary(order);
        }
        String header = "【智能客服转接】";
        String text = question == null ? header + summary : header + "\n\n顾客咨询：";
        if (question != null) text += shorten(question, MESSAGE_LIMIT - length(text) - length(summary)) + summary;
        return customerSend(customer, new CustomerSend(shop, null, request, text, reference)).thread();
    }

    private static String orderSummary(OrderService.Order order) {
        List<OrderService.Item> items = order.items();
        String labels = String.join("、", items.stream().limit(2).map(item -> {
            String variant = item.variantName();
            return item.itemName() + "（" + (variant == null || variant.isBlank() ? "默认单款" : variant) + "）×" + item.quantity();
        }).toList());
        String status = switch (order.status()) {
            case "pending" -> "待发货";
            case "shipped" -> "已发货";
            case "completed" -> "已完成";
            case "cancelled" -> "已取消";
            default -> "状态待确认";
        };
        String more = items.size() > 2 ? " 等 " + items.stream().mapToLong(OrderService.Item::quantity).sum() + " 件" : "";
        return labels + more + "｜" + status;
    }

    private static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    private static String shorten(String text, int limit) {
        return length(text) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit - 1)) + "…";
    }

    /** 商家在既有会话中回复顾客：锁定店铺与会话行后校验 {@code requestId} 幂等性，将会话置为 {@code replied} 并在事务提交后淘汰顾客未读缓存及推送通知。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Sent merchantSend(String shop, String id, Send input) {
        String requestId = OrderService.uuid(input.requestId(), "消息请求编号无效。");
        String text = content(input.text());
        var viewer = new Viewer(true, shop);
        lockEnabledShop(shop);
        ThreadLock current = lock(viewer, id);
        var existing = findMessage(id, viewer.sender(), requestId);
        if (!existing.isEmpty()) return replay(viewer, existing.getFirst(), text);
        requireOpen(current);
        Sent sent = send(viewer, id, requestId, text, null);
        unreadCache.ifPresent(cache -> cache.evictAfterCommit(current.customer()));
        notify(new Viewer(false, current.customer()));
        return sent;
    }

    /** 查询商家可主动发起会话的顾客列表：仅本店买家返回 {@code username}，仅有咨询记录的潜在顾客隐藏 {@code username}。 */
    List<Recipient> recipients(String shop) {
        return jdbc.query("SELECT c.id, c.nickname, IF(" + SHOP_ORDER + ", c.username, NULL) AS username"
                        + " FROM customer_account c WHERE " + SHOP_ORDER + " OR " + SHOP_CONVERSATION + " ORDER BY c.nickname, c.id",
                (row, index) -> new Recipient(row.getString(1), row.getString(2), row.getString(3)), shop, shop, shop);
    }

    /** 商家主动向有关联关系（下过单或咨询过）的顾客发起新人工会话。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Sent merchantStart(String shop, MerchantStart input) {
        String customer = OrderService.uuid(input.customerId(), "请选择顾客。");
        String requestId = OrderService.uuid(input.requestId(), "消息请求编号无效。");
        String text = content(input.text());
        var viewer = new Viewer(true, shop);
        boolean related = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM customer_account c WHERE c.id = ? AND (" + SHOP_ORDER + " OR " + SHOP_CONVERSATION + "))",
                Boolean.class, customer, shop, shop));
        if (!related) throw notFound();
        lockEnabledShop(shop);
        var existing = jdbc.query("""
                SELECT m.* FROM support_thread t JOIN support_message m ON m.thread_id = t.id
                WHERE t.shop_id = ? AND t.customer_id = ? AND m.sender = 'merchant' AND m.request_id = ?
                """, SupportService::message, shop, customer, requestId);
        if (!existing.isEmpty()) return replay(viewer, existing.getFirst(), text);
        Sent sent = send(viewer, createThread(customer, shop), requestId, text, null);
        unreadCache.ifPresent(cache -> cache.evictAfterCommit(customer));
        notify(new Viewer(false, customer));
        notify(viewer);
        return sent;
    }

    /** 单侧软删除会话：核对 {@code last_message == expected} 防止并发新消息被误删，同时将本方已读游标推齐至删除点以清零该会话未读数。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(Viewer viewer, String id, long expected) {
        ThreadLock current = lock(viewer, id, false);
        if (current.lastMessage() != expected) throw conflict("有新消息，请查看后再删除对话。");
        boolean changed = jdbc.update("UPDATE support_thread t SET " + viewer.deletedThrough() + " = ?, " + viewer.seen()
                        + " = GREATEST(" + viewer.seen() + ", ?) WHERE t.id = ? AND " + viewer.visible(),
                expected, expected, id) > 0;
        if (changed) {
            if (!viewer.merchant()) unreadCache.ifPresent(cache -> cache.evictAfterCommit(viewer.owner()));
            notify(viewer);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ThreadView markRead(Viewer viewer, String id, long through) {
        ThreadLock current = lock(viewer, id);
        if (through < 0 || through > current.lastMessage()) throw bad("已读位置无效。");
        boolean changed = advanceSeen(viewer, id, through);
        if (changed && !viewer.merchant()) {
            unreadCache.ifPresent(cache -> cache.evictAfterCommit(viewer.owner()));
            notify(viewer);
        }
        return view(viewer, id);
    }

    /** 商家结束会话：核对 {@code last_message == expected} 后将状态置为不可逆终态 {@code closed}，并通知顾客端刷新会话状态。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ThreadView close(String shop, String id, long expected) {
        var viewer = new Viewer(true, shop);
        lockEnabledShop(shop);
        ThreadLock current = lock(viewer, id);
        if (current.lastMessage() != expected) throw conflict("有新消息，请查看后再结束会话。");
        if (!current.status().equals("closed")) {
            jdbc.update("UPDATE support_thread SET status = 'closed', closed_at = CURRENT_TIMESTAMP(6) WHERE id = ?", id);
            notify(new Viewer(false, current.customer()));
        }
        return view(viewer, id);
    }

    private void notify(Viewer audience) {
        events.publishEvent(new SupportNotifications.SupportChanged(audience));
    }

    private String createThread(String customer, String shop) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO support_thread (id, customer_id, shop_id, status) VALUES (?, ?, ?, 'waiting')",
                id, customer, shop);
        return id;
    }

    private Sent send(Viewer viewer, String id, String requestId, String text, ReferenceView reference) {
        jdbc.update("""
                INSERT INTO support_message (thread_id, sender, request_id, body, ref_kind, ref_id, ref_label, ref_order)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, viewer.sender(), requestId, text, reference == null ? null : reference.kind(), reference == null ? null : reference.id(),
                reference == null ? null : reference.label(), reference == null ? null : reference.orderNumber());
        Message message = findMessage(id, viewer.sender(), requestId).getFirst();
        jdbc.update("UPDATE support_thread SET status = ?, last_message = ? WHERE id = ?",
                viewer.merchant() ? "replied" : "waiting", message.id(), id);
        return new Sent(view(viewer, id), message);
    }

    private Sent replay(Viewer viewer, Message original, String text) {
        ThreadView thread = view(viewer, original.threadId());
        if (original.id() <= thread.historyAfter()) throw notFound();
        if (!original.text().equals(text)) throw conflict("消息已发送，请刷新会话后再发送新内容。");
        return new Sent(thread, original);
    }

    private List<Message> findMessage(String thread, String sender, String requestId) {
        return jdbc.query("SELECT * FROM support_message WHERE thread_id = ? AND sender = ? AND request_id = ?",
                SupportService::message, thread, sender, requestId);
    }

    private boolean advanceSeen(Viewer viewer, String id, long through) {
        return jdbc.update("UPDATE support_thread SET " + viewer.seen() + " = ? WHERE id = ? AND " + viewer.seen() + " < ?",
                through, id, through) > 0;
    }

    private ThreadLock lock(Viewer viewer, String id) {
        return lock(viewer, id, true);
    }

    private ThreadLock lock(Viewer viewer, String id, boolean visibleOnly) {
        return jdbc.query("SELECT t.status, t.last_message, t.customer_id FROM support_thread t WHERE " + viewer.scope()
                        + " = ? AND t.id = ?" + (visibleOnly ? " AND " + viewer.visible() : "") + " FOR UPDATE",
                (row, index) -> new ThreadLock(row.getString(1), row.getLong(2), row.getString(3)), viewer.owner(), id).stream().findFirst().orElseThrow(SupportService::notFound);
    }

    private ThreadView view(Viewer viewer, String id) {
        return findView(viewer, id).orElseThrow(SupportService::notFound);
    }

    private Optional<ThreadView> findView(Viewer viewer, String id) {
        return jdbc.query(threadSql(viewer) + " WHERE " + viewer.scope() + " = ? AND t.id = ? AND " + viewer.visible(),
                SupportService::thread, viewer.sender(), viewer.owner(), id).stream().findFirst();
    }

    private static String threadSql(Viewer viewer) { return THREAD.formatted("t." + viewer.deletedThrough(), "t." + viewer.seen()); }

    private void lockEnabledShop(String shop) {
        var enabled = jdbc.query("SELECT enabled FROM platform_shop WHERE id = ? FOR UPDATE", (row, index) -> row.getBoolean(1), shop);
        if (enabled.isEmpty() || !enabled.getFirst()) throw conflict("店铺当前无法接收新消息。");
    }

    private ReferenceView resolveReference(String customer, String shop, Reference reference) {
        if (reference == null) return null;
        String id = OrderService.uuid(reference.id(), "关联内容无效。");
        String kind = reference.kind() == null ? "" : reference.kind();
        return switch (kind) {
            case "product" -> jdbc.query("SELECT name FROM product WHERE tenant_id = ? AND id = ? AND published = TRUE",
                    (r, n) -> new ReferenceView(kind, id, r.getString(1), null), shop, id).stream().findFirst().orElseThrow(SupportService::missingReference);
            case "order" -> jdbc.query("SELECT number FROM mall_order WHERE shop_id = ? AND customer_id = ? AND number = ?",
                    (r, n) -> new ReferenceView(kind, id, "订单 " + id, id), shop, customer, id).stream().findFirst().orElseThrow(SupportService::missingReference);
            case "after-sale" -> jdbc.query("""
                    SELECT o.number FROM mall_after_sale a JOIN mall_order o ON o.number = a.order_number
                    WHERE o.shop_id = ? AND o.customer_id = ? AND a.id = ?
                    """, (r, n) -> new ReferenceView(kind, id, "售后工单 " + id, r.getString(1)), shop, customer, id)
                    .stream().findFirst().orElseThrow(SupportService::missingReference);
            default -> throw bad("关联内容类型无效。");
        };
    }

    private static ThreadView thread(ResultSet row, int index) throws SQLException {
        var sent = row.getTimestamp("sent_at");
        return new ThreadView(row.getString("id"), row.getString("shop_id"), row.getString("shop_name"), row.getBoolean("enabled"),
                row.getString("nickname"), row.getString("status"), row.getLong("last_message"), row.getInt("unread_count"),
                row.getString("excerpt"), sent == null ? null : sent.getTime(), row.getLong("history_after"));
    }

    private static Message message(ResultSet row, int index) throws SQLException {
        String kind = row.getString("ref_kind");
        var reference = kind == null ? null : new ReferenceView(kind, row.getString("ref_id"), row.getString("ref_label"), row.getString("ref_order"));
        return new Message(row.getLong("id"), row.getString("thread_id"), row.getString("sender"), row.getString("body"),
                row.getTimestamp("sent_at").getTime(), reference);
    }

    private static String content(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || length(value) > MESSAGE_LIMIT) throw bad("请填写消息，最多 500 字。");
        return value;
    }

    private static void requireOpen(ThreadLock thread) { if (thread.status().equals("closed")) throw conflict("会话已结束。"); }
    private static ResponseStatusException bad(String detail) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail); }
    private static ResponseStatusException conflict(String detail) { return new ResponseStatusException(HttpStatus.CONFLICT, detail); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到该咨询会话。"); }
    private static ResponseStatusException missingReference() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "所关联的内容已不可用或不属于该店铺。"); }

    record Viewer(boolean merchant, String owner) {
        String scope() { return merchant ? "t.shop_id" : "t.customer_id"; }
        String sender() { return merchant ? "merchant" : "customer"; }
        String seen() { return merchant ? "merchant_seen" : "customer_seen"; }
        String deletedThrough() { return merchant ? "merchant_deleted_through" : "customer_deleted_through"; }
        String visible() { return "(t." + deletedThrough() + " IS NULL OR t.last_message > t." + deletedThrough() + ")"; }
    }
    private record ThreadLock(String status, long lastMessage, String customer) {}
    record Reference(String kind, String id) {}
    record ReferenceView(String kind, String id, String label, String orderNumber) {}
    record Send(String requestId, String text) { @Override public String toString() { return "Send[requestId=" + requestId + "]"; } }
    record CustomerSend(String shopId, String threadId, String requestId, String text, Reference reference, Boolean newThread) {
        CustomerSend(String shopId, String threadId, String requestId, String text, Reference reference) {
            this(shopId, threadId, requestId, text, reference, false);
        }
        boolean startsNewThread() { return Boolean.TRUE.equals(newThread); }
        @Override public String toString() { return "CustomerSend[requestId=" + requestId + "]"; }
    }
    record MerchantStart(String customerId, String requestId, String text) {
        @Override public String toString() { return "MerchantStart[requestId=" + requestId + "]"; }
    }
    record Recipient(String id, String nickname, String username) {}
    record ThreadView(String id, String shopId, String shopName, boolean enabled, String nickname, String status, long lastMessage,
                      int unread, String excerpt, Long sentAt, long historyAfter) {}
    record Message(long id, String threadId, String sender, String text, long sentAt, ReferenceView reference) {
        @Override public String toString() { return "Message[id=" + id + "]"; }
    }
    record Page(ThreadView thread, List<Message> messages, boolean older) {}
    record Sent(ThreadView thread, Message message) {}
}
