<script setup lang="ts">
/**
 * 统一客服工作台组件（双端复用：顾客端“消息”中心 + 商家后台“客服工作台”）。
 * - 顾客端（role='customer'）：左侧边栏整合平台智能客服入口、智能客服历史对话、各店铺专属智能客服链接以及店铺人工会话列表；
 *   右侧通过 assistantActive 在 AssistantPane（v-show 保活以保留流式状态）与人工会话详情间切换；
 * - 商家端（role='merchant'）：支持按“待回复 / 已回复 / 已结束”筛选咨询会话、主动向有过订单或咨询的顾客发起对话、
 *   以及基于当前已同步末尾消息水位（closePosition = tail）安全结束会话。
 */
import { sendMessageOnEnter } from './message-shortcuts'
import { computed, nextTick, onMounted, shallowRef, useTemplateRef, watch } from 'vue'
import { getPublicShops, type PublicShopSummary, type SessionCsrf } from '../product-api'
import { dateTime, type Role } from './model'
import { referenceHref, referenceNames, shopAssistantHref, supportHref, supportStates, type SupportEntry, type SupportRecipient, type SupportStatus, type SupportThread } from './support'
import AssistantPane from './AssistantPane.vue'
import AssistantMessageBody from './AssistantMessageBody.vue'
import { listSupportRecipients, loadSupportMessages } from './live-api'
import { useSupportChat } from './useSupportChat'

const { role, session, initialEntry, handleSessionError, shopEntry } = defineProps<{
  role: Role; session: SessionCsrf & { tenantId?: string }; initialEntry?: SupportEntry; shopEntry?: SupportEntry
  handleSessionError?: (cause: unknown) => Promise<boolean>
}>()
const merchant = role === 'merchant'
// 顾客端未指定直达人工上下文（initialEntry）时，默认激活智能客服主面板
const assistantActive = shallowRef(!merchant && !initialEntry)
// 传入可见性断言 () => !assistantActive.value，避免在浏览智能客服时误将后台人工会话标为已读
const chat = useSupportChat(role, session, initialEntry, handleSessionError, () => !assistantActive.value)
const { threads, selected, entry, messages, listLoading, loading, older, busy, syncing, error, syncWarning, draft, tail } = chat
const shops = shallowRef<PublicShopSummary[]>([])
const filter = shallowRef<SupportStatus | 'all'>('all')
const filterLabels = { all: '全部', ...supportStates }
const list = computed(() => filter.value === 'all' ? threads.value : threads.value.filter(thread => thread.status === filter.value))
const shopName = computed(() => selected.value?.shopName ?? shops.value.find(shop => shop.id === entry.value?.shopId)?.name ?? '联系商家')
const assistant = useTemplateRef<InstanceType<typeof AssistantPane>>('assistant')
const pane = computed(() => !!selected.value || !!entry.value)
const log = useTemplateRef<HTMLElement>('log')
const composer = useTemplateRef<HTMLTextAreaElement>('composer')
const closeDialog = useTemplateRef<HTMLDialogElement>('closeDialog')
// 打开“结束会话”确认弹窗瞬间锁定的消息 ID 水位，传给后端做乐观并发校验
const closePosition = shallowRef(0)
const newDialog = useTemplateRef<HTMLDialogElement>('newDialog')
const deleteDialog = useTemplateRef<HTMLDialogElement>('deleteDialog')
const newButton = useTemplateRef<HTMLButtonElement>('newButton')
const recipients = shallowRef<SupportRecipient[]>([])
const target = shallowRef('')
const targetsLoading = shallowRef(false)
const targetsError = shallowRef('')
const deletion = shallowRef<SupportThread>()
const customerName = computed(() => selected.value?.nickname
  ?? recipients.value.find(person => person.id === entry.value?.customerId)?.nickname ?? '顾客')

onMounted(async () => {
  if (!merchant) try { shops.value = await getPublicShops() } catch { /* The contextual entry is still available. */ }
})

watch(messages, (next, previous) => {
  const area = log.value
  if (!area || !next.length) return
  const earlier = previous.length > 0 && next[0].id < previous[0].id
  const nearBottom = area.scrollHeight - area.scrollTop - area.clientHeight < 60
  const before = area.scrollHeight
  void nextTick(() => {
    if (earlier) area.scrollTop += area.scrollHeight - before
    else if (!previous.length || nearBottom || next.at(-1)?.sender === role) area.scrollTop = area.scrollHeight
  })
})

async function askToStart() {
  newDialog.value?.showModal()
  target.value = ''
  targetsError.value = ''
  targetsLoading.value = true
  try {
    if (merchant) recipients.value = await listSupportRecipients(session)
    else shops.value = await getPublicShops()
  } catch (cause) {
    if (!await handleSessionError?.(cause)) targetsError.value = '暂时无法加载可联系对象，请重试。'
  } finally {
    targetsLoading.value = false
  }
}

async function startNew() {
  if (!target.value || (merchant && !session.tenantId)) return
  const next = merchant
    ? { shopId: session.tenantId!, customerId: target.value, newThread: true }
    : { shopId: target.value, newThread: true }
  newDialog.value?.close()
  assistantActive.value = false
  filter.value = 'all'
  await chat.start(next)
  await nextTick()
  composer.value?.focus()
}

async function openThread(id: string, known?: SupportThread) {
  try {
    const thread = known ?? threads.value.find(item => item.id === id)
      ?? (await loadSupportMessages(role, session, id)).thread
    assistantActive.value = false
    await chat.open(thread)
    void chat.sync({ manual: true })
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '暂时无法打开会话。'
  }
}

function openAssistantConversation(id: string) {
  if (!assistant.value || assistant.value.conversationBlocked) return
  assistantActive.value = true
  assistant.value.openConversation(id)
}

function refresh() {
  void chat.sync({ manual: true })
  if (assistantActive.value) void assistant.value?.refresh()
}

function askToClose() {
  if (!tail.value) return
  closePosition.value = tail.value
  closeDialog.value?.showModal()
}

async function close() {
  closeDialog.value?.close()
  await chat.end(closePosition.value)
}

function askToDelete() {
  if (!selected.value) return
  deletion.value = selected.value
  deleteDialog.value?.showModal()
}

async function deleteConversation() {
  deleteDialog.value?.close()
  const thread = deletion.value
  if (thread && await chat.remove(thread)) {
    await nextTick()
    newButton.value?.focus()
  }
}
</script>

<template>
  <section class="support-workspace" :class="{ 'support-has-pane': pane || assistantActive }">
    <header :class="merchant ? 'list-heading' : 'support-heading'">
      <h1>{{ merchant ? '客服工作台' : '消息' }}</h1>
      <div class="support-actions">
        <button ref="newButton" type="button" class="button primary" :disabled="busy || loading" @click="askToStart">新增对话</button>
        <button type="button" class="button secondary" :disabled="busy || syncing || listLoading" @click="refresh">刷新</button>
      </div>
    </header>
    <p v-if="error" class="support-error" role="alert">{{ error }}</p>
    <p v-if="syncWarning" class="support-sync-warning" role="status">{{ syncWarning }}</p>
    <div class="support-shell">
      <aside class="support-inbox" :aria-label="merchant ? '咨询列表' : '消息列表'" tabindex="0">
        <a v-if="shopEntry" class="support-thread support-assistant" :href="supportHref()">
          <strong>星河智能客服</strong><span class="thread-excerpt">查订单、问政策</span>
        </a>
        <button v-else-if="!merchant" type="button" class="support-thread support-assistant"
          :aria-current="assistantActive && !assistant?.currentConversationId ? 'true' : undefined" :disabled="assistant?.humanSending"
          @click="assistantActive = true; assistant?.showAssistant()">
          <strong>星河智能客服</strong><span class="thread-excerpt">查订单、问政策</span>
        </button>
        <template v-if="!merchant && assistant?.conversations.length">
          <div class="support-list-header"><h2 id="assistant-history-heading">{{ shopEntry ? '本店智能客服对话' : '平台智能客服对话' }}</h2></div>
          <ul class="support-list support-assistant-history" aria-labelledby="assistant-history-heading">
            <li v-for="item in assistant.conversations" :key="item.id">
              <button type="button" class="support-thread" :disabled="assistant.conversationBlocked"
                :aria-current="assistantActive && item.id === assistant.currentConversationId ? 'true' : undefined"
                @click="openAssistantConversation(item.id)">
                <strong class="support-assistant-title">{{ item.title?.replace(/\s+/g, ' ').trim() || '新对话' }}</strong>
                <time class="support-thread-meta">{{ dateTime(item.updatedAt) }}</time>
              </button>
            </li>
          </ul>
        </template>
        <template v-if="!merchant && shops.length">
          <div class="support-list-header"><h2>店铺智能客服</h2></div>
          <ul class="support-list">
            <li v-for="shop in shops" :key="shop.id">
              <a class="support-thread" :href="shopAssistantHref(shop.id)" :aria-current="shopEntry?.shopId === shop.id && assistantActive ? 'true' : undefined">
                <strong>{{ shop.name }}智能客服</strong>
              </a>
            </li>
          </ul>
        </template>
        <div class="support-list-header">
          <h2>{{ merchant ? '咨询列表' : '店铺会话' }}</h2>
          <div v-if="merchant" class="support-filters" role="group" aria-label="咨询状态">
            <button v-for="(label, key) in filterLabels" :key="key" type="button" :aria-pressed="filter === key" @click="filter = key">{{ label }}</button>
          </div>
        </div>
        <p v-if="listLoading" class="support-empty" role="status">正在读取咨询…</p>
        <p v-else-if="!list.length" class="support-empty">{{ filter === 'all' ? '暂无咨询会话' : '暂无' + filterLabels[filter] + '的咨询' }}</p>
        <ul v-else class="support-list">
          <li v-for="item in list" :key="item.id">
            <button type="button" class="support-thread" :disabled="busy" :aria-current="!assistantActive && item.id === selected?.id ? 'true' : undefined" @click="openThread(item.id, item)">
              <span class="thread-line"><strong>{{ merchant ? item.nickname || '顾客' : item.shopName }}</strong>
                <span v-if="item.unread" class="support-unread" :aria-label="item.unread + ' 条未读'">{{ item.unread }}</span></span>
              <span class="thread-excerpt">{{ item.excerpt }}</span>
              <span class="thread-line support-thread-meta"><span :class="'support-state ' + item.status">{{ supportStates[item.status] }}</span>
                <time v-if="item.sentAt">{{ dateTime(item.sentAt) }}</time></span>
            </button>
          </li>
        </ul>
      </aside>

      <AssistantPane v-if="!merchant" v-show="assistantActive" ref="assistant" :session="session"
        :shop-entry="shopEntry" :shops="shops" :active="assistantActive" @list="assistantActive = false; chat.reset()"
        @handoff="chat.sync({ manual: true })" />
      <section v-if="!assistantActive && pane" class="support-conversation" aria-label="当前会话">
        <header class="support-chat-header">
          <div class="support-title">
            <button type="button" class="button secondary support-back" :disabled="busy" @click="chat.reset()">返回咨询列表</button>
            <h2>{{ merchant ? customerName : shopName }}</h2>
            <span v-if="selected" :class="'support-state ' + selected.status">{{ supportStates[selected.status] }}</span>
          </div>
          <div v-if="selected" class="support-actions">
            <button v-if="merchant && selected.status !== 'closed' && tail" type="button" class="button secondary" :disabled="busy || syncing || loading" @click="askToClose">结束会话</button>
            <button type="button" class="button secondary support-delete" :disabled="busy || syncing || loading" @click="askToDelete">删除对话</button>
          </div>
        </header>
        <div ref="log" class="support-log" tabindex="0" aria-label="消息历史">
          <p v-if="loading" class="support-empty" role="status">正在读取消息…</p>
          <button v-if="older" type="button" class="button secondary support-earlier" :disabled="syncing || busy" @click="chat.earlier">加载更早消息</button>
          <p v-if="!loading && !messages.length" class="support-empty">暂无消息</p>
          <article v-for="message in messages" :key="message.id" class="support-message" :class="{ 'support-own': message.sender === role }">
            <p class="support-message-meta"><strong>{{ message.sender === 'merchant' ? '商家' : message.sender === 'agent' ? '智能客服' : '顾客' }}</strong>
              <time>{{ dateTime(message.sentAt) }}</time></p>
            <div class="support-bubble">
              <AssistantMessageBody v-if="message.sender === 'agent'" :text="message.text" />
              <p v-else>{{ message.text }}</p>
              <a
                v-if="message.reference && selected"
                class="support-reference"
                :href="referenceHref(message.reference, selected.shopId, role)"
                :target="merchant && message.reference.kind === 'product' ? '_blank' : undefined"
                :rel="merchant && message.reference.kind === 'product' ? 'noopener' : undefined"
              >
                <span>{{ referenceNames[message.reference.kind] }}</span><strong>{{ message.reference.label }}</strong>
              </a>
            </div>
          </article>
        </div>
        <div v-if="selected?.status === 'closed'" class="support-footer">
          <p>会话已结束，历史消息可以继续查看。</p>
          <button v-if="!merchant && selected.enabled" type="button" class="button primary" @click="chat.start({ shopId: selected.shopId })">再次联系</button>
        </div>
        <p v-else-if="selected && !selected.enabled" class="support-footer">店铺当前无法接收新消息。</p>
        <form v-else class="support-composer" @submit.prevent="chat.send">
          <p v-if="entry?.reference" class="support-compose-reference">本条消息关联{{ referenceNames[entry.reference.kind] }}</p>
          <label>消息<textarea ref="composer" v-model="draft" @keydown.enter="sendMessageOnEnter" rows="3" maxlength="500" :disabled="busy || loading" placeholder="输入消息" /></label>
          <div class="support-send"><span>{{ draft.length }} / 500</span><button type="submit" class="button primary" :disabled="!draft.trim() || busy || syncing || loading">发送</button></div>
        </form>
      </section>
      <section v-else-if="!assistantActive" class="support-idle" aria-label="当前会话">
        <h2>{{ merchant ? '选择一条咨询开始回复' : '选择咨询或联系店铺' }}</h2>
        <p>{{ merchant ? '顾客的新消息会进入「待回复」。' : '从商品、订单或售后详情发起咨询，可以一起发送关联内容。' }}</p>
      </section>
    </div>
    <dialog ref="closeDialog" class="support-close-dialog" aria-labelledby="support-close-title">
      <h2 id="support-close-title">结束会话</h2><p>双方可以继续查看历史消息。顾客再次联系时会开启新会话。</p>
      <div class="support-send"><button type="button" class="button secondary" autofocus @click="closeDialog?.close()">返回</button>
        <button type="button" class="button primary" @click="close">确认结束</button></div>
    </dialog>
    <dialog ref="newDialog" class="support-close-dialog" aria-labelledby="support-new-title">
      <h2 id="support-new-title">新增对话</h2>
      <p v-if="targetsLoading" role="status">正在加载…</p>
      <p v-else-if="targetsError" role="alert">{{ targetsError }}</p>
      <p v-else-if="merchant ? !recipients.length : !shops.length">{{ merchant ? '暂无有订单或咨询记录的顾客。' : '暂无可联系的店铺。' }}</p>
      <form @submit.prevent="startNew">
        <label v-if="!targetsLoading && !targetsError && (merchant ? recipients.length : shops.length)" class="support-shop-picker">
          {{ merchant ? '顾客' : '店铺' }}
          <select v-model="target" required>
            <option value="" disabled>{{ merchant ? '选择顾客' : '选择店铺' }}</option>
            <template v-if="merchant">
              <option v-for="person in recipients" :key="person.id" :value="person.id">{{ person.nickname }}{{ person.username ? ' · ' + person.username : '' }}</option>
            </template>
            <template v-else>
              <option v-for="shop in shops" :key="shop.id" :value="shop.id">{{ shop.name }}</option>
            </template>
          </select>
        </label>
        <div class="support-send">
          <button type="button" class="button secondary" autofocus @click="newDialog?.close()">返回</button>
          <button type="submit" class="button primary" :disabled="!target || targetsLoading">继续</button>
        </div>
      </form>
    </dialog>
    <dialog ref="deleteDialog" class="support-close-dialog" aria-labelledby="support-delete-title">
      <h2 id="support-delete-title">删除对话</h2>
      <p>这段对话将从你的列表移除。对方再次发送消息时，你会看到新消息。</p>
      <div class="support-send">
        <button type="button" class="button secondary" autofocus @click="deleteDialog?.close()">返回</button>
        <button type="button" class="button secondary support-delete" @click="deleteConversation">确认删除</button>
      </div>
    </dialog>
  </section>
</template>

<style scoped>
.support-workspace { --chat-blue: #2856bd; --chat-ink: #142540; --chat-muted: #4d607b; --chat-line: #dae3ef; display: flex; flex-direction: column; color: var(--chat-ink); }
.support-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 15px; }
.support-heading h1 { margin: 0; font-size: clamp(24px, 3vw, 31px); }
.support-shell { display: grid; grid-template-columns: minmax(190px, 270px) minmax(0, 1fr); grid-template-rows: minmax(0, 1fr); flex: 1 1 auto; height: var(--support-shell-height, max(380px, calc(100dvh - 175px))); min-height: 0; overflow: hidden; border: 1px solid var(--chat-line); border-radius: 12px; background: white; }
.support-assistant { border-bottom: 1px solid var(--chat-line); }
.support-inbox { min-width: 0; min-height: 0; overflow: auto; overscroll-behavior: contain; border-right: 1px solid var(--chat-line); }
.support-inbox:focus-visible { outline-offset: -3px; }
.support-list-header { padding: 13px; border-bottom: 1px solid var(--chat-line); }
.support-list-header h2, .support-chat-header h2, .support-idle h2 { margin: 0; font-size: 17px; }
.support-filters { display: flex; flex-wrap: wrap; gap: 5px; margin-top: 10px; }
.support-filters button { min-height: 34px; padding: 4px 7px; border: 1px solid var(--chat-line); border-radius: 5px; background: white; color: var(--chat-muted); font-size: 13px; }
.support-filters button[aria-pressed='true'] { border-color: #abc2ef; color: var(--chat-blue); background: #edf3ff; }
.support-shop-picker, .support-composer label { display: grid; gap: 5px; color: var(--chat-muted); font-size: 13px; font-weight: 650; }
.support-shop-picker { margin-top: 10px; }
.support-list { margin: 0; padding: 0; list-style: none; }
.support-thread { text-decoration: none; display: grid; gap: 5px; width: 100%; padding: 11px 13px; border: 0; border-bottom: 1px solid var(--chat-line); background: white; color: inherit; text-align: start; }
.support-assistant-title { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 14px; }
.support-thread:is(:hover, [aria-current='true']) { background: #edf3ff; }
.support-thread[aria-current='true'] { box-shadow: inset 3px 0 var(--chat-blue); }
.support-thread:focus-visible { outline-offset: -3px; }
.thread-line { display: flex; justify-content: space-between; align-items: baseline; gap: 5px 8px; min-width: 0; }
.thread-line strong { min-width: 0; overflow-wrap: anywhere; font-size: 14px; }
.thread-excerpt { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--chat-muted); font-size: 13px; }
.support-thread-meta { flex-wrap: wrap; color: var(--chat-muted); font-size: 12px; }
.support-unread { flex: 0 0 auto; min-width: 22px; padding: 1px 5px; border-radius: 9px; background: var(--chat-blue); color: white; font-size: 12px; text-align: center; }
.support-state { flex: 0 0 auto; padding: 2px 7px; border-radius: 5px; color: #415672; background: #eff2f7; font-size: 12px; }
.support-state.waiting { color: #784f19; background: #fff2db; }
.support-state.replied { color: #204e91; background: #eaf2ff; }
.support-conversation { display: flex; flex-direction: column; min-width: 0; min-height: 0; }
.support-chat-header, .support-footer { display: flex; flex: none; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px; padding: 12px 16px; }
.support-chat-header { border-bottom: 1px solid var(--chat-line); }
.support-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.support-delete { color: #8b2930; }
.support-title { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 9px; min-width: 0; }
.support-title h2, .support-footer p { overflow-wrap: anywhere; }
.support-back { display: none; }
.support-log { flex: 1; min-height: 0; min-width: 0; overflow: auto; overscroll-behavior: contain; padding: 12px 16px; background: #f3f6fb; }
.support-earlier { display: flex; margin: 0 auto 12px; }
.support-message { max-width: 86%; width: fit-content; margin: 0 0 13px; }
.support-own { margin-inline-start: auto; }
.support-message-meta { display: flex; flex-wrap: wrap; gap: 1px 7px; margin: 0 0 4px; color: var(--chat-muted); font-size: 12px; }
.support-own .support-message-meta { justify-content: flex-end; }
.support-bubble { padding: 8px 11px; border: 1px solid var(--chat-line); border-radius: 4px 10px 10px 10px; background: white; overflow-wrap: anywhere; font-size: 14px; }
.support-bubble > p { margin: 0; white-space: pre-wrap; }
.support-own .support-bubble { border-color: #d3e0fc; border-radius: 10px 4px 10px 10px; background: #eaf1ff; }
.support-reference { display: grid; gap: 2px; margin-top: 8px; padding: 6px 8px; border-left: 2px solid #92ade3; border-radius: 3px; background: white; color: #204e91; text-decoration: none; }
.support-reference:hover { text-decoration: underline; }
.support-reference span, .support-compose-reference { color: var(--chat-muted); font-size: 12px; }
.support-composer, .support-footer { border-top: 1px solid var(--chat-line); }
.support-composer { display: grid; flex: none; gap: 8px; padding: 12px 16px; }
.support-composer textarea, .support-shop-picker select { width: 100%; min-width: 0; border: 1px solid #c8d5eb; border-radius: 6px; background: white; color: inherit; font-size: 16px; font-weight: 450; }
.support-composer textarea { max-height: 25dvh; padding: 7px 9px; resize: vertical; }
.support-shop-picker select { min-height: 38px; padding: 4px 7px; }
.support-send { display: flex; justify-content: flex-end; align-items: center; gap: 8px 12px; color: var(--chat-muted); font-size: 12px; }
.support-idle { display: grid; align-content: center; justify-items: center; gap: 6px; padding: 22px; background: #f7f9fd; text-align: center; }
.support-idle p, .support-empty { color: var(--chat-muted); font-size: 14px; }
.support-empty { margin: 0; padding: 16px 13px; }
.support-error { margin-bottom: 10px; padding: 9px 12px; border-radius: 7px; background: #fff0f0; color: #8b2930; overflow-wrap: anywhere; }
.support-sync-warning { margin-bottom: 10px; padding: 9px 12px; border-radius: 7px; background: #fff5e3; color: #784f19; }
.support-close-dialog { width: min(430px, calc(100% - 28px)); padding: 20px; border: 1px solid var(--chat-line); border-radius: 10px; color: inherit; }
.support-close-dialog::backdrop { background: #14254080; }
.support-close-dialog p { margin: 8px 0 12px; }
.support-close-dialog form { display: grid; gap: 12px; }
@media (max-width: 760px) {
  .support-shell { grid-template-columns: minmax(0, 1fr); }
  .support-inbox { border: 0; }
  .support-idle, .support-has-pane .support-inbox { display: none; }
  .support-back { display: inline-flex; }
  .support-title { width: 100%; }
}
</style>
