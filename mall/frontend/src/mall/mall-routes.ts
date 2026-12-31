/**
 * 独立 C 端商城 SPA 路由编解码器：
 * 支持商城首页（`#home`）、全部店铺（`#shops`）、全站商品搜索（`#search`）、
 * 单店橱窗（`#shop/:shopId`）与商品详情（`#shop/:shopId/:productId`），
 * 以及 `?preview=merchant` 显式商家新窗口预览标识透传。
 */
import { readShopFilters, shopHref, type ShopFilters } from '../design-p0/routes'

export type ShopSort = 'default' | 'newest' | 'nameAsc'
export type SearchSort = 'updatedDesc' | 'priceAsc' | 'priceDesc'

export interface ShopDirectoryQuery {
  q: string
  hasProducts: boolean
  sort: ShopSort
  page: number
  pageSize: 12 | 20 | 24 | 50
}

export interface ProductSearchQuery {
  q: string
  shopId: string
  inStock: boolean
  minPriceCents?: number
  maxPriceCents?: number
  sort: SearchSort
  page: number
  pageSize: 12 | 20 | 24 | 40
}

export type MallRoute =
  | { kind: 'home' }
  | { kind: 'shops'; query: ShopDirectoryQuery }
  | { kind: 'search'; query: ProductSearchQuery }
  | { kind: 'shop'; shop: string; id?: string; filters: ShopFilters }

const SHOP_ID = /^[a-z0-9-]{1,32}$/

function decodeSegment(value = '') {
  try { return decodeURIComponent(value) } catch { return '' }
}

function parsePage(value: string | null) {
  const n = Number(value)
  return Number.isSafeInteger(n) && n >= 1 && n <= 100 ? n : 1
}

function parsePriceBound(value: string | null) {
  return value && /^\d{1,9}$/.test(value) ? Number(value) : undefined
}

export function isMerchantPreviewSearch(search: string) {
  return new URLSearchParams(search).get('preview') === 'merchant'
}

export function readMallRoute(hash: string): MallRoute {
  const cleaned = hash.replace(/^#/, '')
  const [path, search] = cleaned.split('?', 2)
  const params = new URLSearchParams(search)
  const [section, first, second, ...rest] = path.split('/')

  if (section === 'shops' && !first) {
    const sortParam = params.get('sort')
    const sort: ShopSort = sortParam === 'newest' || sortParam === 'nameAsc' ? sortParam : 'default'
    const sizeNum = Number(params.get('pageSize'))
    const pageSize = sizeNum === 20 || sizeNum === 24 || sizeNum === 50 ? sizeNum : 12
    return {
      kind: 'shops',
      query: {
        q: (params.get('q') ?? '').trim(),
        hasProducts: params.get('hasProducts') === '1' || params.get('hasProducts') === 'true',
        sort,
        page: parsePage(params.get('page')),
        pageSize,
      },
    }
  }

  if (section === 'search' && !first) {
    const sortParam = params.get('sort')
    const sort: SearchSort = sortParam === 'priceAsc' || sortParam === 'priceDesc' ? sortParam : 'updatedDesc'
    const sizeNum = Number(params.get('pageSize'))
    const pageSize = sizeNum === 12 || sizeNum === 24 || sizeNum === 40 ? sizeNum : 20
    const rawShop = (params.get('shopId') ?? '').trim()
    const min = parsePriceBound(params.get('minPriceCents'))
    const max = parsePriceBound(params.get('maxPriceCents'))
    const validPrice = min === undefined || max === undefined || min <= max
    return {
      kind: 'search',
      query: {
        q: (params.get('q') ?? '').trim(),
        shopId: SHOP_ID.test(rawShop) ? rawShop : '',
        inStock: params.get('inStock') === '1' || params.get('inStock') === 'true',
        minPriceCents: validPrice ? min : undefined,
        maxPriceCents: validPrice ? max : undefined,
        sort,
        page: parsePage(params.get('page')),
        pageSize,
      },
    }
  }

  if (section === 'shop') {
    const shop = rest.length ? '' : decodeSegment(first)
    const id = decodeSegment(second) || undefined
    return { kind: 'shop', shop, id, filters: readShopFilters(hash) }
  }

  return { kind: 'home' }
}

export function mallHomeHref() {
  return '#home'
}

export function mallShopsHref(query: Partial<ShopDirectoryQuery> = {}) {
  const params = new URLSearchParams()
  if (query.q) params.set('q', query.q)
  if (query.hasProducts) params.set('hasProducts', '1')
  if (query.sort && query.sort !== 'default') params.set('sort', query.sort)
  if (query.page && query.page > 1) params.set('page', String(query.page))
  if (query.pageSize && query.pageSize !== 12) params.set('pageSize', String(query.pageSize))
  return params.size ? `#shops?${params}` : '#shops'
}

export function mallSearchHref(query: Partial<ProductSearchQuery> = {}) {
  const params = new URLSearchParams()
  if (query.q) params.set('q', query.q)
  if (query.shopId) params.set('shopId', query.shopId)
  if (query.inStock) params.set('inStock', '1')
  if (query.minPriceCents !== undefined) params.set('minPriceCents', String(query.minPriceCents))
  if (query.maxPriceCents !== undefined) params.set('maxPriceCents', String(query.maxPriceCents))
  if (query.sort && query.sort !== 'updatedDesc') params.set('sort', query.sort)
  if (query.page && query.page > 1) params.set('page', String(query.page))
  if (query.pageSize && query.pageSize !== 20) params.set('pageSize', String(query.pageSize))
  return params.size ? `#search?${params}` : '#search'
}

export function mallShopHref(shop: string, id?: string, options?: { preview?: boolean; filters?: ShopFilters }) {
  const hash = shopHref(shop, id, options?.filters)
  return options?.preview ? `?preview=merchant${hash}` : hash
}
