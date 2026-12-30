import { useEffect, useState } from 'react'
import { ChevronRight, Heart, MessageCircle, RefreshCw, Users } from 'lucide-react'
import { type LiveHost, useQuery } from './client'
import { FriendIdentity, friendDate, friendGet, hasFriendActivity, useFriendActions } from './FriendShared'
import { FriendConversation, type Conversation } from './FriendConversation'
import './friends.css'

type Status = {
  eligible: boolean; authenticated: boolean; paused: boolean; registered: boolean; cutoffAt: number
  revealAt: number; unread: number; roundId: string; resultRoundId: string | null; resultState: string
}
type Candidate = {
  matchId: string; decisionUntil: number; decision: string; state: string; relaxed?: boolean
  peer: Conversation['peer'] & { intro?: string; interests?: string[]; grade?: string; college?: string; publicId: string }
  reasons: string[]; scores: { friendship?: number; partner?: number }
}
const results: Record<string, string> = {
  computing: '匹配中', empty: '本轮暂无合适人选', expired: '已结束', matched: '已建立联系',
  ready: '等待选择', none: '暂无匹配结果',
}

function Round({ status, reload }: { status: Status; reload: () => void }) {
  const s = status
  const usable = s.eligible && !s.paused
  return <header className="card friends-round">
    <div className="friends-between">
      <span><Users size={21}/> 本周相遇</span>
      <button className="btn" onClick={reload}><RefreshCw size={15}/> 刷新状态</button>
    </div>
    <h2>{!s.eligible ? (s.authenticated ? '请在手机核对交友资格' : '登录教务或绑定后可报名') :
      s.paused ? '已暂停交友' : s.registered ? '本轮已报名' : '本轮未报名'}</h2>
    <div className="friends-times">
      <span>报名截止 <b>{friendDate(s.cutoffAt)}</b></span>
      <span>结果揭晓 <b>{friendDate(s.revealAt)}</b></span>
    </div>
    <small>第 {s.roundId} 轮 · 北京时间。请在手机端管理报名、交友卡和画像授权。</small>
    {usable && <div className="friends-between">
      <span><Heart size={17}/> {s.resultRoundId || '最近一轮'} · {results[s.resultState] || '待核实'}</span>
      <span><MessageCircle size={17}/> {s.unread} 条未读</span>
    </div>}
  </header>
}

function Directory({ s, reload, open }: { s: Status; reload: () => void; open: (id: string) => void }) {
  const [data, show] = useState<{ contacts: Conversation[]; cards: Candidate[] }>()
  const [error, fail] = useState('')
  const { act, busy, safety, notice } = useFriendActions(reload, () => { show(undefined); reload() })
  useEffect(() => {
    let run = 0
    const check = async () => {
      const seq = ++run
      if (document.hidden) { show(undefined); return }
      const round = s.resultRoundId
      try {
        const [contacts, cards] = await Promise.all([
          friendGet<{ items: Conversation[] }>('conversations'),
          round && s.resultState === 'ready'
            ? friendGet<{ items: Candidate[] }>('rounds/' + encodeURIComponent(round) + '/candidates')
            : { items: [] },
        ])
        if (seq === run) {
          show({ contacts: contacts.items, cards: cards.items })
          fail('')
        }
      } catch (e) {
        if (seq === run) { show(undefined); fail((e as Error).message) }
      }
    }
    void check()
    document.addEventListener('visibilitychange', check)
    const timer = window.setInterval(() => { if (!document.hidden) void check() }, 20000)
    return () => { run++; clearInterval(timer); document.removeEventListener('visibilitychange', check) }
  }, [s])
  if (!data) return <div className="ll-state" role="status">{error || '正在核对交友状态…'}</div>
  const { contacts, cards } = data
  const chosen = cards.find(c => c.decision === 'accept')
  return <fieldset className="friends-stack" disabled={busy}>
    {notice && <small role="status">{notice}</small>}
    {cards.length > 0 && <>
      <h3>推荐给你 · {cards.length} 人</h3>
      <small>{friendDate(cards[0].decisionUntil)} 前可选一人，单向选择保密。双方互选后即可聊天。</small>
      <div className="friend-cards">{cards.map(c => {
        const p = c.peer
        const selected = chosen === c
        return <article className="card" key={c.matchId}>
          <FriendIdentity peer={p}/>
          <small>{[p.grade, p.college, ...(p.interests || [])].filter(Boolean).join(' · ')}</small>
          {p.intro && <p>{p.intro}</p>}
          <div className="friends-actions">
            {c.scores.friendship != null && <span>同频 {c.scores.friendship} 分</span>}
            {c.scores.partner != null && <span>搭子 {c.scores.partner} 分</span>}
          </div>
          {c.relaxed && <small>双方同意放宽 · 补充推荐</small>}
          {c.reasons?.map(r => <small key={r}>{r}</small>)}
          <div className="friends-actions">
            {c.state === 'matched' ? <button className="btn primary" onClick={() => open(c.matchId)}>进入聊天</button> :
              <button className={'btn ' + (selected ? '' : 'primary')} onClick={() => {
                if (chosen && !selected && !confirm('将改选这位同学，取消上一次选择。确认改选？')) return
                void act('matches/' + c.matchId + '/decision', { decision: selected ? 'pending' : 'accept' })
              }}>{selected ? '撤回选择' : '想认识'}</button>}
            <button className="btn" onClick={() => safety(p.publicId, false)}>举报</button>
            <button className="btn" onClick={() => safety(p.publicId, true)}>拉黑</button>
          </div>
        </article>
      })}</div>
    </>}
    <h3>我的朋友</h3>
    <div className="card friends-list">
      {!contacts.length && <p>双方都选择「想认识」后，可以在这里发送消息和邀约。</p>}
      {contacts.map(c => <button key={c.id} onClick={() => open(c.id)}>
        <FriendIdentity peer={c.peer}/>
        <span className="friends-recent">
          <small>{friendDate(c.at)}</small>
          {c.unread > 0 && <b>{c.unread} 条未读</b>}
          {c.invitations.some(i => i.state === 'pending' && !i.mine) && <b>待确认邀约</b>}
        </span>
        <ChevronRight size={17}/>
      </button>)}
    </div>
  </fieldset>
}

export function Friends({ host }: { host?: LiveHost }) {
  const [chosen, set] = useState('')
  const id = host ? (host.id.startsWith('thread:') ? host.id.slice(7) : '') : chosen
  const open = (target: string) => host ? host.go('校园生活', '同频交友', target ? 'thread:' + target : '') : set(target)
  const q = useQuery<Status>('/friendship/status', true)
  if (!q.data) return <div className="ll-state" role="status">
    {q.error || '正在核对交友状态…'}{q.error && <button className="btn" onClick={q.reload}>重新核验</button>}
    {id && <button className="btn" onClick={() => open('')}>返回交友</button>}
  </div>
  const s = q.data
  if (id && s.eligible && !s.paused)
    return <FriendConversation key={JSON.stringify([host?.account,id])} id={id} leave={() => open('')}/>
  return <div className="friends-stack">
    {id && <button className="btn" onClick={() => open('')}>返回交友</button>}
    <Round status={s} reload={q.reload}/>
    {hasFriendActivity(s) ? <Directory key={host?.account} s={s} reload={q.reload} open={open}/> :
      s.eligible && !s.paused && <p>请先在手机端完善交友卡并报名，匹配成功后即可在这里聊天。</p>}
  </div>
}
