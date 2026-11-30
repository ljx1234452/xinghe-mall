/**
 * 售后领域模型与状态文案映射。
 * 区分三类售后：常规售后（after_sale，不涉及直接退钱）、仅退款（refund_only）与退货退款（return_refund）。
 */
import type { OrderStatus } from './model'

export const afterSaleStates = {
  pending: '待受理', accepted: '处理中', rejected: '已驳回', resolved: '已完成',
} as const
// 售后类型字典：refund_only / return_refund 属于退款类售后，会关联退款金额计算与退回状态
export const afterSaleTypes = {
  after_sale: '常规售后', refund_only: '仅退款', return_refund: '退货退款',
} as const
export const afterSaleReasons = {
  wrong_item: '寄错商品或款式', missing_item: '少件', damage: '商品破损', other: '其他问题',
  not_received: '未收到货或物流异常', no_longer_needed: '不想要了或拍错', quality_issue: '商品质量问题',
} as const
export const afterSaleTextLimit = 500

export type AfterSaleType = keyof typeof afterSaleTypes
export type AfterSaleStatus = keyof typeof afterSaleStates
export type AfterSaleReason = keyof typeof afterSaleReasons
// 顾客提交售后申请的载荷，按订单明细行号（lineNumber）粒度发起
export type AfterSaleApplication = { lineNumber: number; reason: AfterSaleReason; description: string; type?: AfterSaleType }
// 商家端处理动作：受理无需附加文本，驳回与完结需填写处理结果
export type AfterSaleAction = { action: 'accept' } | { action: 'reject' | 'resolve'; result: string }
export type AfterSaleTicket = AfterSaleApplication & {
  id: string; refundCents?: number; orderNumber: string; itemName: string; variantName: string | null; quantity: number; shopName: string
  orderStatus: OrderStatus; status: AfterSaleStatus; result: string | null; createdAt: number; acceptedAt: number | null; closedAt: number | null
}

// 判断是否为涉及资金退回的售后类型（仅退款 / 退货退款）
export const isRefundAfterSale = (type?: AfterSaleType | null) => type === 'refund_only' || type === 'return_refund'
// 退款类售后在工单完结（resolved）时视为退款成功
export const afterSaleRefundSucceeded = (ticket: AfterSaleTicket) => isRefundAfterSale(ticket.type) && ticket.status === 'resolved'
// 统一状态徽标文案：退款类完结优先展示“退款成功”，其余使用通用工单状态
export const afterSaleStatusText = (ticket: AfterSaleTicket) =>
  afterSaleRefundSucceeded(ticket) ? '退款成功' : afterSaleStates[ticket.status]
