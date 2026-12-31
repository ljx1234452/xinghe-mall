<script setup lang="ts">
/**
 * C 端全部营业店铺目录页：
 * 支持按店铺名搜索、仅看有商品店铺、排序切换与分页浏览。
 */
import { computed, shallowRef, watch } from 'vue'
import ProductImage from '../ProductImage.vue'
import type { PublicShopPage } from './mall-api'
import { mallHomeHref, mallShopHref, type ShopDirectoryQuery, type ShopSort } from './mall-routes'

const props = defineProps<{
  query: ShopDirectoryQuery
  result?: PublicShopPage
  loading: boolean
  error?: string
}>()

const emit = defineEmits<{
  change: [patch: Partial<ShopDirectoryQuery>]
  reset: []
  retry: []
}>()

const searchText = shallowRef(props.query.q)
watch(() => props.query.q, value => { searchText.value = value })

const hasFilters = computed(() => Boolean(props.query.q) || props.query.hasProducts || props.query.sort !== 'default')
const pageCount = computed(() => Math.max(1, props.result?.totalPages ?? 1))

function applySearch() {
  emit('change', { q: searchText.value.trim(), page: 1 })
}

function changeSort(event: Event) {
  emit('change', { sort: (event.target as HTMLSelectElement).value as ShopSort, page: 1 })
}

function toggleHasProducts(event: Event) {
  emit('change', { hasProducts: (event.target as HTMLInputElement).checked, page: 1 })
}

function changePage(page: number) {
  emit('change', { page })
}
</script>

<template>
  <div class="mall-directory">
    <nav class="mall-breadcrumb" aria-label="当前位置">
      <a :href="mallHomeHref()">商城首页</a>
      <span aria-hidden="true">/</span>
      <strong>全部店铺</strong>
    </nav>

    <header class="mall-page-head">
      <div>
        <h1>全部店铺</h1>
        <p class="mall-page-sub">
          <template v-if="result && !error">共 {{ result.total.toLocaleString('zh-CN') }} 家营业中店铺</template>
          <template v-else>浏览星河商城全部营业中店铺</template>
        </p>
      </div>
    </header>

    <section class="mall-filter-bar" aria-label="筛选店铺">
      <form class="mall-inline-search" role="search" @submit.prevent="applySearch">
        <input v-model="searchText" type="search" maxlength="80" placeholder="按店铺名称搜索…" aria-label="按店铺名称搜索" />
        <button type="submit" class="button primary compact">搜索</button>
      </form>

      <label class="mall-checkbox">
        <input type="checkbox" :checked="query.hasProducts" @change="toggleHasProducts" />
        <span>仅看有商品店铺</span>
      </label>

      <label class="mall-select">
        <span>排序</span>
        <select :value="query.sort" @change="changeSort">
          <option value="default">推荐（商品最多）</option>
          <option value="newest">最新开店</option>
          <option value="nameAsc">店铺名称排序</option>
        </select>
      </label>

      <button v-if="hasFilters" type="button" class="button ghost compact" @click="emit('reset')">重置筛选</button>
    </section>

    <section v-if="error" class="mall-state" role="alert">
      <h2>店铺列表加载失败</h2>
      <p>{{ error }}</p>
      <button type="button" class="button primary" @click="emit('retry')">重试</button>
    </section>

    <section v-else-if="loading && !result" class="mall-state" role="status">
      <p>正在加载店铺列表…</p>
    </section>

    <section v-else-if="result && !result.items.length" class="mall-state">
      <h2>没有找到符合条件的店铺</h2>
      <p>可调整关键词或取消筛选后再试。</p>
      <button v-if="hasFilters" type="button" class="button secondary" @click="emit('reset')">查看全部店铺</button>
    </section>

    <template v-else-if="result">
      <ul class="shop-card-grid" role="list" :aria-busy="loading">
        <li v-for="shop in result.items" :key="shop.id">
          <a class="shop-card" :href="mallShopHref(shop.id)">
            <div class="shop-card-head">
              <span class="shop-card-avatar" aria-hidden="true">{{ Array.from(shop.name)[0] ?? '店' }}</span>
              <div class="shop-card-info">
                <strong>{{ shop.name }}</strong>
                <span>在售 {{ shop.productCount }} 件 · 有货 {{ shop.inStockProductCount }} 件</span>
              </div>
            </div>
            <div class="shop-card-thumbs" aria-hidden="true">
              <span v-for="slot in 3" :key="slot" class="shop-thumb">
                <ProductImage v-if="shop.previewCovers[slot - 1]" :src="shop.previewCovers[slot - 1]" loading="lazy" />
                <span v-else class="shop-thumb-empty"></span>
              </span>
            </div>
            <span class="shop-card-cta">进店逛逛 →</span>
          </a>
        </li>
      </ul>

      <footer v-if="pageCount > 1" class="mall-pager" aria-label="店铺分页">
        <button type="button" class="button secondary compact" :disabled="loading || result.page <= 1" @click="changePage(result.page - 1)">上一页</button>
        <span>第 <strong>{{ result.page }}</strong> / {{ pageCount }} 页</span>
        <button type="button" class="button secondary compact" :disabled="loading || result.page >= pageCount" @click="changePage(result.page + 1)">下一页</button>
      </footer>
    </template>
  </div>
</template>
