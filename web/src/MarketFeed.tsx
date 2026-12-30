import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import { MessageCircle } from 'lucide-react'
import { request, type LiveHost } from './client'
import { applyRecalls } from './teamRules'

export type Person = { id: string; name: string; label: string; student: boolean; avatarVersion?: string }
export type Thread = {
  id: string
  item: string
  peer: Person
  selling: boolean
  blocked: boolean
  mode: string
  folded: boolean
  state: 'pending' | 'accepted'
  title: string
  unread: number
  lastAt: number
  lastId: string
  ended: string
  recallVersion?: number
}
type Box = { me: Person; threads: Thread[] }
export type Message = { id: string; thread: string; text: string; at: number; mine?: boolean; photo?: string;
  recalled?: boolean; isRequest?: boolean }
type Feed = {
  sent: Message[]
  remember: (m: Message) => void
  retract: (ids: Set<string>) => void
  data?: Box
  error: string
  loading: boolean
  reload: () => void
}
const MarketContext = createContext<Feed>({
  sent: [],
  remember: () => {},
  retract: () => {},
  loading: true,
  error: '',
  reload: () => {},
})
export const useMarket = () => useContext(MarketContext)
export const isRequest = (t: Thread) => t.selling && t.state === 'pending'
export const attention = (t: Thread) => (isRequest(t) ? 1 : t.unread)
export const chatId = (id = '') => (id ? 'messages:' + id : 'messages')
export const isChat = (id: string) => id === 'messages' || id.startsWith('messages:')
export const openChat = (host: LiveHost, id?: string) => host.go('校园生活', '闲置集市', chatId(id))

// 仅轮询当前账号的会话目录，进入会话后才读取中转正文。
export function MarketProvider({ host, children }: { host: LiveHost; children: ReactNode }) {
  const enabled = host.live && host.online
  const chatting = host.page === '校园生活' && host.sub === '闲置集市' && isChat(host.id)
  const [sent, append] = useState<Message[]>([])
  const retract = useCallback((ids: Set<string>) =>
    append(list => list.some(m => ids.has(m.id) && !m.recalled) ? applyRecalls(list, ids) : list), [])
  const remember = (m: Message) =>
    append((list) => (list.some((prev) => prev.id === m.id) ? list : [...list, m]))
  const [data, set] = useState<Box>()
  const [error, problem] = useState('')
  const [alert, show] = useState<{ id: string; text: string }>()
  const previous = useRef<Thread[]>([])
  const controller = useRef<AbortController | null>(null)
  const sync = useCallback(async (background: boolean) => {
    if (!enabled || (document.hidden && !background)) return
    controller.current?.abort()
    const next = new AbortController()
    controller.current = next
    try {
      const box = await request<Box>('/market/inbox', { signal: next.signal, method: 'GET' })
      if (next.signal.aborted) return
      const threads = box.threads.filter(
        (t) => !t.blocked && !t.folded && t.mode === 'normal' && ['pending', 'accepted'].includes(t.state)
      )
      const old = new Map(previous.current.map((t) => [t.id, t]))
      const incoming = threads.filter((t) => isRequest(t) && !old.has(t.id))
      const accepted = threads.find(
        (t) => !t.selling && t.state === 'accepted' && old.get(t.id)?.state === 'pending'
      )
      const message = threads.find(t => {
        const prev = old.get(t.id)
        return t.unread && t.lastId !== prev?.lastId && (!prev || t.lastAt >= prev.lastAt)
      })
      const target = incoming[0] || accepted || message
      if (target)
        show({
          id: target.id,
          text: incoming.length
            ? '收到 ' + incoming.length + ' 条联系申请'
            : accepted
              ? '联系申请已通过'
              : '闲置集市有新消息',
        })
      else show(current => {
        const row = current && threads.find(t => t.id === current.id)
        if (!row || row.recallVersion !== old.get(row.id)?.recallVersion) return undefined
        return current
      })
      previous.current = threads
      const allowed = new Set(threads.map(t => t.id))
      append(list => list.filter(m => allowed.has(m.thread)))
      set({ ...box, threads })
      problem('')
    } catch (e) {
      if (next.signal.aborted) return
      problem((e as Error).message)
      if ([401, 403].includes((e as { status?: number }).status || 0)) {
        set(undefined)
        append([])
        show(undefined)
        previous.current = []
      }
    } finally {
      if (controller.current === next) controller.current = null
    }
  }, [enabled])
  const reload = useCallback(() => sync(false), [sync])
  useEffect(() => {
    if (!enabled) {
      set(undefined)
      append([])
      show(undefined)
      previous.current = []
      return
    }
    const poll = () => {
      if (!controller.current && document.visibilityState === 'visible') void reload()
    }
    const background = () => { if (!controller.current && document.hidden) void sync(true) }
    poll()
    const interval = window.setInterval(poll, chatting ? 5000 : 20000)
    document.addEventListener('visibilitychange', poll)
    window.addEventListener('refresh-web', poll)
    window.addEventListener('background-market', background)
    return () => {
      controller.current?.abort()
      controller.current = null
      clearInterval(interval)
      document.removeEventListener('visibilitychange', poll)
      window.removeEventListener('refresh-web', poll)
      window.removeEventListener('background-market', background)
    }
  }, [enabled, chatting, reload, sync])
  useEffect(() => {
    if (!alert) return
    if (chatting && host.id === chatId(alert.id)) {
      show(undefined)
      return
    }
    const timer = setTimeout(() => show(undefined), 8000)
    return () => clearTimeout(timer)
  }, [alert, chatting, host.id])
  const target = alert && data?.threads.find((t) => t.id === alert.id)
  return (
    <MarketContext.Provider
      value={{ sent, remember, retract, data: enabled ? data : undefined, error, loading: !data && !error, reload }}
    >
      {children}
      {enabled && alert && target && !(chatting && host.id === chatId(target.id)) && (
        <div className="market-alert" role="status">
          <button
            onClick={() => {
              show(undefined)
              openChat(host, target.id)
            }}
          >
            <MessageCircle size={18} />
            {target.peer.name} · {target.title || '历史商品'}　{alert.text}
            <b>查看</b>
          </button>
          <button aria-label="关闭集市提示" onClick={() => show(undefined)}>
            ×
          </button>
        </div>
      )}
    </MarketContext.Provider>
  )
}
export function MarketButton({ host }: { host: LiveHost }) {
  const { data } = useMarket()
  const queue = data?.threads.filter(attention) || []
  const total = queue.reduce((sum, t) => sum + attention(t), 0)
  return (
    <button
      className="icon"
      title="集市聊天"
      aria-label={'集市聊天' + (total ? '，' + total + ' 条待处理' : '')}
      onClick={() => openChat(host, queue.length === 1 ? queue[0].id : undefined)}
    >
      <MessageCircle />
      {total > 0 && <span className="market-count">{total > 99 ? '99+' : total}</span>}
    </button>
  )
}
