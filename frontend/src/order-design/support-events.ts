import type { Role } from './model'

type Refresh = () => void
const streams = new Map<Role, { source: EventSource; listeners: Set<Refresh> }>()
export const supportPollInterval = 30_000

export function subscribeSupportUpdates(role: Role, refresh: Refresh) {
  if (typeof EventSource === 'undefined') return () => {}
  let stream = streams.get(role)
  if (!stream) {
    const source = new EventSource(`/api/${role}/support/events`)
    const listeners = new Set<Refresh>()
    const notify = () => listeners.forEach(listener => listener())
    source.addEventListener('open', notify)
    source.addEventListener('support-change', notify)
    stream = { source, listeners }
    streams.set(role, stream)
  }
  const { source, listeners } = stream
  listeners.add(refresh)
  return () => {
    listeners.delete(refresh)
    if (!listeners.size) {
      source.close()
      streams.delete(role)
    }
  }
}
