<script setup lang="ts">
import { formatPrice } from '../format-price'
import { computed, shallowRef } from 'vue'
import ProductImage from '../ProductImage.vue'
import { type DemoProduct } from './demo-products'

const { products, notice, toggleProduct, shopHref = '#shop' } = defineProps<{
  products: DemoProduct[]
  notice: { text: string; productId: string } | null
  toggleProduct: (product: DemoProduct) => Promise<void>
  shopHref?: string
}>()

const filterOptions = [
  { id: 'all', label: '全部', accessibleLabel: '全部商品' },
  { id: 'published', label: '已上架', accessibleLabel: '已上架' },
  { id: 'unpublished', label: '未上架', accessibleLabel: '未上架' },
] as const
type StatusFilter = typeof filterOptions[number]['id']

const coverPlaceholders: Record<string, string> = {
  'grid-notebook': 'list-notebook',
  'gel-pen': 'list-pen',
  'brass-bookmark': 'list-bookmark',
  'desk-tray': 'list-tray',
}

const query = shallowRef('')
const filter = shallowRef<StatusFilter>('all')
const pendingId = shallowRef('')
const error = shallowRef('')
const searched = computed(() => {
  const term = query.value.trim().toLocaleLowerCase()
  return products.filter(product => product.name.toLocaleLowerCase().includes(term))
})
const counts = computed(() => {
  const published = searched.value.filter(product => product.published).length
  return { all: searched.value.length, published, unpublished: searched.value.length - published }
})
const rows = computed(() => searched.value.filter(product => {
  if (filter.value === 'all') return true
  return product.published === (filter.value === 'published')
}))

function detailHref(id: string) {
  return `${shopHref}/${encodeURIComponent(id)}`
}

async function toggle(product: DemoProduct) {
  if (pendingId.value) return
  pendingId.value = product.id
  error.value = ''
  try {
    await toggleProduct(product)
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '无法更新上架状态，请重试。'
  } finally {
    pendingId.value = ''
  }
}
</script>

<template>
  <header class="demo-page-header list-header">
    <h1>商品列表</h1>
    <a class="demo-button demo-button-primary" href="#products/new"><span aria-hidden="true" class="list-plus">+</span>新增商品</a>
  </header>

  <div v-if="notice" class="demo-feedback" role="status">
    <span>{{ notice.text }}</span>
    <a :href="detailHref(notice.productId)">查看 C 端详情</a>
  </div>
  <p v-if="error" class="demo-feedback demo-error" role="alert">{{ error }}</p>

  <section class="demo-card list-panel" aria-label="商品列表">
    <div class="list-filters">
      <label class="list-search">
        <span class="list-search-icon" aria-hidden="true"></span>
        <input v-model.trim="query" type="search" aria-label="搜索商品名称" placeholder="搜索商品名称" />
      </label>
      <div class="list-status-filters" role="group" aria-label="上架状态筛选">
        <button
          v-for="option in filterOptions"
          :key="option.id"
          type="button"
          :aria-label="`${option.accessibleLabel} ${counts[option.id]} 件`"
          :aria-pressed="filter === option.id"
          @click="filter = option.id"
        >{{ option.label }}<span>{{ counts[option.id] }}</span></button>
      </div>
    </div>

    <div v-if="rows.length" class="list-scroll">
      <table>
        <thead><tr>
          <th scope="col">商品</th>
          <th scope="col" class="list-num">售价</th>
          <th scope="col" class="list-num">库存</th>
          <th scope="col">上架状态</th>
          <th scope="col">操作</th>
        </tr></thead>
        <tbody>
          <tr v-for="product in rows" :key="product.id">
            <th scope="row">
              <div class="list-product">
                <span class="list-photo" :class="!product.imageUrl && coverPlaceholders[product.id]">
                  <ProductImage :src="product.imageUrl" />
                </span>
                <a :href="`#products/${encodeURIComponent(product.id)}/edit`">{{ product.name }}</a>
              </div>
            </th>
            <td class="list-num list-price"><span class="list-mobile-label" aria-hidden="true">售价</span>{{ formatPrice(product.priceCents) }}</td>
            <td class="list-num list-stock" :class="{ 'list-zero': product.stock === 0 }">
              <span class="list-mobile-label" aria-hidden="true">库存</span>
              <span><strong>{{ product.stock }}</strong> 件</span>
              <span v-if="product.stock === 0" class="list-stock-note">缺货</span>
            </td>
            <td class="list-state">
              <span class="list-status" :class="{ 'is-published': product.published }">
                <span aria-hidden="true"></span>{{ product.published ? '已上架' : '未上架' }}
              </span>
            </td>
            <td class="list-action-cell">
              <div class="list-actions">
                <a class="list-edit" :href="`#products/${encodeURIComponent(product.id)}/edit`" :aria-label="`编辑 ${product.name}`">编辑</a>
                <button
                  class="list-toggle"
                  :class="{ 'list-publish': !product.published }"
                  type="button"
                  :aria-label="`${product.published ? '下架' : '上架'} ${product.name}`"
                  :aria-busy="product.id === pendingId"
                  :disabled="Boolean(pendingId)"
                  @click="toggle(product)"
                >
                  {{ product.published ? '下架' : '上架' }}
                </button>
                <a class="list-preview" :href="detailHref(product.id)" :aria-label="`预览 ${product.name} 的 C 端详情`">C 端预览</a>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-else class="list-empty">
      <p>{{ query ? '没有符合条件的商品' : '这个状态下还没有商品' }}</p>
      <button v-if="query" class="demo-button demo-button-light" type="button" @click="query = ''">清除搜索</button>
      <a v-else class="demo-button demo-button-light" href="#products/new">新增商品</a>
    </div>

    <footer class="list-footer" aria-live="polite">共 {{ rows.length }} 件商品</footer>
  </section>
</template>

<style scoped>
.list-header { margin-bottom: 20px; }
.list-header h1 { font-size: clamp(24px, 2.7vw, 34px); }
.list-plus { font-size: 17px; line-height: 1; }
.list-panel { border-radius: 9px; overflow: hidden; }
.list-filters { display: flex; align-items: center; gap: 10px 16px; flex-wrap: wrap; padding: 13px 16px; }
.list-status-filters { display: flex; flex-wrap: wrap; align-items: center; gap: 2px; padding: 3px; border-radius: 7px; background: #f2f5fb; }
.list-status-filters button { display: inline-flex; align-items: center; gap: 5px; padding: 5px 9px; border: 1px solid transparent; border-radius: 5px; background: transparent; color: var(--demo-muted); font-size: 13px; white-space: nowrap; }
.list-status-filters button[aria-pressed="true"] { color: var(--demo-blue); border-color: #d9e4f6; background: #fff; font-weight: 700; }
.list-status-filters button:hover:not([aria-pressed="true"]) { background: #e8eef9; }
.list-status-filters button span { font-size: 12px; font-variant-numeric: tabular-nums; }
.list-search { display: flex; align-items: center; gap: 9px; min-height: 36px; width: min(100%, 241px); padding: 7px 11px; border: 1px solid #d4dfef; border-radius: 6px; background: #fff; color: #536a88; }
.list-search:focus-within { outline: 2px solid #6c95f0; outline-offset: 1px; }
.list-search-icon { position: relative; width: 12px; height: 12px; border: 1.5px solid currentColor; border-radius: 100%; flex: 0 0 12px; }
.list-search-icon::after { content: ""; position: absolute; right: -5px; bottom: -2px; width: 6px; border-top: 1.5px solid currentColor; transform: rotate(45deg); }
.list-search input { min-width: 0; width: 100%; padding: 0 0 0 3px; border: 0; outline: none; background: transparent; color: var(--demo-ink); font-size: 14px; }
.list-search input::placeholder { color: var(--demo-muted); opacity: 1; }
.list-scroll { overflow-x: auto; }
.list-scroll table { width: 100%; text-align: left; border-collapse: collapse; font-size: 14px; }
.list-scroll th, .list-scroll td { padding: 11px 14px; border-top: 1px solid var(--demo-line); vertical-align: middle; }
.list-scroll thead th { padding-block: 9px; background: #f4f7fc; color: #415775; font-size: 13px; font-weight: 650; white-space: nowrap; }
.list-scroll th:first-child { width: 35%; }
.list-scroll thead th:last-child { width: 26%; }
.list-scroll tbody tr:hover { background: #f9fbfe; }
.list-product { display: flex; align-items: center; gap: 10px; min-width: 0; }
.list-product a { font-weight: 700; overflow-wrap: anywhere; }
.list-product a:hover { color: var(--demo-blue); text-decoration: underline; text-underline-offset: 3px; }
.list-photo { display: block; width: 48px; height: 43px; flex: 0 0 48px; border-radius: 6px; overflow: hidden; background: #eef3f9; }
.list-photo :deep(.product-image-fallback) { position: relative; }
.list-notebook :deep(.product-image-fallback) { background: linear-gradient(145deg, #e2e6dc, #c8d1c1); }
.list-notebook :deep(.product-image-fallback::before) { position: absolute; inset: 6px 12px; width: auto; aspect-ratio: auto; transform: rotate(-15deg); border: 0; border-left: 3px solid #3c5049; border-radius: 2px; background: #66816c; box-shadow: 2px 3px 3px #334b3e56, inset -2px -2px #edf0e3; opacity: 1; }
.list-bookmark :deep(.product-image-fallback) { background: linear-gradient(145deg, #efe8da, #dacbb1); }
.list-bookmark :deep(.product-image-fallback::before) { position: absolute; inset: 7px 18px; width: auto; aspect-ratio: auto; transform: rotate(24deg); border: 0; border-radius: 3px 3px 1px 1px; background: linear-gradient(110deg, #785921, #d8ae61 43%, #e9c987 64%, #a4772c); box-shadow: 2px 2px 3px #705c3655; opacity: 1; }
.list-bookmark :deep(.product-image-fallback::after) { content: ""; position: absolute; width: 3px; height: 3px; left: 27px; top: 10px; border-radius: 50%; background: #745623; }
.list-pen :deep(.product-image-fallback) { background: linear-gradient(145deg, #e3eaf0, #cbd8e6); }
.list-pen :deep(.product-image-fallback::before) { position: absolute; width: 33px; height: 5px; aspect-ratio: auto; border: 0; border-radius: 5px 2px 2px 5px; transform: rotate(-38deg); background: linear-gradient(to right, #4b6484 85%, #24394e 85%); box-shadow: 1px 2px 3px #2e456355; opacity: 1; }
.list-tray :deep(.product-image-fallback) { background: linear-gradient(145deg, #f1e7df, #e1d5ca); }
.list-tray :deep(.product-image-fallback::before) { width: 62%; height: 45%; aspect-ratio: auto; border: 3px solid #a97762; border-radius: 4px; background: #c49580; transform: rotate(-13deg); box-shadow: 2px 3px 3px #533a2e42; opacity: 1; }
.list-num { text-align: right; white-space: nowrap; font-variant-numeric: tabular-nums; }
.list-stock > span:not(.list-mobile-label) { font-size: 12px; }
.list-stock strong { font-size: 14px; }
.list-zero, .list-stock-note { color: #925118; }
.list-stock-note { display: block; font-weight: 650; line-height: 1.25; }
.list-mobile-label { display: none; }
.list-status { display: inline-flex; align-items: center; gap: 5px; white-space: nowrap; padding: 4px 7px; border-radius: 5px; background: #f1f4f9; color: #465b77; font-size: 12px; font-weight: 650; }
.list-status span { width: 6px; height: 6px; border-radius: 50%; background: currentColor; }
.list-status.is-published { color: var(--demo-success); background: var(--demo-success-bg); }
.list-actions { display: grid; grid-template-columns: auto 43px auto; justify-content: start; align-items: center; gap: 9px; white-space: nowrap; font-size: 13px; }
.list-actions a { padding-block: 5px; }
.list-actions a:hover { text-decoration: underline; text-underline-offset: 3px; }
.list-edit { color: var(--demo-blue); font-weight: 700; }
.list-toggle { padding: 4px; border: 1px solid #d4dfef; border-radius: 5px; background: #fff; color: #415775; font-size: 13px; line-height: 1.35; }
.list-toggle:hover:not(:disabled) { background: #f1f5fc; border-color: #9bb4de; }
.list-publish { background: #eaf1ff; color: var(--demo-blue); border-color: transparent; font-weight: 650; }
.list-preview { color: var(--demo-muted); }
.list-actions button:disabled { opacity: .65; }
.list-footer { padding: 10px 15px; border-top: 1px solid var(--demo-line); color: var(--demo-muted); font-size: 13px; }
.list-empty { display: grid; justify-items: center; gap: 12px; padding: 37px 14px; border-top: 1px solid var(--demo-line); color: var(--demo-muted); }
@media (max-width: 900px) {
  .list-scroll th, .list-scroll td { padding-inline: 9px; }
}
@media (max-width: 570px) {
  .list-filters { padding-inline: 11px; }
  .list-search { width: 100%; }
  .list-scroll table, .list-scroll tbody { display: block; }
  .list-scroll thead { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
  .list-scroll tbody tr { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 7px 12px; align-items: center; padding: 11px 13px; border-top: 1px solid var(--demo-line); }
  .list-scroll tbody th, .list-scroll tbody td { width: auto; border: 0; padding: 0; }
  .list-price { grid-row: 2; grid-column: 1; text-align: left; }
  .list-stock { grid-row: 2; grid-column: 2; }
  .list-state { grid-row: 1; grid-column: 2; justify-self: end; }
  .list-action-cell { grid-column: 1 / -1; }
  .list-actions { gap: 12px; }
  .list-mobile-label { display: inline; margin-right: 5px; color: var(--demo-muted); font-size: 12px; }
  .list-stock-note { display: inline; margin-left: 4px; }
}
</style>
