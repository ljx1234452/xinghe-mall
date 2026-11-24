export interface SessionCsrf {
  csrfHeader: string
  csrfParameter: string
  csrfToken: string
}

export interface MerchantSession extends SessionCsrf {
  tenantId: string
  shopName: string
  mustChangePassword: boolean
}

export type PublicShopSummary = { id: string; name: string }

export interface Product {
  id: string
  name: string
  priceCents: number
  stock: number
  published: boolean
  imageUrl?: string | null
  description?: string | null
  updatedAt?: string | null
}

export interface ShopCatalog {
  shopName: string
  products: Product[]
}

interface ProductForm {
  name: string
  price: string
  stock: number
  published: boolean
  imageUrl?: string
  description?: string
}

const merchantProductsUrl = '/api/merchant/products'

function shopProductsUrl(shopId: string) {
  return `/api/shops/${encodeURIComponent(shopId)}/products`
}

export async function checkResponse(response: Response) {
  if (response.ok) return
  if (response.status === 401 || response.status === 403) {
    throw new Error('登录或会话已失效，请刷新页面后重新登录。')
  }
  const problem = await response.json().catch(() => null) as { detail?: string } | null
  throw new Error(problem?.detail || `请求未成功（${response.status}）`)
}

export async function getJson<T>(response: Response): Promise<T> {
  await checkResponse(response)
  return response.json()
}

export function postSessionForm(path: string, csrf: SessionCsrf, fields: Record<string, string> = {}) {
  const body = new URLSearchParams({ ...fields, [csrf.csrfParameter]: csrf.csrfToken })
  return fetch(path, { method: 'POST', body, credentials: 'same-origin' })
}

export function loginBlockMessage(response: Response) {
  if (response.status === 429) {
    const seconds = Number(response.headers.get('Retry-After'))
    return Number.isSafeInteger(seconds) && seconds > 0
      ? `登录尝试过多，请在 ${seconds} 秒后重试`
      : '登录尝试过多，请稍后重试。'
  }
  if (response.status === 503) return '登录服务暂时不可用，请稍后重试。'
}

export async function submitLogin(path: string, csrfPath: string, username: string, password: string) {
  async function submit() {
    const csrf = await getJson<SessionCsrf>(await fetch(csrfPath, { cache: 'no-store' }))
    return postSessionForm(path, csrf, { username, password })
  }

  const response = await submit()
  // Another tab may have replaced the session cookie after CSRF was fetched.
  return response.status === 403 ? submit() : response
}

export async function getMerchantSession(): Promise<MerchantSession | null> {
  const response = await fetch('/api/merchant/session', { cache: 'no-store' })
  return response.status === 401 || response.status === 403 ? null : getJson<MerchantSession>(response)
}

export async function changeMerchantPassword(session: MerchantSession, password: string, currentPassword?: string) {
  const response = await fetch('/api/merchant/session/password', jsonWrite(session, 'POST', { password, currentPassword }))
  if (response.status === 401) return 'expired' as const
  await checkResponse(response)
  return 'changed' as const
}

export async function listMerchantProducts() {
  return getJson<Product[]>(await fetch(merchantProductsUrl))
}

export async function getShopCatalog(shopId: string) {
  return getJson<ShopCatalog>(await fetch(shopProductsUrl(shopId), { cache: 'no-store' }))
}

export async function getPublicShops() {
  return getJson<PublicShopSummary[]>(await fetch('/api/shops', { cache: 'no-store' }))
}

export async function getShopProduct(shopId: string, id: string): Promise<Product | null> {
  const response = await fetch(`${shopProductsUrl(shopId)}/${encodeURIComponent(id)}`, { cache: 'no-store' })
  return response.status === 404 ? null : getJson<Product>(response)
}

function jsonWrite(session: MerchantSession, method: 'POST' | 'PUT', data: object): RequestInit {
  return {
    method,
    headers: {
      'Content-Type': 'application/json',
      [session.csrfHeader]: session.csrfToken,
      'X-Expected-Tenant': session.tenantId,
    },
    body: JSON.stringify(data),
  }
}

export async function createProduct(session: MerchantSession, form: ProductForm) {
  return getJson<Product>(await fetch(merchantProductsUrl, jsonWrite(session, 'POST', form)))
}

export async function updateProduct(session: MerchantSession, id: string, form: ProductForm) {
  const url = `${merchantProductsUrl}/${encodeURIComponent(id)}`
  return getJson<Product>(await fetch(url, jsonWrite(session, 'PUT', form)))
}

export async function setPublished(session: MerchantSession, product: Pick<Product, 'id'>, published: boolean) {
  const url = `${merchantProductsUrl}/${encodeURIComponent(product.id)}/publication`
  await checkResponse(await fetch(url, jsonWrite(session, 'PUT', { published })))
}
