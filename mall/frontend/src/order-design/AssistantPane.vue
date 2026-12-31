<script setup lang="ts">
/**
 * 智能客服主交互面板（同时承载平台总客服、店铺专属智能客服，以及转人工后的同窗内嵌人工会话）。
 * 核心机制：
 * 1. 双通道合一：通过 useAssistantChat 管理 AI 流式问答，通过 useSupportChat（conversationOnly 模式）管理转接后的人工消息，
 *    当 inlineThreadId 激活时，底部输入框（composerDraft）与顶栏状态无缝切换至对应店铺人工会话，并持久化到 sessionStorage；
 * 2. 上下文挂载：从订单或商品详情进入时自动加载关联 OrderView / 商品摘要，随提问传递给后端 Agent；
 * 3. 结构化交互：支持订单消歧点选（selectOrder）、店铺选择转人工（transfer）、二次确认动作卡片（AssistantActionCard）及失败重试；
 * 4. 智能滚动：区分向上加载历史（保持视口锚点）、用户在底部/刚发消息（自动滚底）与浏览上文时来新消息（浮现“有新消息”按钮）。
 */
import { sendMessageOnEnter } from './message-shortcuts'
import { computed, nextTick, onMounted, shallowRef, useTemplateRef, watch } from 'vue'
import type { PublicShopSummary, SessionCsrf } from '../product-api'
import { loadPublicProduct } from '../design-p0/live-api'
import { ordersHref, shopHref } from '../design-p0/routes'
import type { AssistantMessage, OrderChoice } from './assistant'
import { loadOrder, loadSupportMessages, OrderRequestError } from './live-api'
import { dateTime, type OrderView } from './model'
import { referenceHref, referenceNames, type SupportEntry, type SupportThread } from './support'
import { useAssistantChat } from './useAssistantChat'
import { useSupportChat } from './useSupportChat'
import AssistantMessageBody from './AssistantMessageBody.vue'
import AssistantActionCard from './AssistantActionCard.vue'

const props = defineProps<{ session: SessionCsrf; shopEntry?: SupportEntry; shops: PublicShopSummary[]; active: boolean }>()
const emit = defineEmits<{ list: []; handoff: [] }>()
const shopId = props.shopEntry?.shopId
const reference = props.shopEntry?.reference
const chat = useAssistantChat(props.session, shopId)
const shopName = computed(() => chat.shop.value?.shopName ?? props.shops.find(shop => shop.id === shopId)?.name)
const assistantName = computed(() => shopId ? (shopName.value ?? '店铺') + '智能客服' : '星河智能客服')
const shopUnavailable = computed(() => !!shopId && !chat.shop.value?.enabled)
const {
  conversations, threadId, messages, older, busy, sending, transferring, changing, loading, pending, error,
  failedSend, optimisticUser, streamingMessageId, streamingText, streamingStatus,
} = chat
// 当前内嵌展开的人工客服会话 ID；非空时面板处于“内嵌人工客服”模式，为空时处于“智能客服”模式
const inlineThreadId = shallowRef<string>()
const human = useSupportChat('customer', props.session, undefined, undefined,
  () => props.active && !!inlineThreadId.value, { conversationOnly: true, pollInterval: 5000 })
const { selected: humanThread, messages: humanMessages, older: humanOlder, loading: humanLoading,
  busy: humanSending, syncing: humanSyncing, error: humanError, syncWarning: humanSyncWarning } = human
const draft = shallowRef('')
// 统一双向绑定草稿：根据是否处于内嵌人工模式自动路由到人工草稿或 AI 提问草稿
const composerDraft = computed({
  get: () => inlineThreadId.value ? human.draft.value : draft.value,
  set: text => { if (inlineThreadId.value) human.draft.value = text; else draft.value = text },
})
const focused = shallowRef<OrderView>()
const focusedProduct = shallowRef<{ id: string; name: string }>()
const contextLoading = shallowRef(!!reference)
const contextError = shallowRef('')
const inlineError = shallowRef('')
const showTransfer = shallowRef(false)
const transferShop = shallowRef('')
const transferOrigin = shallowRef<string>()
const log = useTemplateRef<HTMLDivElement>('log')
const showScrollBottom = shallowRef(false)
const hasUnreadBelow = shallowRef(false)
const composer = useTemplateRef<HTMLTextAreaElement>('composer')
const deleteDialog = useTemplateRef<HTMLDialogElement>('deleteDialog')
const deletion = shallowRef<{ id: string; human?: SupportThread }>()
const assistantBlocked = computed(() => sending.value || busy.value || transferring.value
  || changing.value || loading.value || contextLoading.value || shopUnavailable.value)
const conversationBlocked = computed(() => sending.value || transferring.value || changing.value || humanSending.value)
const humanReady = computed(() => humanThread.value?.id === inlineThreadId.value
  && humanThread.value?.enabled && humanThread.value.status !== 'closed')
const blocked = computed(() => inlineThreadId.value
  ? !humanReady.value || humanSending.value || humanSyncing.value || humanLoading.value
  : assistantBlocked.value)
// 按平台/店铺作用域隔离记忆上次展开的内嵌人工会话 ID，刷新后自动恢复现场
const storageKey = 'xinghe:assistant-inline-thread' + (shopId ? ':' + shopId : '')

// 根据当前聚焦上下文（指定订单 / 指定店铺及商品 / 平台全局）动态推荐快捷提问卡片
const quickPrompts = computed(() => focused.value
  ? [
      { title: '这笔订单发货了吗？', hint: '查询当前状态与运单信息', text: '这笔订单发货了吗？' },
      { title: '可以申请售后或取消吗？', hint: '核对取消与售后资格', text: '这笔订单可以申请售后或取消吗？' },
      { title: '查看商品规格与明细', hint: '确认所购款式和数量', text: '这笔订单里面是什么商品和规格？' },
      { title: '转接店铺人工客服', hint: `联系 ${focused.value.shopName}`, text: `帮我转接 ${focused.value.shopName} 人工客服` },
    ]
  : shopId
    ? [
        ...(focusedProduct.value ? [{ title: '查看当前商品规格', hint: '查询该商品的公开资料', text: '这款商品有哪些规格和款式？' }] : []),
        { title: '查看本店订单', hint: '查询您在本店的订单', text: '我的订单有哪些？' },
        { title: '店里一般多久发货？', hint: '咨询发货说明', text: '店里一般多久发货？' },
      ]
    : [
      { title: '查看我的订单', hint: '按状态汇总名下订单', text: '我的订单有哪些？' },
      { title: '最近一单发货了吗？', hint: '查询发货进度与承运商', text: '我最近一笔订单发货了吗？' },
      { title: '七天无理由退货条件', hint: '了解平台退换货政策', text: '七天无理由退货有什么条件？' },
      { title: '发票怎么申请？', hint: '查看电子发票开具说明', text: '发票怎么开？' },
    ])

type ParsedOrderChoice = {
  items: string
  shortId: string
  status: string
  tone: 'pending' | 'shipped' | 'completed' | 'cancelled' | ''
}

const statusToneMap: Record<string, ParsedOrderChoice['tone']> = {
  待发货: 'pending',
  已发货: 'shipped',
  已完成: 'completed',
  已取消: 'cancelled',
}

// 拆解后端组装的“商品摘要 · 短单号 · 状态”候选标签，用于卡片高亮着色展示
function parseOrderChoice(choice: OrderChoice): ParsedOrderChoice {
  const parts = choice.label.split(' · ')
  if (parts.length >= 3) {
    const status = parts[parts.length - 1].trim()
    const shortId = parts[parts.length - 2].trim()
    const items = parts.slice(0, -2).join(' · ').trim()
    return { items, shortId, status, tone: statusToneMap[status] ?? '' }
  }
  return { items: choice.label, shortId: choice.orderNumber.slice(0, 8), status: '', tone: '' }
}

function rememberThread(id?: string) {
  try {
    if (id) sessionStorage.setItem(storageKey, id)
    else sessionStorage.removeItem(storageKey)
  } catch { /* Chat stays usable when storage is unavailable. */ }
}

function rememberedThread() {
  try { return sessionStorage.getItem(storageKey) } catch { return null }
}

defineExpose({
  refresh: () => {
    void chat.refresh()
    if (inlineThreadId.value) void human.sync({ manual: true })
  },
  showAssistant,
  openConversation: selectConversation,
  conversations,
  currentConversationId: threadId,
  conversationBlocked,
  humanSending,
})

// 若 URL 携带关联订单或商品参数，挂载时预加载业务对象作为提问上下文横幅展示
onMounted(async () => {
  if (!reference || !shopId) return
  try {
    if (reference.kind === 'order') {
      const order = await loadOrder('customer', reference.id)
      if (order.shopId !== shopId) throw new Error('订单与当前店铺不匹配。')
      focused.value = order
    } else if (reference.kind === 'product') {
      const product = await loadPublicProduct(shopId, reference.id)
      if (!product) throw new Error('商品暂不可用。')
      focusedProduct.value = { id: product.id, name: product.name }
    }
  } catch {
    contextError.value = '无法打开关联内容。您仍可以咨询当前店铺。'
  } finally { contextLoading.value = false }
})

function syncScrollIndicator() {
  const area = log.value
  if (!area) {
    showScrollBottom.value = false
    hasUnreadBelow.value = false
    return
  }
  const distance = area.scrollHeight - area.scrollTop - area.clientHeight
  const away = distance > 110
  showScrollBottom.value = away
  if (!away) hasUnreadBelow.value = false
}

function scrollToBottom() {
  const area = log.value
  if (!area) return
  hasUnreadBelow.value = false
  showScrollBottom.value = false
  area.scrollTo({ top: area.scrollHeight, behavior: 'smooth' })
}

// 统一监听 AI 消息、内嵌人工消息、乐观气泡与流式增量文本，维护平滑滚动体验
watch([messages, humanMessages, optimisticUser, streamingText], ([next, nextHuman, nextOpt, nextStream], [previous, previousHuman, prevOpt, prevStream]) => {
  const area = log.value
  if (!area) return
  const prepended = (next[0] && previous[0] && next[0].id < previous[0].id)
    || (nextHuman[0] && previousHuman[0] && nextHuman[0].id < previousHuman[0].id)
  const height = area.scrollHeight
  const atEnd = height - area.scrollTop - area.clientHeight < 100
  const justSent = (!!nextOpt && !prevOpt)
    || (nextHuman.at(-1)?.sender === 'customer' && nextHuman.at(-1)?.id !== previousHuman.at(-1)?.id)
  const streaming = nextStream.length > prevStream.length
  const appended = !prepended && (
    next.length > previous.length
    || nextHuman.length > previousHuman.length
    || next.at(-1)?.status !== previous.at(-1)?.status
    || streaming
  )
  void nextTick(() => {
    if (prepended) {
      // 加载更早历史后补偿高度差，避免阅读位置跳动
      area.scrollTop += area.scrollHeight - height
      syncScrollIndicator()
    } else if (atEnd || justSent || (!previous.length && !previousHuman.length)) {
      area.scrollTop = area.scrollHeight
      showScrollBottom.value = false
      hasUnreadBelow.value = false
    } else if (appended) {
      // 用户上翻阅读历史时底部到达新消息，弹出悬浮“有新消息”胶囊提示
      showScrollBottom.value = true
      hasUnreadBelow.value = true
    } else {
      syncScrollIndicator()
    }
  })
})

// 首次加载完消息后，若 sessionStorage 记录了当前对话关联的人工会话，则自动恢复进入内嵌人工视图
let restored = !!reference
watch([loading, () => props.active], ([pendingLoad, active]) => {
  if (!active) return
  if (inlineThreadId.value) void human.sync({ manual: true })
  if (restored || pendingLoad) return
  restored = true
  const saved = rememberedThread()
  if (saved && messages.value.some(message => message.handoffThreadId === saved)) void openHuman(saved)
}, { immediate: true })

// 在当前面板底部无缝切入指定人工客服会话，必要时将 AI 输入框中未发出的草稿迁移过去
async function openHuman(id: string, known?: SupportThread, focus = false) {
  if (humanSending.value || (inlineThreadId.value === id && !inlineError.value)) return
  human.reset()
  inlineThreadId.value = id
  inlineError.value = ''
  showTransfer.value = false
  rememberThread(id)
  try {
    const thread = known ?? (await loadSupportMessages('customer', props.session, id)).thread
    if (inlineThreadId.value !== id) return
    if (shopId && thread.shopId !== shopId) throw new Error('人工会话与当前店铺不匹配。')
    await human.open(thread)
    if (inlineThreadId.value !== id) return
    if (focus && draft.value) {
      human.draft.value = draft.value
      draft.value = ''
    }
    await nextTick()
    if (log.value) log.value.scrollTop = log.value.scrollHeight
    if (focus && props.active) composer.value?.focus({ preventScroll: true })
  } catch (cause) {
    if (inlineThreadId.value === id) {
      inlineError.value = cause instanceof OrderRequestError && cause.status === 404
        ? '该人工对话已不可查看。'
        : cause instanceof Error ? cause.message : '暂时无法读取人工会话。'
    }
  }
}

function showAssistant() {
  if (humanSending.value) return
  restored = true
  if (inlineThreadId.value) void backToAssistant()
  else rememberThread()
}

// 退出内嵌人工模式，切回智能客服对话并清理记忆的 inlineThreadId
async function backToAssistant() {
  const id = inlineThreadId.value
  inlineThreadId.value = undefined
  inlineError.value = ''
  human.reset()
  rememberThread()
  await nextTick()
  if (id && log.value) log.value.scrollTop = log.value.scrollHeight
  composer.value?.focus({ preventScroll: true })
}

// 发送 AI 提问；若 Agent 判定需自动转人工并返回 handoffThread，则自动切入内嵌人工对话并通知父工作台刷新列表
async function sendText(text: string, restoreOnFailure = false) {
  const trimmed = text.trim()
  if (!trimmed || assistantBlocked.value || inlineThreadId.value) return
  const receipt = await chat.send(trimmed, focused.value?.number, undefined, false, focusedProduct.value?.id)
  if (!receipt) {
    if (restoreOnFailure && !draft.value && !failedSend.value) draft.value = trimmed
    return
  }
  if (receipt.handoffThread) {
    await openHuman(receipt.handoffThread.id, receipt.handoffThread, true)
    emit('handoff')
  }
}

async function retryLastSend() {
  if (assistantBlocked.value || inlineThreadId.value) return
  const receipt = await chat.retry()
  if (!receipt) return
  if (receipt.handoffThread) {
    await openHuman(receipt.handoffThread.id, receipt.handoffThread, true)
    emit('handoff')
  }
}

function originalQuestion(message: AssistantMessage) {
  return messages.value.find(entry => entry.sender === 'customer' && entry.requestId === message.requestId)
}

async function retryFailedMessage(message: AssistantMessage) {
  if (assistantBlocked.value || inlineThreadId.value) return
  const question = originalQuestion(message)
  if (!question?.text.trim()) return
  const receipt = await chat.send(question.text, question.orderNumber ?? focused.value?.number, undefined, true, focusedProduct.value?.id)
  if (!receipt) return
  if (receipt.handoffThread) {
    await openHuman(receipt.handoffThread.id, receipt.handoffThread, true)
    emit('handoff')
  }
}

async function sendDraft() {
  if (blocked.value) return
  if (inlineThreadId.value) {
    await human.send()
    return
  }
  const text = draft.value.trim()
  if (!text) return
  draft.value = ''
  await sendText(text, true)
}

// 点选候选订单卡片：若同时附带店铺选择则为跨店转人工选单，否则携带原问题与选定单号继续追问 AI
async function selectOrder(message: AssistantMessage, choice: OrderChoice) {
  if (message.payload?.shopChoices.length) {
    await transfer(choice.shopId, message.requestId, choice.orderNumber)
    return
  }
  const original = messages.value.find(entry => entry.sender === 'customer' && entry.requestId === message.requestId)
  const receipt = await chat.send(original?.text ?? '查看订单详情', focused.value?.number, choice.orderNumber)
  if (!receipt) return
  focused.value = undefined
  if (receipt.handoffThread) {
    await openHuman(receipt.handoffThread.id, receipt.handoffThread, true)
    emit('handoff')
  }
}

// 点击“转人工客服”：店铺客服下直接转接本店，平台总客服下展开店铺选择栏
function chooseShop(requestId?: string) {
  const origin = requestId ?? pending.value?.requestId
  if (shopId) {
    void transfer(shopId, origin, focused.value?.number, focusedProduct.value?.id)
    return
  }
  transferOrigin.value = origin
  transferShop.value = ''
  showTransfer.value = true
}

async function transfer(targetShop: string, origin?: string, order?: string, productId?: string) {
  if (shopId && targetShop !== shopId) return
  const result = await chat.handoff({ shopId: targetShop, originalRequestId: origin, orderNumber: order, productId })
  if (!result) return
  await openHuman(result.id, result, true)
  emit('handoff')
}

async function confirmTransfer() {
  if (!transferShop.value) return
  const number = focused.value?.shopId === transferShop.value ? focused.value.number : undefined
  await transfer(transferShop.value, transferOrigin.value, number)
}

function clearDraft() {
  focused.value = undefined
  focusedProduct.value = undefined
  draft.value = ''
  showTransfer.value = false
}

async function selectConversation(id: string) {
  if (conversationBlocked.value) return
  if (inlineThreadId.value) await backToAssistant()
  if (await chat.open(id)) clearDraft()
}

async function openConversation(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  await selectConversation(id)
}

async function startConversation() {
  if (await chat.create()) {
    clearDraft()
    await nextTick()
    composer.value?.focus({ preventScroll: true })
  }
}

function askToDelete() {
  const human = inlineThreadId.value ? humanThread.value : undefined
  const id = human?.id ?? threadId.value
  if (!id) return
  deletion.value = { id, human }
  deleteDialog.value?.showModal()
}

async function deleteConversation() {
  deleteDialog.value?.close()
  const current = deletion.value
  if (!current) return
  if (current.human) {
    if (await human.remove(current.human)) {
      await backToAssistant()
      emit('handoff')
    }
  } else if (await chat.remove(current.id)) {
    clearDraft()
    await nextTick()
    composer.value?.focus({ preventScroll: true })
  }
}
</script>

<template>
  <section class="assistant-pane" :aria-label="assistantName">
    <header class="assistant-head">
      <div class="assistant-title">
        <button type="button" class="button secondary small-btn assistant-back" @click="emit('list')">店铺会话</button>
        <span class="assistant-badge" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="16" height="16"><path d="M12 2c1.1 6.2 3.8 8.9 10 10-6.2 1.1-8.9 3.8-10 10-1.1-6.2-3.8-8.9-10-10 6.2-1.1 8.9-3.8 10-10Z" fill="currentColor" /></svg>
        </span>
        <div class="assistant-heading">
          <h2>{{ inlineThreadId && humanThread ? humanThread.shopName : assistantName }}</h2>
          <span class="assistant-subtitle">
            <i class="assistant-dot" :class="{ muted: inlineThreadId && humanThread ? (!humanThread.enabled || humanThread.status === 'closed') : shopUnavailable }" aria-hidden="true"></i>
            <template v-if="inlineThreadId && humanThread">
              {{ humanThread.status === 'closed' ? '人工会话已结束' : humanThread.enabled ? '已转接店铺人工客服' : '店铺当前无法接收新消息' }}
            </template>
            <template v-else-if="shopId">{{ shopUnavailable ? '店铺智能客服暂不可用' : '在线 · 可查本店订单、咨询政策' }}</template>
            <template v-else>在线 · 可查订单、售后与平台政策</template>
          </span>
        </div>
      </div>
      <div class="assistant-actions">
        <template v-if="inlineThreadId">
          <button type="button" class="button secondary small-btn" :disabled="humanSending" @click="backToAssistant">返回智能客服</button>
          <button v-if="humanThread" type="button" class="text assistant-delete" :disabled="humanSending || humanLoading || humanSyncing" @click="askToDelete">删除对话</button>
        </template>
        <template v-else>
          <button type="button" class="button secondary small-btn" aria-label="新增智能客服对话" :disabled="sending || transferring || changing || shopUnavailable" @click="startConversation">新增对话</button>
          <button type="button" class="button secondary small-btn" :disabled="transferring || changing || (!!shopId && (!chat.shop.value?.open || contextLoading))" @click="chooseShop()">{{ shopId ? '转本店人工' : '转人工客服' }}</button>
          <button v-if="threadId" type="button" class="text assistant-delete" :disabled="assistantBlocked" @click="askToDelete">删除对话</button>
        </template>
      </div>
    </header>

    <div v-if="conversations.length && !inlineThreadId" class="assistant-subbar assistant-mobile-threads">
      <label class="assistant-conversations">
        <span>历史对话</span>
        <select :value="threadId ?? ''" :disabled="sending || transferring || changing" @change="openConversation">
          <option v-for="thread in conversations" :key="thread.id" :value="thread.id">
            {{ thread.title?.replace(/\s+/g, ' ').trim() || '新对话' }} · {{ dateTime(thread.updatedAt) }}
          </option>
        </select>
      </label>
    </div>

    <div v-if="focused && !inlineThreadId" class="assistant-context">
      <a :href="'/orders.html' + ordersHref(focused.number)">
        <span class="context-tag">当前订单</span>
        {{ focused.shopName }} · {{ focused.itemName }}
      </a>
      <button type="button" class="text" @click="focused = undefined">移除</button>
    </div>

    <div v-if="focusedProduct && shopId && !inlineThreadId" class="assistant-context">
      <a :href="'/index.html' + shopHref(shopId, focusedProduct.id)">
        <span class="context-tag">当前商品</span>{{ focusedProduct.name }}
      </a>
      <button type="button" class="text" @click="focusedProduct = undefined">移除</button>
    </div>
    <p v-if="shopUnavailable && chat.shop.value?.open && !inlineThreadId" class="assistant-banner" role="status">店铺智能客服暂未开启，可以转本店人工。</p>
    <p v-if="chat.shop.value && !chat.shop.value.open && !inlineThreadId" class="assistant-banner" role="status">店铺当前无法接收新消息，您可以查看历史。</p>
    <p v-if="contextError" class="assistant-banner" role="status">{{ contextError }}</p>
    <div v-if="error && !inlineThreadId" class="assistant-banner assistant-error" role="alert">
      <span>{{ error }}</span>
      <button v-if="failedSend" type="button" class="retry-inline-btn" :disabled="assistantBlocked" @click="retryLastSend">重试</button>
    </div>

    <form v-if="showTransfer" class="assistant-transfer" @submit.prevent="confirmTransfer">
      <label>选择店铺
        <select v-model="transferShop" required :disabled="transferring">
          <option value="" disabled>请选择要联系的店铺</option>
          <option v-for="shop in shops" :key="shop.id" :value="shop.id">{{ shop.name }}</option>
        </select>
      </label>
      <button type="submit" class="button primary small-btn" :disabled="!transferShop || transferring">确认转接</button>
      <button type="button" class="text" @click="showTransfer = false">取消</button>
    </form>

    <div class="assistant-log-wrap">
      <div ref="log" class="assistant-log" aria-label="智能客服消息历史" tabindex="0" @scroll="syncScrollIndicator">
      <p v-if="loading && !messages.length && !optimisticUser" class="assistant-state" role="status">正在读取消息…</p>
      <button v-if="older" type="button" class="button secondary small-btn assistant-earlier" :disabled="loading" @click="chat.earlier">加载更早消息</button>

      <div v-if="!loading && !messages.length && !optimisticUser" class="assistant-welcome">
        <span class="welcome-mark" aria-hidden="true">
          <svg viewBox="0 0 28 28" width="22" height="22"><path d="M14 2c1.3 7.4 4.6 10.7 12 12-7.4 1.3-10.7 4.6-12 12-1.3-7.4-4.6-10.7-12-12 7.4-1.3 10.7-4.6 12-12Z" fill="currentColor" /></svg>
        </span>
        <h3>您好，有什么可以帮您？</h3>
        <p>{{ focused ? `已关联「${focused.shopName}」的订单，可直接点选下方常见问题或自由提问。` : shopId ? '可以帮您查询本店订单与政策，或转接店铺人工。' : '可以帮您查询订单进度、核对售后条件、解答平台政策，或一键转接店铺人工。' }}</p>
        <div class="quick-grid">
          <button v-for="item in quickPrompts" :key="item.title" type="button" class="quick-chip"
            :disabled="assistantBlocked" @click="sendText(item.text)">
            <strong>{{ item.title }}</strong>
            <span>{{ item.hint }}</span>
          </button>
        </div>
      </div>

      <article v-for="message in messages" :key="message.id" class="assistant-message" :class="{ own: message.sender === 'customer' }">
        <span v-if="message.sender === 'agent'" class="msg-avatar" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="14" height="14"><path d="M12 2c1.1 6.2 3.8 8.9 10 10-6.2 1.1-8.9 3.8-10 10-1.1-6.2-3.8-8.9-10-10 6.2-1.1 8.9-3.8 10-10Z" fill="currentColor" /></svg>
        </span>
        <div class="msg-col">
          <p class="assistant-meta">
            <strong>{{ message.sender === 'customer' ? '您' : assistantName }}</strong>
            <time>{{ dateTime(message.sentAt) }}</time>
          </p>
          <div class="assistant-bubble">
            <template v-if="message.status === 'pending'">
              <div v-if="streamingMessageId === message.id && streamingText" class="streaming-wrap">
                <AssistantMessageBody :text="streamingText" />
                <span class="stream-cursor" aria-hidden="true"></span>
              </div>
              <div v-else class="thinking-row" role="status">
                <span class="thinking-dots" aria-hidden="true"><i></i><i></i><i></i></span>
                <span>{{ (streamingMessageId === message.id && streamingStatus) || '正在为您查询…' }}</span>
              </div>
            </template>
            <AssistantMessageBody v-else-if="message.sender === 'agent'" :text="message.text" />
            <p v-else>{{ message.text }}</p>

            <div v-if="(message.status === 'failed' && !inlineThreadId && !message.handoffThreadId && originalQuestion(message)) || (message.payload && (message.payload.orderChoices.length || message.payload.shopChoices.length || message.payload.actionLinks.length || message.payload.actionDraft || message.payload.citations.length || (message.payload.fallbackHandoff && !inlineThreadId && !message.handoffThreadId && !message.payload.shopChoices.length)))" class="assistant-cards">
              <div v-if="message.payload?.orderChoices.length" class="order-card-list">
                <button v-for="choice in message.payload.orderChoices" :key="choice.orderNumber" type="button" class="order-choice-card"
                  :disabled="assistantBlocked || !!inlineThreadId || !!message.handoffThreadId" @click="selectOrder(message, choice)">
                  <span class="order-choice-main">
                    <span class="order-choice-top">
                      <strong>{{ parseOrderChoice(choice).items }}</strong>
                      <span v-if="parseOrderChoice(choice).status" class="choice-status" :class="parseOrderChoice(choice).tone">{{ parseOrderChoice(choice).status }}</span>
                    </span>
                    <span class="order-choice-sub">{{ choice.shopName }} · 单号 {{ parseOrderChoice(choice).shortId }}</span>
                  </span>
                  <span class="order-choice-arrow" aria-hidden="true">›</span>
                </button>
              </div>

              <div v-if="message.payload?.shopChoices.length" class="shop-card-list">
                <button v-for="shop in message.payload.shopChoices" :key="shop.shopId" type="button" class="shop-choice-card"
                  :disabled="transferring || !!inlineThreadId || !!message.handoffThreadId" @click="transfer(shop.shopId, message.requestId)">
                  <span>联系 {{ shop.shopName }}</span>
                  <span class="order-choice-arrow" aria-hidden="true">›</span>
                </button>
              </div>

              <AssistantActionCard v-if="message.payload?.actionDraft" :key="message.payload.actionDraft.draftId"
                :card="message.payload.actionDraft" :session="props.session" />
              <div v-if="message.payload?.actionLinks.length" class="action-pill-row">
                <a v-for="action in message.payload.actionLinks" :key="action.kind + action.orderNumber" class="action-pill"
                  :href="'/orders.html' + (action.kind === 'after-sale' ? '?afterSale=1' : '') + ordersHref(action.orderNumber)">
                  {{ action.kind === 'after-sale' ? '前往订单售后' : '查看订单详情' }}
                  <span aria-hidden="true">↗</span>
                </a>
              </div>

              <div v-if="message.payload?.citations.length" class="citation-row">
                <span v-for="citation in message.payload.citations" :key="citation.source + citation.title" class="citation-chip">
                  <svg viewBox="0 0 16 16" width="12" height="12" aria-hidden="true"><path d="M4 1.75h5.25L12.5 5v9.25H4V1.75Zm5 .75v3h2.75" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linejoin="round" /></svg>
                  {{ citation.shopId || citation.source === '平台政策' ? citation.source : '政策来源' }} · {{ citation.title }}
                </span>
              </div>

              <div v-if="(message.status === 'failed' && !inlineThreadId && !message.handoffThreadId && originalQuestion(message)) || (message.payload?.fallbackHandoff && !inlineThreadId && !message.handoffThreadId && !message.payload?.shopChoices.length)" class="fallback-actions">
                <button v-if="message.status === 'failed' && !inlineThreadId && !message.handoffThreadId && originalQuestion(message)"
                  type="button" class="button primary small-btn" :disabled="assistantBlocked" @click="retryFailedMessage(message)">重试</button>
                <button v-if="message.payload?.fallbackHandoff && !inlineThreadId && !message.handoffThreadId && !message.payload?.shopChoices.length"
                  type="button" class="button secondary small-btn fallback-handoff" @click="chooseShop(message.requestId)">{{ shopId ? '转本店人工' : '选择店铺转人工' }}</button>
              </div>
            </div>

            <button v-if="message.handoffThreadId && message.handoffThreadId !== inlineThreadId" type="button" class="button secondary small-btn assistant-human"
              :disabled="humanSending || assistantBlocked" @click="openHuman(message.handoffThreadId)">查看人工会话</button>
          </div>
        </div>
      </article>

      <!-- 本地乐观发送气泡：在 SSE start 帧返回前即时反馈用户提问与思考动画 -->
      <template v-if="optimisticUser">
        <article class="assistant-message own">
          <div class="msg-col">
            <p class="assistant-meta"><strong>您</strong><time>{{ dateTime(optimisticUser.sentAt) }}</time></p>
            <div class="assistant-bubble"><p>{{ optimisticUser.text }}</p></div>
          </div>
        </article>
        <article class="assistant-message">
          <span class="msg-avatar" aria-hidden="true">
            <svg viewBox="0 0 24 24" width="14" height="14"><path d="M12 2c1.1 6.2 3.8 8.9 10 10-6.2 1.1-8.9 3.8-10 10-1.1-6.2-3.8-8.9-10-10 6.2-1.1 8.9-3.8 10-10Z" fill="currentColor" /></svg>
          </span>
          <div class="msg-col">
            <p class="assistant-meta"><strong>{{ assistantName }}</strong></p>
            <div class="assistant-bubble">
              <div class="thinking-row" role="status">
                <span class="thinking-dots" aria-hidden="true"><i></i><i></i><i></i></span>
                <span>{{ streamingStatus || '正在思考…' }}</span>
              </div>
            </div>
          </div>
        </article>
      </template>

      <!-- 同窗内嵌人工客服消息区：转接人工后直接在当前滚动流底部衔接展示 -->
      <section v-if="inlineThreadId" class="assistant-human-history" aria-label="人工会话消息">
        <p class="assistant-human-status" role="status">
          <template v-if="humanThread?.id === inlineThreadId">
            {{ humanThread.shopName }} · {{ humanThread.status === 'closed' ? '人工会话已结束' : humanThread.enabled ? '人工客服已接入' : '店铺当前无法接收新消息' }}
          </template>
          <template v-else-if="!inlineError">正在连接人工客服…</template>
        </p>
        <p v-if="inlineError || humanError || humanSyncWarning" class="assistant-banner assistant-error" role="alert">
          {{ inlineError || humanError || humanSyncWarning }}
          <button v-if="inlineError" type="button" class="text" @click="openHuman(inlineThreadId)">重试</button>
        </p>
        <button v-if="humanOlder" type="button" class="button secondary small-btn assistant-earlier" :disabled="humanLoading || humanSyncing" @click="human.earlier">加载更早人工消息</button>
        <article v-for="message in humanMessages" :key="message.id" class="assistant-message" :class="{ own: message.sender === 'customer' }">
          <div class="msg-col">
            <p class="assistant-meta"><strong>{{ message.sender === 'customer' ? '您' : humanThread?.shopName || '人工客服' }}</strong><time>{{ dateTime(message.sentAt) }}</time></p>
            <div class="assistant-bubble">
              <p>{{ message.text }}</p>
              <a v-if="message.reference && humanThread" class="assistant-reference"
                :href="referenceHref(message.reference, humanThread.shopId, 'customer')">
                {{ referenceNames[message.reference.kind] }} · {{ message.reference.label }}
              </a>
            </div>
          </div>
        </article>
      </section>
      </div>
      <Transition name="scroll-fab">
        <button v-if="showScrollBottom" type="button" class="scroll-bottom-btn" :class="{ highlight: hasUnreadBelow }"
          aria-label="回到聊天底部" @click="scrollToBottom">
          <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true"><path d="M8 3.25v9.5m0 0L4.25 9m3.75 3.75L11.75 9" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" /></svg>
          <span>{{ hasUnreadBelow ? '有新消息' : '回到底部' }}</span>
        </button>
      </Transition>
    </div>

    <form class="assistant-compose" @submit.prevent="sendDraft">
      <div class="assistant-input-box" :class="{ disabled: !!inlineThreadId && !humanReady }">
        <textarea ref="composer" v-model="composerDraft" @keydown.enter="sendMessageOnEnter" rows="2" maxlength="500"
          :aria-label="inlineThreadId ? '给人工客服发消息' : '向智能客服提问'"
          :disabled="inlineThreadId ? !humanReady : shopUnavailable" :placeholder="inlineThreadId ? '给人工客服发消息…' : '输入您想咨询的问题，例如：我的订单发货了吗？'" />
        <div class="compose-foot">
          <span class="compose-hint">Enter 发送 · Shift+Enter 换行</span>
          <div class="compose-right">
            <small class="compose-count">{{ composerDraft.length }} / 500</small>
            <button type="submit" class="button primary send-btn" :disabled="!composerDraft.trim() || blocked">
              {{ sending || humanSending ? '回复中…' : '发送' }}
            </button>
          </div>
        </div>
      </div>
    </form>

    <dialog ref="deleteDialog" class="assistant-delete-dialog" aria-labelledby="assistant-delete-title">
      <h2 id="assistant-delete-title">删除对话</h2>
      <p>{{ deletion?.human ? '这段对话将从你的列表移除。对方再次发送消息时，你会看到新消息。' : '这段对话及其消息将从智能客服历史中移除。' }}</p>
      <div class="assistant-actions">
        <button type="button" class="button secondary" autofocus @click="deleteDialog?.close()">返回</button>
        <button type="button" class="button secondary assistant-delete" @click="deleteConversation">确认删除</button>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
.assistant-pane { display: flex; flex-direction: column; min-width: 0; min-height: 0; background: #fff; }
.assistant-pane > :not(.assistant-log-wrap) { flex-shrink: 0; }
.assistant-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: nowrap; padding: 11px 16px; border-bottom: 1px solid var(--chat-line); background: #fff; }
.assistant-title { display: flex; align-items: center; gap: 8px; min-width: 0; flex: 1; }
.assistant-actions { display: flex; align-items: center; gap: 7px; flex: 0 0 auto; flex-wrap: wrap; }
.assistant-badge { display: grid; place-items: center; width: 32px; height: 32px; flex: 0 0 auto; border-radius: 9px; background: #edf3ff; color: #2856bd; border: 1px solid #d9e5fc; }
.assistant-heading { display: grid; gap: 1px; min-width: 0; }
.assistant-head h2 { margin: 0; font-size: 16px; line-height: 1.3; color: #142540; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.assistant-subtitle { display: inline-flex; align-items: center; gap: 5px; font-size: 12px; color: var(--chat-muted); line-height: 1.3; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.assistant-dot { width: 7px; height: 7px; flex: 0 0 auto; border-radius: 50%; background: #2f9b69; display: inline-block; }
.assistant-dot.muted { background: #94a3b8; }
.small-btn { min-height: 33px; padding: 5px 10px; font-size: 13px; white-space: nowrap; }
.assistant-back { display: none; }

.assistant-subbar { display: none; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; padding: 7px 16px; border-bottom: 1px solid #edf2f8; background: #fafcff; }
.assistant-conversations { display: flex; align-items: center; gap: 8px; min-width: 0; flex: 1; color: var(--chat-muted); font-size: 12px; }
.assistant-conversations span { flex: 0 0 auto; }
.assistant-conversations select { min-width: 0; max-width: min(100%, 26rem); flex: 1; min-height: 30px; padding: 3px 8px; border: 1px solid #d5e0f0; border-radius: 6px; font-size: 13px; color: var(--chat-ink); background: #fff; }
.assistant-delete { color: #9a3940; font-size: 12px; font-weight: 550; }
.assistant-delete:disabled { opacity: .45; }

.assistant-context, .assistant-transfer { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; padding: 8px 16px; border-bottom: 1px solid var(--chat-line); background: #f2f6fe; font-size: 13px; overflow-wrap: anywhere; }
.assistant-context a { display: inline-flex; align-items: center; gap: 7px; color: #1f4b90; text-decoration: none; font-weight: 550; }
.assistant-context a:hover { text-decoration: underline; }
.context-tag { padding: 1px 6px; border-radius: 4px; background: #dfeaff; color: #204e91; font-size: 11px; font-weight: 650; }
.assistant-transfer label { display: inline-flex; align-items: center; gap: 8px; color: var(--chat-muted); font-size: 13px; }
.assistant-transfer select { min-height: 34px; width: auto; min-width: 170px; padding: 4px 8px; border: 1px solid #c8d5eb; border-radius: 6px; background: #fff; font-size: 13px; }

.assistant-banner { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; margin: 8px 16px 0; padding: 8px 11px; border-radius: 7px; background: #f3f7fe; color: var(--chat-muted); font-size: 13px; }
.assistant-error { background: #fff2f2; color: #8b2930; }
.retry-inline-btn { flex: 0 0 auto; padding: 3px 10px; border: 1px solid #e3b2b6; border-radius: 6px; background: #fff; color: #8b2930; font-size: 12px; font-weight: 620; }
.retry-inline-btn:not(:disabled):hover { background: #fff7f7; border-color: #c97d84; }

.assistant-log-wrap { position: relative; flex: 1; display: flex; flex-direction: column; min-height: 0; }
.assistant-log { flex: 1; min-height: 0; overflow: auto; overscroll-behavior: contain; padding: 15px 18px; display: flex; flex-direction: column; align-items: flex-start; gap: 14px; background: #f6f9fe; }
.scroll-bottom-btn { position: absolute; right: 18px; bottom: 14px; z-index: 2; display: inline-flex; align-items: center; gap: 5px; padding: 7px 13px; border: 1px solid #c9d8f0; border-radius: 999px; background: #fff; color: #1e459f; font-size: 12px; font-weight: 620; box-shadow: 0 4px 14px #1425401f; transition: background .15s, border-color .15s, transform .15s; }
.scroll-bottom-btn:hover { background: #f2f7ff; border-color: #88a9e6; transform: translateY(-1px); }
.scroll-bottom-btn.highlight { border-color: #2856bd; background: #2856bd; color: #fff; }
.scroll-bottom-btn.highlight:hover { background: #1e459f; border-color: #1e459f; }
.scroll-fab-enter-active, .scroll-fab-leave-active { transition: opacity .16s ease, transform .16s ease; }
.scroll-fab-enter-from, .scroll-fab-leave-to { opacity: 0; transform: translateY(6px); }
.assistant-earlier { align-self: center; }
.assistant-state { margin: auto; color: var(--chat-muted); font-size: 14px; }

.assistant-welcome { align-self: center; width: min(100%, 540px); margin: auto; padding: 24px 16px 14px; text-align: center; }
.welcome-mark { display: inline-grid; place-items: center; width: 44px; height: 44px; margin-bottom: 11px; border-radius: 13px; background: #e8f0ff; color: #2856bd; border: 1px solid #d5e3fc; }
.assistant-welcome h3 { margin: 0 0 6px; font-size: 17px; color: #142540; }
.assistant-welcome p { margin: 0 0 18px; color: var(--chat-muted); font-size: 13px; line-height: 1.6; }
.quick-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 9px; text-align: left; }
.quick-chip { display: grid; gap: 3px; padding: 11px 13px; border: 1px solid #d8e3f4; border-radius: 10px; background: #fff; color: #142540; text-align: left; transition: border-color .15s, background .15s, box-shadow .15s; }
.quick-chip:not(:disabled):hover { border-color: #88a9e6; background: #f9fbff; box-shadow: 0 2px 8px #1e459f12; }
.quick-chip strong { font-size: 13px; font-weight: 620; color: #1b3661; }
.quick-chip span { font-size: 12px; color: #647794; }

.assistant-message { display: flex; align-items: flex-start; gap: 9px; max-width: min(90%, 72ch); min-width: 0; }
.assistant-message.own { align-self: flex-end; flex-direction: row-reverse; }
.msg-avatar { display: grid; place-items: center; width: 28px; height: 28px; flex: 0 0 auto; margin-top: 2px; border-radius: 8px; background: #edf3ff; color: #2856bd; border: 1px solid #dbe6fb; }
.msg-col { min-width: 0; flex: 1; }
.assistant-meta { display: flex; align-items: baseline; gap: 7px; flex-wrap: wrap; margin: 0 0 4px; font-size: 12px; color: #6c7f9b; }
.assistant-meta strong { font-weight: 600; color: #394d6b; }
.own .assistant-meta { justify-content: flex-end; }
.assistant-bubble { background: #fff; border: 1px solid #dce5f2; border-radius: 4px 13px 13px 13px; padding: 11px 14px; overflow-wrap: anywhere; font-size: 14px; line-height: 1.66; box-shadow: 0 1px 2px #14254008; }
.own .assistant-bubble { background: #e8f1ff; border-color: #cfe0fc; border-radius: 13px 4px 13px 13px; padding: 9px 13px; box-shadow: none; }
.assistant-bubble > p { margin: 0; white-space: pre-wrap; }

.thinking-row { display: inline-flex; align-items: center; gap: 9px; color: #4d607b; font-size: 13px; }
.thinking-dots { display: inline-flex; align-items: center; gap: 4px; }
.thinking-dots i { width: 6px; height: 6px; border-radius: 50%; background: #4a76cf; opacity: .35; animation: dotPulse 1.2s ease-in-out infinite; }
.thinking-dots i:nth-child(2) { animation-delay: .18s; }
.thinking-dots i:nth-child(3) { animation-delay: .36s; }
@keyframes dotPulse { 0%, 80%, 100% { opacity: .28; transform: translateY(0); } 40% { opacity: 1; transform: translateY(-2px); } }

.streaming-wrap { position: relative; }
.stream-cursor { display: inline-block; width: 7px; height: 14px; margin-left: 3px; border-radius: 2px; background: #2856bd; vertical-align: -2px; animation: blinkCursor .9s steps(2, start) infinite; }
@keyframes blinkCursor { 0% { opacity: 1; } 100% { opacity: 0; } }

.assistant-cards { display: grid; gap: 9px; margin-top: 11px; padding-top: 10px; border-top: 1px solid #edf2f8; }
.order-card-list, .shop-card-list { display: grid; gap: 6px; }
.order-choice-card, .shop-choice-card { display: flex; align-items: center; justify-content: space-between; gap: 10px; width: 100%; padding: 9px 11px; border: 1px solid #d5e0f1; border-radius: 8px; background: #fafcff; color: #172944; text-align: left; transition: border-color .15s, background .15s; }
.order-choice-card:not(:disabled):hover, .shop-choice-card:not(:disabled):hover { border-color: #88a9e6; background: #eff5ff; }
.order-choice-card:disabled, .shop-choice-card:disabled { opacity: .6; cursor: default; }
.order-choice-main { display: grid; gap: 3px; min-width: 0; flex: 1; }
.order-choice-top { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; }
.order-choice-top strong { font-size: 13px; font-weight: 620; color: #142540; line-height: 1.4; }
.order-choice-sub { font-size: 12px; color: #5b6f8d; }
.order-choice-arrow { flex: 0 0 auto; font-size: 17px; line-height: 1; color: #8397b5; }
.shop-choice-card { font-size: 13px; font-weight: 600; color: #1f4b90; }

.choice-status { flex: 0 0 auto; padding: 1px 7px; border-radius: 999px; font-size: 11px; font-weight: 650; line-height: 1.5; background: #eef2f7; color: #4a5e7a; }
.choice-status.pending { background: #fff4e0; color: #825418; }
.choice-status.shipped { background: #e9f2ff; color: #204f9e; }
.choice-status.completed { background: #eaf7ef; color: #1f6145; }
.choice-status.cancelled { background: #f1f3f6; color: #64748b; }

.action-pill-row, .citation-row { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.action-pill { display: inline-flex; align-items: center; gap: 4px; padding: 5px 11px; border: 1px solid #c5d7f4; border-radius: 999px; background: #f2f7ff; color: #1e459f; font-size: 12px; font-weight: 620; text-decoration: none; transition: background .15s, border-color .15s; }
.action-pill:hover { background: #e5effe; border-color: #88a9e6; }
.citation-chip { display: inline-flex; align-items: center; gap: 5px; padding: 3px 9px; border-radius: 6px; background: #f3f6fb; color: #536783; font-size: 12px; }
.fallback-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.fallback-handoff { justify-self: start; }
.assistant-human { margin-top: 10px; }

.assistant-human-history { align-self: stretch; display: flex; flex-direction: column; align-items: flex-start; gap: 13px; }
.assistant-human-status { align-self: stretch; margin: 4px 0 0; padding: 7px 12px; border-radius: 8px; background: #eaf2ff; color: #204e91; font-size: 12px; font-weight: 600; text-align: center; }
.assistant-reference { display: block; margin-top: 6px; font-size: 13px; color: #204e91; }

.assistant-compose { padding: 12px 16px 14px; border-top: 1px solid var(--chat-line); background: #fff; }
.assistant-input-box { border: 1px solid #cad7ec; border-radius: 12px; background: #fff; padding: 9px 11px 8px; transition: border-color .15s, box-shadow .15s; }
.assistant-input-box:focus-within { border-color: #3b70d2; box-shadow: 0 0 0 3px #2856bd1a; }
.assistant-input-box.disabled { background: #f7f9fc; }
.assistant-input-box textarea { display: block; width: 100%; min-height: 44px; padding: 0; border: 0; background: transparent; color: var(--chat-ink); font-size: 14px; line-height: 1.55; resize: none; outline: none; }
.compose-foot { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-top: 6px; padding-top: 6px; border-top: 1px solid #f0f4fa; }
.compose-hint { font-size: 12px; color: #7b8da8; }
.compose-right { display: flex; align-items: center; gap: 10px; margin-left: auto; }
.compose-count { font-size: 12px; color: #7b8da8; font-variant-numeric: tabular-nums; }
.send-btn { min-height: 34px; padding: 5px 15px; border-radius: 8px; font-size: 13px; }

.assistant-delete-dialog { width: min(430px, calc(100% - 28px)); padding: 20px; border: 1px solid var(--chat-line); border-radius: 10px; color: inherit; }
.assistant-delete-dialog::backdrop { background: #14254080; }
.assistant-delete-dialog h2 { margin: 0; font-size: 1.1rem; }
.assistant-delete-dialog .assistant-actions { justify-content: flex-end; margin-top: 14px; }

@media (max-width: 760px) {
  .assistant-head { flex-wrap: wrap; }
  .assistant-title { flex-basis: 100%; }
  .assistant-head .assistant-actions { flex: 0 1 auto; }
  .assistant-back { display: inline-flex; order: 1; margin-inline-start: auto; }
  .assistant-mobile-threads { display: flex; }
  .assistant-log { padding: 13px 12px; }
  .quick-grid { grid-template-columns: minmax(0, 1fr); }
  .compose-hint { display: none; }
}
@media (prefers-reduced-motion: reduce) {
  .thinking-dots i, .stream-cursor { animation: none; }
}
</style>
