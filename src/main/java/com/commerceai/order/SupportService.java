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

@Service
public class SupportService {
    private static final int PAGE_SIZE = 50;
    private static final String THREAD = """
            SELECT t.id, t.shop_id, t.status, t.last_message, s.name AS shop_name, s.enabled,
                   c.nickname, latest.body AS excerpt, latest.sent_at,
                   (SELECT COUNT(*) FROM support_message unread WHERE unread.thread_id = t.id
                    AND unread.id > %s AND unread.sender <> ?) AS unread_count
            FROM support_thread t JOIN platform_shop s ON s.id = t.shop_id
            LEFT JOIN customer_account c ON c.id = t.customer_id
            LEFT JOIN support_message latest ON latest.id = t.last_message
            """;

    private final JdbcTemplate jdbc;
    private final CartService accounts;
    private final Optional<CustomerUnreadCache> unreadCache;
    private final ApplicationEventPublisher events;

    public SupportService(JdbcTemplate jdbc, CartService accounts, Optional<CustomerUnreadCache> unreadCache,
                          ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.unreadCache = unreadCache;
        this.events = events;
    }

    List<ThreadView> list(Viewer viewer) {
        return jdbc.query(threadSql(viewer) + " WHERE " + viewer.scope() + " = ? ORDER BY t.last_message DESC",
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

    Page history(Viewer viewer, String id, Long before, Long after) {
        if ((before != null && before <= 0) || (after != null && after < 0) || (before != null && after != null)) {
            throw bad("消息位置无效。");
        }
        ThreadView thread = view(viewer, id);
        if (after != null) {
            var rows = jdbc.query("SELECT * FROM support_message WHERE thread_id = ? AND id > ? ORDER BY id LIMIT ?",
                    SupportService::message, id, after, PAGE_SIZE);
            return new Page(thread, rows, false);
        }
        var rows = before == null
                ? jdbc.query("SELECT * FROM support_message WHERE thread_id = ? ORDER BY id DESC LIMIT ?", SupportService::message, id, PAGE_SIZE + 1)
                : jdbc.query("SELECT * FROM support_message WHERE thread_id = ? AND id < ? ORDER BY id DESC LIMIT ?", SupportService::message, id, before, PAGE_SIZE + 1);
        boolean older = rows.size() > PAGE_SIZE;
        if (older) rows.removeLast();
        Collections.reverse(rows);
        return new Page(thread, rows, older);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Sent customerSend(String customer, CustomerSend input) {
        String requestId = OrderService.uuid(input.requestId(), "消息请求编号无效。");
        String text = content(input.text());
        var viewer = new Viewer(false, customer);
        accounts.lockCustomer(customer);
        if (input.threadId() != null) {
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
        if (id == null) {
            id = jdbc.query("SELECT id FROM support_thread WHERE customer_id = ? AND shop_id = ? AND active_slot = 1",
                    (row, index) -> row.getString(1), customer, input.shopId()).stream().findFirst().orElse(null);
            if (id == null) {
                id = UUID.randomUUID().toString();
                jdbc.update("INSERT INTO support_thread (id, customer_id, shop_id, status) VALUES (?, ?, ?, 'waiting')",
                        id, customer, input.shopId());
            }
        }
        requireOpen(lock(viewer, id));
        Sent sent = send(viewer, id, requestId, text, reference);
        notify(new Viewer(true, input.shopId()));
        return sent;
    }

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
        if (!original.text().equals(text)) throw conflict("消息已发送，请刷新会话后再发送新内容。");
        return new Sent(view(viewer, original.threadId()), original);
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
        return jdbc.query("SELECT t.status, t.last_message, t.customer_id FROM support_thread t WHERE " + viewer.scope() + " = ? AND t.id = ? FOR UPDATE",
                (row, index) -> new ThreadLock(row.getString(1), row.getLong(2), row.getString(3)), viewer.owner(), id).stream().findFirst().orElseThrow(SupportService::notFound);
    }

    private ThreadView view(Viewer viewer, String id) {
        return jdbc.query(threadSql(viewer) + " WHERE " + viewer.scope() + " = ? AND t.id = ?",
                SupportService::thread, viewer.sender(), viewer.owner(), id).stream().findFirst().orElseThrow(SupportService::notFound);
    }

    private static String threadSql(Viewer viewer) { return THREAD.formatted("t." + viewer.seen()); }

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
                row.getString("excerpt"), sent == null ? null : sent.getTime());
    }

    private static Message message(ResultSet row, int index) throws SQLException {
        String kind = row.getString("ref_kind");
        var reference = kind == null ? null : new ReferenceView(kind, row.getString("ref_id"), row.getString("ref_label"), row.getString("ref_order"));
        return new Message(row.getLong("id"), row.getString("thread_id"), row.getString("sender"), row.getString("body"),
                row.getTimestamp("sent_at").getTime(), reference);
    }

    private static String content(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > 500) throw bad("请填写消息，最多 500 字。");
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
    }
    private record ThreadLock(String status, long lastMessage, String customer) {}
    record Reference(String kind, String id) {}
    record ReferenceView(String kind, String id, String label, String orderNumber) {}
    record Send(String requestId, String text) { @Override public String toString() { return "Send[requestId=" + requestId + "]"; } }
    record CustomerSend(String shopId, String threadId, String requestId, String text, Reference reference) {
        @Override public String toString() { return "CustomerSend[requestId=" + requestId + "]"; }
    }
    record ThreadView(String id, String shopId, String shopName, boolean enabled, String nickname, String status, long lastMessage,
                      int unread, String excerpt, Long sentAt) {}
    record Message(long id, String threadId, String sender, String text, long sentAt, ReferenceView reference) {
        @Override public String toString() { return "Message[id=" + id + "]"; }
    }
    record Page(ThreadView thread, List<Message> messages, boolean older) {}
    record Sent(ThreadView thread, Message message) {}
}
