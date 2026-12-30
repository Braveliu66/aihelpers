import { useEffect, useRef, useState } from 'react'
import { ArrowLeft, Ellipsis, Send } from 'lucide-react'
import { Avatar, ChatLog, TradeBubble } from './TradeMessages'
import { friendDate, friendGet, useFriendActions } from './FriendShared'
import type { Message } from './MarketFeed'
import { request } from './client'

type Invitation = {
  id: string; activity: string; at: number; end: number; place: string; mine: boolean; revision: number; state: string
}
export type Conversation = {
  id: string; at: number; unread: number; recallVersion: number
  peer: { id: string; nickname: string; authenticated: boolean; gender: string; avatarVersion?: string }
  commonActivities: { id: string; name: string }[]; invitations: Invitation[]; friendship: string; partner: string
}
type Actions = ReturnType<typeof useFriendActions>
type Pending = { messages: Message[]; expired: { id: string }[]; more: boolean }

function Relations({ c, actions, leave }: { c: Conversation; actions: Actions; leave: () => void }) {
  const { act, safety } = actions
  const [edit, pick] = useState<Invitation | 'create'>()
  const [activity, choose] = useState(c.commonActivities[0]?.id)
  const [inviteId, nextId] = useState(() => crypto.randomUUID())
  const route = 'relationships/' + c.id
  const date = (ms: number) => new Date(ms + 28800000).toISOString().slice(0,16)
  return <fieldset className="friends-stack friend-relations" disabled={actions.busy}>
    {(['friendship','partner'] as const).map(kind => {
      const label = kind === 'friendship' ? '好友' : '长期搭子'
      const call = (action: string) => void act(route, { kind, action })
      return <div className="friends-actions" key={kind}>
        <strong>{label}</strong>
        {c[kind] === 'accepted' ? <small>已成为{label}</small> : c[kind] === 'sent' ? <small>等待对方确认</small> :
          c[kind] === 'received' ? <>
            <button className="btn primary" onClick={() => call('accept')}>接受申请</button>
            <button className="btn" onClick={() => call('decline')}>拒绝</button>
          </> : <button className="btn" onClick={() => call('request')}>申请成为{label}</button>}
      </div>
    })}
    <div className="friends-between">
      <h3>活动邀约</h3>
      {c.commonActivities.length > 0 && <button className="btn" onClick={() => pick('create')}>发起邀约</button>}
    </div>
    {!c.commonActivities.length && !c.invitations.length && <small>有共同活动后可以发起邀约。</small>}
    {edit && <form className="card friends-stack" key={edit === 'create' ? edit : edit.id} onSubmit={e => {
      e.preventDefault()
      const form = new FormData(e.currentTarget)
      const ms = (name: string) => Date.parse(String(form.get(name)) + '+08:00')
      const plan = { at: ms('at'), end: ms('end'), place: String(form.get('place')).trim() }
      if (!(plan.at > Date.now() && plan.end > plan.at && plan.place)) {
        actions.tell('请填写未来的开始时间、较晚的结束时间和地点。')
        return
      }
      if (edit === 'create') void act('invitations', { ...plan, thread: c.id, id: inviteId, activity }, () => {
        nextId(crypto.randomUUID())
        pick(undefined)
      }, 'POST')
      else void act('invitations/' + edit.id, { ...plan, action: 'edit', revision: edit.revision }, () => pick(undefined))
    }}>
      {edit === 'create' && <select aria-label="共同活动" value={activity} onChange={e => choose(e.target.value)}>
        {c.commonActivities.map(a => <option key={a.id} value={a.id}>{a.name}</option>)}
      </select>}
      <small>北京时间 · 改约后需要双方重新确认</small>
      <label>开始<input name="at" type="datetime-local" required defaultValue={edit !== 'create' ? date(edit.at) : ''}/></label>
      <label>结束<input name="end" type="datetime-local" required defaultValue={edit !== 'create' ? date(edit.end) : ''}/></label>
      <label>地点<input name="place" required maxLength={100} defaultValue={edit !== 'create' ? edit.place : ''}/></label>
      <div className="friends-actions"><button className="btn primary">发送邀约</button>
        <button className="btn" type="button" onClick={() => pick(undefined)}>取消</button></div>
    </form>}
    {c.invitations.map(i => {
      const respond = (action: string) => void act('invitations/' + i.id, { revision: i.revision, action })
      return <article key={i.id} className="card friends-stack">
        <b>{c.commonActivities.find(a => a.id === i.activity)?.name || '活动'} · {
          i.state === 'accepted' ? '已确认' : i.state === 'declined' ? '已拒绝' : i.mine ? '等待对方确认' : '待确认'}</b>
        <small>{friendDate(i.at)} – {friendDate(i.end)} · {i.place}</small>
        {i.state !== 'declined' && i.at > Date.now() && <div className="friends-actions">
          {i.state === 'pending' && !i.mine && <>
            <button className="btn primary" onClick={() => respond('accept')}>接受邀约</button>
            <button className="btn" onClick={() => respond('decline')}>拒绝</button>
          </>}
          <button className="btn" onClick={() => pick(i)}>改约</button>
        </div>}
      </article>
    })}
    <div className="friends-actions">
      <button className="btn" onClick={() => safety(c.peer.id, false)}>举报</button>
      <button className="btn" onClick={() => safety(c.peer.id, true, leave)}>拉黑</button>
      <button className="btn" onClick={() => {
        if (confirm('确认解除双方所有关系并结束聊天？')) void act(route, { action: 'close' }, leave)
      }}>解除关系</button>
    </div>
  </fieldset>
}

export function FriendConversation({ id, leave }: { id: string; leave: () => void }) {
  const [c, set] = useState<Conversation>()
  const [rows, show] = useState<Message[]>([])
  const [error, fail] = useState('')
  const [draft, type] = useState('')
  const [details, view] = useState(false)
  const [follow, following] = useState(true)
  const [revision, bump] = useState(0)
  const [blocked, block] = useState(false)
  const outgoing = useRef<{ text: string; clientId: string } | null>(null)
  const seen = useRef('')
  const version = useRef(0)
  const refresh = () => { block(false); bump(n => n + 1) }
  function lock() {
    block(true)
    show([]); set(undefined); type(''); view(false)
    outgoing.current = null
    version.current = 0
    fail('该会话已结束或权限已变化。')
  }
  const actions = useFriendActions(refresh, lock)

  // The browser previews the selected thread only. Never acknowledge relay delivery on behalf of a phone.
  useEffect(() => {
    if (blocked) return
    let run = 0
    let timer = 0
    async function sync() {
      clearTimeout(timer)
      const seq = ++run
      if (document.hidden) { set(undefined); return }
      try {
        const list = await friendGet<{ items: Conversation[] }>('conversations')
        if (seq !== run) return
        const current = list.items.find(t => t.id === id)
        if (!current) { lock(); return }
        const query = '?thread=' + encodeURIComponent(id)
        const incoming: Message[] = []
        if (current.recallVersion > 0 && version.current !== current.recallVersion) {
          set(undefined)
          const { items } = await friendGet<{ items: Pick<Message,'id'|'mine'|'at'>[] }>('recalls' + query)
          if (seq !== run) return
          for (const m of items) incoming.push({ id: m.id, at: m.at, mine: m.mine, thread: id, text: '', recalled: true })
        }
        let after = ''
        while (true) {
          const page: Pending = await friendGet('messages/pending' + query + (after ? '&after=' + after : ''))
          if (seq !== run) return
          for (const m of page.messages) if (m.thread === id) incoming.push({ ...m, mine: false })
          if (!page.more) break
          const last = [...page.messages, ...page.expired].map(m => m.id).sort().at(-1)
          if (!last || last <= after) throw Error('消息列表已变化，请刷新。')
          after = last
        }
        version.current = current.recallVersion
        show(old => {
          const map = new Map(old.map(m => [m.id, m]))
          for (const m of incoming) if (!map.get(m.id)?.recalled) map.set(m.id, m)
          return [...map.values()].sort((a,b) => a.at - b.at || a.id.localeCompare(b.id))
        })
        set(current)
        fail('')
      } catch (e) {
        if (seq !== run) return
        if ([401,403,404].includes((e as {status: number}).status)) { lock(); return }
        set(undefined)
        fail((e as Error).message)
      }
      if (seq === run) timer = window.setTimeout(sync, 5000)
    }
    void sync()
    document.addEventListener('visibilitychange', sync)
    return () => { run++; clearTimeout(timer); document.removeEventListener('visibilitychange', sync) }
  }, [id, revision, blocked])

  useEffect(() => {
    if (!c?.unread || details || !follow || document.hidden) return
    const lastId = rows.findLast(m => !m.mine && !m.recalled)?.id
    if (!lastId || seen.current === lastId) return
    seen.current = lastId
    void request('/friendship/relationships/' + id, {
      method: 'PUT', body: JSON.stringify({ action: 'read', lastId }),
    }).then(() => window.dispatchEvent(new Event('friendship-read')), () => { seen.current = '' })
  }, [c, details, follow, rows, id])

  function send() {
    const text = draft.trim()
    if (!text || actions.busy) return
    if (outgoing.current?.text !== text) outgoing.current = { text, clientId: crypto.randomUUID() }
    void actions.act<Message>('conversations/' + id + '/messages', outgoing.current, m => {
      outgoing.current = null
      type('')
      show(old => old.some(r => r.id === m.id) ? old : [...old, { ...m, mine: true, text: m.recalled ? '' : text }])
    }, 'POST')
  }
  function recall(idToRemove: string) {
    void actions.act('conversations/' + id + '/messages/' + idToRemove + '/recall', undefined, () => {
      show(old => old.map(m => m.id !== idToRemove ? m : { id: m.id, thread: id, mine: true, at: m.at, text: '', recalled: true }))
    }, 'POST')
  }
  if (!c || blocked) return <div className="ll-state" role="status">
    {error || '正在核对好友关系…'}{error && <button className="btn" onClick={refresh}>重新核验</button>}
    <button className="btn" onClick={leave}>返回交友</button>
  </div>
  return <section className="card friend-chat">
    <header className="friends-between">
      <button className="btn" aria-label="返回交友" onClick={leave}><ArrowLeft size={18}/></button>
      <Avatar name={c.peer.nickname} version={c.peer.avatarVersion}/><strong>{c.peer.nickname}</strong>
      <button className="btn" aria-label="邀约与好友管理" aria-expanded={details} onClick={() => view(!details)}>
        {details ? '聊天' : <Ellipsis size={19}/>}
      </button>
    </header>
    {actions.notice && <small role="status">{actions.notice}</small>}
    {details ? <Relations c={c} actions={actions} leave={leave}/> : <>
      <small>只显示待收取和本页聊天。退出页面后不保留正文。</small>
      <ChatLog last={rows.at(-1)?.id} onFollow={following}>
        {!rows.length && <small className="chat-stamp">和对方打个招呼吧</small>}
        {rows.map((m, index) => {
          const prev = rows[index-1]
          const stamp = !prev || m.at - prev.at >= 300000
          return <TradeBubble key={m.id} name={m.mine ? '我' : c.peer.nickname} version={m.mine ? undefined : c.peer.avatarVersion}
            mine={m.mine} text={m.text} at={m.at} time={stamp ? friendDate(m.at) : undefined}
            continued={!stamp && !prev.recalled && m.mine === prev.mine} recalled={m.recalled}
            onRecall={m.mine ? () => recall(m.id) : undefined}
            onReport={m.mine ? undefined : () => actions.safety(c.peer.id, false)} toast={actions.tell}/>
        })}
      </ChatLog>
      <form className="friend-compose" onSubmit={e => { e.preventDefault(); send() }}>
        <textarea rows={1} placeholder="发消息…" maxLength={1000} aria-label="好友消息" value={draft}
          disabled={actions.busy} onChange={e => type(e.target.value)}
          onKeyDown={e => {
            if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); send() }
          }}/>
        <button className="btn primary" disabled={actions.busy || !draft.trim()} aria-label="发送"><Send size={19}/></button>
      </form>
    </>}
  </section>
}
