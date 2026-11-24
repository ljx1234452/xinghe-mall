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

@Service
public class AfterSalesService {
    private static final Set<String> REASONS = Set.of("wrong_item", "missing_item", "damage", "other");
    private static final String READ = """
            SELECT t.*, i.item_name, i.variant_name, i.quantity, i.shop_name, o.status AS order_status
            """ + OrderService.ORDER_TABLES + " JOIN mall_after_sale t ON t.order_number = o.number AND t.line_number = i.line_number";
    private static final String SORT = " ORDER BY t.created_at DESC, t.id DESC";
    private final JdbcTemplate jdbc;
    private final OrderService orders;

    public AfterSalesService(JdbcTemplate jdbc, OrderService orders) { this.jdbc = jdbc; this.orders = orders; }

    List<Ticket> customerTickets(String customer, String number) {
        if (jdbc.query("SELECT number FROM mall_order WHERE customer_id = ? AND number = ?",
                (row, index) -> row.getString(1), customer, number).isEmpty()) throw notFound("找不到该订单。");
        return jdbc.query(READ + " WHERE o.customer_id = ? AND o.number = ?" + SORT, AfterSalesService::read, customer, number);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Ticket create(String customer, String number, Application input) {
        var status = jdbc.query("SELECT status FROM mall_order WHERE customer_id = ? AND number = ? FOR UPDATE",
                (row, index) -> row.getString(1), customer, number).stream().findFirst().orElseThrow(() -> notFound("找不到该订单。"));
        if (!status.equals("shipped") && !status.equals("completed")) throw conflict("订单发货后才能申请售后。");
        var order = orders.forCustomer(customer, number);
        if (order.items().stream().noneMatch(line -> line.lineNumber() == input.lineNumber())) throw bad("请选择此订单中的商品。");
        if (input.reason() == null || !REASONS.contains(input.reason())) throw bad("请选择售后原因。");
        String description = required(input.description(), "说明");
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update("""
                    INSERT INTO mall_after_sale (id, order_number, line_number, status, reason, description)
                    VALUES (?, ?, ?, 'pending', ?, ?)
                    """, id, number, input.lineNumber(), input.reason(), description);
        } catch (DuplicateKeyException duplicate) {
            throw conflict("这条商品明细已有进行中的售后工单。");
        }
        return find("o.customer_id", customer, id);
    }

    List<Ticket> merchantTickets(String shop) {
        return jdbc.query(READ + " WHERE o.shop_id = ?" + SORT, AfterSalesService::read, shop);
    }

    Ticket merchantTicket(String shop, String id) { return find("o.shop_id", shop, id); }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Ticket update(String shop, String id, Handling input) {
        var ticket = merchantTicket(shop, id);
        String action = input.action() == null ? "" : input.action();
        String requiredStatus;
        String next;
        switch (action) {
            case "accept" -> { requiredStatus = "pending"; next = "accepted"; }
            case "reject" -> { requiredStatus = "pending"; next = "rejected"; }
            case "resolve" -> { requiredStatus = "accepted"; next = "resolved"; }
            default -> throw bad("请选择售后处理操作。");
        }
        if (!ticket.status().equals(requiredStatus)) throw conflict("工单状态已变化，请刷新后重试。");
        boolean accepting = next.equals("accepted");
        String result = accepting ? null : required(input.result(), next.equals("rejected") ? "驳回原因" : "处理结果");
        int changed = jdbc.update("""
                UPDATE mall_after_sale t JOIN mall_order o ON o.number = t.order_number
                SET t.status = ?, t.result = ?,
                    t.accepted_at = IF(?, CURRENT_TIMESTAMP(6), t.accepted_at),
                    t.closed_at = IF(?, t.closed_at, CURRENT_TIMESTAMP(6))
                WHERE t.id = ? AND o.shop_id = ? AND t.status = ?
                """, next, result, accepting, accepting, id, shop, requiredStatus);
        if (changed != 1) throw conflict("工单状态已变化，请刷新后重试。");
        return merchantTicket(shop, id);
    }

    private Ticket find(String column, String owner, String id) {
        return jdbc.query(READ + " WHERE " + column + " = ? AND t.id = ?", AfterSalesService::read, owner, id)
                .stream().findFirst().orElseThrow(() -> notFound("找不到该售后工单。"));
    }

    private static Ticket read(ResultSet row, int index) throws SQLException {
        return new Ticket(row.getString("id"), row.getString("order_number"), row.getInt("line_number"), row.getString("item_name"),
                row.getString("variant_name"), row.getInt("quantity"), row.getString("shop_name"), row.getString("order_status"),
                row.getString("status"), row.getString("reason"), row.getString("description"), row.getString("result"),
                time(row, "created_at"), time(row, "accepted_at"), time(row, "closed_at"));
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

    record Application(int lineNumber, String reason, String description) {
        @Override public String toString() { return "Application[lineNumber=" + lineNumber + "]"; }
    }
    record Handling(String action, String result) {
        @Override public String toString() { return "Handling[action=" + action + "]"; }
    }
    record Ticket(String id, String orderNumber, int lineNumber, String itemName, String variantName, int quantity, String shopName,
                  String orderStatus, String status, String reason, String description, String result, Long createdAt, Long acceptedAt, Long closedAt) {
        @Override public String toString() { return "Ticket[id=" + id + "]"; }
    }
}
