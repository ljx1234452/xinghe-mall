package com.commerceai.order;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 订单明细级售后工单领域服务，负责售后资格校验、退款金额核算及工单状态机推进。
 *
 * <p>核心业务规则与并发约束：
 * <ul>
 *   <li>售后类型：{@code after_sale}（常规售后，无直接退款）、{@code refund_only}（仅退款）、{@code return_refund}（退货退款）。</li>
 *   <li>状态流转：申请初始为 {@code pending}；商家驳回转 {@code rejected}；商家同意（{@code accept}）时，退款类工单直接完结为
 *       {@code resolved} 并标记已退款，常规售后先进入 {@code accepted} 再由 {@code resolve} 完结为 {@code resolved}。</li>
 *   <li>互斥隔离：同一订单行存在进行中工单（{@code active_line IS NOT NULL}）或已完成退款（{@link #REFUNDED_TICKET}）时，禁止重复发起申请。</li>
 * </ul>
 */
@Service
public class AfterSalesService {
    private static final Set<String> TYPES = Set.of("after_sale", "refund_only", "return_refund");
    private static final String REFUND_SUCCEEDED = "退款成功";
    static final String REFUNDED = "refunded";
    // 已办结的仅退款/退货退款工单视为该商品行已完成退款，后续永久阻断再次发起售后
    private static final String REFUNDED_TICKET = "(a.status = 'resolved' AND a.type IN ('refund_only', 'return_refund'))";
    // 供智能客服快照与内部工具复用的 SQL 片段：识别占用商品行售后资格的活跃工单或已退款工单
    static final String BLOCKING_TICKET = "(a.active_line IS NOT NULL OR " + REFUNDED_TICKET + ")";
    static final String BLOCKING_STATUS = "CASE WHEN " + REFUNDED_TICKET + " THEN '" + REFUNDED + "' ELSE a.status END";
    private static final Set<String> REASONS = Set.of("wrong_item", "missing_item", "damage", "other",
            "not_received", "no_longer_needed", "quality_issue");
    private static final String READ = """
            SELECT t.*, i.item_name, i.variant_name, i.quantity, i.shop_name, o.status AS order_status
            """ + OrderService.ORDER_TABLES + " JOIN mall_after_sale t ON t.order_number = o.number AND t.line_number = i.line_number";
    private static final String SORT = " ORDER BY t.created_at DESC, t.id DESC";
    private final JdbcTemplate jdbc;
    private final OrderService orders;

    public AfterSalesService(JdbcTemplate jdbc, OrderService orders) { this.jdbc = jdbc; this.orders = orders; }

    /** 校验订单归属当前顾客后，按创建时间倒序返回该订单关联的所有售后工单。 */
    List<Ticket> customerTickets(String customer, String number) {
        if (jdbc.query("SELECT number FROM mall_order WHERE customer_id = ? AND number = ?",
                (row, index) -> row.getString(1), customer, number).isEmpty()) throw notFound("找不到该订单。");
        return jdbc.query(READ + " WHERE o.customer_id = ? AND o.number = ?" + SORT, AfterSalesService::read, customer, number);
    }

    /**
     * 创建售后工单：先对父订单加 {@code FOR UPDATE} 排他锁以串行化同一订单下的并发申请，
     * 并结合数据库生成的 {@code active_line} 唯一索引兜底拦截同一商品行的并发重复提单。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Ticket create(String customer, String number, Application input) {
        jdbc.query("SELECT number FROM mall_order WHERE customer_id = ? AND number = ? FOR UPDATE",
                (row, index) -> row.getString(1), customer, number).stream().findFirst().orElseThrow(() -> notFound("找不到该订单。"));
        Quote quote = quote(orders.forCustomer(customer, number), input);
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update("""
                    INSERT INTO mall_after_sale (id, order_number, line_number, status, reason, description, type, refund_cents)
                    VALUES (?, ?, ?, 'pending', ?, ?, ?, ?)
                    """, id, number, input.lineNumber(), input.reason(), quote.description(), quote.type(), quote.refundCents());
        } catch (DuplicateKeyException duplicate) {
            throw conflict("这条商品明细已有进行中的售后工单。");
        }
        return find("o.customer_id", customer, id);
    }

    /**
     * 售后申请资格校验与退款报价试算（同时供正式提单与智能客服 {@link AssistantActionDrafts} 生成确认卡片复用）：
     * 仅 {@code shipped}/{@code completed} 订单允许申请售后，退款类工单按该明细行实付总额（{@code price * quantity}）核定退款分值。
     */
    Quote quote(OrderService.Order order, Application input) {
        if (!order.status().equals("shipped") && !order.status().equals("completed")) throw conflict("订单发货后才能申请售后。");
        var item = order.items().stream().filter(line -> line.lineNumber() == input.lineNumber()).findFirst()
                .orElseThrow(() -> bad("请选择此订单中的商品。"));
        String type = input.type() == null ? "after_sale" : input.type();
        if (!TYPES.contains(type)) throw bad("请选择售后类型。");
        if (input.reason() == null || !REASONS.contains(input.reason())) throw bad("请选择售后原因。");
        String description = required(input.description(), "说明");
        var blocking = jdbc.query("SELECT " + BLOCKING_STATUS + " FROM mall_after_sale a"
                        + " WHERE a.order_number = ? AND a.line_number = ? AND " + BLOCKING_TICKET,
                (row, index) -> row.getString(1), order.number(), item.lineNumber());
        if (blocking.contains(REFUNDED)) throw conflict("这条商品明细已退款成功。");
        if (!blocking.isEmpty()) throw conflict("这条商品明细已有进行中的售后工单。");
        return new Quote(item, type, description, refundType(type) ? (long) item.price() * item.quantity() : 0L);
    }

    List<Ticket> merchantTickets(String shop) {
        return jdbc.query(READ + " WHERE o.shop_id = ?" + SORT, AfterSalesService::read, shop);
    }

    Ticket merchantTicket(String shop, String id) { return find("o.shop_id", shop, id); }

    /**
     * 商家处理售后工单状态流转：
     * <ul>
     *   <li>{@code accept}：仅允许从 {@code pending} 发起；若为退款类工单直接置为 {@code resolved}（一步完成退款），常规售后置为 {@code accepted}。</li>
     *   <li>{@code reject}：仅允许从 {@code pending} 驳回为 {@code rejected}，必须填写驳回原因。</li>
     *   <li>{@code resolve}：仅允许常规售后从 {@code accepted} 办结为 {@code resolved}，必须填写处理结果。</li>
     * </ul>
     * 更新语句通过 {@code o.shop_id = ? AND t.status = ?} 强制校验租户边界与前置状态，防止跨店越权或并发重复处理。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Ticket update(String shop, String id, Handling input) {
        var ticket = merchantTicket(shop, id);
        String action = input.action() == null ? "" : input.action();
        boolean refund = refundType(ticket.type());
        String requiredStatus;
        String next;
        switch (action) {
            case "accept" -> { requiredStatus = "pending"; next = refund ? "resolved" : "accepted"; }
            case "reject" -> { requiredStatus = "pending"; next = "rejected"; }
            case "resolve" -> { requiredStatus = "accepted"; next = "resolved"; }
            default -> throw bad("请选择售后处理操作。");
        }
        if (!ticket.status().equals(requiredStatus)) throw conflict("工单状态已变化，请刷新后重试。");
        boolean accepting = action.equals("accept");
        boolean closing = !next.equals("accepted");
        String result = refund && next.equals("resolved") ? REFUND_SUCCEEDED
                : accepting ? null : required(input.result(), next.equals("rejected") ? "驳回原因" : "处理结果");
        int changed = jdbc.update("""
                UPDATE mall_after_sale t JOIN mall_order o ON o.number = t.order_number
                SET t.status = ?, t.result = ?,
                    t.accepted_at = IF(?, CURRENT_TIMESTAMP(6), t.accepted_at),
                    t.closed_at = IF(?, CURRENT_TIMESTAMP(6), t.closed_at)
                WHERE t.id = ? AND o.shop_id = ? AND t.status = ?
                """, next, result, accepting, closing, id, shop, requiredStatus);
        if (changed != 1) throw conflict("工单状态已变化，请刷新后重试。");
        return merchantTicket(shop, id);
    }

    private static boolean refundType(String type) {
        return "refund_only".equals(type) || "return_refund".equals(type);
    }

    /** 同一商品行存在多条历史记录时，优先保留 {@code refunded} 终态以准确标记已退款。 */
    static String prioritizeRefund(String existing, String incoming) {
        return REFUNDED.equals(existing) ? existing : incoming;
    }

    private Ticket find(String column, String owner, String id) {
        return jdbc.query(READ + " WHERE " + column + " = ? AND t.id = ?", AfterSalesService::read, owner, id)
                .stream().findFirst().orElseThrow(() -> notFound("找不到该售后工单。"));
    }

    private static Ticket read(ResultSet row, int index) throws SQLException {
        return new Ticket(row.getString("id"), row.getString("order_number"), row.getInt("line_number"), row.getString("item_name"),
                row.getString("variant_name"), row.getInt("quantity"), row.getString("shop_name"), row.getString("order_status"),
                row.getString("status"), row.getString("reason"), row.getString("description"), row.getString("result"),
                time(row, "created_at"), time(row, "accepted_at"), time(row, "closed_at"),
                row.getString("type"), row.getLong("refund_cents"));
    }

    private static Long time(ResultSet row, String name) throws SQLException {
        Timestamp value = row.getTimestamp(name);
        return value == null ? null : value.getTime();
    }

    private static String required(String input, String label) {
        String value = input == null ? "" : input.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > 500) throw bad("请填写" + label + "，最多 500 字。");
        return value;
    }

    private static ResponseStatusException notFound(String detail) { return new ResponseStatusException(HttpStatus.NOT_FOUND, detail); }
    private static ResponseStatusException bad(String detail) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail); }
    private static ResponseStatusException conflict(String detail) { return new ResponseStatusException(HttpStatus.CONFLICT, detail); }

    record Application(int lineNumber, String reason, String description, String type) {
        Application(int lineNumber, String reason, String description) { this(lineNumber, reason, description, null); }
        @Override public String toString() { return "Application[lineNumber=" + lineNumber + "]"; }
    }
    record Quote(OrderService.Item item, String type, String description, long refundCents) {}
    record Handling(String action, String result) {
        @Override public String toString() { return "Handling[action=" + action + "]"; }
    }
    record Ticket(String id, String orderNumber, int lineNumber, String itemName, String variantName, int quantity, String shopName,
                  String orderStatus, String status, String reason, String description, String result, Long createdAt,
                  Long acceptedAt, Long closedAt, String type, long refundCents) {
        @Override public String toString() { return "Ticket[id=" + id + "]"; }
    }
}
