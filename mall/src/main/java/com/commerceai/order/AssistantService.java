package com.commerceai.order;

import com.commerceai.TraceIdFilter;
import com.commerceai.platform.PlatformService;
import com.commerceai.product.ProductService;
import com.commerceai.product.ProductVariant;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 智能客服核心编排服务，衔接顾客端会话持久化、Python Agent 远程推理、MCP 工具令牌签发、操作草稿卡片与人工客服转接。
 *
 * <p>核心并发模型与跨服务安全边界：
 * <ul>
 *   <li>分段短事务：发送消息拆分为 {@link #prepareSend}（加顾客行锁写入 {@code customer=completed} 与 {@code agent=pending} 占位行后立即释放事务）、
 *       无事务远程调用 {@link AssistantAgentClient}、以及 {@link #complete}（重获顾客行锁校验归属并落库最终回复），避免远程 LLM 耗时占用数据库连接与行锁。</li>
 *   <li>并发互斥与幂等：同一会话同时仅允许一条 {@code pending} 消息（超过 40 秒自动 {@link #expire} 降级为超时失败）；
 *       相同 {@code requestId} 且内容一致的重试直接幂等重放已有消息对。</li>
 *   <li>零信任回复清洗：{@link #complete} 对 Python Agent 返回的候选订单、候选店铺、跳转链接、政策引用及草稿卡片逐一核验归属权，越权项一律剔除。</li>
 *   <li>跨店隐私隔离转接：转接人工客服提取历史提问（{@link #handoffQuestion}）时，自动跳过纯“转人工”寒暄，并严格拦截包含其他店铺名称或非本店订单号的提问，防止跨店隐私泄露。</li>
 * </ul>
 */
@Service
class AssistantService {
    private static final Logger LOG = LoggerFactory.getLogger(AssistantService.class);
    private static final int PAGE_SIZE = 50;
    private static final int SNAPSHOT_LIMIT = 40;
    private static final String TIMEOUT = "智能客服暂时无法回复。您的消息已保留，可以选择店铺转人工客服。";
    // 提取用户文本中提及的完整 36 位订单 UUID 或 8 位十六进制短前缀，用于快照订单优先级排序与跨店引用审计
    private static final Pattern ORDER_REF = Pattern.compile("(?i)(?<![a-f0-9])([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}|[a-f0-9]{8})(?![a-f0-9])");
    // 识别“帮我转人工客服”等纯转接意图短句：回溯转人工上下文摘要时跳过此类无实质业务诉求的消息
    private static final Pattern TRANSFER_ONLY = Pattern.compile(
            "(?:你好|您好)?(?:请|麻烦)?(?:可以|能不能|能|我想|我要|我需要|想要|需要)?(?:帮我|给我)?"
            + "(?:转接到|转接|转给|转|换|接通|联系|找|叫|咨询|接)?(?:一下)?"
            + "(?:人工(?:客服)?|真人(?:客服)?|商家(?:客服)?|店铺客服|客服人员|店员|店主|客服)"
            + "(?:一下|可以|行)?(?:吧|吗|呢|呀|啊)?(?:谢谢|多谢)?");
    private static final Payload FALLBACK = new Payload(List.of(), List.of(), List.of(), List.of(), true);
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final CartService accounts;
    private final OrderService orders;
    private final ProductService products;
    private final PlatformService platform;
    private final SupportService support;
    private final AssistantAgentClient client;
    private final ShopAssistantPolicies policies;
    private final AssistantContextToken tokens;
    private final AssistantActionDrafts drafts;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;

    AssistantService(JdbcTemplate jdbc, JsonMapper json, CartService accounts, OrderService orders, ProductService products, PlatformService platform,
                     SupportService support, AssistantAgentClient client, ShopAssistantPolicies policies, PlatformTransactionManager manager,
                     ApplicationEventPublisher events, AssistantContextToken tokens, AssistantActionDrafts drafts) {
        this.jdbc = jdbc;
        this.json = json;
        this.accounts = accounts;
        this.orders = orders;
        this.products = products;
        this.platform = platform;
        this.support = support;
        this.client = client;
        this.policies = policies;
        this.tokens = tokens;
        this.drafts = drafts;
        this.tx = new TransactionTemplate(manager);
        this.events = events;
    }

    Page history(String customer, Long before, Long after, String requestId) {
        return history(customer, null, before, after, requestId);
    }

    /**
     * 查询智能客服会话历史消息（支持 {@code requestId} 单轮定位、{@code after} 增量拉取、{@code before} 向上翻页）：
     * 若检测到挂起的 {@code pending} 消息，先在短事务内尝试清理超过 40 秒的超时占位行，并实时刷新历史消息内嵌的确认卡片状态。
     */
    Page history(String customer, String threadId, Long before, Long after, String requestId) {
        if ((before != null && before <= 0) || (after != null && after < 0)
                || (before != null && after != null) || (requestId != null && (before != null || after != null))) {
            throw error(HttpStatus.BAD_REQUEST, "消息位置无效。");
        }
        ThreadView thread = findThread(customer, threadId);
        if (thread == null && threadId != null) throw missingThread();
        if (thread == null) return new Page(null, List.of(), false, false);
        if (pending(thread.id()) != null) tx.executeWithoutResult(status -> {
            accounts.lockCustomer(customer);
            expire(customer, thread.id());
        });
        List<Message> messages;
        boolean older = false;
        if (requestId != null) {
            messages = pair(thread.id(), OrderService.uuid(requestId, "消息请求编号无效。"));
        } else if (after != null) {
            messages = jdbc.query("SELECT * FROM assistant_message WHERE thread_id = ? AND id > ? ORDER BY id LIMIT ?",
                    this::message, thread.id(), after, PAGE_SIZE);
        } else {
            messages = before == null
                    ? jdbc.query("SELECT * FROM assistant_message WHERE thread_id = ? ORDER BY id DESC LIMIT ?", this::message, thread.id(), PAGE_SIZE + 1)
                    : jdbc.query("SELECT * FROM assistant_message WHERE thread_id = ? AND id < ? ORDER BY id DESC LIMIT ?", this::message, thread.id(), before, PAGE_SIZE + 1);
            older = messages.size() > PAGE_SIZE;
            if (older) messages.removeLast();
            Collections.reverse(messages);
        }
        ThreadView latest = findThread(customer, thread.id());
        if (latest == null) throw missingThread();
        return new Page(latest, messages.stream().map(message -> refreshDraft(customer, thread.id(), message)).toList(),
                older, pending(thread.id()) != null);
    }

    AssistantActionDrafts.Card resolveAction(String customer, String rawId, boolean confirm) {
        return drafts.resolve(customer, OrderService.uuid(rawId, "确认卡片编号无效。"), confirm);
    }

    /**
     * 同步问答主流程：阶段一落库占位消息（{@link #prepareSend}），阶段二事务外组装快照并请求 Python Agent，
     * 阶段三校验结果并完成回复落库（{@link #complete}）；远程异常时自动降级写入超时提示并开启人工转接兜底开关。
     */
    Sent send(String customer, Send raw) {
        Start start = prepareSend(customer, raw);
        if (start.replay() != null) return start.replay();
        try {
            AssistantAgentClient.Chat snapshot = snapshot(customer, start);
            AssistantAgentClient.Reply reply = client.chat(snapshot);
            return tx.execute(status -> complete(customer, start.thread(), start.input().requestId(), reply, snapshot));
        } catch (RuntimeException failure) {
            LOG.warn("Mall assistant turn {} failed ({})", start.input().requestId(), failure.getClass().getSimpleName());
            return tx.execute(status -> {
                accounts.lockCustomer(customer);
                fail(customer, start.thread().id(), start.input().requestId(), TIMEOUT);
                return sent(customer, latestOrOriginal(customer, start.thread()), pair(start.thread().id(), start.input().requestId()));
            });
        }
    }

    /**
     * SSE 流式问答主流程：同步完成占位落库或幂等重放判定后，在虚拟线程（{@code assistant-stream}）中消费 Agent 流，
     * 依次向浏览器推送 {@code start} -> {@code status}/{@code token} -> {@code done} 事件，即使流异常也会推送降级后的 {@code done} 收尾。
     */
    SseEmitter sendStream(String customer, Send raw) {
        Start start = prepareSend(customer, raw);
        SseEmitter emitter = new SseEmitter(45_000L);
        AtomicBoolean open = new AtomicBoolean(true);
        emitter.onCompletion(() -> open.set(false));
        emitter.onTimeout(() -> open.set(false));
        emitter.onError(ignored -> open.set(false));
        if (start.replay() != null) {
            emit(emitter, open, "done", start.replay());
            finish(emitter, open);
            return emitter;
        }
        emit(emitter, open, "start", start.initial());
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        Thread.ofVirtual().name("assistant-stream").start(() -> {
            try {
                if (traceId != null) MDC.put(TraceIdFilter.MDC_KEY, traceId);
                AssistantAgentClient.Chat snapshot = snapshot(customer, start);
                AssistantAgentClient.Reply reply = client.streamChat(
                        snapshot,
                        token -> emit(emitter, open, "token", Map.of("content", token)),
                        status -> emit(emitter, open, "status", Map.of("status", status))
                );
                Sent completed = tx.execute(status -> complete(customer, start.thread(), start.input().requestId(), reply, snapshot));
                emit(emitter, open, "done", completed);
                finish(emitter, open);
            } catch (RuntimeException failure) {
                LOG.warn("Mall assistant stream {} failed ({})", start.input().requestId(), failure.getClass().getSimpleName());
                Sent failed = tx.execute(status -> {
                    accounts.lockCustomer(customer);
                    fail(customer, start.thread().id(), start.input().requestId(), TIMEOUT);
                    return sent(customer, latestOrOriginal(customer, start.thread()), pair(start.thread().id(), start.input().requestId()));
                });
                emit(emitter, open, "done", failed);
                finish(emitter, open);
            } finally {
                MDC.remove(TraceIdFilter.MDC_KEY);
            }
        });
        return emitter;
    }

    /**
     * 发送前置事务：在顾客账户行锁（{@code lockCustomer}）保护下校验订单与商品归属、清理超时挂起轮次、执行 {@code requestId} 幂等重放检查，
     * 确保同一会话无并发在途请求后插入顾客提问与 {@code pending} 状态的 Agent 占位消息。
     */
    private Start prepareSend(String customer, Send raw) {
        Send input = new Send(OrderService.uuid(raw.requestId(), "消息请求编号无效。"),
                raw.text() == null ? "" : raw.text().strip(), orderNumber(raw.focusedOrderNumber()),
                orderNumber(raw.selectedOrderNumber()), raw.threadId(), raw.productId());
        if (input.text().isEmpty() || input.text().length() > 500) {
            throw error(HttpStatus.BAD_REQUEST, "请输入 1 至 500 字的消息。");
        }
        return tx.execute(status -> {
            accounts.lockCustomer(customer);
            ThreadView thread = ensureThread(customer, input.threadId());
            String shop = thread.shopId();
            if (input.focusedOrderNumber() != null) orders.forCustomer(customer, input.focusedOrderNumber(), shop);
            if (input.selectedOrderNumber() != null) orders.forCustomer(customer, input.selectedOrderNumber(), shop);
            expire(customer, thread.id());
            List<Message> existing = pair(thread.id(), input.requestId());
            if (!existing.isEmpty()) {
                if (existing.size() != 2 || !existing.getFirst().text().equals(input.text())
                        || !Objects.equals(existing.getFirst().orderNumber(), input.selectedOrderNumber() == null
                                ? input.focusedOrderNumber() : input.selectedOrderNumber())) {
                    throw error(HttpStatus.CONFLICT, "此请求编号已用于另一条消息。");
                }
                if (existing.getLast().status().equals("pending")) throw busy();
                return new Start(input, thread, sent(customer, thread, existing), null, null, null);
            }
            if (pending(thread.id()) != null) throw busy();
            if (shop != null) platform.requirePublicShop(shop);
            var policy = shop == null ? null : policies.requireEnabled(shop);
            var product = productContext(shop, input.productId());
            String reference = input.selectedOrderNumber() == null ? input.focusedOrderNumber() : input.selectedOrderNumber();
            insert(thread.id(), "customer", input.requestId(), "completed", input.text(), reference, null, null);
            insert(thread.id(), "agent", input.requestId(), "pending", "", null, null, null);
            List<Message> created = pair(thread.id(), input.requestId());
            touch(customer, thread.id(), created.getLast().id());
            return new Start(input, thread, null, new Sent(thread, created.getFirst(), created.getLast(), null), policy, product);
        });
    }

    private void emit(SseEmitter emitter, AtomicBoolean open, String event, Object data) {
        if (!open.get()) return;
        try {
            emitter.send(SseEmitter.event().name(event).data(json.writeValueAsString(data), MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException ignored) {
            open.set(false);
        }
    }

    private static void finish(SseEmitter emitter, AtomicBoolean open) {
        if (!open.compareAndSet(true, false)) return;
        try {
            emitter.complete();
        } catch (IllegalStateException ignored) {
            // Client already disconnected.
        }
    }

    /**
     * 顾客主动转人工客服：支持 {@code requestId} 与 {@code originalRequestId} 双层幂等重放，
     * 自动关联本轮或上一轮订单/商品上下文创建或复用 {@link SupportService} 店铺人工会话，并将当前在途 {@code pending} 轮次收敛为“已转人工客服”。
     */
    Transferred transfer(String customer, Transfer input) {
        String request = OrderService.uuid(input.requestId(), "消息请求编号无效。");
        String order = orderNumber(input.orderNumber());
        String requestedShop = shopScope(input.shopId());
        String requestedOrigin = input.originalRequestId() == null ? null
                : OrderService.uuid(input.originalRequestId(), "原消息请求编号无效。");
        return tx.execute(status -> {
            accounts.lockCustomer(customer);
            ThreadView thread = ensureThread(customer, input.threadId());
            String shop = thread.shopId() == null ? requestedShop : thread.shopId();
            if (shop == null) throw error(HttpStatus.BAD_REQUEST, "请选择店铺。");
            if (requestedShop != null && !requestedShop.equals(shop)) {
                throw error(HttpStatus.NOT_FOUND, "该店铺不属于当前对话。");
            }
            List<Message> previous = pair(thread.id(), request);
            if (!previous.isEmpty()) {
                Message replay = previous.getLast();
                if (replay.handoffThreadId() == null) throw error(HttpStatus.CONFLICT, "此请求编号已用于另一条消息。");
                SupportService.ThreadView target = support.customerThread(customer, replay.handoffThreadId());
                if (!target.shopId().equals(shop) || (order != null && !order.equals(replay.orderNumber()))) {
                    throw error(HttpStatus.CONFLICT, "此请求编号已用于另一笔转接。");
                }
                return new Transferred(thread, replay, target);
            }
            String inFlight = thread.shopId() == null ? null : pending(thread.id());
            String origin = requestedOrigin == null ? inFlight : requestedOrigin;
            String originOrder = null;
            if (origin != null) {
                List<Message> turn = pair(thread.id(), origin);
                if (turn.isEmpty() || !turn.getFirst().sender().equals("customer") || turn.getFirst().id() <= thread.contextAfter()) {
                    throw error(HttpStatus.NOT_FOUND, "找不到关联的提问。");
                }
                Message last = turn.getLast();
                if (last.handoffThreadId() != null) {
                    SupportService.ThreadView target = support.customerThread(customer, last.handoffThreadId());
                    if (!target.shopId().equals(shop)) {
                        throw error(HttpStatus.CONFLICT, "这条提问已转接至另一笔咨询。");
                    }
                    return new Transferred(thread, last, target);
                }
                if (thread.shopId() != null) {
                    originOrder = last.orderNumber() != null ? last.orderNumber() : turn.getFirst().orderNumber();
                }
            }
            List<OrderService.Order> owned = orders.customerOrders(customer, thread.shopId());
            String previousNumber = order == null && originOrder == null && input.productId() == null ? previousOrder(thread) : originOrder;
            String linked = order == null
                    ? owned.stream().filter(item -> item.number().equals(previousNumber) && item.shopId().equals(shop))
                            .map(OrderService.Order::number).findFirst().orElse(null)
                    : order;
            if (order != null && owned.stream().noneMatch(item -> item.number().equals(order) && item.shopId().equals(shop))) {
                throw error(HttpStatus.NOT_FOUND, "所关联的订单已不可用或不属于该店铺。");
            }
            String productId = linked == null && input.productId() != null
                    ? requireProductId(thread.shopId(), input.productId()) : null;
            SupportService.ThreadView target = handoff(customer, shop, linked, productId, request, thread, null, null, owned);
            if (origin != null) {
                jdbc.update("""
                        UPDATE assistant_message SET handoff_thread_id = ?
                        WHERE thread_id = ? AND sender = 'agent' AND request_id = ? AND id > ?
                        """, target.id(), thread.id(), origin, thread.contextAfter());
                fail(customer, thread.id(), origin, "已转人工客服。");
            }
            if (inFlight != null && !inFlight.equals(origin)) {
                fail(customer, thread.id(), inFlight, "已转人工客服。");
            }
            insert(thread.id(), "agent", request, "completed", transferText(target), linked, null, target.id());
            Message message = pair(thread.id(), request).getLast();
            touch(customer, thread.id(), message.id());
            return new Transferred(findThread(customer, thread.id()), message, target);
        });
    }

    ThreadView reset(String customer) {
        return reset(customer, null);
    }

    ThreadView reset(String customer, String threadId) {
        return tx.execute(status -> {
            accounts.lockCustomer(customer);
            ThreadView thread = ensureThread(customer, threadId);
            expire(customer, thread.id());
            if (pending(thread.id()) != null) throw busy();
            jdbc.update("""
                    UPDATE assistant_thread SET agent_thread_id = ?, context_after = last_message,
                        updated_at = CURRENT_TIMESTAMP(6) WHERE id = ?
                    """, UUID.randomUUID().toString(), thread.id());
            notifyCustomer(customer);
            return findThread(customer, thread.id());
        });
    }

    List<ThreadSummary> conversations(String customer) {
        return conversations(customer, null);
    }

    List<ThreadSummary> conversations(String customer, String shopId) {
        return jdbc.query("""
                SELECT t.id, t.shop_id, t.updated_at, (
                    SELECT LEFT(m.body, 50) FROM assistant_message m
                    WHERE m.thread_id = t.id AND m.sender = 'customer' ORDER BY m.id LIMIT 1
                ) AS title
                FROM assistant_thread t WHERE t.customer_id = ? AND t.shop_id <=> ? AND t.deleted_at IS NULL
                ORDER BY t.updated_at DESC, t.id DESC
                """, (row, index) -> new ThreadSummary(row.getString(1), row.getString("title"),
                row.getTimestamp("updated_at").getTime(), row.getString("shop_id")), customer, shopScope(shopId));
    }

    ThreadView create(String customer, String rawId) {
        return create(customer, rawId, null);
    }

    ThreadView create(String customer, String rawId, String shopId) {
        String id = OrderService.uuid(rawId, "对话编号无效。");
        String shop = shopScope(shopId);
        return tx.execute(status -> {
            accounts.lockCustomer(customer);
            var existing = findThread(customer, id);
            if (existing != null) {
                if (!Objects.equals(existing.shopId(), shop)) throw error(HttpStatus.CONFLICT, "该对话已绑定其他范围。");
                return existing;
            }
            if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM assistant_thread WHERE id = ?)",
                    Boolean.class, id))) throw missingThread();
            if (shop != null) platform.requirePublicShop(shop);
            var created = insertThread(customer, id, shop);
            notifyCustomer(customer);
            return created;
        });
    }

    void delete(String customer, String id) {
        tx.executeWithoutResult(status -> {
            accounts.lockCustomer(customer);
            if (findThread(customer, id) == null) {
                if (Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM assistant_thread WHERE id = ? AND customer_id = ? AND deleted_at IS NOT NULL)
                        """, Boolean.class, id, customer))) return;
                throw missingThread();
            }
            expire(customer, id);
            if (pending(id) != null) throw busy();
            jdbc.update("UPDATE assistant_thread SET deleted_at = CURRENT_TIMESTAMP(6) WHERE id = ? AND customer_id = ?", id, customer);
            notifyCustomer(customer);
        });
    }

    /**
     * 收敛单轮 Agent 回复并持久化：
     * 1. 若本轮已因超时或人工转接脱离 {@code pending} 状态，直接幂等返回最新消息对，丢弃迟到的 Agent 回复；
     * 2. 当开启 {@code contextToken} 工具模式时，补全 Agent 通过内部工具新检索出的 36 位完整订单号归属映射；
     * 3. 过滤越权的候选订单、店铺、跳转链接与跨版本知识引用，必要时自动触发人工转接或绑定本轮确认卡片。
     */
    private Sent complete(String customer, ThreadView original, String request, AssistantAgentClient.Reply reply,
                          AssistantAgentClient.Chat snapshot) {
        String thread = original.id();
        accounts.lockCustomer(customer);
        expire(customer, thread);
        List<Message> messages = pair(thread, request);
        if (!messages.getLast().status().equals("pending")) return sent(customer, latestOrOriginal(customer, original), messages);
        if (original.shopId() != null) {
            platform.requirePublicShop(original.shopId());
            policies.requireEnabled(original.shopId());
        }
        Map<String, String> orderShops = new HashMap<>();
        snapshot.orders().forEach(order -> orderShops.put(order.number(), order.shopId()));
        Set<String> shops = new HashSet<>();
        snapshot.enabledShops().forEach(shop -> shops.add(shop.shopId()));
        var action = reply.handoff();
        if (snapshot.contextToken() != null) {
            var references = new HashSet<String>();
            references.add(reply.selectedOrderNumber());
            if (action != null) references.add(action.orderNumber());
            reply.orderChoices().forEach(choice -> references.add(choice.orderNumber()));
            reply.actionLinks().forEach(link -> references.add(link.orderNumber()));
            references.stream().filter(Objects::nonNull).filter(number -> number.length() == 36)
                    .filter(number -> !orderShops.containsKey(number)).limit(40)
                    .forEach(number -> orders.scopedOrderReferences(customer, original.shopId(), number).stream()
                            .filter(order -> number.equals(order.number())).forEach(order -> orderShops.put(number, order.shopId())));
        }
        SupportService.ThreadView target = null;
        String reference = orderShops.containsKey(reply.selectedOrderNumber()) ? reply.selectedOrderNumber() : null;
        if (action != null && shops.contains(action.shopId())
                && (action.orderNumber() == null || action.shopId().equals(orderShops.get(action.orderNumber())))) {
            String productId = snapshot.product() == null ? null : snapshot.product().id();
            target = handoff(customer, action.shopId(), action.orderNumber(), productId, request, original, request, reference,
                    orders.customerOrders(customer, original.shopId()));
            if (action.orderNumber() != null) reference = action.orderNumber();
        }
        var draft = reply.actionDraft() == null ? null
                : drafts.forTurn(customer, thread, request, reply.actionDraft().draftId());
        if (draft != null && action == null) reference = draft.orderNumber();
        var payload = new Payload(reply.orderChoices().stream().filter(choice ->
                choice.shopId() != null && choice.shopId().equals(orderShops.get(choice.orderNumber()))).toList(),
                reply.shopChoices().stream().filter(shop -> shops.contains(shop.shopId())).toList(),
                reply.actionLinks().stream().filter(link -> orderShops.containsKey(link.orderNumber())).toList(),
                AssistantAgentClient.scopedCitations(reply.citations(), snapshot.policyScope()),
                reply.suggestHuman() || reply.policyUnavailable() || (action != null && target == null), draft);
        String body = reply.reply();
        if (body == null || body.isBlank() || body.length() > 12000) throw new IllegalArgumentException("Invalid assistant reply");
        jdbc.update("""
                UPDATE assistant_message SET status = 'completed', body = ?, ref_id = ?, payload_json = ?, handoff_thread_id = ?
                WHERE thread_id = ? AND sender = 'agent' AND request_id = ? AND status = 'pending'
                """, body, reference, json.writeValueAsString(payload), target == null ? null : target.id(), thread, request);
        touch(customer, thread, messages.getLast().id());
        return sent(customer, latestOrOriginal(customer, original), pair(thread, request));
    }

    private String previousOrder(ThreadView thread) {
        return jdbc.query("""
                SELECT a.ref_id FROM assistant_message a WHERE a.thread_id = ? AND a.id > ? AND a.sender = 'agent'
                    AND a.status = 'completed' AND a.ref_id IS NOT NULL
                    AND EXISTS (SELECT 1 FROM assistant_message u
                        WHERE u.thread_id = a.thread_id AND u.request_id = a.request_id AND u.sender = 'customer')
                ORDER BY a.id DESC LIMIT 1
                """, (row, index) -> row.getString(1), thread.id(), thread.contextAfter()).stream().findFirst().orElse(null);
    }

    /**
     * 组装发往 Python Agent 的单轮对话快照：
     * 截取 {@code context_after} 之后最近 4 轮已完成历史，按焦点订单/文本提及订单号/店铺与商品名相关性挑选最多 40 笔订单摘要，
     * 合并各商品行的活跃售后与已退款状态，并签发绑定当前轮次的 60 秒 {@code X-Mall-Context} 工具令牌。
     */
    private AssistantAgentClient.Chat snapshot(String customer, Start start) {
        ThreadView thread = start.thread();
        Send input = start.input();
        String previous = previousOrder(thread);
        String shop = thread.shopId();
        List<AssistantAgentClient.HistoryTurn> history = jdbc.query("""
                SELECT LEFT(u.body, 500), LEFT(a.body, 1200)
                FROM assistant_message a
                JOIN assistant_message u ON u.thread_id = a.thread_id AND u.request_id = a.request_id
                    AND u.sender = 'customer'
                WHERE a.thread_id = ? AND a.id > ? AND a.sender = 'agent' AND a.status = 'completed'
                    AND a.request_id <> ?
                ORDER BY a.id DESC LIMIT 4
                """, (row, index) -> new AssistantAgentClient.HistoryTurn(row.getString(1), row.getString(2)),
                thread.id(), thread.contextAfter(), input.requestId());
        Collections.reverse(history);
        List<OrderService.Order> owned = orders.customerOrders(customer, shop);
        Set<String> refs = new HashSet<>();
        ORDER_REF.matcher(input.text()).results().forEach(match -> refs.add(match.group().toLowerCase(Locale.ROOT)));
        Comparator<OrderService.Order> priority = Comparator.comparingInt(order -> {
            if (order.number().equals(input.selectedOrderNumber()) || order.number().equals(input.focusedOrderNumber())
                    || order.number().equals(previous) || refs.stream().anyMatch(order.number()::startsWith)) return 0;
            if (input.text().contains(order.shopName()) || order.items().stream().anyMatch(item -> input.text().contains(item.itemName()))) return 1;
            return 2;
        });
        List<OrderService.Order> chosen = owned.stream().sorted(priority).limit(SNAPSHOT_LIMIT).toList();
        Map<String, Map<Integer, String>> active = new HashMap<>();
        jdbc.query("""
                SELECT a.order_number, a.line_number, %s
                FROM mall_after_sale a JOIN mall_order o ON o.number = a.order_number
                WHERE o.customer_id = ? AND (? IS NULL OR o.shop_id = ?) AND %s
                """.formatted(AfterSalesService.BLOCKING_STATUS, AfterSalesService.BLOCKING_TICKET), row -> {
            active.computeIfAbsent(row.getString(1), ignored -> new HashMap<>())
                    .merge(row.getInt(2), row.getString(3), AfterSalesService::prioritizeRefund);
        }, customer, shop, shop);
        var available = shop == null ? platform.publicShops() : List.of(platform.requirePublicShop(shop));
        List<AssistantAgentClient.Shop> shops = available.stream()
                .map(entry -> new AssistantAgentClient.Shop(entry.id(), entry.name())).toList();
        String previousInScope = shop == null || chosen.stream().anyMatch(order -> order.number().equals(previous)) ? previous : null;
        var policy = shop == null ? platformPolicy(input, owned, shops) : start.policy();
        return new AssistantAgentClient.Chat(thread.agentThreadId(), input.requestId(), input.text(), input.focusedOrderNumber(),
                input.selectedOrderNumber(), previousInScope, shops,
                chosen.stream().map(order -> snapshotOrder(order, active.getOrDefault(order.number(), Map.of()))).toList(),
                owned.size() > SNAPSHOT_LIMIT, history, shop, policy, start.product(),
                tokens.issue(customer, shop, thread.id(), input.requestId()));
    }

    ShopStatus shopStatus(String rawShop) {
        String shop = shopScope(rawShop);
        return jdbc.query("""
                SELECT s.id, s.name, s.enabled, s.enabled AND COALESCE(settings.enabled, TRUE)
                FROM platform_shop s LEFT JOIN shop_assistant_settings settings ON settings.shop_id = s.id
                WHERE s.id = ? AND s.approval_status = 'approved'
                """, (row, index) -> new ShopStatus(row.getString(1), row.getString(2), row.getBoolean(3), row.getBoolean(4)), shop)
                .stream().findFirst().orElseThrow(() -> error(HttpStatus.NOT_FOUND, "店铺暂不可用。"));
    }

    private AssistantAgentClient.ProductContext productContext(String shop, String rawId) {
        if (rawId == null) return null;
        String id = requireProductId(shop, rawId);
        var product = products.getForShop(shop, id);
        return new AssistantAgentClient.ProductContext(product.id(), shop, product.name(), product.description(),
                product.variants().stream().map(ProductVariant::name).toList());
    }

    private static String requireProductId(String shop, String id) {
        if (shop == null) throw error(HttpStatus.BAD_REQUEST, "请选择商品所属店铺。");
        return OrderService.uuid(id, "商品编号无效。");
    }

    private AssistantAgentClient.PolicyScope platformPolicy(Send input, List<OrderService.Order> owned,
                                                            List<AssistantAgentClient.Shop> shops) {
        var mentioned = shops.stream().filter(shop -> input.text().contains(shop.shopName())).toList();
        if (mentioned.size() > 1) return null;
        String number = input.selectedOrderNumber() != null ? input.selectedOrderNumber() : input.focusedOrderNumber();
        String orderShop = owned.stream().filter(order -> order.number().equals(number))
                .map(OrderService.Order::shopId).findFirst().orElse(null);
        if (mentioned.isEmpty()) return shops.stream().anyMatch(shop -> shop.shopId().equals(orderShop))
                ? policies.active(orderShop) : null;
        String named = mentioned.getFirst().shopId();
        return orderShop == null || named.equals(orderShop) ? policies.active(named) : null;
    }

    static AssistantAgentClient.Order snapshotOrder(OrderService.Order order, Map<Integer, String> tickets) {
        boolean shipped = order.status().equals("shipped") || order.status().equals("completed");
        var items = order.items();
        return new AssistantAgentClient.Order(order.number(), order.shopId(), order.shopName(), order.status(),
                items.stream().map(AssistantService::itemLabel).toList(),
                items.stream().map(item -> new AssistantAgentClient.Item(item.itemName(), orderVariant(item), item.quantity())).toList(),
                order.createdAt(), order.shipping() == null ? null : order.shipping().carrier(),
                order.shipping() == null ? null : order.shipping().tracking(), order.shippedAt(),
                order.cancelRequest() != null && order.cancelRequest().status().equals("pending"),
                shipped ? items.stream().filter(item -> !tickets.containsKey(item.lineNumber())).map(AssistantService::itemLabel).toList() : List.of(),
                items.stream().filter(item -> tickets.containsKey(item.lineNumber())
                        && !AfterSalesService.REFUNDED.equals(tickets.get(item.lineNumber()))).map(item ->
                        itemLabel(item) + ("accepted".equals(tickets.get(item.lineNumber())) ? "（已受理）" : "（待受理）")).toList(),
                items.stream().filter(item -> AfterSalesService.REFUNDED.equals(tickets.get(item.lineNumber())))
                        .map(AssistantService::itemLabel).toList());
    }

    private static String itemLabel(OrderService.Item item) {
        String variant = orderVariant(item);
        return variant == null ? item.itemName() : item.itemName() + " " + variant;
    }

    private static String orderVariant(OrderService.Item item) {
        return item.variantName() == null || item.variantName().isBlank() ? null : item.variantName();
    }

    private SupportService.ThreadView handoff(String customer, String shop, String order, String productId, String request, ThreadView thread,
                                             String automaticRequest, String selectedOrder, List<OrderService.Order> owned) {
        String question = handoffQuestion(thread, shop, automaticRequest, selectedOrder, owned);
        String supportRequest = UUID.nameUUIDFromBytes(("assistant:" + request).getBytes(StandardCharsets.UTF_8)).toString();
        return support.handoffFromAssistant(customer, shop, supportRequest, order, productId, question);
    }

    /**
     * 回溯筛选可安全透传给目标店铺人工客服的最近一条实质性顾客提问：
     * 过滤掉纯“转人工”指令后，校验关联订单、文本提及的店铺名及正则匹配出的订单号均不包含其他店铺信息，否则返回 {@code null} 仅发送纯转接头。
     */
    private String handoffQuestion(ThreadView thread, String shop, String automaticRequest, String selectedOrder,
                                   List<OrderService.Order> owned) {
        Map<String, String> shopNames = new HashMap<>();
        jdbc.query("SELECT id, name FROM platform_shop WHERE approval_status = 'approved'", rows -> {
            shopNames.put(rows.getString(1), compact(rows.getString(2)));
        });
        var candidate = jdbc.query("""
                SELECT u.body, u.request_id, u.ref_id, a.ref_id AS reply_ref
                FROM assistant_message u LEFT JOIN assistant_message a ON a.thread_id = u.thread_id
                    AND a.request_id = u.request_id AND a.sender = 'agent' AND a.id > ?
                WHERE u.thread_id = ? AND u.sender = 'customer' AND u.id > ? ORDER BY u.id DESC
                """, rows -> {
            while (rows.next()) {
                String text = rows.getString(1);
                if (!transferOnly(text, shopNames.values())) {
                    return new HandoffQuestion(text, rows.getString(2), rows.getString(3), rows.getString(4));
                }
            }
            return null;
        }, thread.contextAfter(), thread.id(), thread.contextAfter());
        if (candidate == null) return null;
        if (!belongsToShop(candidate.userOrder(), shop, owned) || !belongsToShop(candidate.replyOrder(), shop, owned)
                || (candidate.request().equals(automaticRequest) && !belongsToShop(selectedOrder, shop, owned))) return null;

        String text = compact(candidate.text());
        boolean mentionsAnotherShop = shopNames.entrySet().stream().anyMatch(entry ->
                !entry.getKey().equals(shop) && !entry.getValue().isEmpty() && text.contains(entry.getValue()))
                || owned.stream().filter(item -> !item.shopId().equals(shop)).map(OrderService.Order::shopName)
                        .map(AssistantService::compact).anyMatch(name -> !name.isEmpty() && text.contains(name));
        if (mentionsAnotherShop) return null;
        String normalized = Normalizer.normalize(candidate.text(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\u2010-\\u2015\\u2212]", "-");
        boolean foreignReference = ORDER_REF.matcher(normalized).results()
                .anyMatch(match -> !belongsToShop(match.group(), shop, owned));
        return foreignReference ? null : candidate.text();
    }

    private static boolean transferOnly(String text, Collection<String> shopNames) {
        String phrase = compact(text);
        if (phrase.isEmpty()) return true;
        for (String name : shopNames) {
            if (!name.isEmpty()) phrase = phrase.replace(name + "的", "").replace(name, "");
        }
        return TRANSFER_ONLY.matcher(phrase).matches();
    }

    private static boolean belongsToShop(String reference, String shop, List<OrderService.Order> orders) {
        if (reference == null) return true;
        var matching = orders.stream().filter(order -> order.number().startsWith(reference)).toList();
        return !matching.isEmpty() && matching.stream().allMatch(order -> order.shopId().equals(shop));
    }

    private static String compact(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{Z}\\p{P}\\s]", "");
    }

    private static String transferText(SupportService.ThreadView target) {
        return "已转接「" + target.shopName() + "」人工客服。";
    }

    private void expire(String customer, String thread) {
        int count = jdbc.update("""
                UPDATE assistant_message SET status = 'failed', body = ?, payload_json = ?
                WHERE thread_id = ? AND status = 'pending' AND sent_at <= TIMESTAMPADD(SECOND, -40, CURRENT_TIMESTAMP(6))
                """, TIMEOUT, json.writeValueAsString(FALLBACK), thread);
        if (count > 0) notifyCustomer(customer);
    }

    private void fail(String customer, String thread, String request, String body) {
        int count = jdbc.update("""
                UPDATE assistant_message SET status = 'failed', body = ?, payload_json = ?
                WHERE thread_id = ? AND sender = 'agent' AND request_id = ? AND status = 'pending'
                """, body, json.writeValueAsString(FALLBACK), thread, request);
        if (count > 0) notifyCustomer(customer);
    }

    private String pending(String thread) {
        return jdbc.query("SELECT request_id FROM assistant_message WHERE thread_id = ? AND status = 'pending' LIMIT 1",
                (row, index) -> row.getString(1), thread).stream().findFirst().orElse(null);
    }

    private void insert(String thread, String sender, String request, String status, String text, String reference,
                        Payload payload, String handoff) {
        jdbc.update("""
                INSERT INTO assistant_message (thread_id, sender, request_id, status, body, ref_id, payload_json, handoff_thread_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, thread, sender, request, status, text, reference, payload == null ? null : json.writeValueAsString(payload), handoff);
    }

    private List<Message> pair(String thread, String request) {
        return jdbc.query("SELECT * FROM assistant_message WHERE thread_id = ? AND request_id = ? ORDER BY id", this::message, thread, request);
    }

    private Message message(ResultSet row, int index) throws SQLException {
        String payload = row.getString("payload_json");
        return new Message(row.getLong("id"), row.getString("sender"), row.getString("request_id"), row.getString("status"),
                row.getString("body"), row.getString("ref_id"), payload == null ? null : json.readValue(payload, Payload.class),
                row.getString("handoff_thread_id"), row.getTimestamp("sent_at").getTime());
    }

    private ThreadView findThread(String customer, String id) {
        String sql = """
                SELECT id, agent_thread_id, context_after, last_message, shop_id FROM assistant_thread
                WHERE customer_id = ? AND deleted_at IS NULL
                """;
        return jdbc.query(sql + (id == null ? " AND shop_id IS NULL ORDER BY updated_at DESC, id DESC LIMIT 1" : " AND id = ?"),
                (row, index) -> new ThreadView(row.getString(1), row.getString(2), row.getLong(3), row.getLong(4), row.getString(5)),
                id == null ? new Object[]{customer} : new Object[]{customer, id}).stream().findFirst().orElse(null);
    }

    private ThreadView ensureThread(String customer, String id) {
        ThreadView thread = findThread(customer, id);
        if (thread != null) return thread;
        if (id != null) throw missingThread();
        return insertThread(customer, UUID.randomUUID().toString(), null);
    }

    private ThreadView insertThread(String customer, String id, String shop) {
        jdbc.update("INSERT INTO assistant_thread (id, customer_id, agent_thread_id, shop_id) VALUES (?, ?, ?, ?)",
                id, customer, UUID.randomUUID().toString(), shop);
        return findThread(customer, id);
    }

    private ThreadView latestOrOriginal(String customer, ThreadView original) {
        return Objects.requireNonNullElse(findThread(customer, original.id()), original);
    }

    private void touch(String customer, String thread, long id) {
        jdbc.update("""
                UPDATE assistant_thread SET last_message = GREATEST(last_message, ?), updated_at = CURRENT_TIMESTAMP(6)
                WHERE id = ?
                """, id, thread);
        notifyCustomer(customer);
    }

    private void notifyCustomer(String customer) {
        events.publishEvent(new SupportNotifications.SupportChanged(new SupportService.Viewer(false, customer)));
    }

    private Sent sent(String customer, ThreadView thread, List<Message> pair) {
        Message agent = refreshDraft(customer, thread.id(), pair.getLast());
        String target = agent.handoffThreadId();
        return new Sent(thread, pair.getFirst(), agent, target == null ? null : support.findCustomerThread(customer, target).orElse(null));
    }

    private Message refreshDraft(String customer, String thread, Message message) {
        Payload payload = message.payload();
        if (payload == null || payload.actionDraft() == null) return message;
        var card = drafts.forTurn(customer, thread, message.requestId(), payload.actionDraft().draftId());
        return new Message(message.id(), message.sender(), message.requestId(), message.status(), message.text(),
                message.orderNumber(), new Payload(payload.orderChoices(), payload.shopChoices(), payload.actionLinks(),
                payload.citations(), payload.fallbackHandoff(), card), message.handoffThreadId(), message.sentAt());
    }

    private static String orderNumber(String raw) {
        return raw == null ? null : OrderService.uuid(raw, "订单编号无效。");
    }
    private static String shopScope(String shop) {
        if (shop != null && (shop.isEmpty() || shop.length() > 32 || !shop.equals(shop.strip()))) {
            throw error(HttpStatus.BAD_REQUEST, "请选择店铺。");
        }
        return shop;
    }
    private static ResponseStatusException busy() { return error(HttpStatus.CONFLICT, "上一条消息还在处理，请稍候。"); }
    private static ResponseStatusException missingThread() { return error(HttpStatus.NOT_FOUND, "找不到该智能客服对话。"); }
    private static ResponseStatusException error(HttpStatus status, String message) { return new ResponseStatusException(status, message); }

    record Send(String requestId, String text, String focusedOrderNumber, String selectedOrderNumber, String threadId, String productId) {
        Send(String requestId, String text, String focusedOrderNumber, String selectedOrderNumber, String threadId) {
            this(requestId, text, focusedOrderNumber, selectedOrderNumber, threadId, null);
        }
        Send(String requestId, String text, String focusedOrderNumber, String selectedOrderNumber) {
            this(requestId, text, focusedOrderNumber, selectedOrderNumber, null);
        }
    }
    record Transfer(String requestId, String shopId, String orderNumber, String originalRequestId, String threadId, String productId) {
        Transfer(String requestId, String shopId, String orderNumber, String originalRequestId, String threadId) {
            this(requestId, shopId, orderNumber, originalRequestId, threadId, null);
        }
        Transfer(String requestId, String shopId, String orderNumber, String originalRequestId) {
            this(requestId, shopId, orderNumber, originalRequestId, null);
        }
    }
    record ShopStatus(String shopId, String shopName, boolean open, boolean enabled) {}
    record ThreadView(String id, String agentThreadId, long contextAfter, long lastMessage, String shopId) {}
    record ThreadSummary(String id, String title, long updatedAt, String shopId) {}
    record Message(long id, String sender, String requestId, String status, String text, String orderNumber, Payload payload,
                   String handoffThreadId, long sentAt) {}
    record Payload(List<AssistantAgentClient.OrderChoice> orderChoices, List<AssistantAgentClient.Shop> shopChoices,
                   List<AssistantAgentClient.ActionLink> actionLinks, List<AssistantAgentClient.Citation> citations, boolean fallbackHandoff,
                   @JsonInclude(JsonInclude.Include.NON_NULL) AssistantActionDrafts.Card actionDraft) {
        Payload(List<AssistantAgentClient.OrderChoice> orderChoices, List<AssistantAgentClient.Shop> shopChoices,
                List<AssistantAgentClient.ActionLink> actionLinks, List<AssistantAgentClient.Citation> citations, boolean fallbackHandoff) {
            this(orderChoices, shopChoices, actionLinks, citations, fallbackHandoff, null);
        }
    }
    record Page(ThreadView thread, List<Message> messages, boolean older, boolean busy) {}
    record Sent(ThreadView thread, Message userMessage, Message agentMessage, SupportService.ThreadView handoffThread) {}
    record Transferred(ThreadView thread, Message assistantMessage, SupportService.ThreadView handoffThread) {}
    private record Start(Send input, ThreadView thread, Sent replay, Sent initial, AssistantAgentClient.PolicyScope policy,
                         AssistantAgentClient.ProductContext product) {}
    private record HandoffQuestion(String text, String request, String userOrder, String replyOrder) {}
}
