<script setup lang="ts">
import { formatPrice } from '../format-price'
import { computed, reactive, shallowRef } from 'vue'
import { type DemoProduct } from './demo-products'

const {
  products,
  productId,
  loading,
  shopName = '青屿文具',
  shopHref = '#shop',
  shops = [],
  error = '',
} = defineProps<{
  products: DemoProduct[]
  productId: string | null
  loading: boolean
  shopName?: string
  shopHref?: string
  shops?: { name: string; href: string; current: boolean }[]
  error?: string
}>()

const publishedProducts = computed(() => products.filter((product) => product.published))
const activeProduct = computed(() => publishedProducts.value.find(({ id }) => id === productId))
const failedImages = reactive(new Set<string>())
const purchaseNoticeId = shallowRef<string | null>(null)

function detailLink(id: string) {
  return `${shopHref}/${encodeURIComponent(id)}`
}

function imageAvailable(url: string) {
  return Boolean(url) && !failedImages.has(url)
}
</script>

<template>
  <div class="storefront">
    <header class="store-header">
      <div class="store-container store-header-inner">
        <a class="store-identity" :href="shopHref">
          <span class="store-mark" aria-hidden="true">{{ shopName.charAt(0) }}</span>
          <span>{{ shopName }}</span>
        </a>
        <a class="merchant-link" href="#products">返回商家后台</a>
      </div>
      <nav v-if="shops.length > 1" class="store-container shop-switch" aria-label="切换店铺">
        <a v-for="shop in shops" :key="shop.href" :href="shop.href" :aria-current="shop.current ? 'page' : undefined">
          {{ shop.name }}
        </a>
      </nav>
    </header>

    <main class="store-container store-content">
      <p v-if="loading" class="state-message" role="status">正在加载商品…</p>
      <p v-else-if="error" class="state-message state-error" role="alert">{{ error }}</p>
      <template v-else-if="productId === null">
        <div class="catalog-heading">
          <h1>在售商品</h1>
          <p>{{ shopName }}</p>
        </div>
        <ul v-if="publishedProducts.length" class="catalog-grid">
          <li v-for="product in publishedProducts" :key="product.id">
            <a :href="detailLink(product.id)" class="catalog-card">
              <div class="catalog-image">
                <img
                  v-if="imageAvailable(product.imageUrl)"
                  :src="product.imageUrl"
                  alt=""
                  @error="failedImages.add(product.imageUrl)"
                />
                <span v-else class="image-placeholder" aria-hidden="true">暂无商品图片</span>
              </div>
              <div class="catalog-info">
                <h2>{{ product.name }}</h2>
                <p>{{ formatPrice(product.priceCents) }}</p>
                <span v-if="product.stock === 0" class="catalog-stock">暂时缺货</span>
              </div>
            </a>
          </li>
        </ul>
        <p v-else class="state-message">店铺暂时没有在售商品。</p>
      </template>

      <template v-else>
        <nav class="breadcrumb" aria-label="商品页位置">
          <a :href="shopHref">店铺首页</a>
          <span aria-hidden="true">/</span>
          <span aria-current="page">商品详情</span>
        </nav>

        <section v-if="activeProduct" class="product-detail" aria-labelledby="detail-title">
          <div class="hero-image">
            <img
              v-if="imageAvailable(activeProduct.imageUrl)"
              :src="activeProduct.imageUrl"
              :alt="activeProduct.name"
              @error="failedImages.add(activeProduct?.imageUrl ?? '')"
            />
            <span v-else class="image-placeholder">暂无商品图片</span>
          </div>

          <div class="product-information">
            <h1 id="detail-title">{{ activeProduct.name }}</h1>
            <p class="product-price">{{ formatPrice(activeProduct.priceCents) }}</p>
            <p class="product-stock">库存 {{ activeProduct.stock }} 件</p>
            <div class="product-intro">
              <h2>商品简介</h2>
              <p>{{ activeProduct.description.trim() || '暂无商品简介。' }}</p>
            </div>
            <div class="product-actions">
              <a class="store-button outline-button" :href="shopHref">返回店铺</a>
              <button
                type="button"
                class="store-button buy-button"
                :disabled="activeProduct.stock === 0"
                @click="purchaseNoticeId = activeProduct?.id ?? null"
              >
                {{ activeProduct.stock === 0 ? '暂时缺货' : '立即购买' }}
              </button>
            </div>
            <p
              v-if="purchaseNoticeId === activeProduct.id && activeProduct.stock > 0"
              class="purchase-notice"
              role="status"
            >
              订单确认将随订单模块接入。
            </p>
          </div>
        </section>

        <section v-else class="unavailable" aria-labelledby="unavailable-title" role="status">
          <h1 id="unavailable-title">商品暂不可用</h1>
          <a class="store-button buy-button" :href="shopHref">返回店铺</a>
        </section>
      </template>
    </main>
  </div>
</template>

<style scoped>
.storefront {
  min-height: 100vh;
  color: var(--demo-ink, #192b45);
  background: #f8f6f0;
}

.store-container {
  width: min(100% - 4rem, 1180px);
  margin-inline: auto;
}

.store-header {
  border-bottom: 1px solid #ebe4d9;
  background: #fcfaf6;
}

.store-header-inner {
  min-height: 4.625rem;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 1rem;
}

.shop-switch {
  display: flex;
  flex-wrap: wrap;
  gap: .25rem 1rem;
  padding-bottom: .75rem;
  font-size: .875rem;
}

.shop-switch a { color: #52637c; }
.shop-switch a:hover,
.shop-switch a[aria-current] { color: var(--demo-blue, #2857bb); text-decoration: underline; text-underline-offset: .2em; }

.store-identity {
  display: inline-flex;
  align-items: center;
  gap: .65rem;
  color: inherit;
  font-size: 1.125rem;
  font-weight: 700;
  text-decoration: none;
}

.store-mark {
  display: grid;
  width: 2.25rem;
  height: 2.25rem;
  place-items: center;
  border-radius: .45rem;
  color: #fff;
  background: #182f56;
}

.merchant-link,
.breadcrumb a {
  color: #435779;
  font-size: .875rem;
  text-decoration: none;
}

.merchant-link:hover,
.breadcrumb a:hover {
  text-decoration: underline;
  text-underline-offset: .22em;
}

.store-content { padding-block: 2rem 4rem; }

.breadcrumb {
  display: flex;
  align-items: center;
  gap: .55rem;
  margin-bottom: 1.25rem;
  color: #62718a;
  font-size: .875rem;
}

.catalog-heading { margin-bottom: 1.6rem; }

.catalog-heading h1,
.product-information h1,
.unavailable h1 {
  margin: 0;
  overflow-wrap: anywhere;
  font-size: clamp(1.85rem, 4vw, 2.7rem);
  line-height: 1.2;
  letter-spacing: -.045em;
}

.catalog-heading p {
  margin: .45rem 0 0;
  color: #62718a;
}

.catalog-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 15rem), 1fr));
  gap: 1.25rem;
  margin: 0;
  padding: 0;
  list-style: none;
}

.catalog-card {
  display: flex;
  height: 100%;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid #ebe4d9;
  border-radius: .65rem;
  color: inherit;
  background: #fffdf9;
  text-decoration: none;
}

.catalog-card:hover { border-color: #728ab5; }
.catalog-image { aspect-ratio: 16 / 10; }

.catalog-image,
.hero-image {
  overflow: hidden;
  background: #ede7dc;
}

.catalog-image img,
.hero-image img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.image-placeholder {
  display: grid;
  width: 100%;
  height: 100%;
  place-items: center;
  padding: 1rem;
  color: #655e55;
  font-size: .875rem;
  text-align: center;
}

.catalog-info { padding: 1rem; }
.catalog-info h2 { margin: 0; overflow-wrap: anywhere; font-size: 1rem; }

.catalog-info p {
  margin: .35rem 0 0;
  color: var(--demo-blue, #2857bb);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.catalog-stock {
  display: block;
  margin-top: .35rem;
  color: #5c6779;
  font-size: .875rem;
}

.product-detail {
  display: grid;
  grid-template-columns: minmax(0, 1.2fr) minmax(0, 1fr);
  align-items: start;
  gap: clamp(1.75rem, 5vw, 4.25rem);
  padding: clamp(1rem, 3vw, 2rem);
  border: 1px solid #ebe4d9;
  border-radius: .9rem;
  background: #fffdf9;
}

.hero-image {
  aspect-ratio: 4 / 3;
  border-radius: .65rem;
}

.product-information { padding-block: .75rem; }

.product-price {
  margin: 1rem 0 .35rem;
  color: var(--demo-blue, #2857bb);
  font-size: clamp(1.6rem, 3.75vw, 2.35rem);
  font-weight: 750;
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
}

.product-stock {
  margin: 0;
  color: #596982;
  font-size: .9375rem;
}

.product-intro {
  margin-top: 1.4rem;
  padding-top: 1.2rem;
  border-top: 1px solid #ebe4d9;
}

.product-intro h2 { margin: 0; font-size: 1rem; }

.product-intro p {
  margin: .5rem 0 0;
  overflow-wrap: anywhere;
  color: #52637c;
  font-size: 1rem;
  line-height: 1.75;
  white-space: pre-line;
}

.product-actions {
  display: flex;
  flex-wrap: wrap;
  gap: .65rem;
  margin-top: 1.5rem;
}

.store-button {
  display: inline-flex;
  min-height: 2.75rem;
  align-items: center;
  justify-content: center;
  padding: .625rem 1rem;
  border: 1px solid transparent;
  border-radius: .45rem;
  font: inherit;
  font-size: .9375rem;
  font-weight: 650;
  text-decoration: none;
}

.outline-button {
  border-color: #c6d0df;
  color: #314769;
  background: #fffdf9;
}

.outline-button:hover { background: #f0f3f9; }

.buy-button {
  min-width: 8.75rem;
  color: #fff;
  background: var(--demo-blue, #2857bb);
  cursor: pointer;
}

.buy-button:hover:not(:disabled) { background: #1e4599; }

.buy-button:disabled {
  border-color: #d6dbe4;
  color: #586274;
  background: #edf0f5;
  cursor: not-allowed;
}

.purchase-notice,
.state-message {
  color: #52637c;
  font-size: .875rem;
}

.purchase-notice { margin: .75rem 0 0; }
.state-error { color: var(--demo-danger, #a13839); }

.unavailable {
  display: grid;
  min-height: 15rem;
  place-content: center;
  justify-items: center;
  gap: 1.2rem;
  padding: 1rem;
  border: 1px solid #ebe4d9;
  border-radius: .9rem;
  background: #fffdf9;
  text-align: center;
}

@media (max-width: 740px) {
  .store-container { width: calc(100% - 2rem); }
  .store-header-inner { min-height: 4rem; }
  .store-content { padding-top: 1.25rem; }
  .product-detail { grid-template-columns: minmax(0, 1fr); gap: 1rem; }
  .product-information { padding-block: .25rem .5rem; }
  .product-actions .buy-button { flex: 1; }
}

@media (max-width: 370px) {
  .product-actions .store-button { width: 100%; }
}
</style>
