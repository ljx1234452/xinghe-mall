package com.commerceai.order;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 智能客服操作确认卡片（Action Draft）生命周期服务，实现“Agent 预检生成草稿 -> 顾客前端二次确认执行”的安全闭环。
 *
 * <p>架构契约与安全边界：
 * <ul>
 *   <li>Python Agent 在工具调用阶段通过 {@link MallInternalToolsController} 调用 {@link #prepare}，不会直接修改订单或创建工单，
 *       仅校验业务前置条件并生成有效期 30 分钟的 {@code pending} 草稿卡片（支持 {@code cancel_order} 与 {@code after_sale}）。</li>
 *   <li>单轮幂等约束：同一 {@code (customer_id, thread_id, request_id)} 仅允许生成一张草稿卡片；完全一致的重试直接幂等返回，参数变更则拒绝。</li>
 *   <li>会话活性校验：生成草稿时必须存在对应 {@code request_id} 且处于 {@code pending} 状态的 {@code agent} 占位消息，防止持过期或伪造令牌重放。</li>
 *   <li>顾客在前端点击确认或取消时调用 {@link #resolve}，在顾客账户锁与草稿行 {@code FOR UPDATE} 锁保护下正式提交取消申请或售后工单。</li>
 * </ul>
 */
@Service
class AssistantActionDrafts {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final CartService accounts;
    private final OrderService orders;
    private final AfterSalesService afterSales;
    private final boolean enabled;

    AssistantActionDrafts(JdbcTemplate jdbc, JsonMapper json, CartService accounts, OrderService orders,
            AfterSalesService afterSales, @Value("${xinghe.assistant.action-drafts-enabled:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.json = json;
        this.accounts = accounts;
        this.orders = orders;
        this.afterSales = afterSales;
        this.enabled = enabled;
    }

    /**
     * 为当前对话轮次预生成取消订单或售后申请确认卡片：
     * 锁定顾客账户后，在 {@code scope} 限定域（顾客 + 可选店铺）内唯一定位目标订单，校验本轮 {@code requestId} 幂等性与在途状态，
     * 复用 {@link OrderService} / {@link AfterSalesService} 核算资格与退款金额，落库 30 分钟有效的 {@code pending} 草稿。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Card prepare(AssistantContextToken.Scope scope, String kind, Preparation input) {
        if (!enabled) throw error(HttpStatus.CONFLICT, "客服暂时无法生成确认卡片，请在订单详情提交申请。");
        accounts.lockCustomer(scope.customerId());
        if (input.orderRef() == null) throw error(HttpStatus.BAD_REQUEST, "请选择订单。");
        var found = orders.scopedOrderReferences(scope.customerId(), scope.shopId(), input.orderRef().toLowerCase(Locale.ROOT));
        if (found.isEmpty()) throw error(HttpStatus.NOT_FOUND, "找不到该订单。");
        if (found.size() != 1) throw error(HttpStatus.CONFLICT, "请使用完整订单号确认订单。");
        var order = found.getFirst();
        Integer lineNumber = input.lineNumber();
        String type = input.afterSaleType();
        String reason = input.reason() == null ? null : input.reason().strip();
        String description = input.description() == null ? null : input.description().strip();
        boolean cancel = kind.equals("cancel_order");
        // 取消订单针对整单（禁止传明细行/售后类型/说明），售后申请针对单行商品（必须传行号与售后类型）
        if (cancel && (lineNumber != null || type != null || description != null)
                || !cancel && (lineNumber == null || type == null)) {
            throw error(HttpStatus.BAD_REQUEST, "请填写完整的申请信息。");
        }
        // 单轮 requestId 幂等重放检查：参数完全一致则返回已有卡片，否则报冲突防止同一轮覆盖多张草稿
        var existing = find("""
                WHERE customer_id = ? AND thread_id = ? AND request_id = ?
                """, scope.customerId(), scope.threadId(), scope.requestId());
        if (existing != null) {
            Card card = existing.card();
            if (card.kind().equals(kind) && card.orderNumber().equals(order.number())
                    && Objects.equals(existing.lineNumber(), lineNumber) && Objects.equals(card.afterSaleType(), type)
                    && Objects.equals(card.reason(), reason) && Objects.equals(card.description(), description)) return card;
            throw error(HttpStatus.CONFLICT, "本轮已生成确认卡片。如需更改，请先取消后重新申请。");
        }
        // 二次核验当前智能客服轮次仍处于 pending 处理中，阻断已超时/已结束轮次的迟到工具调用
        Boolean active = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM assistant_message
                WHERE thread_id = ? AND request_id = ? AND sender = 'agent' AND status = 'pending')
                """, Boolean.class, scope.threadId(), scope.requestId());
        if (!Boolean.TRUE.equals(active)) throw AssistantContextToken.unauthorized();
        Instant expiry = Instant.now().plusSeconds(30 * 60);
        String id = UUID.randomUUID().toString();
        Card card;
        if (cancel) {
            String cancellationReason = OrderService.cancellationApplicationReason(order, reason);
            String items = order.items().stream().map(AssistantActionDrafts::label).collect(Collectors.joining("、"));
            card = new Card(id, kind, order.number(), order.shopName(), items, null, order.totalCents(),
                    cancellationReason, null, "pending", expiry.toEpochMilli(), null, false);
        } else {
            var quote = afterSales.quote(order, new AfterSalesService.Application(lineNumber, reason, description, type));
            card = new Card(id, kind, order.number(), order.shopName(), label(quote.item()), quote.type(),
                    quote.refundCents(), reason, quote.description(), "pending", expiry.toEpochMilli(), null, false);
        }
        jdbc.update("""
                INSERT INTO assistant_action_draft (id, customer_id, thread_id, shop_id, request_id, kind, order_number,
                    line_number, after_sale_type, refund_cents, reason, description, summary_json, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, scope.customerId(), scope.threadId(), order.shopId(), scope.requestId(), kind,
                order.number(), lineNumber, card.afterSaleType(), card.refundCents(), card.reason(),
                card.description(), json.writeValueAsString(card), java.sql.Timestamp.from(expiry));
        return card;
    }

    /** 按顾客、会话、请求轮次与草稿 ID 精确读取最新状态的确认卡片（用于历史消息渲染与 Agent 回复绑定校验）。 */
    Card forTurn(String customer, String thread, String request, String id) {
        if (id == null) return null;
        var draft = find("WHERE customer_id = ? AND thread_id = ? AND request_id = ? AND id = ?",
                customer, thread, request, id);
        return draft == null ? null : draft.card();
    }

    /**
     * 顾客确认或取消草稿卡片（{@code pending -> confirmed / cancelled}，超时自动计算为 {@code expired}）：
     * 对同一终态的重复点击直接幂等返回当前卡片；确认时再次校验订单与店铺归属并执行真实业务动作，记录生成的申请/工单 ID。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Card resolve(String customer, String id, boolean confirm) {
        accounts.lockCustomer(customer);
        var draft = find("WHERE customer_id = ? AND id = ? FOR UPDATE", customer, id);
        if (draft == null) throw error(HttpStatus.NOT_FOUND, "找不到该确认卡片。");
        var card = draft.card();
        // 相同动作（已确认再点确认 / 已取消再点取消）按幂等重放处理
        if (confirm && card.status().equals("confirmed") || !confirm && card.status().equals("cancelled")) return card;
        if (!card.status().equals("pending")) {
            String message = switch (card.status()) {
                case "expired" -> "确认卡片已过期，请重新申请。";
                case "confirmed" -> "申请已提交，请到订单详情查看进度。";
                default -> "确认卡片已取消，请重新申请。";
            };
            throw error(HttpStatus.CONFLICT, message);
        }
        String state = confirm ? "confirmed" : "cancelled";
        String result = null;
        if (confirm) {
            orders.forCustomer(customer, card.orderNumber(), draft.shopId());
            if (card.kind().equals("cancel_order")) {
                result = orders.requestCancellation(customer, card.orderNumber(), card.reason()).cancelRequest().id();
            } else {
                result = afterSales.create(customer, card.orderNumber(), new AfterSalesService.Application(
                        draft.lineNumber(), card.reason(), card.description(), card.afterSaleType())).id();
            }
        }
        jdbc.update("""
                UPDATE assistant_action_draft SET status = ?, result_ref_id = ?, resolved_at = CURRENT_TIMESTAMP(6)
                WHERE id = ?
                """, state, result, id);
        return card.resolved(state, result, false);
    }

    /**
     * 读取草稿并动态合成实时有效状态与退款完成标记：
     * 超时未处理的 {@code pending} 草稿在查询时直接投影为 {@code expired}；已确认草稿实时关联取消审批单或售后工单判断是否已退款成功。
     */
    private Draft find(String filter, Object... args) {
        List<Draft> rows = jdbc.query("""
                SELECT line_number, shop_id, summary_json, result_ref_id,
                    IF(status = 'pending' AND expires_at <= CURRENT_TIMESTAMP(6), 'expired', status) AS effective_status,
                    CASE WHEN status <> 'confirmed' THEN FALSE
                        WHEN kind = 'cancel_order' THEN EXISTS (
                            SELECT 1 FROM mall_order_cancel_request c WHERE c.order_number = d.order_number
                                AND CAST(c.id AS CHAR) = d.result_ref_id AND c.status = 'approved')
                        WHEN after_sale_type IN ('refund_only', 'return_refund') THEN EXISTS (
                            SELECT 1 FROM mall_after_sale a WHERE a.id = d.result_ref_id
                                AND a.order_number = d.order_number AND a.status = 'resolved')
                        ELSE FALSE END AS refund_succeeded
                FROM assistant_action_draft d
                """ + filter, (row, index) -> {
            var card = json.readValue(row.getString("summary_json"), Card.class)
                    .resolved(row.getString("effective_status"), row.getString("result_ref_id"), row.getBoolean("refund_succeeded"));
            return new Draft(row.getObject("line_number", Integer.class), row.getString("shop_id"), card);
        }, args);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static String label(OrderService.Item item) {
        return item.itemName() + (item.variantName() == null || item.variantName().isBlank() ? "" : " · " + item.variantName())
                + " ×" + item.quantity();
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }

    record Preparation(String orderRef, Integer lineNumber, String afterSaleType, String reason, String description) {}
    record Card(String draftId, String kind, String orderNumber, String shopName, String itemSummary, String afterSaleType,
                long refundCents, String reason, String description, String status, long expiresAt, String resultRefId,
                Boolean refundSucceeded) {
        Card {
            refundSucceeded = Boolean.TRUE.equals(refundSucceeded);
        }

        Card resolved(String state, String result, boolean refunded) {
            return new Card(draftId, kind, orderNumber, shopName, itemSummary, afterSaleType, refundCents,
                    reason, description, state, expiresAt, result, refunded);
        }
    }
    private record Draft(Integer lineNumber, String shopId, Card card) {}
}
