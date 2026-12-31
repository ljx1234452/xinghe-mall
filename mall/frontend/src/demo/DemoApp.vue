<script setup lang="ts">
import { computed, onMounted, onUnmounted, shallowRef } from 'vue'
import DemoMerchantLogin from './DemoMerchantLogin.vue'
import DemoProductForm from './DemoProductForm.vue'
import DemoProductList from './DemoProductList.vue'
import DemoShop from './DemoShop.vue'
import { isReadyMerchantSession, type MerchantSession } from '../product-api'
import {
  createProduct, loadProducts, setProductPublished, updateProduct,
  type DemoProduct, type DemoProductInput,
} from './demo-products'
import {
  createLiveProduct, getLiveSession, loadLiveProducts, loadLiveShopCatalog,
  loadLiveShopProduct, loadLiveShops, setLiveProductPublished,
  updateLiveProduct,
} from './live-products'
import { signIn, signOut } from '../merchant-session'

const { live = false } = defineProps<{ live?: boolean }>()

type Route =
  | { kind: 'list' | 'new' }
  | { kind: 'edit'; id: string }
  | { kind: 'shop'; shopId?: string }
  | { kind: 'detail'; shopId?: string; id: string }

function currentRoute(): Route {
  const parts = location.hash.replace(/^#\/?/, '').split('/')
  try {
    if (parts[0] === 'shop') {
      const shopId = live && parts[1] ? decodeURIComponent(parts[1]) : undefined
      const productId = parts[live ? 2 : 1]
      return productId
        ? { kind: 'detail', shopId, id: decodeURIComponent(productId) }
        : { kind: 'shop', shopId }
    }
    if (parts[0] === 'products' && parts[1] === 'new') return { kind: 'new' }
    if (parts[0] === 'products' && parts[1] && parts[2] === 'edit') {
      return { kind: 'edit', id: decodeURIComponent(parts[1]) }
    }
  } catch {
    // An invalid encoded URL falls back to the product list.
  }
  return { kind: 'list' }
}

const route = shallowRef(currentRoute())
const products = shallowRef<DemoProduct[]>([])
const busy = shallowRef(true)
const readError = shallowRef('')
const notice = shallowRef<{ text: string; productId: string } | null>(null)
const merchant = shallowRef<MerchantSession | null>(null)
const storefrontProducts = shallowRef<DemoProduct[]>([])
const storefrontName = shallowRef('')
const shops = shallowRef<{ id: string; name: string }[]>([])
const sessionError = shallowRef('')
const logoutError = shallowRef('')
const signingOut = shallowRef(false)
let ready = !live
let readVersion = 0
let currentHash = location.hash

const isShop = computed(() => route.value.kind === 'shop' || route.value.kind === 'detail')
const readyMerchant = computed(() => isReadyMerchantSession(merchant.value) ? merchant.value : null)
const merchantName = computed(() => merchant.value?.shopName || merchant.value?.username || '青屿文具')
const selectedShopId = computed(() => {
  const current = route.value
  const routeShopId = 'shopId' in current ? current.shopId : undefined
  return routeShopId ?? merchant.value?.tenantId ?? shops.value[0]?.id ?? 'a'
})
const selectedShopName = computed(() => {
  if (!live) return '青屿文具'
  return storefrontName.value
    || shops.value.find(shop => shop.id === selectedShopId.value)?.name
    || '消费者店铺'
})
const shopHref = computed(() => live ? liveShopHref(selectedShopId.value) : '#shop')
const shopLinks = computed(() => shops.value.map(shop => ({
  name: shop.name, href: liveShopHref(shop.id), current: shop.id === selectedShopId.value,
})))
const editing = computed(() => {
  const current = route.value
  return current.kind === 'edit' ? products.value.find(product => product.id === current.id) : undefined
})
const title = computed(() => {
  if (route.value.kind === 'new') return '新增商品'
  if (route.value.kind === 'edit') return '编辑商品'
  return '商品列表'
})

function liveShopHref(shopId: string) {
  return `#shop/${encodeURIComponent(shopId)}`
}

function handleRoute() {
  if (currentHash === location.hash) return
  currentHash = location.hash
  route.value = currentRoute()
  window.scrollTo(0, 0)
  if (live && ready) void refreshLiveRoute()
}

async function refreshProducts() {
  try {
    products.value = await loadProducts()
    readError.value = ''
  } catch (error) {
    readError.value = error instanceof Error ? error.message : '商品加载失败。'
  } finally {
    busy.value = false
  }
}

async function refreshLiveRoute() {
  const version = ++readVersion
  const current = route.value
  const shopId = selectedShopId.value
  readError.value = ''
  busy.value = true
  try {
    if (current.kind === 'detail') {
      const product = await loadLiveShopProduct(shopId, current.id)
      if (version !== readVersion) return
      storefrontName.value = ''
      storefrontProducts.value = product ? [product] : []
    } else if (current.kind === 'shop') {
      const catalog = await loadLiveShopCatalog(shopId)
      if (version !== readVersion) return
      storefrontName.value = catalog.shopName
      storefrontProducts.value = catalog.products
    } else if (merchant.value?.shopReady) {
      const list = await loadLiveProducts()
      if (version === readVersion) products.value = list
    } else if (merchant.value) {
      products.value = []
      readError.value = '当前店铺尚未通过审核，请前往商家工作台（/live.html）完成入驻申请与审核。'
    }
  } catch (error) {
    if (version === readVersion) readError.value = error instanceof Error ? error.message : '商品加载失败。'
  } finally {
    if (version === readVersion) busy.value = false
  }
}

async function initializeLive() {
  busy.value = true
  sessionError.value = ''
  const [account, catalogShops] = await Promise.allSettled([getLiveSession(), loadLiveShops()])
  if (account.status === 'fulfilled') {
    merchant.value = account.value
  } else {
    sessionError.value = account.reason instanceof Error ? account.reason.message : '无法读取商家登录状态。'
  }
  if (catalogShops.status === 'fulfilled') shops.value = catalogShops.value
  ready = true
  await refreshLiveRoute()
}

async function loginMerchant(username: string, password: string) {
  const account = await signIn(username, password)
  busy.value = true
  merchant.value = account
  sessionError.value = ''
  await refreshLiveRoute()
}

async function logoutMerchant() {
  const account = merchant.value
  if (!account || signingOut.value) return
  signingOut.value = true
  logoutError.value = ''
  try {
    await signOut(account)
    ++readVersion
    merchant.value = null
    products.value = []
    notice.value = null
    goTo('#products')
    busy.value = false
  } catch (error) {
    logoutError.value = error instanceof Error ? error.message : '退出失败，请重试。'
  } finally {
    signingOut.value = false
  }
}

onMounted(() => {
  window.addEventListener('hashchange', handleRoute)
  if (live) {
    void initializeLive()
  } else {
    window.addEventListener('storage', refreshProducts)
    void refreshProducts()
  }
})

onUnmounted(() => {
  window.removeEventListener('hashchange', handleRoute)
  window.removeEventListener('storage', refreshProducts)
  ++readVersion
})

function goTo(routeHash: string) {
  location.hash = routeHash
  handleRoute()
}

function rememberProduct(product: DemoProduct) {
  const otherProducts = products.value.filter(item => item.id !== product.id)
  products.value = [product, ...otherProducts]
}

async function submitProduct(input: DemoProductInput, publish: boolean) {
  const old = editing.value
  const account = readyMerchant.value
  let saved: DemoProduct
  if (live) {
    if (!account) throw new Error('请先登录已通过审核的商家账号。')
    saved = old ? await updateLiveProduct(account, old.id, input) : await createLiveProduct(account, input)
    if (readyMerchant.value !== account) return
  } else {
    saved = old ? await updateProduct(old.id, input) : await createProduct(input)
  }
  rememberProduct(saved)
  const status = publish ? '已上架' : old ? '已保存修改' : '已保存草稿'
  notice.value = { text: `「${saved.name}」${status}`, productId: saved.id }
  goTo('#products')
}

async function toggleProduct(product: DemoProduct) {
  const published = !product.published
  const account = readyMerchant.value
  let saved: DemoProduct
  if (live) {
    if (!account) throw new Error('请先登录已通过审核的商家账号。')
    await setLiveProductPublished(account, product.id, published)
    if (readyMerchant.value !== account) return
    saved = { ...product, published }
  } else {
    saved = await setProductPublished(product.id, published)
  }
  rememberProduct(saved)
  notice.value = {
    text: `「${saved.name}」${saved.published ? '已上架' : '已下架'}`,
    productId: saved.id,
  }
}
</script>

<template>
  <DemoShop
    v-if="isShop"
    :products="live ? storefrontProducts : products"
    :product-id="route.kind === 'detail' ? route.id : null"
    :loading="busy"
    :error="readError"
    :shop-name="selectedShopName"
    :shop-href="shopHref"
    :shops="shopLinks"
  />

  <main v-else-if="live && sessionError" class="demo-session-error">
    <p class="demo-feedback demo-error" role="alert">{{ sessionError }}</p>
    <button type="button" class="demo-button demo-button-light" @click="initializeLive">重新加载</button>
  </main>

  <DemoMerchantLogin v-else-if="live && !merchant && !busy" :sign-in="loginMerchant" :shop-href="shopHref" />

  <div v-else class="demo-layout" :class="{ 'demo-layout-list': route.kind === 'list' }">
    <aside class="demo-side" aria-label="商家后台">
      <a class="demo-brand" href="#products">
        <span class="demo-mark" aria-hidden="true">✦</span>
        <span>星河商城<span class="demo-brand-detail">服务平台</span></span>
      </a>
      <nav class="demo-nav" aria-label="后台导航">
        <a class="demo-nav-link" href="#products" aria-current="page">
          <span class="demo-nav-grid" aria-hidden="true"></span>
          商品管理
        </a>
        <a class="demo-nav-link demo-nav-preview" :href="shopHref">
          <span class="demo-nav-shop" aria-hidden="true"></span>
          消费者店铺
        </a>
      </nav>
      <div class="demo-merchant-identity">
        <span class="demo-shop-avatar" aria-hidden="true">{{ merchantName[0] }}</span>
        <div><strong>{{ merchantName }}</strong><small v-if="!live && route.kind !== 'list'">演示店铺</small></div>
        <button v-if="live && merchant" class="demo-sign-out" type="button" :disabled="signingOut" @click="logoutMerchant">退出</button>
      </div>
    </aside>

    <div class="demo-main">
      <header v-if="route.kind !== 'list'" class="demo-top">
        <nav class="demo-breadcrumb" aria-label="当前位置">
          <a href="#products">商品管理</a>
          <span aria-hidden="true">/</span>
          <span aria-current="page">{{ title }}</span>
        </nav>
        <a class="demo-button demo-button-light demo-top-preview" :href="shopHref">预览 C 端店铺</a>
      </header>

      <main class="demo-workspace">
        <p v-if="logoutError" class="demo-feedback demo-error" role="alert">{{ logoutError }}</p>
        <p v-if="busy" class="demo-feedback" role="status">正在加载商品…</p>
        <div v-else-if="readError" class="demo-feedback demo-error" role="alert">
          <span>{{ readError }}</span>
          <button type="button" class="demo-button demo-button-light" @click="live ? initializeLive() : refreshProducts()">重新加载</button>
        </div>
        <DemoProductList
          v-else-if="route.kind === 'list'"
          :products="products"
          :notice="notice"
          :toggle-product="toggleProduct"
          :shop-href="shopHref"
        />
        <DemoProductForm
          v-else-if="route.kind === 'new' || editing"
          :key="editing?.id ?? 'new'"
          :product="editing"
          :submit-product="submitProduct"
        />
        <section v-else class="demo-card demo-missing">
          <h1>商品不存在</h1>
          <a class="demo-button demo-button-light" href="#products">返回商品列表</a>
        </section>
      </main>
    </div>
  </div>
</template>

<style scoped>
.demo-session-error { max-width: 36rem; margin: 4rem auto; padding: 1rem; }
.demo-sign-out {
  margin-left: auto; padding: 4px 5px; border: 0; border-radius: 3px;
  background: transparent; color: #dce7fa; font-size: 12px; white-space: nowrap;
}
.demo-sign-out:hover:not(:disabled) { background: #2a4b82; color: white; }
@media (max-width: 700px) {
  .demo-merchant-identity:has(.demo-sign-out) {
    display: flex; margin-top: .15rem; justify-content: end; padding: 4px 0;
  }
  .demo-merchant-identity:has(.demo-sign-out) .demo-shop-avatar { display: none; }
  .demo-sign-out { margin-left: 0; }
}
</style>
