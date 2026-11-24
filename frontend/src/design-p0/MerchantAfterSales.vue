<script setup lang="ts">
import { computed, onUnmounted, shallowRef, watch } from 'vue'
import AfterSaleSummary from '../order-design/AfterSaleSummary.vue'
import { afterSaleReasons, afterSaleStates, afterSaleTextLimit, type AfterSaleAction, type AfterSaleStatus, type AfterSaleTicket } from '../order-design/after-sales'
import { listMerchantAfterSales, loadMerchantAfterSale, OrderRequestError, updateAfterSale } from '../order-design/live-api'
import { dateTime, statusLabels } from '../order-design/model'
import type { MerchantSession } from '../product-api'
import { afterSalesHref, ordersHref } from './routes'

const { id, session, handleSessionError } = defineProps<{ id?: string; session: MerchantSession; handleSessionError: (error: unknown) => Promise<boolean> }>()
const tickets = shallowRef<AfterSaleTicket[]>([])
const ticket = shallowRef<AfterSaleTicket>()
const filter = shallowRef<'all' | AfterSaleStatus>('all')
const loading = shallowRef(false)
const busy = shallowRef(false)
const error = shallowRef('')
const actionError = shallowRef('')
const notice = shallowRef('')
const decision = shallowRef<'resolve' | 'reject'>()
const result = shallowRef('')
const options = { all: '全部', ...afterSaleStates }
const visible = computed(() => filter.value === 'all' ? tickets.value : tickets.value.filter(item => item.status === filter.value))
const counts = computed(() => {
  const total = { all: tickets.value.length, pending: 0, accepted: 0, rejected: 0, resolved: 0 }
  for (const item of tickets.value) total[item.status]++
  return total
})
let request = 0

function explain(cause: unknown) { return cause instanceof Error ? cause.message : '售后工单暂时无法读取，请重试。' }

async function load() {
  const selected = id
  const current = ++request
  loading.value = true
  error.value = ''
  try {
    if (selected) {
      const data = await loadMerchantAfterSale(session, selected)
      if (current === request) ticket.value = data
    } else {
      const data = await listMerchantAfterSales(session)
      if (current === request) tickets.value = data
    }
  } catch (cause) {
    if (current !== request || await handleSessionError(cause)) return
    if (current === request) error.value = explain(cause)
  } finally { if (current === request) loading.value = false }
}

watch(() => [id, session] as const, () => {
  ticket.value = undefined
  decision.value = undefined
  busy.value = false
  actionError.value = ''
  notice.value = ''
  void load()
}, { immediate: true })
onUnmounted(() => { ++request })

function choose(action: 'reject' | 'resolve') {
  decision.value = action
  result.value = ''
  notice.value = ''
  actionError.value = ''
}

async function handle(action: AfterSaleAction) {
  if (!id || busy.value) return
  const current = request
  busy.value = true
  actionError.value = ''
  notice.value = ''
  try {
    const updated = await updateAfterSale(session, id, action)
    if (current !== request) return
    ticket.value = updated
    decision.value = undefined
    notice.value = action.action === 'accept' ? '工单已受理。' : action.action === 'reject' ? '已驳回申请并记录原因。' : '处理结果已保存。'
  } catch (cause) {
    if (current !== request || await handleSessionError(cause)) return
    if (current !== request) return
    actionError.value = explain(cause)
    if (cause instanceof OrderRequestError && cause.status === 409) {
      decision.value = undefined
      busy.value = false
      await load()
    }
  } finally { if (current === request) busy.value = false }
}

function submit() {
  if (decision.value && result.value.trim()) void handle({ action: decision.value, result: result.value.trim() })
}
</script>

<template>
  <section class="merchant-orders merchant-after-sales" aria-label="本店售后">
    <a v-if="id" :href="afterSalesHref()" class="text back">‹ 返回售后列表</a>
    <header class="list-heading"><h1>{{ id ? '售后工单详情' : '售后管理' }}</h1></header>
    <p v-if="loading" class="card empty" role="status">正在加载售后工单…</p>
    <div v-else-if="error" class="card empty" role="alert">{{ error }}<button type="button" class="button secondary" @click="load">重试</button></div>
    <template v-else-if="id && ticket">
      <p v-if="notice" class="feedback success" role="status">{{ notice }}</p>
      <article class="card form-panel merchant-after-sale-detail">
        <div class="order-reference">
          <span class="subtle small">订单 {{ statusLabels[ticket.orderStatus] }}</span>
          <a :href="ordersHref(ticket.orderNumber)" class="text numeric">查看原订单 {{ ticket.orderNumber }}</a>
        </div>
        <AfterSaleSummary :ticket="ticket" />
        <p v-if="actionError && !decision" class="feedback error" role="alert">{{ actionError }}</p>
        <form v-if="decision" class="after-sale-handling fields" @submit.prevent="submit">
          <label>{{ decision === 'reject' ? '驳回原因' : '处理结果' }}
            <textarea v-model="result" rows="3" :maxlength="afterSaleTextLimit" required :disabled="busy" placeholder="填写顾客可见的处理说明" />
          </label>
          <p v-if="actionError" class="feedback error" role="alert">{{ actionError }}</p>
          <div class="form-actions">
            <button type="button" class="button secondary" :disabled="busy" @click="decision = undefined; actionError = ''">返回</button>
            <button type="submit" class="button" :class="decision === 'reject' ? 'danger' : 'primary'" :disabled="busy || !result.trim()">{{ decision === 'reject' ? '确认驳回' : '保存处理结果' }}</button>
          </div>
        </form>
        <div v-else-if="ticket.status === 'pending' || ticket.status === 'accepted'" class="form-actions">
          <template v-if="ticket.status === 'pending'">
            <button type="button" class="button secondary danger-text" :disabled="busy" @click="choose('reject')">驳回</button>
            <button type="button" class="button primary" :disabled="busy" @click="handle({ action: 'accept' })">受理</button>
          </template>
          <button v-else type="button" class="button primary" :disabled="busy" @click="choose('resolve')">完成处理</button>
        </div>
      </article>
    </template>
    <section v-else class="catalog">
      <div class="status-filters" role="group" aria-label="工单状态">
        <button v-for="(label, key) in options" :key="key" type="button" class="status-filter" :aria-pressed="filter === key" @click="filter = key">
          {{ label }} <span class="status-total">{{ counts[key] }}</span>
        </button>
      </div>
      <div v-if="!visible.length" class="empty"><h2>暂无{{ filter === 'all' ? '售后' : options[filter] }}工单</h2></div>
      <ul v-else class="after-sale-list">
        <li v-for="row in visible" :key="row.id" class="after-sale-row">
          <div><strong>{{ row.itemName }}</strong><p class="subtle small">{{ row.variantName ? row.variantName + ' · ' : '' }}{{ afterSaleReasons[row.reason] }}</p>
            <p class="subtle small numeric">{{ row.orderNumber }}</p></div>
          <p><strong>{{ afterSaleStates[row.status] }}</strong><br /><time class="subtle small numeric">{{ dateTime(row.createdAt) }}</time></p>
          <a class="button secondary" :href="afterSalesHref(row.id)">查看工单</a>
        </li>
      </ul>
    </section>
  </section>
</template>

<style scoped>
.merchant-after-sales .catalog { --order-gutter: 20px; }
.merchant-after-sales .back { display: inline-block; }
.after-sale-list { margin: 0; padding: 0; list-style: none; }
.after-sale-row { display: grid; grid-template-columns: minmax(0, 1fr) minmax(126px, .28fr) auto; gap: 12px; align-items: center; padding: 13px 20px; overflow-wrap: anywhere; }
.after-sale-row + .after-sale-row, .after-sale-handling { border-top: 1px solid var(--line); }
.after-sale-row .button { white-space: nowrap; }
.merchant-after-sale-detail { display: grid; gap: 14px; max-width: 900px; }
.order-reference { display: flex; flex-wrap: wrap; align-items: baseline; gap: 4px 12px; padding-bottom: 8px; border-bottom: 1px solid var(--line); }
.after-sale-handling { padding-top: 12px; }
.after-sale-handling textarea { width: 100%; border: 1px solid var(--line); border-radius: 7px; }
@media (max-width: 560px) { .after-sale-row { grid-template-columns: minmax(0, 1fr) auto; } .after-sale-row > div { grid-column: 1 / -1; } }
</style>
