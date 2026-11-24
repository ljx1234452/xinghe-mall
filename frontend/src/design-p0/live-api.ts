import { getMerchantSession, getPublicShops, type MerchantSession, type Product as ApiProduct, type PublicShopSummary } from '../product-api'
import { MerchantSignInError, signIn, signOut } from '../demo/live-products'
import { queryParams } from './routes'
import type { ListQuery, Product, ProductInput, ProductPage, ProductVariant, PublicationItem, PublicationResult } from './model'

const productsUrl = '/api/merchant/products'
type FieldName = 'name' | 'price' | 'stock' | 'imageUrl' | 'description' | 'variants' | `variants[${number}].${string}`
export type FieldErrors = Partial<Record<FieldName, string>>
type VersionedProduct = ApiProduct & {
  version?: string; coverUrl?: string; variants?: ProductVariant[]; maxPriceCents?: number
  variantCount?: number; outOfStockVariantCount?: number
}
type BatchCandidate = Omit<PublicationItem, 'revision'> & { version: string }

export class LiveRequestError extends Error {
  constructor(public status: number, message: string, public fieldErrors?: FieldErrors) {
    super(message)
  }
}

async function request(path: string, init?: RequestInit) {
  const response = await fetch(path, init)
  if (response.ok) return response
  const problem = await response.json().catch(() => null) as { detail?: string; fieldErrors?: FieldErrors } | null
  throw new LiveRequestError(response.status, problem?.detail || ({
    401: '登录已失效，请重新登录。',
    403: '本次请求未通过会话校验，请重试。',
    404: '无法访问该商品。',
    409: '商品已在另一会话更新，请核对后重试。',
  } as Record<number, string>)[response.status] || `请求失败（${response.status}），请重试。`, problem?.fieldErrors)
}

async function json<T>(path: string, init?: RequestInit): Promise<T> {
  return (await request(path, init)).json()
}

function productUrl(id: string) {
  return `${productsUrl}/${encodeURIComponent(id)}`
}

function normalize(product: VersionedProduct): Product {
  return {
    id: product.id, name: product.name, priceCents: product.priceCents, stock: product.stock, published: product.published,
    imageUrl: product.coverUrl ?? product.imageUrl ?? '', description: product.description ?? '',
    updatedAt: product.updatedAt ?? '', revision: product.version ?? product.updatedAt ?? '',
    variants: product.variants, maxPriceCents: product.maxPriceCents,
    variantCount: product.variantCount, outOfStockVariantCount: product.outOfStockVariantCount,
  }
}

function write(session: MerchantSession, method: 'PUT' | 'POST', body: object, revision?: Product['revision']): RequestInit {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json', [session.csrfHeader]: session.csrfToken, 'X-Expected-Tenant': session.tenantId,
  }
  if (revision !== undefined) headers['X-Product-Version'] = String(revision)
  return { method, headers, body: JSON.stringify(body) }
}

export { getMerchantSession, MerchantSignInError, signIn, signOut }
export type { MerchantSession, PublicShopSummary }

function merchantRead(shop: string): RequestInit {
  return { headers: { 'X-Expected-Tenant': shop } }
}

export async function loadPage(shop: string, query: ListQuery): Promise<ProductPage> {
  const result = await json<Omit<ProductPage, 'items' | 'shopTotal'> & {
    items: VersionedProduct[]; storeTotal: number
  }>(`${productsUrl}/page?${queryParams(query)}`, merchantRead(shop))
  return { ...result, shopTotal: result.storeTotal, items: result.items.map(normalize) }
}

async function loadOne(path: string, init?: RequestInit) {
  try { return normalize(await json<VersionedProduct>(path, init)) }
  catch (error) {
    if (error instanceof LiveRequestError && error.status === 404) return undefined
    throw error
  }
}

export const loadMerchantProduct = (shop: string, id: string) => loadOne(productUrl(id), merchantRead(shop))
export const loadPublicProduct = (shop: string, id: string) => loadOne(`/api/shops/${encodeURIComponent(shop)}/products/${encodeURIComponent(id)}`, { cache: 'no-store' })

export async function loadPublicCatalog(shop: string) {
  try {
    const catalog = await json<{ products: VersionedProduct[] }>(`/api/shops/${encodeURIComponent(shop)}/products`, { cache: 'no-store' })
    return catalog.products.map(normalize)
  } catch (error) {
    if (error instanceof LiveRequestError && error.status === 404) return undefined
    throw error
  }
}

export const loadPublicShops = getPublicShops

function decimalPrice(cents: number) {
  return `${Math.trunc(cents / 100)}.${String(cents % 100).padStart(2, '0')}`
}

export async function saveProduct(session: MerchantSession, { priceCents, variants, ...input }: ProductInput, product?: Product) {
  const body = {
    ...input, price: decimalPrice(priceCents),
    variants: variants?.map(({ priceCents: cents, ...variant }) => ({ ...variant, price: decimalPrice(cents) })),
  }
  const path = product ? productUrl(product.id) : productsUrl
  return normalize(await json<VersionedProduct>(path, write(session, product ? 'PUT' : 'POST', body, product?.revision)))
}

export async function publishProduct(session: MerchantSession, product: Product) {
  await request(`${productUrl(product.id)}/publication`, write(session, 'PUT', { published: !product.published }, product.revision))
}

export async function loadOutOfStock(shop: string): Promise<PublicationItem[]> {
  const products = await json<BatchCandidate[]>(`${productsUrl}/out-of-stock`, merchantRead(shop))
  return products.map(({ version, ...product }) => ({ ...product, revision: version }))
}

export async function publishBatch(session: MerchantSession, targets: PublicationItem[], published: boolean, onlyOutOfStock: boolean) {
  const items = targets.map(({ id, revision }) => ({ id, version: String(revision) }))
  return (await json<{ items: PublicationResult[] }>(`${productsUrl}/publication/batch`, write(session, 'POST', {
    published, onlyOutOfStock, items,
  }))).items
}
