package com.commerceai.order;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 面向 Python Agent / MCP 工具层的商城内部回调接口控制器（{@code /internal/mall-tools}）。
 *
 * <p>双重安全防线（{@link #requireScope}）：
 * <ol>
 *   <li>密码学验签：通过 {@link AssistantContextToken#require} 验证 {@code X-Mall-Context} 请求头的 HMAC 签名与 60s 时效，提取不可篡改的 {@code customerId}/{@code shopId}/{@code threadId}/{@code requestId}。</li>
 *   <li>数据库实时状态联表核验：确认会话未删除、顾客账号未被封禁、单店模式下店铺及智能客服开关仍处于开启状态，且本轮 {@code requestId} 对应的 {@code agent} 消息仍处于 {@code pending} 在途状态，防止会话关闭、权限变更或轮次结束后的残留令牌越权访问。</li>
 * </ol>
 */
@RestController
@RequestMapping("/internal/mall-tools")
class MallInternalToolsController {
    private static final String CONTEXT = "X-Mall-Context";
    private static final Set<String> STATUSES = Set.of("pending", "shipped", "completed", "cancelled");
    private final AssistantContextToken tokens;
    private final JdbcTemplate jdbc;
    private final OrderService orders;
    private final AssistantActionDrafts drafts;

    MallInternalToolsController(AssistantContextToken tokens, JdbcTemplate jdbc, OrderService orders, AssistantActionDrafts drafts) {
        this.tokens = tokens;
        this.jdbc = jdbc;
        this.orders = orders;
        this.drafts = drafts;
    }

    /** 供 Agent 分页检索当前顾客（及会话限定店铺）下的订单列表，多查 1 条以精确判断 {@code moreOrders}。 */
    @GetMapping("/orders")
    OrderPage orders(@RequestHeader(name = CONTEXT, required = false) String token,
                     @RequestParam(required = false) String keyword, @RequestParam(required = false) String status,
                     @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "8") int pageSize) {
        var scope = requireScope(token);
        if (page < 1 || pageSize < 1 || pageSize > 30 || (status != null && !STATUSES.contains(status))
                || (keyword != null && keyword.length() > 100)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单查询条件无效。");
        }
        String query = keyword == null || keyword.isBlank() ? null : keyword.strip();
        var found = orders.searchCustomerOrders(scope.customerId(), scope.shopId(), query, status,
                (long) (page - 1) * pageSize, pageSize + 1);
        return new OrderPage(found.stream().limit(pageSize).map(order -> details(order, false)).toList(),
                found.size() > pageSize, page);
    }

    /** 按完整订单 UUID 或 8 位短前缀定位订单；仅当唯一命中单笔订单时联表加载各明细行的售后资格与已退款状态。 */
    @GetMapping({"/orders/{orderRef}", "/orders/{orderRef}/eligibility"})
    OrderLookup order(@RequestHeader(name = CONTEXT, required = false) String token, @PathVariable String orderRef) {
        var scope = requireScope(token);
        var found = orders.scopedOrderReferences(scope.customerId(), scope.shopId(), orderRef.toLowerCase(Locale.ROOT));
        return new OrderLookup(found.stream().limit(8).map(order -> details(order, found.size() == 1)).toList());
    }

    /** 供 Agent 预创建“取消订单”确认卡片草稿（需顾客在前端点击确认后才会真正提交取消申请）。 */
    @PostMapping("/action-drafts/cancel-order")
    AssistantActionDrafts.Card cancelOrder(@RequestHeader(name = CONTEXT, required = false) String token,
                                          @RequestBody AssistantActionDrafts.Preparation input) {
        return drafts.prepare(requireScope(token), "cancel_order", input);
    }

    /** 供 Agent 预创建“申请售后/退款”确认卡片草稿（需顾客在前端点击确认后才会真正创建售后工单）。 */
    @PostMapping("/action-drafts/after-sale")
    AssistantActionDrafts.Card afterSale(@RequestHeader(name = CONTEXT, required = false) String token,
                                       @RequestBody AssistantActionDrafts.Preparation input) {
        return drafts.prepare(requireScope(token), "after_sale", input);
    }

    /** 校验 {@code X-Mall-Context} 令牌签名，并联表核实顾客、店铺开关与当前轮次 {@code pending} 活性。 */
    private AssistantContextToken.Scope requireScope(String token) {
        var scope = tokens.require(token);
        boolean active = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM assistant_thread t JOIN customer_account c ON c.id = t.customer_id
                    LEFT JOIN customer_account_access a ON a.customer_id = c.id
                    LEFT JOIN platform_shop s ON s.id = t.shop_id
                    LEFT JOIN shop_assistant_settings settings ON settings.shop_id = s.id
                    JOIN assistant_message m ON m.thread_id = t.id AND m.sender = 'agent'
                    WHERE t.id = ? AND c.id = ? AND t.shop_id <=> ? AND t.deleted_at IS NULL
                      AND COALESCE(a.enabled, TRUE) AND (t.shop_id IS NULL OR (s.enabled AND COALESCE(settings.enabled, TRUE)))
                      AND m.request_id = ? AND m.status = 'pending'
                )
                """, Boolean.class, scope.threadId(), scope.customerId(), scope.shopId(), scope.requestId()));
        if (!active) throw AssistantContextToken.unauthorized();
        return scope;
    }

    private OrderDetails details(OrderService.Order order, boolean includeStatus) {
        var tickets = new HashMap<Integer, String>();
        if (includeStatus) jdbc.query("SELECT a.line_number, " + AfterSalesService.BLOCKING_STATUS
                        + " FROM mall_after_sale a WHERE a.order_number = ? AND " + AfterSalesService.BLOCKING_TICKET,
                rows -> { tickets.merge(rows.getInt(1), rows.getString(2), AfterSalesService::prioritizeRefund); }, order.number());
        var snapshot = AssistantService.snapshotOrder(order, tickets);
        boolean afterSaleStatus = order.status().equals("shipped") || order.status().equals("completed");
        List<Line> lines = order.items().stream().map(item -> {
            String ticketStatus = tickets.get(item.lineNumber());
            boolean refunded = AfterSalesService.REFUNDED.equals(ticketStatus);
            return new Line(item.lineNumber(), item.itemName(), item.variantName(), item.quantity(), item.price(),
                    includeStatus && afterSaleStatus && ticketStatus == null, refunded, refunded ? null : ticketStatus);
        }).toList();
        return new OrderDetails(snapshot, lines, order.totalCents());
    }

    record Line(int lineNumber, String name, String variant, int quantity, int priceCents, boolean eligible,
                boolean refundSucceeded, String activeAfterSale) {}
    record OrderDetails(AssistantAgentClient.Order order, List<Line> lines, long totalCents) {}
    record OrderPage(List<OrderDetails> orders, boolean moreOrders, int page) {}
    record OrderLookup(List<OrderDetails> orders) {}
}
