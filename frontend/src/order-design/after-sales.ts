import type { OrderStatus } from './model'

export const afterSaleStates = {
  pending: '待受理', accepted: '处理中', rejected: '已驳回', resolved: '已完成',
} as const
export const afterSaleReasons = {
  wrong_item: '寄错商品或款式', missing_item: '少件', damage: '商品破损', other: '其他问题',
} as const
export const afterSaleTextLimit = 500

export type AfterSaleStatus = keyof typeof afterSaleStates
export type AfterSaleReason = keyof typeof afterSaleReasons
export type AfterSaleApplication = { lineNumber: number; reason: AfterSaleReason; description: string }
export type AfterSaleAction = { action: 'accept' } | { action: 'reject' | 'resolve'; result: string }
export type AfterSaleTicket = AfterSaleApplication & {
  id: string; orderNumber: string; itemName: string; variantName: string | null; quantity: number; shopName: string
  orderStatus: OrderStatus; status: AfterSaleStatus; result: string | null; createdAt: number; acceptedAt: number | null; closedAt: number | null
}
