import { afterSalesHref, ordersHref, shopHref } from '../design-p0/routes'
import type { Role } from './model'

export const supportStates = { waiting: '待回复', replied: '已回复', closed: '已结束' } as const
export const customerSupportReadEvent = 'xinghe:customer-support-read'
export const referenceNames = { product: '商品', order: '订单', 'after-sale': '售后工单' } as const
export type SupportStatus = keyof typeof supportStates
type ReferenceKind = keyof typeof referenceNames
export type SupportReference = { kind: ReferenceKind; id: string }
export type SupportEntry = { shopId: string; reference?: SupportReference }
export type MessageReference = SupportReference & { label: string; orderNumber: string | null }
export type SupportThread = { id: string; shopId: string; shopName: string; enabled: boolean; nickname: string | null;
  status: SupportStatus; lastMessage: number; unread: number; excerpt: string | null; sentAt: number | null }
export type SupportMessage = { id: number; threadId: string; sender: Role | 'agent'; text: string; sentAt: number; reference: MessageReference | null }
export type SupportPage = { thread: SupportThread; messages: SupportMessage[]; older: boolean }
export type SentSupportMessage = { thread: SupportThread; message: SupportMessage }
export type SupportSend = { requestId: string; text: string; shopId?: string; threadId?: string; reference?: SupportReference }

export function supportHref(shopId?: string, kind?: ReferenceKind, id?: string) {
  const params = new URLSearchParams()
  if (shopId) params.set('shop', shopId)
  if (kind && id) { params.set('refKind', kind); params.set('refId', id) }
  return `/orders.html${params.size ? '?' + params : ''}#support`
}

export function supportEntry(params: URLSearchParams): SupportEntry | undefined {
  const shopId = params.get('shop')
  if (!shopId) return
  const kind = params.get('refKind') as ReferenceKind | null
  const id = params.get('refId')
  return { shopId, reference: kind && id && Object.hasOwn(referenceNames, kind) ? { kind, id } : undefined }
}

export function referenceHref(reference: MessageReference, shopId: string, viewer: Role) {
  if (viewer === 'merchant') {
    if (reference.kind === 'product') return `#products/${encodeURIComponent(reference.id)}/preview`
    if (reference.kind === 'after-sale') return afterSalesHref(reference.id)
    return ordersHref(reference.id)
  }
  if (reference.kind === 'product') return '/live.html' + shopHref(shopId, reference.id)
  if (reference.kind === 'after-sale' && reference.orderNumber) {
    return `/orders.html?ticket=${encodeURIComponent(reference.id)}` + ordersHref(reference.orderNumber)
  }
  return '/orders.html' + ordersHref(reference.id)
}
