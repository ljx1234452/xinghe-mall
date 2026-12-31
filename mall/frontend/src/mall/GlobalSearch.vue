<script setup lang="ts">
/**
 * C 端全站商品搜索页：
 * 支持关键词（商品名/店铺名）、限定店铺、仅看有货、价格区间（元转分）、排序与分页。
 */
import { computed, shallowRef, watch } from 'vue'
import ProductImage from '../ProductImage.vue'
import type { PublicShopSummary } from '../product-api'
import { priceLabel } from '../design-p0/model'
import type { PublicProductSearchPage, PublicProductSummary } from './mall-api'
import { mallHomeHref, mallShopHref, type ProductSearchQuery, type SearchSort } from './mall-routes'

const props = defineProps<{
  query: ProductSearchQuery
  result?: PublicProductSearchPage
  shops: PublicShopSummary[]
  loading: boolean
  error?: string
}>()

const emit = defineEmits<{
  change: [patch: Partial<ProductSearchQuery>]
  reset: []
  retry: []
}>()

const keywordInput = shallowRef(props.query.q)
const minYuanInput = shallowRef(formatYuan(props.query.minPriceCents))
const maxYuanInput = shallowRef(formatYuan(props.query.maxPriceCents))
const priceError = shallowRef('')

watch(() => props.query.q, value => { keywordInput.value = value })
watch(() => props.query.minPriceCents, value => { minYuanInput.value = formatYuan(value) })
watch(() => props.query.maxPriceCents, value => { maxYuanInput.value = formatYuan(value) })

const hasFilters = computed(() => Boolean(props.query.q) || Boolean(props.query.shopId) || props.query.inStock
  || props.query.minPriceCents !== undefined || props.query.maxPriceCents !== undefined || props.query.sort !== 'updatedDesc')
const pageCount = computed(() => Math.max(1, props.result?.totalPages ?? 1))

function formatYuan(cents?: number) {
  if (cents === undefined) return ''
  return cents % 100 === 0 ? String(cents / 100) : (cents / 100).toFixed(2)
}

function parseYuanToCents(raw: string): number | undefined | null {
  const value = raw.trim()
  if (!value) return undefined
  if (!/^\d{1,7}(?:\.\d{1,2})?$/.test(value)) return null
  const [yuan, dec = ''] = value.split('.')
  const cents = Number(yuan) * 100 + Number(dec.padEnd(2, '0'))
  return cents <= 999_999_999 ? cents : null
}

function submitFilters() {
  priceError.value = ''
  const min = parseYuanToCents(minYuanInput.value)
  const max = parseYuanToCents(maxYuanInput.value)
  if (min === null || max === null) {
    priceError.value = '请输入有效价格（最多两位小数）。'
    return
  }
  if (min !== undefined && max !== undefined && min > max) {
    priceError.value = '最低价不能高于最高价。'
    return
  }
  emit('change', {
    q: keywordInput.value.trim(),
    minPriceCents: min,
    maxPriceCents: max,
    page: 1,
  })
}

function changeShop(event: Event) {
  emit('change', { shopId: (event.target as HTMLSelectElement).value, page: 1 })
}

function toggleInStock(event: Event) {
  emit('change', { inStock: (event.target as HTMLInputElement).checked, page: 1 })
}

function changeSort(event: Event) {
  emit('change', { sort: (event.target as HTMLSelectElement).value as SearchSort, page: 1 })
}

function changePage(page: number) {
  emit('change', { page })
}

function productPrice(product: PublicProductSummary) {
  return product.maxPriceCents > product.priceCents
    ? `${priceLabel(product.priceCents)} – ${priceLabel(product.maxPriceCents)}`
    : priceLabel(product.priceCents)
}
</script>

<template>
  <div class="mall-search-page">
    <nav class="mall-breadcrumb" aria-label="当前位置">
      <a :href="mallHomeHref()">商城首页</a>
      <span aria-hidden="true">/</span>
      <strong>全站商品搜索</strong>
    </nav>

    <header class="mall-page-head">
      <div>
        <h1>{{ query.q ? `搜索「${query.q}」` : '全站商品搜索' }}</h1>
        <p class="mall-page-sub">
          <template v-if="result && !error">共找到 {{ result.total.toLocaleString('zh-CN') }} 件在售商品</template>
          <template v-else>按商品名、店铺、价格区间与库存状态筛选全站商品</template>
        </p>
      </div>
    </header>

    <form class="mall-filter-bar search-filter-bar" role="search" aria-label="商品搜索与筛选" @submit.prevent="submitFilters">
      <div class="mall-inline-search">
        <input v-model="keywordInput" type="search" maxlength="80" placeholder="搜索商品名称或店铺名称…" aria-label="搜索商品名称或店铺名称" />
      </div>

      <label class="mall-select">
        <span>店铺</span>
        <select :value="query.shopId" @change="changeShop">
          <option value="">全部店铺</option>
          <option v-for="shop in shops" :key="shop.id" :value="shop.id">{{ shop.name }}</option>
        </select>
      </label>

      <div class="price-filter-group" aria-label="价格区间（元）">
        <input v-model="minYuanInput" type="text" inputmode="decimal" placeholder="最低价 ¥" aria-label="最低售价（元）" />
        <span aria-hidden="true">–</span>
        <input v-model="maxYuanInput" type="text" inputmode="decimal" placeholder="最高价 ¥" aria-label="最高售价（元）" />
      </div>

      <label class="mall-checkbox">
        <input type="checkbox" :checked="query.inStock" @change="toggleInStock" />
        <span>仅看有货</span>
      </label>

      <label class="mall-select">
        <span>排序</span>
        <select :value="query.sort" @change="changeSort">
          <option value="updatedDesc">最新上架</option>
          <option value="priceAsc">价格从低到高</option>
          <option value="priceDesc">价格从高到低</option>
        </select>
      </label>

      <button type="submit" class="button primary compact">应用筛选</button>
      <button v-if="hasFilters" type="button" class="button ghost compact" @click="priceError = ''; emit('reset')">重置</button>
    </form>

    <p v-if="priceError" class="price-error" role="alert">{{ priceError }}</p>

    <section v-if="error" class="mall-state" role="alert">
      <h2>搜索失败</h2>
      <p>{{ error }}</p>
      <button type="button" class="button primary" @click="emit('retry')">重试</button>
    </section>

    <section v-else-if="loading && !result" class="mall-state" role="status">
      <p>正在搜索全站商品…</p>
    </section>

    <section v-else-if="result && !result.items.length" class="mall-state">
      <h2>没有找到符合条件的商品</h2>
      <p>可以尝试更换关键词、放宽价格区间或取消“仅看有货”筛选。</p>
      <button v-if="hasFilters" type="button" class="button secondary" @click="emit('reset')">清空筛选条件</button>
    </section>

    <template v-else-if="result">
      <ul class="mall-product-grid" role="list" :aria-busy="loading">
        <li v-for="product in result.items" :key="product.id">
          <a class="mall-product-card" :href="mallShopHref(product.shopId, product.id)">
            <span class="mall-product-media" aria-hidden="true">
              <ProductImage :src="product.coverUrl" loading="lazy" />
            </span>
            <span class="mall-product-body">
              <span class="mall-product-shop">{{ product.shopName }}</span>
              <span class="mall-product-name">{{ product.name }}</span>
              <span class="mall-product-facts">
                <strong class="mall-product-price">{{ productPrice(product) }}</strong>
                <span v-if="product.stock <= 0" class="mall-product-out">暂时缺货</span>
              </span>
            </span>
          </a>
        </li>
      </ul>

      <footer v-if="pageCount > 1" class="mall-pager" aria-label="搜索结果分页">
        <button type="button" class="button secondary compact" :disabled="loading || result.page <= 1" @click="changePage(result.page - 1)">上一页</button>
        <span>第 <strong>{{ result.page }}</strong> / {{ pageCount }} 页</span>
        <button type="button" class="button secondary compact" :disabled="loading || result.page >= pageCount" @click="changePage(result.page + 1)">下一页</button>
      </footer>
    </template>
  </div>
</template>

<style scoped>
.price-filter-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.price-filter-group input {
  width: 92px;
  min-height: 38px;
  padding: 0 9px;
  border: 1px solid #cbd8eb;
  border-radius: 8px;
  background: #fff;
  color: var(--ink);
  font-size: 14px;
}

.price-error {
  margin: -6px 0 14px;
  color: var(--danger);
  font-size: 13px;
  font-weight: 600;
}
</style>
