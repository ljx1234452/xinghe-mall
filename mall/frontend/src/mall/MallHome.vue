<script setup lang="ts">
/**
 * C 端独立商城首页视图：
 * 展示品牌横幅、营业店铺与在售商品统计、快捷全站搜索框、精选店铺卡片网格以及最新上架商品网格。
 */
import { shallowRef } from 'vue'
import ProductImage from '../ProductImage.vue'
import { priceLabel } from '../design-p0/model'
import type { MallHomeData, PublicProductSummary } from './mall-api'
import { mallSearchHref, mallShopHref, mallShopsHref } from './mall-routes'

defineProps<{
  data?: MallHomeData
  loading: boolean
  error?: string
}>()

const emit = defineEmits<{
  search: [keyword: string]
  retry: []
}>()

const keyword = shallowRef('')

function submitSearch() {
  emit('search', keyword.value.trim())
}

function productPrice(product: PublicProductSummary) {
  return product.maxPriceCents > product.priceCents
    ? `${priceLabel(product.priceCents)} – ${priceLabel(product.maxPriceCents)}`
    : priceLabel(product.priceCents)
}
</script>

<template>
  <div class="mall-home">
    <section class="home-hero" aria-labelledby="mall-home-title">
      <div class="hero-copy">
        <p class="hero-eyebrow">XINGHE MALL · 星河独立商城</p>
        <h1 id="mall-home-title">发现好店与精选商品</h1>
        <p class="hero-subtitle">一站浏览全站营业店铺与在售商品，按商品名称、店铺名称、库存与价格快速直达。</p>

        <form class="hero-search" role="search" aria-label="首页全站搜索" @submit.prevent="submitSearch">
          <input
            v-model="keyword"
            type="search"
            maxlength="80"
            placeholder="搜索全站商品或店铺名称…"
            aria-label="搜索全站商品或店铺名称"
          />
          <button type="submit" class="button primary">全站搜索</button>
        </form>

        <div class="hero-shortcuts">
          <a class="shortcut-link" :href="mallShopsHref()">逛全部店铺</a>
          <a class="shortcut-link" :href="mallSearchHref({ inStock: true })">只看有货商品</a>
          <a class="shortcut-link" :href="mallSearchHref({ sort: 'priceAsc' })">按价格从低到高</a>
        </div>
      </div>

      <dl v-if="data" class="hero-stats" aria-label="商城在售统计">
        <div class="stat-tile">
          <dt>营业店铺</dt>
          <dd>{{ data.stats.shopCount.toLocaleString('zh-CN') }}</dd>
        </div>
        <div class="stat-tile">
          <dt>在售商品</dt>
          <dd>{{ data.stats.productCount.toLocaleString('zh-CN') }}</dd>
        </div>
      </dl>
    </section>

    <section v-if="error" class="mall-state" role="alert">
      <h2>首页加载失败</h2>
      <p>{{ error }}</p>
      <button type="button" class="button primary" @click="emit('retry')">重试</button>
    </section>

    <section v-else-if="loading && !data" class="mall-state" role="status">
      <p>正在加载星河商城首页…</p>
    </section>

    <template v-else-if="data">
      <section class="mall-section" aria-labelledby="featured-shops-title">
        <header class="section-header">
          <div>
            <h2 id="featured-shops-title">精选店铺</h2>
            <p class="section-subtitle">按在售商品活跃度精选营业中店铺</p>
          </div>
          <a class="section-more" :href="mallShopsHref()">查看全部店铺 ›</a>
        </header>

        <p v-if="!data.featuredShops.length" class="mall-empty">当前暂无营业中的店铺。</p>

        <ul v-else class="shop-card-grid" role="list">
          <li v-for="shop in data.featuredShops" :key="shop.id">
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
      </section>

      <section class="mall-section" aria-labelledby="latest-products-title">
        <header class="section-header">
          <div>
            <h2 id="latest-products-title">最新上架</h2>
            <p class="section-subtitle">全站最近更新的在售商品</p>
          </div>
          <a class="section-more" :href="mallSearchHref()">浏览全站商品 ›</a>
        </header>

        <p v-if="!data.latestProducts.length" class="mall-empty">全站暂时还没有已上架商品。</p>

        <ul v-else class="mall-product-grid" role="list">
          <li v-for="product in data.latestProducts" :key="product.id">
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
      </section>
    </template>
  </div>
</template>

<style scoped>
.mall-home { display: grid; gap: clamp(26px, 4vw, 44px); }

.home-hero {
  position: relative;
  isolation: isolate;
  display: grid;
  grid-template-columns: minmax(0, 1.55fr) minmax(220px, 320px);
  align-items: center;
  gap: clamp(20px, 3vw, 40px);
  padding: clamp(24px, 4.5vw, 48px);
  overflow: hidden;
  border: 1px solid #163769;
  border-radius: 18px;
  background: linear-gradient(120deg, #11274d 0%, #1b3e79 58%, #2a5aa6 100%);
  color: #fff;
}

.home-hero::before {
  position: absolute;
  z-index: -1;
  inset: 0;
  background:
    radial-gradient(circle at 82% 24%, #dbe8ffcc 0 1.5px, transparent 2.2px),
    radial-gradient(circle at 90% 66%, #dbe8ff8a 0 1.2px, transparent 2px),
    radial-gradient(circle at 67% 72%, #dbe8ff7a 0 1px, transparent 1.8px),
    radial-gradient(circle at 75% 15%, #9ec2ff29 0 120px, transparent 260px);
  content: '';
}

.hero-eyebrow {
  margin: 0 0 8px;
  color: #b7d2ff;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .12em;
}

.hero-copy h1 {
  margin: 0;
  font-size: clamp(1.75rem, 3.2vw, 2.55rem);
  font-weight: 760;
  line-height: 1.18;
  letter-spacing: -.02em;
}

.hero-subtitle {
  max-width: 54ch;
  margin: 10px 0 20px;
  color: #d6e4fa;
  font-size: 15px;
  line-height: 1.65;
}

.hero-search {
  display: flex;
  gap: 8px;
  max-width: 560px;
  padding: 5px;
  border: 1px solid #ffffff38;
  border-radius: 11px;
  background: #fff;
  box-shadow: 0 10px 28px #0a1b3838;
}

.hero-search input {
  flex: 1;
  min-width: 0;
  min-height: 40px;
  padding: 0 12px;
  border: 0;
  background: transparent;
  color: var(--ink);
  font-size: 15px;
}

.hero-search input:focus-visible { outline: none; }
.hero-search .button { flex: 0 0 auto; min-height: 40px; padding-inline: 18px; }

.hero-shortcuts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 14px;
}

.shortcut-link {
  display: inline-flex;
  align-items: center;
  min-height: 30px;
  padding: 3px 11px;
  border: 1px solid #ffffff30;
  border-radius: 999px;
  background: #ffffff14;
  color: #eaf2ff;
  font-size: 13px;
  font-weight: 560;
  text-decoration: none;
}

.shortcut-link:hover { background: #ffffff29; border-color: #ffffff66; }

.hero-stats {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin: 0;
}

.stat-tile {
  padding: 18px 16px;
  border: 1px solid #ffffff2b;
  border-radius: 13px;
  background: #ffffff14;
  backdrop-filter: blur(4px);
}

.stat-tile dt {
  color: #c6dafc;
  font-size: 13px;
  font-weight: 560;
}

.stat-tile dd {
  margin: 6px 0 0;
  color: #fff;
  font-family: var(--font-numeric);
  font-size: clamp(1.5rem, 2.6vw, 2.15rem);
  font-weight: 760;
  font-variant-numeric: tabular-nums;
  line-height: 1.15;
}

.section-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 16px;
  margin-bottom: 16px;
}

.section-header h2 {
  margin: 0;
  font-size: clamp(1.25rem, 1.9vw, 1.55rem);
  font-weight: 740;
  color: var(--ink);
}

.section-subtitle {
  margin: 3px 0 0;
  color: var(--muted);
  font-size: 14px;
}

.section-more {
  color: var(--blue);
  font-size: 14px;
  font-weight: 650;
  text-decoration: none;
}

.section-more:hover { text-decoration: underline; text-underline-offset: 3px; }

@media (max-width: 820px) {
  .home-hero { grid-template-columns: minmax(0, 1fr); }
}

@media (max-width: 480px) {
  .hero-search { flex-direction: column; }
  .hero-search .button { width: 100%; }
}
</style>
