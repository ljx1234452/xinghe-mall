/**
 * 人工客服会话类型定义与跨端（顾客端 / 商家端）关联业务跳转链接构造工具。
 */
import { afterSalesHref, ordersHref, shopHref } from '../design-p0/routes'
import type { Role } from './model'

export const supportStates = { waiting: '待回复', replied: '已回复', closed: '已结束' } as const
// 顾客端已读或删除会话后派发的全局 DOM 自定义事件，通知顶栏未读数徽标立即刷新
export const customerSupportReadEvent = 'xinghe:customer-support-read'
export const referenceNames = { product: '商品', order: '订单', 'after-sale': '售后工单' } as const
export type SupportStatus = keyof typeof supportStates
type ReferenceKind = keyof typeof referenceNames
export type SupportReference = { kind: ReferenceKind; id: string }
// 唤起客服工作台的上下文入口：可携带关联商品/订单/售后工单，或标记强制新建会话（newThread）
export type SupportEntry = { shopId: string; reference?: SupportReference; customerId?: string; newThread?: boolean }
export type SupportRecipient = { id: string; nickname: string; username: string | null }
export type MessageReference = SupportReference & { label: string; orderNumber: string | null }
// historyAfter 记录当前用户最近一次单侧清空/删除会话的消息水位线，早于该 ID 的消息不再展示
export type SupportThread = { id: string; shopId: string; shopName: string; enabled: boolean; nickname: string | null;
  status: SupportStatus; lastMessage: number; unread: number; excerpt: string | null; sentAt: number | null; historyAfter: number }
export type SupportMessage = { id: number; threadId: string; sender: Role | 'agent'; text: string; sentAt: number; reference: MessageReference | null }
export type SupportPage = { thread: SupportThread; messages: SupportMessage[]; older: boolean }
export type SentSupportMessage = { thread: SupportThread; message: SupportMessage }
export type SupportSend = SupportEntry & { requestId: string; text: string; threadId?: string }

// 构造直达人工客服会话的路由（例如从售后工单点击“咨询此工单”）
export function supportHref(shopId?: string, kind?: ReferenceKind, id?: string) {
  const params = new URLSearchParams()
  if (shopId) params.set('shop', shopId)
  if (kind && id) { params.set('refKind', kind); params.set('refId', id) }
  return `/orders.html${params.size ? '?' + params : ''}#support`
}

// 构造优先进入店铺智能客服的路由（携带 assistant=shop 及订单/商品上下文）
export function shopAssistantHref(shopId: string, kind?: 'order' | 'product', id?: string) {
  const params = new URLSearchParams({ shop: shopId, assistant: 'shop' })
  if (kind && id) { params.set('refKind', kind); params.set('refId', id) }
  return `/orders.html?${params}#support`
}

// 从 URL 查询参数还原客服上下文入口，校验 refKind 白名单合法性
export function supportEntry(params: URLSearchParams): SupportEntry | undefined {
  const shopId = params.get('shop')
  if (!shopId) return
  const kind = params.get('refKind') as ReferenceKind | null
  const id = params.get('refId')
  return { shopId, reference: kind && id && Object.hasOwn(referenceNames, kind) ? { kind, id } : undefined }
}

// 根据查看者角色（商家工作台 vs 顾客端）生成消息中关联卡片（商品 / 售后工单 / 订单）的跳转地址
export function referenceHref(reference: MessageReference, shopId: string, viewer: Role) {
  if (viewer === 'merchant') {
    if (reference.kind === 'product') return `/index.html?preview=merchant${shopHref(shopId, reference.id)}`
    if (reference.kind === 'after-sale') return afterSalesHref(reference.id)
    return ordersHref(reference.id)
  }
  if (reference.kind === 'product') return '/index.html' + shopHref(shopId, reference.id)
  if (reference.kind === 'after-sale' && reference.orderNumber) {
    return `/orders.html?ticket=${encodeURIComponent(reference.id)}` + ordersHref(reference.orderNumber)
  }
  return '/orders.html' + ordersHref(reference.id)
}
