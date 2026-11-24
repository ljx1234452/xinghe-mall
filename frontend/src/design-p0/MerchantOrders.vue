<script setup lang="ts">
import { onUnmounted, shallowRef, watch } from 'vue'
import OrderDetails from '../order-design/OrderDetails.vue'
import OrderDirectory from '../order-design/OrderDirectory.vue'
import { changeOrder, listOrders, loadOrder, OrderRequestError } from '../order-design/live-api'
import type { OrderAction, OrderView } from '../order-design/model'
import type { MerchantSession } from '../product-api'
import './merchant-orders.css'

const { active, number, session, handleSessionError } = defineProps<{
  active: boolean
  number?: string
  session: MerchantSession
  handleSessionError: (error: unknown) => Promise<boolean>
}>()
const emit = defineEmits<{ navigate: [number?: string] }>()
const orders = shallowRef<OrderView[]>([])
const detail = shallowRef<OrderView>()
const loading = shallowRef(false)
const error = shallowRef('')
const notice = shallowRef('')
let generation = 0

function reason(cause: unknown) {
  return cause instanceof OrderRequestError ? cause.message : '订单加载失败，请重试。'
}

async function reload() {
  const current = ++generation
  if (!active) return
  const selected = number
  loading.value = true
  error.value = ''
  try {
    if (selected) {
      const result = await loadOrder('merchant', selected, session)
      if (current === generation) detail.value = result
    } else {
      const result = await listOrders('merchant', session)
      if (current === generation) orders.value = result
    }
  } catch (cause) {
    if (current !== generation || await handleSessionError(cause)) return
    if (current === generation) error.value = reason(cause)
  } finally {
    if (current === generation) loading.value = false
  }
}

watch(() => [active, number] as const, () => {
  detail.value = undefined
  notice.value = ''
  void reload()
}, { immediate: true })
onUnmounted(() => { ++generation })

async function applyOrderAction(action: OrderAction) {
  if (action.type === 'receive' || !number) return '此操作不可用。'
  const selected = number
  const current = generation
  try {
    const updated = await changeOrder('merchant', session, selected, action, session.tenantId)
    if (current === generation) detail.value = updated
  } catch (cause) {
    if (current !== generation || await handleSessionError(cause)) return
    if (cause instanceof OrderRequestError && cause.status === 409) {
      notice.value = cause.message
      void reload()
    }
    return reason(cause)
  }
}
</script>

<template>
  <div class="merchant-orders">
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <div v-show="!number">
      <OrderDirectory role="merchant" workspace :orders="orders" :loading="loading && !number" :error="!number ? error : ''"
        @open="order => emit('navigate', order.number)" @retry="reload" />
    </div>
    <template v-if="active && number">
      <OrderDetails v-if="detail && !loading && !error" :key="detail.number" :order="detail" role="merchant" :apply="applyOrderAction"
        @back="emit('navigate')" />
      <section v-else class="state-panel" :role="error ? 'alert' : 'status'">
        <h1>{{ error ? '无法读取订单' : '正在加载订单' }}</h1>
        <p v-if="error">{{ error }}</p>
        <button v-if="error" type="button" class="button secondary" @click="reload">重试</button>
        <a v-if="error" href="#orders" class="button secondary">返回订单列表</a>
      </section>
    </template>
  </div>
</template>
