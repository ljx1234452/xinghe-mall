<script setup lang="ts">
/**
 * 订单详情页底部的顾客端售后申请与工单追踪面板（仅在已发货 / 已完成订单下挂载）。
 * 核心规则：
 * 1. 按订单明细行（lineNumber）互斥校验：已有待受理/处理中工单（blocked）或已完成退款（refunded）的商品行不可重复发起；
 * 2. 退款金额计算：仅退款（refund_only）与退货退款（return_refund）按 `单价 × 数量` 预估整行退款额，常规售后（after_sale）不计退款；
 * 3. 支持 URL 参数锚点定位（focusedTicket 滚动到具体工单，afterSale=1 滚动到售后标题区）。
 */
import { computed, nextTick, onMounted, shallowRef, useId } from 'vue'
import AfterSaleSummary from './AfterSaleSummary.vue'
import { afterSaleReasons, afterSaleRefundSucceeded, afterSaleTextLimit, afterSaleTypes, type AfterSaleReason, type AfterSaleTicket, type AfterSaleType } from './after-sales'
import { createAfterSale, listCustomerAfterSales, OrderRequestError, type CustomerSession } from './live-api'
import { amount, orderItems, type OrderView } from './model'
import { supportHref } from './support'

const { order, session, focusedTicket } = defineProps<{ order: OrderView; session: CustomerSession; focusedTicket?: string }>()
const tickets = shallowRef<AfterSaleTicket[]>([])
const loading = shallowRef(true)
const busy = shallowRef(false)
const showForm = shallowRef(false)
const issue = shallowRef('')
const error = shallowRef('')
const notice = shallowRef('')
const lineNumber = shallowRef<number | ''>('')
const type = shallowRef<AfterSaleType>('after_sale')
const reason = shallowRef<AfterSaleReason | ''>('')
const description = shallowRef('')
const lineId = useId()
const reasonId = useId()
const typeId = useId()
// 已完成退款的明细行集合与正在处理中的明细行集合，用于禁用下拉选项与控制“申请售后”入口显隐
const refunded = computed(() => new Set(tickets.value.filter(afterSaleRefundSucceeded).map(ticket => ticket.lineNumber)))
const blocked = computed(() => new Set(tickets.value.filter(ticket => ticket.status === 'pending' || ticket.status === 'accepted').map(ticket => ticket.lineNumber)))
const lines = computed(() => orderItems(order).filter(item => item.lineNumber))
// 非常规售后（即仅退款 / 退货退款）实时计算该商品明细行的应退总额（分）
const refundCents = computed(() => {
  const item = lines.value.find(line => line.lineNumber === lineNumber.value)
  return item && type.value !== 'after_sale' ? item.price * item.quantity : null
})
const available = computed(() => lines.value.filter(item => !isUnavailable(item.lineNumber!)))

function isUnavailable(line: number) { return refunded.value.has(line) || blocked.value.has(line) }

function explain(cause: unknown) { return cause instanceof Error ? cause.message : '售后服务暂时不可用，请重试。' }

async function load() {
  loading.value = true
  issue.value = ''
  try { tickets.value = await listCustomerAfterSales(order.number) }
  catch (cause) { issue.value = explain(cause) }
  finally { loading.value = false }
}

// 仅剩单个可申请商品行时自动默认选中，减少顾客操作步骤
function open() {
  lineNumber.value = available.value.length === 1 ? available.value[0].lineNumber! : ''
  type.value = 'after_sale'
  reason.value = ''
  description.value = ''
  notice.value = ''
  error.value = ''
  showForm.value = true
}

async function submit() {
  if (!lineNumber.value || isUnavailable(lineNumber.value) || !reason.value || !description.value.trim() || busy.value) return
  busy.value = true
  error.value = ''
  try {
    const ticket = await createAfterSale(session, order.number, { lineNumber: lineNumber.value, type: type.value, reason: reason.value, description: description.value.trim() })
    tickets.value = [ticket, ...tickets.value]
    showForm.value = false
    notice.value = '售后申请已提交。'
  } catch (cause) {
    error.value = explain(cause)
    // 409 表示并发提交或工单状态已变更，重新拉取工单列表并清理已不可选的商品行
    if (cause instanceof OrderRequestError && cause.status === 409) {
      await load()
      if (lineNumber.value && isUnavailable(lineNumber.value)) lineNumber.value = ''
    }
  } finally { busy.value = false }
}

onMounted(async () => {
  await load()
  await nextTick()
  if (focusedTicket) document.getElementById('support-ticket-' + focusedTicket)?.scrollIntoView({ block: 'start' })
  else if (new URLSearchParams(window.location.search).get('afterSale') === '1') {
    document.getElementById('customer-after-sale-title')?.scrollIntoView({ block: 'start' })
  }
})
</script>

<template>
  <section class="card form-panel customer-after-sales" aria-labelledby="customer-after-sale-title">
    <header class="panel-heading"><h2 id="customer-after-sale-title">订单售后</h2>
      <button v-if="!loading && !issue && !showForm && available.length" type="button" class="button secondary" @click="open">申请售后</button>
    </header>
    <p v-if="loading" class="subtle" role="status">正在读取售后进度…</p>
    <div v-if="issue" class="feedback error" role="alert">{{ issue }} <button class="text" type="button" @click="load">重试</button></div>
    <p v-if="notice" class="feedback success" role="status">{{ notice }}</p>
    <form v-if="showForm" class="fields after-sale-form" @submit.prevent="submit">
      <div class="field-grid">
        <div class="after-sale-choice">
          <label :for="lineId">售后商品</label>
          <select :id="lineId" v-model.number="lineNumber" required :disabled="busy">
            <option value="" disabled>请选择商品</option>
            <option v-for="item in lines" :key="item.lineNumber" :value="item.lineNumber" :disabled="isUnavailable(item.lineNumber!)">
              {{ item.itemName }}{{ item.variantName ? ' · ' + item.variantName : '' }}{{ refunded.has(item.lineNumber!) ? '（已退款）' : blocked.has(item.lineNumber!) ? '（售后中）' : '' }}
            </option>
          </select>
        </div>
        <div class="after-sale-choice">
          <label :for="typeId">售后类型</label>
          <select :id="typeId" v-model="type" :disabled="busy">
            <option v-for="(label, key) in afterSaleTypes" :key="key" :value="key">{{ label }}</option>
          </select>
        </div>
        <div class="after-sale-choice">
          <label :for="reasonId">售后原因</label>
          <select :id="reasonId" v-model="reason" required :disabled="busy">
            <option value="" disabled>请选择原因</option>
            <option v-for="(label, key) in afterSaleReasons" :key="key" :value="key">{{ label }}</option>
          </select>
        </div>
      </div>
      <p v-if="refundCents !== null" class="subtle">申请退款 {{ amount(refundCents) }}</p>
      <label>问题说明<textarea v-model="description" rows="3" :maxlength="afterSaleTextLimit" required :disabled="busy" placeholder="请描述收到的商品和遇到的问题" /></label>
      <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
      <div class="form-actions">
        <button type="button" class="button secondary" :disabled="busy" @click="showForm = false">返回</button>
        <button type="submit" class="button primary" :disabled="busy || !lineNumber || !reason || !description.trim()">提交售后申请</button>
      </div>
    </form>
    <p v-else-if="!loading && !issue && !tickets.length" class="subtle">暂无售后申请。</p>
    <article v-for="ticket in tickets" :id="'support-ticket-' + ticket.id" :key="ticket.id" class="customer-after-sale-ticket">
      <AfterSaleSummary :ticket="ticket" />
      <a class="button secondary after-sale-contact" :href="supportHref(order.shopId, 'after-sale', ticket.id)">咨询此工单</a>
    </article>
  </section>
</template>

<style scoped>
.customer-after-sales { margin-top: 18px; }
.after-sale-form, .customer-after-sale-ticket { padding: 14px 0; border-top: 1px solid var(--line); }
.after-sale-choice { display: grid; gap: 5px; min-width: 0; }
.after-sale-contact { margin-top: 10px; }
.customer-after-sale-ticket:last-child { padding-bottom: 0; }
</style>
