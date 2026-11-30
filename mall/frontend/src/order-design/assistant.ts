/**
 * 智能客服（平台级与店铺级）消息协议与结构化卡片类型定义。
 */
import type { AfterSaleType } from './after-sales'

export type AssistantShop = { shopId: string; shopName: string }
// 多笔订单待顾客点选消歧时的候选卡片数据
export type OrderChoice = AssistantShop & { orderNumber: string; label: string }
type ActionLink = { kind: 'order' | 'after-sale'; orderNumber: string }
// RAG 知识库或平台/店铺政策引用来源
type Citation = { title: string; source: string; shopId?: string; versionId?: string }
// 敏感写操作（取消订单 / 发起售后）的二次确认草稿卡片，含过期时间戳与执行后结果关联 ID
export type ActionDraftCard = {
  draftId: string; kind: 'cancel_order' | 'after_sale'; orderNumber: string; shopName: string; itemSummary: string
  afterSaleType: AfterSaleType | null; refundCents: number; reason: string; description: string | null
  status: 'pending' | 'confirmed' | 'cancelled' | 'expired'; expiresAt: number; resultRefId: string | null; refundSucceeded?: boolean
}
// 单条智能客服消息：pending 表示流式生成或后台处理中，handoffThreadId 记录已转接的人工会话 ID
export type AssistantMessage = {
  id: number; requestId: string; sender: 'customer' | 'agent'; status: 'pending' | 'completed' | 'failed'
  text: string; orderNumber: string | null; handoffThreadId: string | null; sentAt: number
  payload: { orderChoices: OrderChoice[]; shopChoices: AssistantShop[]; actionLinks: ActionLink[];
    citations: Citation[]; fallbackHandoff: boolean; actionDraft?: ActionDraftCard } | null
}
export type AssistantThread = { id: string; shopId?: string | null }
// 店铺客服状态：open 表示店铺营业可接人工，enabled 表示店铺开启了 AI 智能客服
export type AssistantShopStatus = AssistantShop & { open: boolean; enabled: boolean }
export type AssistantConversation = AssistantThread & { title: string | null; updatedAt: number }
export type AssistantPage = { thread: AssistantThread | null; messages: AssistantMessage[]; older: boolean; busy: boolean }
// 提问请求体：携带幂等 requestId，以及当前聚焦订单/点选消歧订单/关联商品上下文
export type AssistantSend = { requestId: string; text: string; focusedOrderNumber?: string; selectedOrderNumber?: string; threadId?: string; productId?: string }
// 转接人工请求体：携带幂等 requestId 及触发转接的原始提问 requestId
export type AssistantTransfer = { requestId: string; shopId: string; orderNumber?: string; originalRequestId?: string; threadId?: string; productId?: string }
