<script setup lang="ts">
/**
 * 售后工单摘要展示卡片（顾客端与商家端售后详情复用）。
 * 根据售后类型区分是否展示退款金额（常规售后不显示金额，仅退款/退货退款显示申请或已退金额），
 * 并在退款成功且结果文案重复时合并冗余字段展示。
 */
import { afterSaleReasons, afterSaleRefundSucceeded, afterSaleStatusText, afterSaleTypes, isRefundAfterSale, type AfterSaleTicket } from './after-sales'
import { amount, dateTime } from './model'

defineProps<{ ticket: AfterSaleTicket }>()
</script>

<template>
  <div class="after-sale-summary">
    <div class="after-sale-item">
      <div><h3>{{ ticket.itemName }}</h3><p class="subtle small">{{ ticket.variantName ? ticket.variantName + ' · ' : '' }}订单明细 {{ ticket.lineNumber }} · {{ ticket.quantity }} 件</p></div>
      <span class="after-sale-state" :class="ticket.status">{{ afterSaleStatusText(ticket) }}</span>
    </div>
    <dl class="after-sale-fields">
      <dt>售后类型</dt><dd>{{ afterSaleTypes[ticket.type ?? 'after_sale'] }}</dd>
      <template v-if="isRefundAfterSale(ticket.type)">
        <dt>{{ afterSaleRefundSucceeded(ticket) ? '退款金额' : '申请退款' }}</dt><dd>{{ amount(ticket.refundCents ?? 0) }}</dd>
      </template>
      <dt>售后原因</dt><dd>{{ afterSaleReasons[ticket.reason] }}</dd>
      <dt>申请说明</dt><dd>{{ ticket.description }}</dd>
      <template v-if="ticket.result && !(afterSaleRefundSucceeded(ticket) && ticket.result === '退款成功')">
        <dt>{{ ticket.status === 'rejected' ? '驳回原因' : '处理结果' }}</dt><dd>{{ ticket.result }}</dd>
      </template>
    </dl>
    <p class="subtle small after-sale-progress">
      <span>申请于 <time>{{ dateTime(ticket.createdAt) }}</time></span>
      <span v-if="ticket.acceptedAt">受理于 <time>{{ dateTime(ticket.acceptedAt) }}</time></span>
      <span v-if="ticket.closedAt">{{ ticket.status === 'rejected' ? '驳回于' : '完成于' }} <time>{{ dateTime(ticket.closedAt) }}</time></span>
    </p>
  </div>
</template>

<style scoped>
.after-sale-summary { display: grid; gap: 12px; min-width: 0; overflow-wrap: anywhere; }
.after-sale-item { display: flex; justify-content: space-between; align-items: flex-start; gap: 8px 14px; }
.after-sale-item h3 { margin: 0; font-size: 16px; }
.after-sale-state { flex: 0 0 auto; padding: 2px 8px; border-radius: 5px; color: #744917; background: #fff3df; font-size: 13px; font-weight: 650; }
.after-sale-state.accepted { color: #244c92; background: #edf3ff; }
.after-sale-state.resolved { color: #216147; background: #e9f6ef; }
.after-sale-state.rejected { color: #713a42; background: #fdf0f2; }
.after-sale-fields { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 6px 12px; margin: 0; font-size: 14px; }
.after-sale-fields dt { color: var(--muted); }
.after-sale-fields dd { margin: 0; white-space: pre-wrap; }
.after-sale-progress { display: flex; flex-wrap: wrap; gap: 4px 12px; }
</style>
