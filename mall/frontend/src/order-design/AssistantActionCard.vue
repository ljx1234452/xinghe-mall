<script setup lang="ts">
/**
 * 智能客服对话内嵌的二次确认动作卡片（支持“取消订单申请”与“售后申请”两类写操作）。
 * 生命周期与状态机：
 * 1. pending（待确认）：展示确认/取消按钮，并启动基于 expiresAt 的本地倒计时器；
 * 2. 到期自动失效：倒计时到达 expiresAt 时将 elapsed 置为 true，前端即时切为 expired（已过期）禁用提交；
 * 3. confirmed / cancelled：点击确认或取消后调用后端动作接口，用返回的终态卡片替换 current，
 *    确认成功后展示前往对应订单或售后工单详情页的深层链接（resultHref）。
 */
import { computed, shallowRef, watch } from 'vue'
import type { SessionCsrf } from '../product-api'
import { ordersHref } from '../design-p0/routes'
import { afterSaleReasons, afterSaleTypes, type AfterSaleReason } from './after-sales'
import type { ActionDraftCard } from './assistant'
import { cancelAssistantAction, confirmAssistantAction } from './live-api'
import { amount } from './model'
import { referenceHref } from './support'

const props = defineProps<{ card: ActionDraftCard; session: SessionCsrf }>()
const current = shallowRef(props.card)
const busy = shallowRef<'confirm' | 'cancel'>()
const error = shallowRef('')
// 本地过期标志：避免在轮询间隔内用户仍能点击已过期的 pending 卡片
const elapsed = shallowRef(false)
const statusLabels = { pending: '待确认', confirmed: '已提交', cancelled: '已取消', expired: '已过期' }
const status = computed(() => current.value.status === 'pending' && elapsed.value ? 'expired' : current.value.status)
const title = computed(() => current.value.kind === 'cancel_order'
  ? '取消订单申请' : afterSaleTypes[current.value.afterSaleType ?? 'after_sale'] + '申请')
const reason = computed(() => current.value.kind === 'cancel_order' ? current.value.reason
  : afterSaleReasons[current.value.reason as AfterSaleReason] ?? current.value.reason)
// 确认提交后的结果跳转链接：售后工单精确锚定到具体工单卡片，取消订单跳转到订单详情
const resultHref = computed(() => {
  const card = current.value
  return card.kind === 'after_sale' && card.resultRefId
    ? referenceHref({ kind: 'after-sale', id: card.resultRefId, orderNumber: card.orderNumber, label: title.value }, '', 'customer')
    : '/orders.html' + ordersHref(card.orderNumber)
})

// 同步父组件轮询传入的最新卡片状态，但防止滞后的 pending 快照覆盖本地刚确认/取消的终态
watch(() => props.card, card => {
  if (card.status !== 'pending' || current.value.status === 'pending') current.value = card
})
// 监听卡片到期时间 expiresAt，注册一次性定时器并在卡片更新或组件卸载时自动清理
watch(current, (card, _, onCleanup) => {
  elapsed.value = card.expiresAt <= Date.now()
  if (card.status !== 'pending' || elapsed.value) return
  const timer = window.setTimeout(() => { elapsed.value = true }, card.expiresAt - Date.now())
  onCleanup(() => window.clearTimeout(timer))
}, { immediate: true })

// 执行确认提交或取消草稿动作
async function resolve(action: 'confirm' | 'cancel') {
  if (busy.value || status.value !== 'pending') return
  busy.value = action
  error.value = ''
  const request = action === 'confirm' ? confirmAssistantAction : cancelAssistantAction
  try {
    current.value = await request(props.session, current.value.draftId)
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '操作失败，请重试。'
  } finally {
    busy.value = undefined
  }
}
</script>

<template>
  <section class="action-card" :aria-label="title">
    <header class="action-card-head">
      <strong>{{ title }}</strong>
      <span class="action-state" :data-state="status" role="status">{{ current.refundSucceeded ? '退款成功' : statusLabels[status] }}</span>
    </header>
    <div class="action-order">
      <p>{{ current.itemSummary }}</p>
      <p class="action-meta">{{ current.shopName }} · 单号 {{ current.orderNumber.slice(0, 8) }}</p>
    </div>
    <dl class="action-detail">
      <template v-if="current.kind === 'cancel_order' || current.afterSaleType !== 'after_sale'">
        <dt>{{ current.refundSucceeded ? '退款金额' : '申请退款' }}</dt><dd class="action-amount">{{ amount(current.refundCents) }}</dd>
      </template>
      <dt>申请原因</dt><dd>{{ reason }}</dd>
      <template v-if="current.description && current.description !== reason">
        <dt>说明</dt><dd>{{ current.description }}</dd>
      </template>
    </dl>
    <p v-if="error" class="action-error" role="alert">{{ error }}</p>
    <footer v-if="status === 'pending'" class="action-card-foot">
      <button type="button" class="button primary" :disabled="!!busy" @click="resolve('confirm')">
        {{ busy === 'confirm' ? '正在提交…' : '确认提交' }}
      </button>
      <button type="button" class="button secondary" :disabled="!!busy" @click="resolve('cancel')">
        {{ busy === 'cancel' ? '正在取消…' : '取消' }}
      </button>
    </footer>
    <footer v-else-if="status === 'confirmed'" class="action-card-foot">
      <a class="action-result" :href="resultHref">{{ current.kind === 'after_sale' ? '查看售后进度' : '查看订单进度' }}</a>
    </footer>
  </section>
</template>

<style scoped>
.action-card { display: grid; min-width: 0; gap: 9px; padding: 12px; border: 1px solid #d5e0f1; border-radius: 8px; background: #fafcff; color: #142540; font-size: 13px; }
.action-card-head, .action-card-foot { display: flex; align-items: center; flex-wrap: wrap; gap: 7px 10px; }
.action-card-head { justify-content: space-between; }
.action-card-head strong { font-size: 14px; }
.action-state { padding: 1px 8px; border-radius: 5px; background: #eef2f7; color: #4a5e7a; font-size: 12px; }
.action-state[data-state="pending"] { background: #fff4e0; color: #825418; }
.action-state[data-state="confirmed"] { background: #eaf7ef; color: #1f6145; }
.action-order p { margin: 0; }
.action-meta, .action-detail dt { color: #5b6f8d; }
.action-meta { font-size: 12px; }
.action-detail { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 3px 12px; margin: 0; }
.action-detail dd { margin: 0; overflow-wrap: anywhere; white-space: pre-wrap; }
.action-amount { color: #1e459f; font-weight: 650; font-variant-numeric: tabular-nums; }
.action-card-foot { border-top: 1px solid #e4ecf8; padding-top: 9px; }
.action-card-foot .button { min-height: 36px; padding: 5px 11px; font-size: 13px; }
.action-result { display: inline-flex; align-items: center; min-height: 32px; color: #1e459f; font-weight: 600; }
.action-error { margin: 0; color: #8b2930; }
</style>
