/**
 * 基础会话与商品接口层（供根入口及跨模块共享）：
 * 封装 Spring Security 表单登录与 CSRF 令牌携带、商家会话状态查询、密码修改，
 * 以及商家端单规格商品管理与公开店铺商品目录读取请求。
 */

/** 会话级 CSRF 元信息，用于表单提交或 JSON 写请求防伪校验 */
export interface SessionCsrf {
  csrfHeader: string
  csrfParameter: string
  csrfToken: string
}

export type ShopApprovalStatus = 'none' | 'pending' | 'approved' | 'rejected'

/** B 端商家登录会话上下文，包含账号名、可选租户标识、入驻审核状态与首次登录强制改密标记 */
export interface MerchantSession extends SessionCsrf {
  username: string
  tenantId: string | null
  shopName: string | null
  approvalStatus: ShopApprovalStatus
  shopReady: boolean
  reviewReason: string | null
  mustChangePassword: boolean
}

/** 已审核通过且绑定店铺的商家会话收窄类型，专供商品/订单/售后/客服/智能客服等业务模块 */
export type ReadyMerchantSession = MerchantSession & {
  tenantId: string
  shopName: string
  shopReady: true
}

export function isReadyMerchantSession(session: MerchantSession | null | undefined): session is ReadyMerchantSession {
  return Boolean(session && session.shopReady && session.tenantId && session.shopName)
}

export type RegistrationFieldErrors = Partial<Record<'username' | 'password', string>>

export class MerchantRegistrationError extends Error {
  constructor(readonly status: number, message: string, readonly fieldErrors?: RegistrationFieldErrors) {
    super(message)
  }
}

export type PublicShopSummary = { id: string; name: string }

export interface Product {
  id: string
  productNo?: number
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

/** 统一校验 HTTP 响应状态：将会话失效与 RFC 7807 Problem Detail 转换为可读中文异常 */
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

/** 以 URL 编码表单提交会话操作（登录/登出），自动附带 CSRF 参数与同源凭据 */
export function postSessionForm(path: string, csrf: SessionCsrf, fields: Record<string, string> = {}) {
  const body = new URLSearchParams({ ...fields, [csrf.csrfParameter]: csrf.csrfToken })
  return fetch(path, { method: 'POST', body, credentials: 'same-origin' })
}

/** 解析登录限流（429 Retry-After）或服务熔断（503）时的友好提示文案 */
export function loginBlockMessage(response: Response) {
  if (response.status === 429) {
    const seconds = Number(response.headers.get('Retry-After'))
    return Number.isSafeInteger(seconds) && seconds > 0
      ? `登录尝试过多，请在 ${seconds} 秒后重试`
      : '登录尝试过多，请稍后重试。'
  }
  if (response.status === 503) return '登录服务暂时不可用，请稍后重试。'
}

/** 执行两步式表单登录：先拉取最新 CSRF 令牌再提交账密；若遇跨标签页会话切换导致 403 则自动重试一次 */
export async function submitLogin(path: string, csrfPath: string, username: string, password: string) {
  async function submit() {
    const csrf = await getJson<SessionCsrf>(await fetch(csrfPath, { cache: 'no-store' }))
    return postSessionForm(path, csrf, { username, password })
  }

  const response = await submit()
  // 另一标签页可能在获取 CSRF 后替换了会话 Cookie，遇到 403 时重新拉取令牌重试一次
  return response.status === 403 ? submit() : response
}

/** 商家自助注册账号：先拉取商家端 CSRF 令牌，遇 403 自动重试一次并解析 ProblemDetail 字段级错误 */
export async function registerMerchant(username: string, password: string): Promise<{ username: string }> {
  async function submit() {
    const csrf = await getJson<SessionCsrf>(await fetch('/api/session/csrf', { cache: 'no-store' }))
    return fetch('/api/merchant/register', {
      method: 'POST',
      credentials: 'same-origin',
      headers: {
        'Content-Type': 'application/json',
        [csrf.csrfHeader]: csrf.csrfToken,
      },
      body: JSON.stringify({ username, password }),
    })
  }

  let response = await submit()
  if (response.status === 403) response = await submit()
  if (response.ok) return response.json() as Promise<{ username: string }>
  const problem = await response.json().catch(() => null) as {
    detail?: string
    fieldErrors?: RegistrationFieldErrors
  } | null
  const fieldDetail = problem?.fieldErrors?.username || problem?.fieldErrors?.password
  throw new MerchantRegistrationError(
    response.status,
    fieldDetail || problem?.detail || ({
      403: '注册校验失败，请刷新页面后重试。',
      409: '该商家账号已存在。',
    } as Record<number, string>)[response.status] || `注册失败（${response.status}），请重试。`,
    problem?.fieldErrors,
  )
}

/** 获取当前商家登录会话，未登录或无权限时返回 null 以便前端切回登录态 */
export async function getMerchantSession(): Promise<MerchantSession | null> {
  const response = await fetch('/api/merchant/session', { cache: 'no-store' })
  return response.status === 401 || response.status === 403 ? null : getJson<MerchantSession>(response)
}

/** 修改商家登录密码：支持首次登录强制改密（免原密码）与日常主动改密（校验原密码），改密成功后旧会话失效 */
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

/** 构造商家端写请求配置，注入 CSRF 请求头，仅在已绑定店铺（tenantId 非空）时附带 X-Expected-Tenant */
function jsonWrite(session: MerchantSession, method: 'POST' | 'PUT', data: object): RequestInit {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    [session.csrfHeader]: session.csrfToken,
  }
  if (session.tenantId) headers['X-Expected-Tenant'] = session.tenantId
  return {
    method,
    headers,
    body: JSON.stringify(data),
  }
}

export async function createProduct(session: ReadyMerchantSession, form: ProductForm) {
  return getJson<Product>(await fetch(merchantProductsUrl, jsonWrite(session, 'POST', form)))
}

export async function updateProduct(session: ReadyMerchantSession, id: string, form: ProductForm) {
  const url = `${merchantProductsUrl}/${encodeURIComponent(id)}`
  return getJson<Product>(await fetch(url, jsonWrite(session, 'PUT', form)))
}

export async function setPublished(session: ReadyMerchantSession, product: Pick<Product, 'id'>, published: boolean) {
  const url = `${merchantProductsUrl}/${encodeURIComponent(product.id)}/publication`
  await checkResponse(await fetch(url, jsonWrite(session, 'PUT', { published })))
}
