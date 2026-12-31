<script setup lang="ts">
/**
 * 独立 C 端星河商城 SPA 根容器（index.html）：
 * - 正常 C 端模式：承载商城首页（`#home`）、全部店铺（`#shops`）、全站商品搜索（`#search`）、
 *   单店橱窗（`#shop/:shopId`）与商品详情（`#shop/:shopId/:productId`）；
 * - 商家新窗口预览模式（`?preview=merchant`）：
 *   1. 进入时、标签页切回（`visibilitychange`）与预览内路由切换时强制复核 `GET /api/merchant/session`；
 *   2. 拦截未登录/会话失效/店铺停用（401）、未完成首登改密（`mustChangePassword`）与跨租户访问（`tenantId !== targetShopId`）；
 *   3. 顶部常驻高对比度 `PreviewBanner`，隐藏顾客个人导航与未读轮询，禁用购买/加购/联系商家写操作，支持未上架草稿预览。
 */
import { computed, nextTick, onMounted, onUnmounted, shallowRef, watch } from 'vue'
import CustomerHeader from '../order-design/CustomerHeader.vue'
import { shopAssistantHref } from '../order-design/support'
import ProductPreview from '../design-p0/ProductPreview.vue'
import PublicShop from '../design-p0/PublicShop.vue'
import * as liveApi from '../design-p0/live-api'
import type { Product } from '../design-p0/model'
import { shopHref, type ShopFilters } from '../design-p0/routes'
import GlobalSearch from './GlobalSearch.vue'
import MallHome from './MallHome.vue'
import PreviewBanner from './PreviewBanner.vue'
import ShopDirectory from './ShopDirectory.vue'
import * as mallApi from './mall-api'
import {
  isMerchantPreviewSearch,
  mallHomeHref,
  mallSearchHref,
  mallShopHref,
  mallShopsHref,
  readMallRoute,
  type ProductSearchQuery,
  type ShopDirectoryQuery,
} from './mall-routes'

type PreviewBlockReason = '' | 'unauthenticated' | 'password' | 'unapproved' | 'tenant' | 'session-error'

const previewMode = isMerchantPreviewSearch(window.location.search)
const hash = shallowRef(window.location.hash || '#home')
const route = computed(() => readMallRoute(hash.value))
const mainRegion = shallowRef<HTMLElement>()

const loading = shallowRef(true)
const readError = shallowRef('')
const homeData = shallowRef<mallApi.MallHomeData>()
const shopPage = shallowRef<mallApi.PublicShopPage>()
const searchPage = shallowRef<mallApi.PublicProductSearchPage>()
const publicDirectory = shallowRef<liveApi.PublicShopSummary[]>([])
const publicProducts = shallowRef<Product[]>([])
const activeProduct = shallowRef<Product>()
const missingShop = shallowRef(false)
const missingProduct = shallowRef(false)

const merchantSession = shallowRef<liveApi.MerchantSession | null>(null)
const previewBlock = shallowRef<PreviewBlockReason>('')

const catalogPositions = new Map<string, { href: string; top: number }>()
let scrollOnReturn: { href: string; top: number } | undefined
let readSequence = 0

const currentShopId = computed(() => route.value.kind === 'shop' ? route.value.shop : undefined)
const currentPublicShop = computed(() => {
  if (!currentShopId.value) return undefined
  if (previewMode && merchantSession.value?.shopReady && merchantSession.value.tenantId === currentShopId.value && merchantSession.value.shopName) {
    return { id: merchantSession.value.tenantId, name: merchantSession.value.shopName }
  }
  return publicDirectory.value.find(store => store.id === currentShopId.value)
})

const customerPages = computed(() => previewMode
  ? undefined
  : '/orders.html' + (currentShopId.value ? '?shop=' + encodeURIComponent(currentShopId.value) : ''))

const headerCurrent = computed(() => {
  if (previewMode) return 'store' as const
  if (route.value.kind === 'home') return 'home' as const
  if (route.value.kind === 'shops') return 'shops' as const
  if (route.value.kind === 'search') return 'search' as const
  return 'store' as const
})

const headerSearchKeyword = computed(() => route.value.kind === 'search' ? route.value.query.q : '')

const returnToShopHref = computed(() => {
  const current = route.value
  if (current.kind !== 'shop' || !current.shop) return mallHomeHref()
  if (!current.id) return mallShopHref(current.shop, undefined, { preview: previewMode })
  const remembered = catalogPositions.get(current.shop)?.href
  if (remembered) return previewMode ? `?preview=merchant${remembered}` : remembered
  return mallShopHref(current.shop, undefined, { preview: previewMode })
})

const headerStoreHref = computed(() => {
  if (previewMode) {
    const shopId = currentShopId.value || merchantSession.value?.tenantId
    return shopId ? mallShopHref(shopId, undefined, { preview: true }) : '/index.html#home'
  }
  return mallHomeHref()
})

const previewEditHref = computed(() => {
  if (!previewMode || route.value.kind !== 'shop' || !route.value.id) return undefined
  return `/live.html#products/${encodeURIComponent(route.value.id)}/edit`
})

const previewLiveCustomerHref = computed(() => {
  if (!previewMode || route.value.kind !== 'shop' || !route.value.shop) return undefined
  if (route.value.id) {
    if (!activeProduct.value?.published) return undefined
    return `/index.html${shopHref(route.value.shop, route.value.id)}`
  }
  return `/index.html${shopHref(route.value.shop)}`
})

function shopDetailLink(productId: string) {
  if (route.value.kind !== 'shop') return mallHomeHref()
  return mallShopHref(route.value.shop, productId, { preview: previewMode })
}

function publicShareHref(shop: string, id: string) {
  if (previewMode && !activeProduct.value?.published) return undefined
  const link = new URL('/index.html', window.location.origin)
  link.hash = shopHref(shop, id)
  return link.href
}

function commitHash(targetHash: string, replace = false) {
  const fullTarget = (previewMode ? '?preview=merchant' : '') + targetHash
  if (replace) window.history.replaceState(null, '', fullTarget)
  else window.history.pushState(null, '', fullTarget)
  hash.value = targetHash
}

function prepareNavigation(targetHash: string) {
  const current = route.value
  const next = readMallRoute(targetHash)
  if (current.kind === 'shop' && !current.id && current.shop) {
    catalogPositions.set(current.shop, { href: hash.value, top: window.scrollY })
  }
  const saved = next.kind === 'shop' && !next.id ? catalogPositions.get(next.shop) : undefined
  scrollOnReturn = saved?.href === targetHash ? saved : undefined
}

function navigate(targetHash: string, options: { replace?: boolean; focus?: boolean } = {}) {
  if (targetHash === hash.value) return
  prepareNavigation(targetHash)
  commitHash(targetHash, options.replace)
  if (options.focus) focusMain()
}

function focusMain() {
  void nextTick(() => {
    if (!scrollOnReturn) window.scrollTo(0, 0)
    mainRegion.value?.focus({ preventScroll: true })
  })
}

function onLinkClick(event: MouseEvent) {
  const target = event.target
  if (!(target instanceof Element)) return
  if (event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return
  const link = target.closest<HTMLAnchorElement>('a[href]')
  if (!link || link.target || link.hasAttribute('download')) return
  const href = link.getAttribute('href') ?? ''
  if (href.startsWith('#')) {
    event.preventDefault()
    navigate(href, { focus: true })
    return
  }
  if (previewMode && href.startsWith('?preview=merchant#')) {
    event.preventDefault()
    navigate(href.slice('?preview=merchant'.length), { focus: true })
  }
}

function onHashChange() {
  const requested = window.location.hash || '#home'
  if (requested === hash.value) return
  prepareNavigation(requested)
  hash.value = requested
  focusMain()
}

function submitGlobalSearch(keyword: string) {
  const current = route.value
  if (current.kind === 'search') {
    navigate(mallSearchHref({ ...current.query, q: keyword, page: 1 }), { focus: true })
  } else {
    navigate(mallSearchHref({ q: keyword }), { focus: true })
  }
}

function changeShopDirectory(patch: Partial<ShopDirectoryQuery>) {
  if (route.value.kind !== 'shops') return
  navigate(mallShopsHref({ ...route.value.query, ...patch }), { focus: true })
}

function resetShopDirectory() {
  navigate(mallShopsHref(), { focus: true })
}

function changeSearch(patch: Partial<ProductSearchQuery>) {
  if (route.value.kind !== 'search') return
  navigate(mallSearchHref({ ...route.value.query, ...patch }), { focus: true })
}

function resetSearch() {
  navigate(mallSearchHref(), { focus: true })
}

function changeShopFilters(patch: Partial<ShopFilters>) {
  const current = route.value
  if (current.kind !== 'shop' || current.id) return
  const nextHash = shopHref(current.shop, undefined, { ...current.filters, ...patch })
  if (nextHash !== hash.value) commitHash(nextHash, true)
}

function clearPreviewData() {
  activeProduct.value = undefined
  publicProducts.value = []
}

async function verifyMerchantPreview(sequence: number, targetShopId?: string): Promise<liveApi.ReadyMerchantSession | null> {
  try {
    const session = await liveApi.getMerchantSession()
    if (sequence !== readSequence) return null
    if (!session) {
      merchantSession.value = null
      previewBlock.value = 'unauthenticated'
      clearPreviewData()
      return null
    }
    merchantSession.value = session
    if (session.mustChangePassword) {
      previewBlock.value = 'password'
      clearPreviewData()
      return null
    }
    if (!liveApi.isReadyMerchantSession(session)) {
      previewBlock.value = 'unapproved'
      clearPreviewData()
      return null
    }
    if (!targetShopId) {
      previewBlock.value = ''
      commitHash(shopHref(session.tenantId), true)
      return null
    }
    if (session.tenantId !== targetShopId) {
      previewBlock.value = 'tenant'
      clearPreviewData()
      return null
    }
    previewBlock.value = ''
    return session
  } catch {
    if (sequence !== readSequence) return null
    previewBlock.value = 'session-error'
    clearPreviewData()
    return null
  }
}

function errorMessage(error: unknown, fallback: string) {
  if (error instanceof mallApi.MallRequestError || error instanceof liveApi.LiveRequestError) {
    return error.message
  }
  return fallback
}

async function ensurePublicShops(sequence: number) {
  const directory = await liveApi.loadPublicShops()
  if (sequence === readSequence) publicDirectory.value = directory
  return directory
}

async function loadCurrent() {
  const sequence = ++readSequence
  const current = route.value
  readError.value = ''
  missingShop.value = false
  missingProduct.value = false
  loading.value = true

  try {
    if (previewMode) {
      const targetShop = current.kind === 'shop' && current.shop ? current.shop : undefined
      const session = await verifyMerchantPreview(sequence, targetShop)
      if (sequence !== readSequence || !session) return
      if (current.kind !== 'shop' || !current.shop) return

      if (current.id) {
        activeProduct.value = undefined
        const product = await liveApi.loadMerchantProduct(session.tenantId, current.id)
        if (sequence !== readSequence) return
        activeProduct.value = product
        missingProduct.value = !product
      } else {
        publicProducts.value = []
        const catalog = await liveApi.loadPublicCatalog(session.tenantId)
        if (sequence !== readSequence) return
        if (catalog) {
          publicProducts.value = catalog
        } else {
          // 若店铺刚被停用，复核商家会话以给出准确停用/失效提示
          const rechecked = await verifyMerchantPreview(sequence, session.tenantId)
          if (sequence === readSequence && rechecked) missingShop.value = true
        }
      }
      return
    }

    switch (current.kind) {
      case 'home': {
        const data = await mallApi.loadMallHome(6, 12)
        if (sequence !== readSequence) return
        homeData.value = data
        break
      }
      case 'shops': {
        const page = await mallApi.loadMallShops(current.query)
        if (sequence !== readSequence) return
        shopPage.value = page
        if (page.page !== current.query.page) {
          commitHash(mallShopsHref({ ...current.query, page: page.page }), true)
        }
        break
      }
      case 'search': {
        const [page] = await Promise.all([
          mallApi.searchMallProducts(current.query),
          publicDirectory.value.length ? Promise.resolve(publicDirectory.value) : ensurePublicShops(sequence).catch(() => []),
        ])
        if (sequence !== readSequence) return
        searchPage.value = page
        if (page.page !== current.query.page) {
          commitHash(mallSearchHref({ ...current.query, page: page.page }), true)
        }
        break
      }
      case 'shop': {
        activeProduct.value = undefined
        publicProducts.value = []
        const directory = await ensurePublicShops(sequence)
        if (sequence !== readSequence) return
        if (!current.shop || !directory.some(store => store.id === current.shop)) {
          missingShop.value = true
          break
        }
        if (current.id) {
          const product = await liveApi.loadPublicProduct(current.shop, current.id)
          if (sequence !== readSequence) return
          activeProduct.value = product
          missingProduct.value = !product
        } else {
          const catalog = await liveApi.loadPublicCatalog(current.shop)
          if (sequence !== readSequence) return
          if (catalog) publicProducts.value = catalog
          else missingShop.value = true
        }
        break
      }
    }
  } catch (error) {
    if (sequence !== readSequence) return
    if (previewMode && error instanceof liveApi.LiveRequestError && (error.status === 401 || error.status === 403)) {
      await verifyMerchantPreview(sequence, current.kind === 'shop' ? current.shop : undefined)
      return
    }
    readError.value = errorMessage(error, '加载失败，请重试。')
  } finally {
    if (sequence === readSequence) {
      loading.value = false
      const position = scrollOnReturn
      scrollOnReturn = undefined
      if (position && !readError.value) {
        void nextTick(() => {
          if (hash.value === position.href && readSequence === sequence) {
            window.scrollTo(0, position.top)
          }
        })
      }
    }
  }
}

watch(hash, (_next, previous) => {
  const past = previous ? readMallRoute(previous) : undefined
  const current = route.value
  // 单店页仅变更店内筛选条件（shop 与 id 未变）时，前端内存过滤即可，无需重复拉取
  if (current.kind === 'shop' && past?.kind === 'shop' && current.shop === past.shop && current.id === past.id) {
    return
  }
  void loadCurrent()
}, { immediate: true })

function onVisibilityChange() {
  if (document.visibilityState !== 'visible') return
  if (previewMode || route.value.kind === 'shop') {
    void loadCurrent()
  }
}

onMounted(() => {
  if (!window.location.hash && !previewMode) {
    window.history.replaceState(null, '', '#home')
  }
  window.addEventListener('hashchange', onHashChange)
  document.addEventListener('visibilitychange', onVisibilityChange)
})

onUnmounted(() => {
  readSequence++
  window.removeEventListener('hashchange', onHashChange)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})
</script>

<template>
  <div class="mall-app" @click="onLinkClick">
    <PreviewBanner
      v-if="previewMode && merchantSession && merchantSession.shopReady && merchantSession.shopName && !previewBlock && route.kind === 'shop' && route.shop"
      :shop-name="merchantSession.shopName"
      :kind="route.id ? 'product' : 'shop'"
      :published="route.id ? activeProduct?.published : undefined"
      workbench-href="/live.html"
      :edit-href="previewEditHref"
      :live-customer-href="previewLiveCustomerHref"
    />

    <CustomerHeader
      :store-href="headerStoreHref"
      :home-href="previewMode ? undefined : mallHomeHref()"
      :shops-href="previewMode ? undefined : mallShopsHref()"
      :customer-pages="customerPages"
      :current="headerCurrent"
      :preview-mode="previewMode"
      :search-keyword="headerSearchKeyword"
      @search="submitGlobalSearch"
    >
      <a v-if="previewMode" href="/index.html#home">退出预览前往商城</a>
    </CustomerHeader>

    <main ref="mainRegion" class="workspace customer-page" tabindex="-1">
      <section v-if="previewMode && previewBlock" class="mall-state" role="alert">
        <template v-if="previewBlock === 'unauthenticated'">
          <h1>无法进入商家预览</h1>
          <p>登录已失效或店铺已停用，请返回商家工作台（/live.html）核实后重新打开预览。</p>
          <div class="mall-state-actions">
            <a class="button primary" href="/live.html">前往商家工作台</a>
            <a class="button secondary" href="/index.html#home">前往星河商城首页</a>
          </div>
        </template>
        <template v-else-if="previewBlock === 'password'">
          <h1>需先完成密码修改</h1>
          <p>首次登录或重置密码后需先完成改密，请前往商家工作台修改密码后再打开预览。</p>
          <div class="mall-state-actions">
            <a class="button primary" href="/live.html">前往修改密码</a>
          </div>
        </template>
        <template v-else-if="previewBlock === 'unapproved'">
          <h1>店铺尚未通过审核</h1>
          <p>当前商家账号尚未开通店铺或店铺尚未通过平台审核，暂无法预览 C 端店铺页面。请返回商家工作台查看入驻进度。</p>
          <div class="mall-state-actions">
            <a class="button primary" href="/live.html">返回商家工作台</a>
            <a class="button secondary" href="/index.html#home">前往星河商城首页</a>
          </div>
        </template>
        <template v-else-if="previewBlock === 'tenant'">
          <h1>当前登录商家与预览店铺不一致</h1>
          <p>您当前登录的是「{{ merchantSession?.shopName || merchantSession?.username }}」，无法跨店预览其他店铺页面。</p>
          <div class="mall-state-actions">
            <a v-if="merchantSession?.tenantId" class="button primary" :href="mallShopHref(merchantSession.tenantId, undefined, { preview: true })">
              预览我的店铺
            </a>
            <a class="button secondary" href="/live.html">返回商家工作台</a>
          </div>
        </template>
        <template v-else>
          <h1>暂时无法校验商家会话</h1>
          <p>请检查网络连接后重试校验。</p>
          <div class="mall-state-actions">
            <button type="button" class="button primary" @click="loadCurrent">重试</button>
            <a class="button secondary" href="/live.html">返回商家工作台</a>
          </div>
        </template>
      </section>

      <MallHome
        v-else-if="!previewMode && route.kind === 'home'"
        :data="homeData"
        :loading="loading"
        :error="readError"
        @search="submitGlobalSearch"
        @retry="loadCurrent"
      />

      <ShopDirectory
        v-else-if="!previewMode && route.kind === 'shops'"
        :query="route.query"
        :result="shopPage"
        :loading="loading"
        :error="readError"
        @change="changeShopDirectory"
        @reset="resetShopDirectory"
        @retry="loadCurrent"
      />

      <GlobalSearch
        v-else-if="!previewMode && route.kind === 'search'"
        :query="route.query"
        :result="searchPage"
        :shops="publicDirectory"
        :loading="loading"
        :error="readError"
        @change="changeSearch"
        @reset="resetSearch"
        @retry="loadCurrent"
      />

      <template v-else-if="route.kind === 'shop'">
        <PublicShop
          v-if="currentPublicShop && !route.id && !missingShop"
          :shop-name="currentPublicShop.name"
          :contact-href="previewMode ? undefined : shopAssistantHref(route.shop)"
          :preview-mode="previewMode"
          :home-href="previewMode ? undefined : mallHomeHref()"
          :shops-href="previewMode ? undefined : mallShopsHref()"
          :products="publicProducts"
          :keyword="route.filters.keyword"
          :in-stock="route.filters.inStock"
          :loading="loading"
          :error="readError"
          :detail-href="shopDetailLink"
          @search="keyword => changeShopFilters({ keyword })"
          @stock="inStock => changeShopFilters({ inStock })"
          @retry="loadCurrent"
        />

        <ProductPreview
          v-else-if="currentPublicShop && activeProduct && route.id && !loading && !readError"
          :product="activeProduct"
          :shop-name="currentPublicShop.name"
          :merchant="false"
          :preview-mode="previewMode"
          :home-href="previewMode ? undefined : mallHomeHref()"
          :shops-href="previewMode ? undefined : mallShopsHref()"
          :list-href="returnToShopHref"
          :share-href="publicShareHref(route.shop, route.id)"
          :purchase-shop="previewMode ? undefined : route.shop"
        />

        <section v-else class="mall-state" :role="loading ? 'status' : 'alert'">
          <p v-if="loading">正在加载{{ route.id ? '商品' : '店铺' }}…</p>
          <template v-else-if="missingShop">
            <h1>店铺暂不可用</h1>
            <p>该店铺可能已停业或不存在，可返回商城首页逛逛其他营业店铺。</p>
            <div class="mall-state-actions">
              <a class="button primary" :href="previewMode ? '/live.html' : mallHomeHref()">
                {{ previewMode ? '返回商家工作台' : '返回商城首页' }}
              </a>
              <a v-if="!previewMode" class="button secondary" :href="mallShopsHref()">浏览全部店铺</a>
            </div>
          </template>
          <template v-else-if="readError">
            <h1>{{ route.id ? '商品加载失败' : '店铺加载失败' }}</h1>
            <p>{{ readError }}</p>
            <div class="mall-state-actions">
              <button type="button" class="button primary" @click="loadCurrent">重试</button>
              <a v-if="route.id && currentPublicShop" class="button secondary" :href="returnToShopHref">返回店铺</a>
            </div>
          </template>
          <template v-else>
            <h1>商品暂不可用</h1>
            <p>{{ previewMode ? '找不到该商品，请返回商家工作台核对。' : '该商品可能已下架或不存在，可返回店铺查看其他在售商品。' }}</p>
            <div class="mall-state-actions">
              <a class="button primary" :href="returnToShopHref">返回店铺</a>
              <a v-if="!previewMode" class="button secondary" :href="mallHomeHref()">返回商城首页</a>
            </div>
          </template>
        </section>
      </template>

      <section v-else class="mall-state" role="status">
        <p>正在加载预览…</p>
      </section>
    </main>
  </div>
</template>
