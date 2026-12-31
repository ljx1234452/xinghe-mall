/**
 * A 端平台管理领域模型与离线原型状态存储：
 * 定义店铺（Shop）、商家账号（MerchantAccount）、顾客账号（CustomerAccount）与状态变更审计记录（StatusChange / AuditEntry）；
 * 在原型预览模式下基于 `localStorage` 实现开店初始化、店名修改、店铺/账号启停、临时密码生成重置与操作审计落盘。
 */
export type Status = 'enabled' | 'disabled'
export type StatusFilter = 'all' | Status
export type ApprovalStatus = 'pending' | 'approved' | 'rejected'
export type ApprovalFilter = 'all' | ApprovalStatus

/** 店铺最近一次启停变更快照，用于在店铺详情页展示审计轨迹 */
export interface StatusChange {
  status: Status
  at: string
  operator: string
  reason: string
}

export interface Shop {
  id: string
  name: string
  status: Status
  approvalStatus: ApprovalStatus
  reviewReason?: string | null
  reviewedBy?: string | null
  reviewedAt?: string | null
  merchantUsername?: string | null
  createdAt: string
  lastChange?: StatusChange
}

export interface MerchantAccount {
  username: string
  shopId: string | null
  status: Status
  mustChangePassword: boolean
}

export interface CustomerAccount {
  id: string
  username: string
  nickname: string
  status: Status
  createdAt: string
}

export interface OpenShopInput {
  name: string
  id: string
  username: string
}

export interface DemoData {
  shops: Shop[]
  accounts: MerchantAccount[]
}

type AuditEntry = {
  action: 'shop_opened' | 'shop_approved' | 'shop_rejected' | 'shop_status_changed' | 'account_status_changed' | 'password_reset'
  target: string
  operator: string
  at: string
  result: 'success'
  status?: Status
  reason?: string
}

interface StoredData extends DemoData {
  auditLog: AuditEntry[]
}

export class DesignError extends Error {
  constructor(message: string, readonly field?: keyof OpenShopInput) {
    super(message)
    this.name = 'DesignError'
  }
}

const storageKey = 'xinghe-platform-design-v1'
const dateTimeFormat = new Intl.DateTimeFormat('sv-SE', {
  dateStyle: 'short',
  timeStyle: 'short',
  hourCycle: 'h23',
  timeZone: 'Asia/Shanghai',
})

function initialData(): StoredData {
  return {
    shops: [
      { id: 'a', name: '青屿文具', status: 'enabled', approvalStatus: 'approved', merchantUsername: 'merchant-a', createdAt: '2026-11-18T02:30:00.000Z' },
      { id: 'b', name: '山岚杂货', status: 'enabled', approvalStatus: 'approved', merchantUsername: 'merchant-b', createdAt: '2026-11-20T06:15:00.000Z' },
      { id: 'demo-pending', name: '星屿手作', status: 'disabled', approvalStatus: 'pending', merchantUsername: 'merchant-pending', createdAt: '2026-12-28T03:00:00.000Z' },
    ],
    accounts: [
      { username: 'merchant-a', shopId: 'a', status: 'enabled', mustChangePassword: false },
      { username: 'merchant-b', shopId: 'b', status: 'enabled', mustChangePassword: false },
      { username: 'merchant-pending', shopId: 'demo-pending', status: 'enabled', mustChangePassword: false },
      { username: 'merchant-new', shopId: null, status: 'enabled', mustChangePassword: false },
    ],
    auditLog: [],
  }
}

function readStoredData(): StoredData {
  try {
    const saved = localStorage.getItem(storageKey)
    if (!saved) return initialData()
    const data = JSON.parse(saved) as StoredData
    if (Array.isArray(data.shops) && Array.isArray(data.accounts) && Array.isArray(data.auditLog)) {
      // 兼容旧版 localStorage 缓存：缺省 approvalStatus 回填为 'approved'
      data.shops = data.shops.map(shop => ({ ...shop, approvalStatus: shop.approvalStatus ?? 'approved' }))
      return data
    }
  } catch {
    throw new DesignError('读取演示数据失败，请重试。')
  }
  throw new DesignError('读取演示数据失败，请重试。')
}

function saveData(data: StoredData) {
  try {
    localStorage.setItem(storageKey, JSON.stringify(data))
  } catch {
    throw new DesignError('无法保存演示数据，请检查浏览器存储后重试。')
  }
}

function findShop(data: DemoData, id: string): Shop {
  const shop = data.shops.find(item => item.id === id)
  if (!shop) throw new DesignError('未找到该店铺，请返回列表后重试。')
  return shop
}

function findAccount(data: DemoData, username: string): MerchantAccount {
  const account = data.accounts.find(item => item.username === username)
  if (!account) throw new DesignError('未找到该商家账号，请返回列表后重试。')
  return account
}

function shopName(value: string): string {
  const name = value.trim()
  if (!name) throw new DesignError('请输入店铺名称。', 'name')
  if (name.length > 50) throw new DesignError('店铺名称最多 50 个字符。', 'name')
  return name
}

/** 使用加密安全随机数生成剔除易混淆字符（0/O/1/I）的一次性临时密码 */
function generateTemporaryPassword(): string {
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'
  const random = crypto.getRandomValues(new Uint8Array(16))
  return `Temp-${Array.from(random, byte => alphabet[byte % alphabet.length]).join('')}`
}

export function readData(): DemoData {
  const { shops, accounts } = readStoredData()
  return { shops, accounts }
}

/** 平台开通店铺（原型模式）：校验店铺公开编号与首个商家账号唯一性，同步创建店铺、待改密商家账号及开店审计日志 */
export function openShop(input: OpenShopInput, operator: string): {
  shop: Shop
  account: MerchantAccount
  temporaryPassword: string
} {
  const name = shopName(input.name)
  const id = input.id.trim().toLowerCase()
  const username = input.username.trim().toLowerCase()
  if (!/^[a-z0-9](?:[a-z0-9-]{0,30}[a-z0-9])?$/.test(id)) {
    throw new DesignError('店铺编号需为 1–32 位字母、数字或连字符，首尾须为字母或数字。', 'id')
  }
  if (!/^[a-z0-9][a-z0-9._-]{2,39}$/.test(username)) {
    throw new DesignError('商家账号需为 3–40 位字母、数字、句点、下划线或连字符，并以字母或数字开头。', 'username')
  }

  const data = readStoredData()
  if (data.shops.some(shop => shop.id === id)) throw new DesignError('该店铺编号已存在。', 'id')
  if (data.accounts.some(account => account.username === username)) throw new DesignError('该商家账号已存在。', 'username')

  const temporaryPassword = generateTemporaryPassword()
  const at = new Date().toISOString()
  const shop: Shop = { id, name, status: 'enabled', approvalStatus: 'approved', merchantUsername: username, createdAt: at }
  const account: MerchantAccount = { username, shopId: id, status: 'enabled', mustChangePassword: true }
  data.shops.push(shop)
  data.accounts.push(account)
  data.auditLog.push({ action: 'shop_opened', target: id, operator, at, result: 'success' })
  saveData(data)
  return { shop, account, temporaryPassword }
}

export function renameShop(id: string, name: string): void {
  const data = readStoredData()
  findShop(data, id).name = shopName(name)
  saveData(data)
}

/** 变更店铺营业状态：仅允许操作已审核通过店铺；停用时强制要求填写原因，更新 `lastChange` 并追加审计流水 */
export function changeShopStatus(id: string, status: Status, reason: string, operator: string): void {
  const data = readStoredData()
  const shop = findShop(data, id)
  if (shop.approvalStatus !== 'approved') {
    throw new DesignError('仅已通过审核的店铺可执行启用或停用操作。')
  }
  const trimmedReason = reason.trim()
  if (status === 'disabled' && !trimmedReason) throw new DesignError('请填写停用原因。')
  if (trimmedReason.length > 200) throw new DesignError('状态变更原因最多 200 个字符。')
  if (shop.status === status) return

  const at = new Date().toISOString()
  const recordedReason = trimmedReason || '恢复店铺营业'
  shop.status = status
  shop.lastChange = { status, at, operator, reason: recordedReason }
  data.auditLog.push({ action: 'shop_status_changed', target: id, operator, at, status, reason: recordedReason, result: 'success' })
  saveData(data)
}

/** 审核通过待审核店铺（原型模式）：同步启用店铺并写入 `shop_approved` 审计流水 */
export function approveShop(id: string, operator: string): void {
  const data = readStoredData()
  const shop = findShop(data, id)
  if (shop.approvalStatus !== 'pending') {
    throw new DesignError('仅待审核的店铺可执行审核通过操作。')
  }
  const at = new Date().toISOString()
  shop.approvalStatus = 'approved'
  shop.status = 'enabled'
  shop.reviewReason = null
  shop.reviewedBy = operator
  shop.reviewedAt = at
  data.auditLog.push({ action: 'shop_approved', target: id, operator, at, result: 'success' })
  saveData(data)
}

/** 驳回待审核店铺（原型模式）：必须填写驳回原因并写入 `shop_rejected` 审计流水 */
export function rejectShop(id: string, reason: string, operator: string): void {
  const data = readStoredData()
  const shop = findShop(data, id)
  const trimmedReason = reason.trim()
  if (!trimmedReason) throw new DesignError('请填写驳回原因。')
  if (trimmedReason.length > 200) throw new DesignError('驳回原因最多 200 个字符。')
  if (shop.approvalStatus !== 'pending') {
    throw new DesignError('仅待审核的店铺可执行驳回操作。')
  }
  const at = new Date().toISOString()
  shop.approvalStatus = 'rejected'
  shop.status = 'disabled'
  shop.reviewReason = trimmedReason
  shop.reviewedBy = operator
  shop.reviewedAt = at
  data.auditLog.push({ action: 'shop_rejected', target: id, operator, at, reason: trimmedReason, result: 'success' })
  saveData(data)
}

/** 启停商家账号并记录平台操作审计日志 */
export function changeAccountStatus(username: string, status: Status, operator: string): void {
  const data = readStoredData()
  const account = findAccount(data, username)
  if (account.status === status) return

  account.status = status
  data.auditLog.push({ action: 'account_status_changed', target: username, operator, at: new Date().toISOString(), status, result: 'success' })
  saveData(data)
}

/** 重置商家账号密码：生成新临时密码、置位首次登录强制改密标记（`mustChangePassword = true`）并写入审计日志 */
export function resetAccountPassword(username: string, operator: string): string {
  const data = readStoredData()
  const account = findAccount(data, username)
  const temporaryPassword = generateTemporaryPassword()

  account.mustChangePassword = true
  data.auditLog.push({ action: 'password_reset', target: username, operator, at: new Date().toISOString(), result: 'success' })
  saveData(data)
  return temporaryPassword
}

export function formatDate(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.valueOf()) ? '—' : dateTimeFormat.format(date)
}
