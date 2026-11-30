<script setup lang="ts">
/**
 * 顾客顶栏“消息”导航项与未读数角标组件。
 * 结合 SSE 推送（subscribeSupportUpdates）、30s 兜底轮询、窗口聚焦/可见性切换以及本地已读广播事件（customerSupportReadEvent）实时刷新未读数；
 * 使用 sequence 递增序号丢弃过期的并发请求响应，且在未登录（loadCustomerUnread 返回 null）时暂停无效轮询与 SSE 订阅。
 */
import { onMounted, onUnmounted, shallowRef, useId, watch } from 'vue'
import { loadCustomerUnread } from './live-api'
import { customerSupportReadEvent, supportHref } from './support'
import { subscribeSupportUpdates, supportPollInterval } from './support-events'

const { active = false, enabled = true } = defineProps<{ active?: boolean; enabled?: boolean }>()
// undefined = 尚未探测，null = 未登录（401），number = 当前已登录顾客的未读消息总数
const unread = shallowRef<number | null>()
const hint = useId()
let sequence = 0
let timer: ReturnType<typeof setInterval>
const signedIn = () => enabled && unread.value !== undefined && unread.value !== null

async function refresh() {
  if (!enabled || document.visibilityState !== 'visible') return
  const current = ++sequence
  try {
    const count = await loadCustomerUnread()
    if (current === sequence) unread.value = count
  } catch { /* Keep the last known count during a temporary failure. */ }
}

watch(() => enabled, () => {
  ++sequence
  unread.value = undefined
  void refresh()
})

// 确认顾客会话有效后再挂载 SSE 监听，退出登录时通过 onCleanup 自动解绑
watch(signedIn, (ready, _, onCleanup) => {
  if (ready) onCleanup(subscribeSupportUpdates('customer', refresh))
})

onMounted(() => {
  void refresh()
  timer = setInterval(() => { if (unread.value !== null) void refresh() }, supportPollInterval)
  window.addEventListener(customerSupportReadEvent, refresh)
  window.addEventListener('focus', refresh)
  document.addEventListener('visibilitychange', refresh)
})

onUnmounted(() => {
  ++sequence
  clearInterval(timer)
  window.removeEventListener(customerSupportReadEvent, refresh)
  window.removeEventListener('focus', refresh)
  document.removeEventListener('visibilitychange', refresh)
})
</script>

<template>
  <a class="customer-messages" :href="supportHref()" aria-label="消息" :aria-current="active ? 'page' : undefined" :aria-describedby="unread ? hint : undefined">
    消息<span v-if="unread" class="message-count" aria-hidden="true">{{ unread > 99 ? '99+' : unread }}</span>
    <span :id="hint" class="message-count-hint" aria-live="polite">{{ unread ? unread + ' 条未读消息' : '' }}</span>
  </a>
</template>

<style scoped>
.message-count { position: absolute; inset-block-start: 0; inset-inline-end: 1px; min-width: 17px; padding: 0 4px; border-radius: 9px; background: #b33143; color: #fff; text-align: center; font-size: 10px; font-weight: 700; line-height: 16px; }
.message-count-hint { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
</style>
