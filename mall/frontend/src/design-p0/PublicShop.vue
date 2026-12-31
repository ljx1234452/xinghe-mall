<script setup lang="ts">
/**
 * C 端公开店铺橱窗目录页：
 * 展示店铺招牌、联系商家客服入口与店内已上架商品网格；
 * 支持按中文商品名实时忽略大小写搜索与“仅看有货”过滤（筛选条件由外层 `DesignApp` 同步至 URL Hash，并在从商品详情返回时恢复滚动位置）。
 */
import { computed, nextTick, shallowRef, useTemplateRef, watch } from 'vue'
import ProductImage from '../ProductImage.vue'
import { priceRangeLabel, type Product } from './model'

const props = defineProps<{
  shopName: string
  products: Product[]
  keyword: string
  inStock: boolean
  loading: boolean
  error?: string
  detailHref: (id: string) => string
  contactHref?: string
  previewMode?: boolean
  homeHref?: string
  shopsHref?: string
}>()

const emit = defineEmits<{
  search: [keyword: string]
  stock: [inStock: boolean]
  retry: []
}>()

const searchText = shallowRef(props.keyword)
const searchInput = useTemplateRef<HTMLInputElement>('searchInput')
const shopInitial = computed(() => Array.from(props.shopName)[0] ?? '')
const searchTerm = computed(() => searchText.value.trim().toLocaleLowerCase('zh-CN'))
// 在前端对本店已上架目录执行实时关键词与“仅看有货”组合过滤，无需每次按键重刷接口
const visibleProducts = computed(() => props.products.filter(product =>
  (!props.inStock || product.stock > 0) && product.name.toLocaleLowerCase('zh-CN').includes(searchTerm.value),
))

watch(() => props.keyword, keyword => {
  if (keyword !== searchText.value.trim()) searchText.value = keyword
})

// 搜索词变化时通知父组件以 `replaceState` 写回 URL Hash，支持刷新或从详情返回时保留筛选条件
watch(searchText, value => {
  const keyword = value.trim()
  if (keyword !== props.keyword) emit('search', keyword)
})

function updateStock(event: Event) {
  emit('stock', (event.target as HTMLInputElement).checked)
}

async function clearFilters() {
  searchText.value = ''
  emit('stock', false)
  await nextTick()
  searchInput.value?.focus({ preventScroll: true })
}
</script>

<template>
  <div class="public-shop">
    <nav v-if="!previewMode && (homeHref || shopsHref)" class="shop-breadcrumb" aria-label="当前位置">
      <a v-if="homeHref" :href="homeHref">商城首页</a>
      <template v-if="homeHref && shopsHref"><span aria-hidden="true">/</span></template>
      <a v-if="shopsHref" :href="shopsHref">全部店铺</a>
      <span aria-hidden="true">/</span>
      <strong>{{ shopName }}</strong>
    </nav>

    <header class="shop-sign">
      <div class="shop-emblem" aria-hidden="true">{{ shopInitial }}</div>
      <h1>{{ shopName }}</h1>
      <button
        v-if="previewMode"
        type="button"
        class="button secondary shop-contact"
        disabled
        title="商家预览模式下不可联系商家"
      >联系商家</button>
      <a v-else-if="contactHref" class="button secondary shop-contact" :href="contactHref">联系商家</a>
    </header>

    <section class="shop-catalog" aria-labelledby="public-catalog-title" :aria-busy="loading">
      <div class="catalog-toolbar">
        <div class="catalog-heading">
          <h2 id="public-catalog-title">全部商品</h2>
          <span v-if="!loading && !error && products.length" class="catalog-count" role="status">{{ visibleProducts.length }} 件</span>
        </div>

        <div class="catalog-filters" role="search" aria-label="筛选店内商品">
          <label class="shop-search">
            <span class="search-icon" aria-hidden="true"></span>
            <input ref="searchInput" v-model="searchText" aria-label="搜索店内商品" type="search" placeholder="搜索店内商品" />
          </label>
          <label class="stock-filter">
            <input type="checkbox" :checked="inStock" @change="updateStock" />
            <span>仅看有货</span>
          </label>
        </div>
      </div>

      <div v-if="error" class="catalog-state" role="alert">
        <strong>商品加载失败</strong>
        <button class="button secondary" type="button" @click="emit('retry')">重试</button>
      </div>
      <p v-else-if="loading" class="catalog-state" role="status">正在加载商品…</p>
      <p v-else-if="!products.length" class="catalog-state">店铺暂无上架商品</p>
      <div v-else-if="!visibleProducts.length" class="catalog-state">
        <strong>没有符合条件的商品</strong>
        <button class="button secondary" type="button" @click="clearFilters">清除筛选</button>
      </div>

      <ul v-else class="public-product-grid" role="list">
        <li v-for="product in visibleProducts" :key="product.id" class="public-product-item">
          <a class="product-card" :href="detailHref(product.id)">
            <span class="product-media" aria-hidden="true">
              <ProductImage :src="product.imageUrl" loading="lazy" />
            </span>
            <span class="product-meta">
              <span class="product-name">{{ product.name }}</span>
              <span class="product-facts">
                <strong class="product-price">{{ priceRangeLabel(product) }}</strong>
                <span v-if="product.stock <= 0" class="product-unavailable">暂时缺货</span>
              </span>
            </span>
          </a>
        </li>
      </ul>
    </section>
  </div>
</template>

<style scoped>
.shop-contact { margin-inline-start: auto; }
.shop-breadcrumb {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 14px;
  color: var(--muted, #4d607b);
  font-size: 13px;
}
.shop-breadcrumb a { color: var(--blue, #2856bd); text-decoration: none; }
.shop-breadcrumb a:hover { text-decoration: underline; text-underline-offset: 3px; }
.shop-breadcrumb strong { color: var(--ink, #142540); font-weight: 650; }
.public-shop { width: 100%; max-width: 1200px; min-width: 0; margin-inline: auto; }
.shop-sign {
  position: relative;
  isolation: isolate;
  display: flex;
  align-items: center;
  gap: clamp(16px, 2.8vw, 29px);
  min-height: clamp(118px, 16vw, 196px);
  padding: clamp(20px, 5vw, 56px);
  overflow: hidden;
  border: 1px solid #163769;
  border-radius: 16px;
  background: linear-gradient(116deg, #142e59 0%, #1b3b74 60%, #2856a0 100%);
  color: #fff;
}
.shop-sign::before {
  position: absolute;
  z-index: -1;
  inset: 0;
  background:
    radial-gradient(circle at 82% 34%, #e1ebffcc 0 1.5px, transparent 2px),
    radial-gradient(circle at 91% 71%, #e1ebff91 0 1px, transparent 1.8px),
    radial-gradient(circle at 72% 63%, #e1ebff80 0 1px, transparent 1.8px),
    radial-gradient(circle at 86% 19%, #e1ebff65 0 1px, transparent 1.8px);
  content: '';
}
.shop-sign::after {
  position: absolute;
  z-index: -1;
  top: 51%;
  right: -20px;
  width: clamp(165px, 33vw, 458px);
  height: 104px;
  transform: translateY(-50%) rotate(-20deg);
  border: 1px solid #d8e6ff52;
  border-radius: 50%;
  box-shadow: 0 0 0 17px #c5d9ff1b, 0 0 0 34px #c5d9ff12;
  pointer-events: none;
  content: '';
}
.shop-emblem {
  display: grid;
  flex: 0 0 auto;
  width: clamp(55px, 7vw, 83px);
  aspect-ratio: 1;
  place-items: center;
  border: 1px solid #fff9;
  border-radius: 14px;
  background: #edf3ff;
  box-shadow: inset 0 0 0 4px #fff;
  color: #2856bd;
  font-size: clamp(24px, 3vw, 37px);
  font-weight: 740;
}
.shop-sign h1 {
  margin: 0;
  color: inherit;
  font-size: clamp(1.75rem, 2.9vw, 2.5rem);
  font-weight: 750;
  line-height: 1.17;
  overflow-wrap: anywhere;
}

.shop-catalog { min-width: 0; margin-top: clamp(24px, 4vw, 42px); }
.catalog-toolbar { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 13px 20px; margin-bottom: 15px; }
.catalog-heading { display: flex; flex-wrap: wrap; align-items: baseline; gap: 4px 12px; }
.catalog-heading h2 { margin: 0; color: var(--ink, #142540); font-size: clamp(1.25rem, 1.7vw, 1.5rem); font-weight: 740; line-height: 1.3; }
.catalog-count { color: var(--muted, #506581); font-family: var(--font-numeric); font-size: 0.9rem; }
.catalog-filters { display: flex; align-items: center; flex-wrap: wrap; gap: 7px 12px; min-width: 0; }
.shop-search {
  display: flex;
  flex: 1 1 220px;
  align-items: center;
  gap: 11px;
  min-width: 0;
  min-height: 44px;
  padding: 0 12px;
  border: 1px solid #cdd9eb;
  border-radius: 8px;
  background: var(--surface, #fff);
}
.shop-search:focus-within { border-color: var(--blue, #2856bd); box-shadow: 0 0 0 2px #2856bd26; }
.shop-search input {
  width: 100%;
  min-width: 0;
  min-height: 42px;
  padding: 0;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--ink, #142540);
  font: inherit;
  font-size: 1rem;
}
.shop-search input:focus-visible { outline: 0; }
.shop-search input::placeholder { color: var(--muted, #506581); }
.search-icon {
  position: relative;
  width: 13px;
  height: 13px;
  flex: 0 0 13px;
  border: 1.5px solid #596d89;
  border-radius: 100%;
}
.search-icon::after {
  position: absolute;
  right: -4px;
  bottom: -2px;
  width: 6px;
  border-bottom: 1.5px solid #596d89;
  transform: rotate(45deg);
  content: '';
}
.stock-filter {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 44px;
  padding: 0 11px;
  border: 1px solid #cdd9eb;
  border-radius: 8px;
  background: var(--surface, #fff);
  color: var(--ink, #142540);
  font-size: .9375rem;
  white-space: nowrap;
  cursor: pointer;
}
.stock-filter:has(input:checked) { border-color: #a7bce6; background: #edf3ff; color: #21458f; }
.stock-filter input { width: 16px; height: 16px; margin: 0; accent-color: var(--blue, #2856bd); }
.catalog-state {
  display: grid;
  justify-items: center;
  align-content: center;
  gap: 10px;
  min-height: 172px;
  margin: 0;
  padding: 24px 12px;
  border: 1px solid #dbe4f0;
  border-radius: 13px;
  background: var(--surface, #fff);
  color: var(--muted, #506581);
  text-align: center;
}
.catalog-state strong { color: var(--ink, #142540); }

.public-product-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: clamp(12px, 2vw, 22px);
  margin: 0;
  padding: 0;
  list-style: none;
}
.public-product-item { min-width: 0; }
.product-card {
  display: flex;
  height: 100%;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid #dce5f1;
  border-radius: 13px;
  background: var(--surface, #fff);
  box-shadow: 0 1px 1px #19335307;
  color: var(--ink, #142540);
  text-decoration: none;
}
.product-card:hover { border-color: #aabfdf; box-shadow: 0 4px 14px #1a376013; }
.product-card:focus-visible { outline-offset: 3px; }
.product-media {
  display: block;
  overflow: hidden;
  aspect-ratio: 4 / 3;
  border-bottom: 1px solid #e7edf6;
  background: #eff3f9;
}
.product-media :deep(.product-image) { object-fit: contain; }
.product-media :deep(.product-image-fallback) { display: grid; place-items: center; background: #eff3f9; }
.product-media :deep(.product-image-fallback::before) {
  width: clamp(29px, 8.4%, 38px);
  aspect-ratio: 4 / 3;
  border: 1.5px solid #8ba5c9;
  border-radius: 5px;
  background: radial-gradient(circle at 32% 31%, #8ba5c9 0 2px, transparent 2.4px),
    linear-gradient(143deg, transparent 49%, #d2e0f2 50% 72%, transparent 73%);
  content: '';
}
.product-meta { display: flex; flex: 1; flex-direction: column; gap: 8px; min-width: 0; padding: clamp(11px, 1.6vw, 17px); }
.product-name {
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  color: var(--ink, #142540);
  font-size: clamp(1rem, 1.5vw, 1.125rem);
  font-weight: 680;
  line-height: 1.43;
  overflow-wrap: anywhere;
}
.product-facts { display: flex; flex-wrap: wrap; align-items: baseline; gap: 5px 9px; min-width: 0; margin-top: auto; }
.product-price {
  min-width: 0;
  color: #173c84;
  font-family: var(--font-numeric);
  font-size: clamp(1rem, 1.7vw, 1.25rem);
  font-weight: 720;
  font-variant-numeric: tabular-nums;
  line-height: 1.25;
  overflow-wrap: anywhere;
}
.product-unavailable {
  flex: 0 0 auto;
  padding: 3px 6px;
  border-radius: 5px;
  background: #fff2e2;
  color: #8b4c13;
  font-size: .75rem;
  font-weight: 620;
  line-height: 1.3;
  white-space: nowrap;
}

@media (max-width: 840px) {
  .public-product-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 580px) {
  .catalog-filters { width: 100%; }
  .shop-search { flex-basis: 144px; }
  .stock-filter { padding-inline: 9px; }
  .shop-sign::after { right: -57px; opacity: .7; }
}
@media (max-width: 355px) {
  .public-product-grid { grid-template-columns: minmax(0, 1fr); }
  .shop-sign { border-radius: 12px; }
}
</style>
