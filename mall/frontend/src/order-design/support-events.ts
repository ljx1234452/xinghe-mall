/**
 * 客服实时事件总线（基于浏览器 EventSource SSE）。
 * 按角色（customer / merchant）复用单条 SSE 长连接，引用计数归零时自动关闭连接；
 * 同时导出兜底轮询间隔常量供各组件在弱网/后台恢复时补偿同步。
 */
import type { Role } from './model'

type Refresh = () => void
// 同一页面内多个组件（如顶栏未读徽标、聊天面板）按角色共享同一个 EventSource 实例
const streams = new Map<Role, { source: EventSource; listeners: Set<Refresh> }>()
export const supportPollInterval = 30_000

export function subscribeSupportUpdates(role: Role, refresh: Refresh) {
  if (typeof EventSource === 'undefined') return () => {}
  let stream = streams.get(role)
  if (!stream) {
    const source = new EventSource(`/api/${role}/support/events`)
    const listeners = new Set<Refresh>()
    const notify = () => listeners.forEach(listener => listener())
    // 连接建立/重连成功（open）及服务端推送变更（support-change）时均广播触发拉取同步
    source.addEventListener('open', notify)
    source.addEventListener('support-change', notify)
    stream = { source, listeners }
    streams.set(role, stream)
  }
  const { source, listeners } = stream
  listeners.add(refresh)
  // 返回取消订阅函数：最后一个监听者卸载时关闭底层连接并释放缓存
  return () => {
    listeners.delete(refresh)
    if (!listeners.size) {
      source.close()
      streams.delete(role)
    }
  }
}
