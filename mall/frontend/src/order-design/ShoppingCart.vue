<script setup lang="ts">
/**
 * 顾客端购物车视图。
 * 按所属店铺自动分组展示加购条目、小计已选有效商品总额，并支持按店铺独立发起勾选结算；
 * 当商品下架、规格失效或库存不足导致服务端标记 unavailable 时，自动禁用勾选并在数量更新后剔除无效勾选态。
 */
import { computed, onMounted, shallowRef } from 'vue'
import { shopHref } from '../design-p0/routes'
import { listCart, removeCartItem, updateCartItem, type CustomerSession } from './live-api'
import { amount, type CartItem } from './model'

const { session } = defineProps<{ session: CustomerSession }>()
const emit = defineEmits<{ checkout: [shop: string, ids: string[]] }>()
const rows = shallowRef<CartItem[]>([])
const selected = shallowRef(new Set<string>())
const loading = shallowRef(true)
const busy = shallowRef(false)
const error = shallowRef('')
const loadFailed = shallowRef(false)
// 按店铺聚合购物车条目，仅将可用且已勾选的条目计入本店待结算列表（picked）与合计金额（total）
const groups = computed(() => {
  const shops = new Map<string, { id: string; name: string; items: CartItem[]; picked: string[]; total: number }>()
  for (const row of rows.value) {
    let group = shops.get(row.shopId)
    if (!group) {
      group = { id: row.shopId, name: row.shopName, items: [], picked: [], total: 0 }
      shops.set(row.shopId, group)
    }
    group.items.push(row)
    if (!row.unavailable && selected.value.has(row.id)) {
      group.picked.push(row.id)
      group.total += row.price * row.quantity
    }
  }
  return [...shops.values()]
})

async function load() {
  loading.value = true
  error.value = ''
  loadFailed.value = false
  try { rows.value = await listCart() }
  catch (cause) { loadFailed.value = true; error.value = explain(cause) }
  finally { loading.value = false }
}

function explain(cause: unknown) { return cause instanceof Error ? cause.message : '购物车暂时无法更新，请重试。' }

function toggle(id: string, checked: boolean) {
  const next = new Set(selected.value)
  if (checked) next.add(id)
  else next.delete(id)
  selected.value = next
}

async function change(row: CartItem, event: Event) {
  const input = event.currentTarget as HTMLInputElement
  if (!input.checkValidity()) { input.reportValidity(); input.value = String(row.quantity); return }
  const quantity = input.valueAsNumber
  if (busy.value || quantity === row.quantity) return
  busy.value = true
  error.value = ''
  try {
    const updated = await updateCartItem(session, row.id, quantity)
    rows.value = rows.value.map(item => item.id === row.id ? updated : item)
    if (updated.unavailable) toggle(row.id, false)
  } catch (cause) { input.value = String(row.quantity); error.value = explain(cause) }
  finally { busy.value = false }
}

async function remove(row: CartItem) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await removeCartItem(session, row.id)
    rows.value = rows.value.filter(item => item.id !== row.id)
    toggle(row.id, false)
  } catch (cause) { error.value = explain(cause) }
  finally { busy.value = false }
}

onMounted(load)
</script>

<template>
  <header class="heading"><h1>购物车</h1></header>
  <p v-if="error" class="feedback error cart-error" role="alert">{{ error }} <button v-if="loadFailed" type="button" class="text" @click="load">重试</button></p>
  <section v-if="loading" class="card empty" role="status">正在加载购物车…</section>
  <section v-else-if="!loadFailed && !groups.length" class="card empty"><h2>购物车还是空的</h2><p class="subtle">从商品详情页加入想买的商品。</p></section>
  <section v-for="group in groups" :key="group.id" class="card cart-group">
    <header class="cart-head"><h2>{{ group.name }}</h2></header>
    <ul class="cart-items">
      <li v-for="item in group.items" :key="item.id" class="cart-row">
        <input class="cart-check" type="checkbox" :checked="selected.has(item.id)" :disabled="busy || !!item.unavailable"
          :aria-label="'选择 ' + item.itemName + (item.variantName ? ' ' + item.variantName : '')" @change="toggle(item.id, ($event.target as HTMLInputElement).checked)" />
        <img v-if="item.image" :src="item.image" alt="" width="56" height="56" />
        <span v-else class="item-placeholder" aria-hidden="true">商品</span>
        <div class="cart-info"><a class="text" :href="'/index.html' + shopHref(item.shopId, item.productId)">{{ item.itemName }}</a>
          <p v-if="item.variantName" class="subtle small">{{ item.variantName }}</p>
          <p v-if="item.unavailable" class="cart-unavailable small">{{ item.unavailable }}<template v-if="item.stock && item.stock < item.quantity"> · 可售 {{ item.stock }} 件</template></p>
          <p v-if="item.price" class="small">单价 {{ amount(item.price) }}</p>
        </div>
        <label class="cart-quantity">数量<input type="number" min="1" :max="Math.max(item.stock, item.quantity)" required
          :aria-label="'数量 ' + item.itemName + (item.variantName ? ' ' + item.variantName : '')" :value="item.quantity" :disabled="busy" @change="change(item, $event)" /></label>
        <strong class="cart-subtotal numeric">{{ item.price ? amount(item.price * item.quantity) : '—' }}</strong>
        <button type="button" class="text cart-remove" :disabled="busy" :aria-label="'移除 ' + item.itemName + (item.variantName ? ' ' + item.variantName : '')" @click="remove(item)">移除</button>
      </li>
    </ul>
    <footer class="cart-footer"><p>已选 {{ group.picked.length }} 项 <strong class="numeric">{{ amount(group.total) }}</strong></p>
      <button type="button" class="button primary" :disabled="busy || !group.picked.length" @click="emit('checkout', group.id, group.picked)">去结算</button></footer>
  </section>
</template>

<style scoped>
.cart-error, .cart-group { margin-bottom: 14px; }
.cart-head, .cart-footer { padding: 14px 18px; background: #f7faff; }
.cart-head { border-bottom: 1px solid var(--line); border-radius: 12px 12px 0 0; }
.cart-footer { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 10px; border-top: 1px solid var(--line); border-radius: 0 0 12px 12px; }
.cart-footer strong { margin-inline-start: 8px; }
.cart-items { margin: 0; padding: 0 18px; list-style: none; }
.cart-row { display: grid; grid-template-columns: auto 56px minmax(0, 1fr) 72px minmax(65px, auto) auto; align-items: center; gap: 8px 12px; padding: 12px 0; }
.cart-row + .cart-row { border-top: 1px solid var(--line); }
.cart-check { width: 16px; min-height: 16px; accent-color: var(--blue); }
.cart-row img { width: 56px; height: 56px; border-radius: 7px; object-fit: cover; }
.cart-info { overflow-wrap: anywhere; }
.cart-quantity { color: var(--muted); font-size: 13px; }
.cart-quantity input { min-height: 34px; }
.cart-unavailable { color: #855019; }
.cart-subtotal { white-space: nowrap; }
@media (max-width: 560px) {
  .cart-row { grid-template-columns: 20px 50px minmax(0, 1fr) auto; }
  .cart-info { grid-column: 3 / -1; }
  .cart-quantity { grid-column: 2 / span 2; width: 68px; }
  .cart-remove { grid-column: 4; justify-self: end; }
  .cart-row img { width: 50px; height: 50px; }
}
</style>
