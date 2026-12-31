/**
 * A 端平台管理接口层与写入适配器（PlatformWriter）：
 * - 封装平台管理员 CSRF 登录/登出、会话探测、店铺/商家账号/顾客账号目录读取与详情查询；
 * - 通过统一的 `PlatformWriter` 接口抹平真实后端（`liveWriter`）与浏览器本地存储演示（`demoWriter`）在开店、改名、启停及重置密码上的调用差异。
 */
import { loginBlockMessage, type SessionCsrf } from '../product-api'
import {
  approveShop, changeAccountStatus, changeShopStatus, DesignError, openShop, rejectShop, renameShop, resetAccountPassword,
  type ApprovalFilter, type CustomerAccount, type MerchantAccount, type OpenShopInput, type Shop, type Status, type StatusFilter,
} from './model'

const shopsPath = '/api/platform/shops'
const accountsPath = '/api/platform/accounts'
const customersPath = '/api/platform/customers'

export type DirectoryMode = 'shops' | 'accounts' | 'customers'
export type DirectoryQuery = { q: string; status: StatusFilter; approvalStatus?: ApprovalFilter }
export type CustomerPage = { accounts: CustomerAccount[]; hasNext: boolean }
export type PlatformSession = SessionCsrf & { username: string }
export type ShopDetail = { shop: Shop; accounts: MerchantAccount[] }
type OpenShopResult = { shop: Shop; account: MerchantAccount; temporaryPassword: string }
type FieldName = keyof OpenShopInput | 'reason' | 'status' | 'approvalStatus'

/** 平台写操作统一契约，供弹窗组件在不感知底层是真实 API 还是本地原型存储的情况下提交变更 */
export interface PlatformWriter {
  openShop(input: OpenShopInput): Promise<OpenShopResult>
  renameShop(id: string, name: string): Promise<unknown>
  changeShopStatus(id: string, status: Status, reason: string): Promise<unknown>
  approveShop(id: string): Promise<unknown>
  rejectShop(id: string, reason: string): Promise<unknown>
  changeAccountStatus(account: MerchantAccount | CustomerAccount, status: Status): Promise<unknown>
  resetAccountPassword(account: MerchantAccount | CustomerAccount): Promise<string>
}

export class PlatformRequestError extends DesignError {
  constructor(readonly status: number, detail: string, field?: keyof OpenShopInput) {
    super(detail, field)
  }
}

/** 统一平台 HTTP 请求处理：识别登录限流提示，提取服务端字段级校验错误并映射具体表单字段名以便自动聚焦 */
async function request(path: string, init: RequestInit = {}) {
  const response = await fetch(path, { cache: 'no-store', credentials: 'same-origin', ...init })
  if (response.ok) return response
  if (path === '/api/platform/login') {
    const blocked = loginBlockMessage(response)
    if (blocked) throw new PlatformRequestError(response.status, blocked)
  }
  const problem = await response.json().catch(() => null) as {
    detail?: string; fieldErrors?: Partial<Record<FieldName, string>>
  } | null
  const field = (['name', 'id', 'username'] as const).find(key => problem?.fieldErrors?.[key])
  const detail = (field ? problem?.fieldErrors?.[field] : problem?.fieldErrors?.reason)
    || problem?.detail
    || ({
      401: '登录已失效，请重新登录。',
      403: '当前会话无法执行此操作，请重试。',
      404: '找不到该记录，请返回列表后重试。',
      409: '该记录已发生变化，请重新核对。',
    } as Record<number, string>)[response.status]
    || `请求失败（${response.status}），请重试。`
  throw new PlatformRequestError(response.status, detail, field)
}

async function json<T>(path: string, init?: RequestInit): Promise<T> {
  return (await request(path, init)).json()
}

function itemPath(base: string, id: string) {
  return `${base}/${encodeURIComponent(id)}`
}

function queryPath(base: string, { q, status, approvalStatus }: DirectoryQuery, includeApproval = false) {
  const params = new URLSearchParams({ q, status })
  if (includeApproval) params.set('approvalStatus', approvalStatus ?? 'all')
  return `${base}?${params}`
}

function sessionForm(action: 'login' | 'logout', csrf: SessionCsrf, fields: Record<string, string> = {}) {
  return request(`/api/platform/${action}`, {
    method: 'POST',
    body: new URLSearchParams({ ...fields, [csrf.csrfParameter]: csrf.csrfToken }),
  })
}

export async function getSession(): Promise<PlatformSession | null> {
  try {
    return await json<PlatformSession>('/api/platform/session')
  } catch (error) {
    if (error instanceof PlatformRequestError && (error.status === 401 || error.status === 403)) return null
    throw error
  }
}

export async function signIn(username: string, password: string): Promise<PlatformSession> {
  const csrf = await json<SessionCsrf>('/api/platform/csrf')
  try {
    await sessionForm('login', csrf, { username, password })
  } catch (error) {
    if (error instanceof PlatformRequestError && error.status === 401) {
      throw new DesignError('管理员账号或密码有误。')
    }
    throw error
  }
  const session = await getSession()
  if (!session) throw new DesignError('此账号没有平台管理权限。')
  return session
}

export async function signOut(session: PlatformSession) {
  await sessionForm('logout', session)
}

export function loadShops(query: DirectoryQuery, signal: AbortSignal) {
  return json<Shop[]>(queryPath(shopsPath, query, true), { signal })
}

export function loadAccounts(query: DirectoryQuery, signal: AbortSignal) {
  return json<MerchantAccount[]>(queryPath(accountsPath, query), { signal })
}

export function loadCustomers(query: DirectoryQuery, page: number, signal: AbortSignal) {
  const params = new URLSearchParams({ q: query.q, status: query.status, page: String(page) })
  return json<CustomerPage>(`${customersPath}?${params}`, { signal })
}

export async function loadShop(id: string, signal: AbortSignal): Promise<ShopDetail | undefined> {
  try {
    return await json<ShopDetail>(itemPath(shopsPath, id), { signal })
  } catch (error) {
    if (error instanceof PlatformRequestError && error.status === 404) return undefined
    throw error
  }
}

/** 真实后端写操作实现：自动附加平台会话 CSRF 头，并根据是否存在 `id` 字段多态路由商家账号与顾客账号接口 */
export function liveWriter(session: PlatformSession): PlatformWriter {
  function write<T>(path: string, method: 'PUT' | 'POST', body?: object) {
    const headers = { [session.csrfHeader]: session.csrfToken, 'Content-Type': 'application/json' }
    return json<T>(path, { method, headers, body: body && JSON.stringify(body) })
  }

  return {
    openShop: input => write<OpenShopResult>(shopsPath, 'POST', input),
    renameShop: (id, name) => write<Shop>(`${itemPath(shopsPath, id)}/name`, 'PUT', { name }),
    changeShopStatus: (id, status, reason) => write<Shop>(`${itemPath(shopsPath, id)}/status`, 'PUT', { status, reason }),
    approveShop: id => write<Shop>(`${itemPath(shopsPath, id)}/approve`, 'POST'),
    rejectShop: (id, reason) => write<Shop>(`${itemPath(shopsPath, id)}/reject`, 'POST', { reason }),
    changeAccountStatus: (account, status) => {
      const path = 'id' in account ? itemPath(customersPath, account.id) : itemPath(accountsPath, account.username)
      return write<MerchantAccount | CustomerAccount>(`${path}/status`, 'PUT', { status })
    },
    resetAccountPassword: async account => {
      if ('id' in account) {
        const result = await write<{ newPassword: string }>(`${itemPath(customersPath, account.id)}/password-reset`, 'POST')
        return result.newPassword
      }
      const result = await write<{ temporaryPassword: string }>(`${itemPath(accountsPath, account.username)}/password-reset`, 'POST')
      return result.temporaryPassword
    },
  }
}

/** 离线原型写操作实现：直接委托给本地 `localStorage` 模型函数并记录演示管理员审计日志 */
export function demoWriter(operator: string): PlatformWriter {
  return {
    openShop: async input => openShop(input, operator),
    renameShop: async (id, name) => renameShop(id, name),
    changeShopStatus: async (id, status, reason) => changeShopStatus(id, status, reason, operator),
    approveShop: async id => approveShop(id, operator),
    rejectShop: async (id, reason) => rejectShop(id, reason, operator),
    changeAccountStatus: async (account, status) => changeAccountStatus(account.username, status, operator),
    resetAccountPassword: async account => resetAccountPassword(account.username, operator),
  }
}

