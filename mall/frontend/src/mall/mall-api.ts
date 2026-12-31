/**
 * C 端独立商城公开只读 API 封装（`/api/mall/**`）：
 * 首页聚合、营业店铺分页列表、全站商品检索，均不携带写凭据。
 */
import type { ProductSearchQuery, ShopDirectoryQuery } from './mall-routes'

export interface MallStats {
  shopCount: number
  productCount: number
}

export interface PublicShopCard {
  id: string
  name: string
  productCount: number
  inStockProductCount: number
  previewCovers: string[]
}

export interface PublicProductSummary {
  id: string
  shopId: string
  shopName: string
  name: string
  priceCents: number
  maxPriceCents: number
  stock: number
  coverUrl: string
  updatedAt: string
}

export interface MallHomeData {
  stats: MallStats
  featuredShops: PublicShopCard[]
  latestProducts: PublicProductSummary[]
}

export interface PublicShopPage {
  items: PublicShopCard[]
  total: number
  page: number
  pageSize: number
  totalPages: number
}

export interface PublicProductSearchPage {
  items: PublicProductSummary[]
  total: number
  page: number
  pageSize: number
  totalPages: number
}

export class MallRequestError extends Error {
  constructor(public status: number, message: string) {
    super(message)
  }
}

async function fetchJson<T>(url: string): Promise<T> {
  const response = await fetch(url, { cache: 'no-store' })
  if (response.ok) return response.json()
  const problem = await response.json().catch(() => null) as { detail?: string } | null
  throw new MallRequestError(response.status, problem?.detail || `加载失败（${response.status}），请重试。`)
}

export function loadMallHome(shopLimit = 6, productLimit = 12) {
  const params = new URLSearchParams({ shopLimit: String(shopLimit), productLimit: String(productLimit) })
  return fetchJson<MallHomeData>(`/api/mall/home?${params}`)
}

export function loadMallShops(query: ShopDirectoryQuery) {
  const params = new URLSearchParams()
  if (query.q) params.set('q', query.q)
  if (query.hasProducts) params.set('hasProducts', 'true')
  params.set('sort', query.sort)
  params.set('page', String(query.page))
  params.set('pageSize', String(query.pageSize))
  return fetchJson<PublicShopPage>(`/api/mall/shops?${params}`)
}

export function searchMallProducts(query: ProductSearchQuery) {
  const params = new URLSearchParams()
  if (query.q) params.set('q', query.q)
  if (query.shopId) params.set('shopId', query.shopId)
  if (query.inStock) params.set('inStock', 'true')
  if (query.minPriceCents !== undefined) params.set('minPriceCents', String(query.minPriceCents))
  if (query.maxPriceCents !== undefined) params.set('maxPriceCents', String(query.maxPriceCents))
  params.set('sort', query.sort)
  params.set('page', String(query.page))
  params.set('pageSize', String(query.pageSize))
  return fetchJson<PublicProductSearchPage>(`/api/mall/products/search?${params}`)
}
