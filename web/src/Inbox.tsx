import { useCallback, useEffect, useRef, useState } from 'react'
import { ArrowLeft, ArrowUpRight, CheckCheck, RefreshCw, Star, Trash2 } from 'lucide-react'
import { request, sessionKey, type LiveHost } from './client'
import { useMarket, attention, isRequest, openChat } from './MarketFeed'
import './inbox.css'
import { subscribeTeams } from './teamLive'

type Content = { id: string; title: string; body: string; created: number }
type Flags = { read: boolean; deleted: boolean; favorite: boolean }
type Activity = Content & { type: 'share' | 'experience' | 'friend' | 'teams'; target: string }
type Notices = {
  targeting: boolean
  items: (Content & Flags & { delivered: boolean })[]
  activities: Activity[]
}
type Entry = Content & Flags & { key: string; opened: boolean; subject?: Activity }
type State = { items: Entry[]; targeting: boolean }
const sources = { teams: '临时组队', share: '好物与美食', experience: '经验分享与求助', friend: '同频交友' }
const dateText = (n: number) =>
  new Date(n).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'short' })
const dotEvent = 'student-notices-dot'

// Keep the message-state key compatible with Android AppMessage.key.
async function stateKey(signature: string) {
  const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(signature))
  return Array.from(new Uint8Array(bytes), (x) => x.toString(16).padStart(2, '0')).join('')
}

type TeamEvent = {
  id: number; room: string; title?: string; kind?: string; label: string; created?: number
  byline?: { nickname: string }; read?: boolean
}
export async function loadInbox(): Promise<State> {
  const [notices, flags, teams] = await Promise.all([
    request<Notices>('/notices'),
    request<{ items: (Flags & { key: string })[] }>('/message-states'),
    request<{items:TeamEvent[]}>('/teams?view=alerts',{method:'GET'}).then(v=>v.items || []).catch(():TeamEvent[]=>[]),
  ])
  const known = new Map(flags.items.map((f) => [f.key, f]))
  const rows = await Promise.all([
    ...notices.items
      .filter((n) => !n.deleted)
      .map(async (n) => {
        const key = await stateKey('system/notice:' + n.id)
        return { ...n, key, opened: n.read, read: n.read || !!known.get(key)?.read }
      }),
    ...teams.map(async (a) => {
      const key = await stateKey('teams/teams:' + a.id)
      const f = known.get(key)
      const read = !!a.read || !!f?.read
      const target = (a.kind === 'chat' ? 'chat:' : a.kind === 'board' ? 'board:' :
        a.kind === 'apply' ? 'requests:' : '') + a.room
      const title = [a.byline?.nickname, a.title].filter(Boolean).join(' · ') || '临时组队'
      const subject: Activity = { type: 'teams', id: String(a.id), title, body: a.label, created: (a.created || 0) * 1000, target }
      return { ...subject, key, subject, read, opened: read, deleted: !!f?.deleted, favorite: !!f?.favorite }
    }),
    ...notices.activities.map(async (n) => {
      const key = await stateKey(n.type + '/activity:' + n.type + ':' + n.id)
      const f = known.get(key)
      return {
        ...n,
        key,
        subject: n,
        read: !!f?.read,
        deleted: !!f?.deleted,
        favorite: !!f?.favorite,
        opened: !!f?.read,
      }
    }),
  ])
  return {
    items: rows.filter((r) => !r.deleted).sort((a, b) => b.created - a.created),
    targeting: notices.targeting,
  }
}

function syncDot(on: boolean) {
  window.dispatchEvent(new CustomEvent(dotEvent, { detail: on }))
}

type Change = 'read' | 'favorite' | 'unfavorite' | 'delete' | 'mark' | 'targeting-on' | 'targeting-off'
async function apply(action: Change, rows: Entry[]) {
  if (action === 'targeting-on' || action === 'targeting-off') {
    await request('/notices/state', { method: 'POST', body: JSON.stringify({ action, ids: [] }) })
    return
  }
  // Batch marking only updates list flags. Only opening an admin notice acknowledges reading.
  const flags = action === 'mark' || !!rows[0].subject
  const values = rows.map((r) => (flags ? r.key : r.id))
  const sid = sessionStorage.getItem(sessionKey)
  for (let at = 0; at < values.length; at += 500) {
    if (sessionStorage.getItem(sessionKey) !== sid) throw Error('账号已切换，请重新打开消息中心')
    await request(flags ? '/message-states' : '/notices/state', {
      method: 'POST',
      body: JSON.stringify({
        action: action === 'mark' ? 'read' : action,
        [flags ? 'keys' : 'ids']: values.slice(at, at + 500),
      }),
    })
  }
}

export function Inbox({ host }: { host: LiveHost }) {
  const market = useMarket()
  const queue = market.data?.threads.filter(attention) || []
  const [data, set] = useState<State>()
  const [error, problem] = useState('')
  const [busy, lock] = useState(false)
  const [category, choose] = useState('全部')
  const [key, open] = useState('')
  const revision = useRef(0)
  const writing = useRef(false)
  const mounted = useRef(false)
  const reload = useCallback(async () => {
    if (writing.current) return
    const check = ++revision.current
    set(undefined)
    problem('')
    if (!host.online) {
      syncDot(false)
      return
    }
    try {
      const result = await loadInbox()
      if (check === revision.current) {
        set(result)
        syncDot(result.items.some((m) => !m.read))
      }
    } catch (e) {
      if (check === revision.current) {
        problem(e instanceof Error ? e.message : '无法获取消息')
        syncDot(false)
      }
    }
  }, [host.online, host.account])
  useEffect(() => {
    mounted.current = true
    void reload()
    const stop=host.online ? subscribeTeams(()=>void reload()) : undefined
    window.addEventListener('refresh-web', reload)
    return () => {
      stop?.()
      mounted.current = false
      revision.current++
      window.removeEventListener('refresh-web', reload)
    }
  }, [reload])
  async function change(action: Change, rows: Entry[]) {
    if (writing.current || !host.online || !data) return
    if (action === 'delete' && !window.confirm('从消息中心删除这条消息？其他设备的列表也将更新。')) return
    writing.current = true
    lock(true)
    problem('')
    const sid = sessionStorage.getItem(sessionKey)
    try {
      await apply(action, rows)
      if (action === 'delete') open('')
    } catch (e) {
      if (mounted.current) {
        set(undefined)
        syncDot(false)
        problem(e instanceof Error ? e.message : '状态更新失败，请刷新核对')
      }
      return
    } finally {
      writing.current = false
      if (mounted.current) lock(false)
    }
    if (sessionStorage.getItem(sessionKey) !== sid) return
    if (mounted.current) void reload()
    else window.dispatchEvent(new Event('refresh-web'))
  }
  const active = data?.items.find((m) => m.key === key)
  const visible =
    data?.items.filter(
      (m) =>
        category === '全部' ||
        (category === '未读'
          ? !m.read
          : category === '收藏'
            ? m.favorite
            : category === '互动'
              ? !!m.subject
              : !m.subject)
    ) || []
  const unread = visible.filter((m) => !m.read)
  function view(entry: Entry) {
    if(entry.subject?.type==='teams') { if(!entry.opened) void change('read',[entry]); jump(entry.subject); return }
    open(entry.key)
    if (!entry.opened) void change('read', [entry])
  }
  function jump(a: Activity) {
    const draft = a.type === 'experience' && /-(returned|approved)$/.test(a.id)
    host.go('校园生活', sources[a.type], a.type === 'friend' ? '' : (draft ? 'draft:' : '') + a.target)
  }
  return (
    <div className="wi-inbox">
      <h2>消息中心</h2>
      {host.online && !active && ['全部', '互动', '未读'].includes(category) && queue.length > 0 && (
        <div className="wi-list market-notices">
          {queue.map((t) => (
            <button key={t.id} className="market-notice" onClick={() => openChat(host, t.id)}>
              <i />
              <span>
                {isRequest(t) ? '收到联系申请' : '集市聊天 · ' + t.unread + ' 条未读'}
                <small>
                  {t.peer.name} · {t.title || '历史商品'}
                </small>
              </span>
              <time>{t.lastAt ? dateText(t.lastAt) : ''}</time>
            </button>
          ))}
        </div>
      )}
      {!host.online ? (
        <p>请联网后查看消息</p>
      ) : error ? (
        <p role="alert">
          {error}{' '}
          <button className="btn" onClick={reload}>
            重试
          </button>
        </p>
      ) : !data ? (
        <p className="muted" role="status">
          正在更新消息…
        </p>
      ) : active ? (
        <article>
          <div className="wi-actions">
            <button className="btn" onClick={() => open('')} disabled={busy}>
              <ArrowLeft size={14} />
              返回
            </button>
            <button
              className="btn"
              disabled={busy}
              onClick={() => void change(active.favorite ? 'unfavorite' : 'favorite', [active])}
            >
              <Star size={15} fill={active.favorite ? 'currentColor' : 'none'} />
              {active.favorite ? '已收藏' : '收藏'}
            </button>
            <button className="btn" onClick={() => void change('delete', [active])} disabled={busy}>
              <Trash2 size={14} />
              删除
            </button>
          </div>
          <h3>{active.title}</h3>
          <small>
            {active.subject ? '互动动态' : '系统通知'} · {dateText(active.created)}
          </small>
          <p>{active.body}</p>
          {active.subject && (
            <button className="btn primary" onClick={() => jump(active.subject!)} disabled={busy}>
              查看{sources[active.subject.type]} <ArrowUpRight size={15} />
            </button>
          )}
        </article>
      ) : (
        <>
          <div className="tabs">
            {['全部', '未读', '系统', '互动', '收藏'].map((c) => (
              <button key={c} className={c === category ? 'active' : ''} onClick={() => choose(c)}>
                {c}
              </button>
            ))}
          </div>
          <div className="wi-actions">
            <button
              className="btn"
              disabled={busy}
              onClick={() => {
                market.reload()
                void reload()
              }}
            >
              <RefreshCw size={14} />
              刷新
            </button>
            <button
              className="btn"
              disabled={busy || !unread.length}
              onClick={() => void change('mark', unread)}
            >
              <CheckCheck size={15} />
              本页标为已读 {unread.length || ''}
            </button>
          </div>
          <small>打开系统通知详情才发送阅读回执。批量标记仅改变列表状态。</small>
          {visible.length === 0 && !(queue.length && ['全部', '互动', '未读'].includes(category)) && (
            <p className="muted">暂无{category === '全部' ? '' : category}消息</p>
          )}
          <div className="wi-list">
            {visible.map((m) => (
              <button key={m.key} disabled={busy} className={m.read ? 'seen' : ''} onClick={() => view(m)}>
                <i />
                <span>
                  {m.title}
                  {m.favorite && <Star size={13} fill="currentColor" />}
                  <small>{m.subject ? m.body : '系统通知'}</small>
                </span>
                <time>{dateText(m.created)}</time>
              </button>
            ))}
          </div>
          <label className="wi-target">
            <input
              type="checkbox"
              role="switch"
              disabled={busy}
              checked={data.targeting}
              onChange={(e) => void change(e.target.checked ? 'targeting-on' : 'targeting-off', [])}
            />
            接收按学籍匹配的通知
          </label>
        </>
      )}
    </div>
  )
}
