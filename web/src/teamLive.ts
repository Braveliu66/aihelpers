import { sessionKey } from './client'

type Topic = 'teams' | 'tasks'
type Listener = { topic: Topic; changed: () => void }

// One credentialed stream per active browser session. Events carry no message bodies.
const streams = new Map<string, Set<Listener>>()
function subscribe(topic: Topic, changed: () => void) {
  const sid = sessionStorage.getItem(sessionKey)
  if (!sid) return () => {}
  const listener = { topic, changed }
  const open = streams.get(sid)
  if (open) {
    open.add(listener)
    return () => remove(sid, listener)
  }

  const listeners = new Set([listener])
  streams.set(sid, listeners)
  let current: AbortController | undefined, retry = 0, attempt = 0
  const active = () => streams.get(sid) === listeners && sessionStorage.getItem(sessionKey) === sid
  const stop = () => {
    window.clearTimeout(retry)
    current?.abort()
    current = undefined
  }
  async function connect() {
    if (!active() || document.hidden || !navigator.onLine || current) return
    const controller = current = new AbortController()
    try {
      const r = await fetch('/student/api/v1/live', {
        headers: { 'X-Student-Web': '1', 'X-Web-Session': sid! },
        signal: controller.signal, cache: 'no-store', redirect: 'error',
      })
      if (!r.ok || !r.body || !r.headers.get('Content-Type')?.includes('text/event-stream')) return
      const reader = r.body.pipeThrough(new TextDecoderStream()).getReader()
      let tail = ''
      while (active() && !controller.signal.aborted) {
        const { done, value } = await reader.read()
        if (done || !active() || controller.signal.aborted) break
        const lines = (tail + value).split('\n')
        tail = lines.pop() || ''
        const data = lines.filter(line => line.startsWith('data:')).map(line => line.slice(5).trim())
        if (data.length) attempt = 0
        for (const sub of listeners)
          if (data.includes('ready') || data.includes(sub.topic)) sub.changed()
      }
    } catch {
      // Each consumer has a periodic read fallback; reconnecting never replays writes.
    } finally {
      if (current === controller) {
        current = undefined
        if (active()) retry = window.setTimeout(connect, Math.min(60000, 2000 * 2 ** attempt++))
      }
    }
  }
  function visibility() {
    stop()
    void connect()
  }
  document.addEventListener('visibilitychange', visibility)
  window.addEventListener('online', visibility)
  window.addEventListener('offline', visibility)
  close.set(listeners, () => {
    stop()
    document.removeEventListener('visibilitychange', visibility)
    window.removeEventListener('online', visibility)
    window.removeEventListener('offline', visibility)
  })
  void connect()
  return () => remove(sid, listener)
}
const close = new WeakMap<Set<Listener>, () => void>()
function remove(id: string, listener: Listener) {
  const listeners = streams.get(id)
  if (listeners?.delete(listener) && !listeners.size) {
    streams.delete(id)
    close.get(listeners)?.()
  }
}
export const subscribeTeams = (changed: () => void) => subscribe('teams', changed)
export const subscribeTasks = (changed: () => void) => subscribe('tasks', changed)
