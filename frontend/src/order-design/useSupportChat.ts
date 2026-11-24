import { computed, onMounted, onUnmounted, shallowRef, watch } from 'vue'
import type { SessionCsrf } from '../product-api'
import { closeSupportThread, listSupportThreads, loadSupportMessages, markSupportRead, sendSupportMessage } from './live-api'
import type { Role } from './model'
import { customerSupportReadEvent, type SupportEntry, type SupportMessage, type SupportSend, type SupportThread } from './support'
import { subscribeSupportUpdates, supportPollInterval } from './support-events'

export function useSupportChat(role: Role, session: SessionCsrf & { tenantId?: string }, initialEntry?: SupportEntry,
  sessionError?: (cause: unknown) => Promise<boolean>) {
  const threads = shallowRef<SupportThread[]>([])
  const selected = shallowRef<SupportThread>()
  const entry = shallowRef(initialEntry)
  const messages = shallowRef<SupportMessage[]>([])
  const listLoading = shallowRef(true)
  const loading = shallowRef(false)
  const older = shallowRef(false)
  const busy = shallowRef(false)
  const syncing = shallowRef(false)
  const error = shallowRef('')
  const syncWarning = shallowRef('')
  const draft = shallowRef('')
  const syncedThrough = shallowRef<number>()
  const tail = computed(() => syncedThrough.value ?? 0)
  let beforeCursor: number | undefined
  let outbox: SupportSend | undefined
  let selection = 0
  let disposed = false
  let refreshPending = false
  let timer: ReturnType<typeof setInterval>
  let unsubscribe: (() => void) | undefined

  async function showError(cause: unknown) {
    if (disposed || await sessionError?.(cause)) return
    error.value = cause instanceof Error ? cause.message : '咨询暂时无法更新，请重试。'
  }

  async function showSyncWarning(cause: unknown, current: number) {
    if (disposed || current !== selection || await sessionError?.(cause)) return
    if (!disposed && current === selection) syncWarning.value = '消息同步暂时失败，可以点击「刷新」重试。'
  }

  function update(thread: SupportThread) {
    threads.value = [thread, ...threads.value.filter(item => item.id !== thread.id)].sort((a, b) => b.lastMessage - a.lastMessage)
    if (selected.value?.id === thread.id) selected.value = thread
  }

  function reset(next?: SupportEntry) {
    ++selection
    selected.value = undefined
    entry.value = next
    resetHistory()
    draft.value = ''
    outbox = undefined
    error.value = ''
    syncWarning.value = ''
    loading.value = false
  }

  function resetHistory() {
    messages.value = []
    older.value = false
    syncedThrough.value = undefined
    beforeCursor = undefined
  }

  function mergeMessages(incoming: SupportMessage[]) {
    const known = new Set(messages.value.map(message => message.id))
    const additions = incoming.filter(message => !known.has(message.id))
    if (additions.length) messages.value = [...messages.value, ...additions].sort((a, b) => a.id - b.id)
  }

  async function markVisible(thread: SupportThread, current: number) {
    if (!thread.unread || !tail.value || document.visibilityState !== 'visible') return
    const updated = await markSupportRead(role, session, thread.id, tail.value)
    if (role === 'customer') window.dispatchEvent(new Event(customerSupportReadEvent))
    if (!disposed && current === selection) update(updated)
  }

  async function open(thread: SupportThread, next?: SupportEntry) {
    if (busy.value) return
    reset(next)
    selected.value = thread
    const current = selection
    loading.value = true
    try {
      await refreshMessages(thread.id, current)
    } catch (cause) { await showSyncWarning(cause, current) }
    finally { if (current === selection) loading.value = false }
  }

  async function start(next: SupportEntry) {
    if (busy.value) return
    const active = threads.value.find(thread => thread.shopId === next.shopId && thread.status !== 'closed')
    if (active) await open(active, next)
    else reset(next)
  }

  async function refreshMessages(id: string, current: number) {
    for (;;) {
      const after = syncedThrough.value
      const page = await loadSupportMessages(role, session, id, after === undefined ? undefined : { after })
      if (disposed || current !== selection) return
      mergeMessages(page.messages)
      if (after === undefined) {
        beforeCursor = page.messages[0]?.id
        older.value = page.older
      }
      // Send receipts can be ahead of the fetched history with other messages in between.
      const through = page.messages.at(-1)?.id ?? after ?? 0
      syncedThrough.value = through
      update(page.thread)
      if (!page.messages.length || through >= page.thread.lastMessage) {
        await markVisible(page.thread, current)
        return
      }
    }
  }

  async function sync({ manual = false, conversationOnly = false } = {}) {
    if (disposed || syncing.value || busy.value || loading.value || (!manual && document.visibilityState !== 'visible')) return
    syncing.value = true
    if (manual) error.value = ''
    const current = selection
    try {
      if (!conversationOnly) {
        const items = await listSupportThreads(role, session)
        if (disposed || current !== selection) return
        threads.value = items
      }
      if (selected.value) await refreshMessages(selected.value.id, current)
      else if (entry.value && messages.value.length === 0 && !draft.value.trim()) {
        const active = threads.value.find(thread => thread.shopId === entry.value?.shopId && thread.status !== 'closed')
        if (active) await open(active, entry.value)
      }
      if (!disposed && current === selection) syncWarning.value = ''
    } catch (cause) { await showSyncWarning(cause, current) }
    finally { syncing.value = false; listLoading.value = false }
  }

  async function earlier() {
    const thread = selected.value
    const before = beforeCursor
    if (!thread || before === undefined || syncing.value || busy.value) return
    const current = selection
    syncing.value = true
    try {
      const page = await loadSupportMessages(role, session, thread.id, { before })
      if (disposed || current !== selection) return
      mergeMessages(page.messages)
      beforeCursor = page.messages[0]?.id ?? before
      older.value = page.older
      syncWarning.value = ''
    } catch (cause) { await showSyncWarning(cause, current) }
    finally { syncing.value = false }
  }

  async function send() {
    const text = draft.value.trim()
    const thread = selected.value
    if (!text || busy.value || syncing.value || loading.value || (role === 'merchant' && !thread)) return
    const current = selection
    const shopId = entry.value?.shopId ?? thread?.shopId
    if (!shopId) return
    if (outbox?.text !== text) {
      outbox = { requestId: crypto.randomUUID(), text, shopId, threadId: thread?.id, reference: entry.value?.reference }
    }
    busy.value = true
    error.value = ''
    let delivered = false
    try {
      const sent = await sendSupportMessage(role, session, outbox)
      if (disposed || current !== selection) return
      outbox = undefined
      draft.value = ''
      entry.value = undefined
      if (thread?.id !== sent.thread.id) {
        resetHistory()
        selected.value = sent.thread
      }
      mergeMessages([sent.message])
      update(sent.thread)
      delivered = true
    } catch (cause) { if (current === selection) await showError(cause) }
    finally { if (current === selection) busy.value = false }
    if (delivered) void sync({ conversationOnly: true })
  }

  async function end(expected: number) {
    if (!selected.value || busy.value) return
    const current = ++selection
    busy.value = true
    error.value = ''
    try {
      const closed = await closeSupportThread(session, selected.value.id, expected)
      if (current === selection && !disposed) update(closed)
    } catch (cause) { if (current === selection) await showError(cause) }
    finally { if (current === selection) busy.value = false }
    if (error.value) void sync()
  }

  function flushRefresh() {
    if (!refreshPending || disposed || busy.value || loading.value || syncing.value || document.hidden) return
    refreshPending = false
    void sync()
  }

  function requestRefresh() {
    refreshPending = true
    flushRefresh()
  }

  watch([busy, loading, syncing], flushRefresh)
  onMounted(() => {
    void sync({ manual: true })
    unsubscribe = subscribeSupportUpdates(role, requestRefresh)
    timer = setInterval(requestRefresh, supportPollInterval)
    document.addEventListener('visibilitychange', requestRefresh)
  })
  onUnmounted(() => {
    disposed = true
    unsubscribe?.()
    clearInterval(timer)
    document.removeEventListener('visibilitychange', requestRefresh)
  })

  return { threads, selected, entry, messages, listLoading, loading, older, busy, syncing, error, syncWarning, draft, tail, open, start, reset, sync, earlier, send, end }
}
