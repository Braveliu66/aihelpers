import { useEffect, useRef, useState, type ReactNode } from 'react'
import { ArrowLeft, Bell, BellOff, Ellipsis, Megaphone, Send, X } from 'lucide-react'
import { type LiveHost } from './client'
import { Sheet } from './Discussion'
import { TeamForm } from './TeamForm'
import { Avatar, ChatLog, TradeBubble } from './TradeMessages'
import { go, now, postTeam, readTeam, useTeamPage, when, type Author, type TeamPage, type View } from './teamData'

const tabs = { board: '留言板', chat: '群聊', members: '成员', requests: '审批' }
const states = { remove: '移除成员', leave: '退出队伍', end: '解散队伍', transfer: '邀请接任队长',
  stop: '停止招募并关闭未处理申请', cancelDraft: '撤回待审内容', handover: '确认接任队长', withdraw: '撤回入队申请' }
const blank = () => ({ body: '', pin: false, reply: 0, nonce: crypto.randomUUID() })
type Props = { host: LiveHost; id: string; tab: View }
type Reason = { op: 'reject' | 'report'; seq?: number; target?: string }
function Identity({ author }: { author: Author }) {
  return <span className="team-meta">
    <Avatar name={author.nickname} version={author.avatarVersion}/>{author.nickname}
    {author.orgVerified && <span className="team-tag">已认证</span>}
  </span>
}

export function TeamRoom({ host, id, tab }: Props) {
  const [offset, move] = useState(0)
  const conversation = tab === 'chat' || tab === 'board'
  const { data, error, act, busy, loading, reload } = useTeamPage(host,
    'id=' + encodeURIComponent(id) + '&view=' + tab + '&offset=' + offset, conversation)
  const room = data?.team
  const [panel, setPanel] = useState<'' | 'info' | 'join' | 'edit'>('')
  const [editSetup, edit] = useState<TeamPage>()
  const [reason, ask] = useState<Reason>()
  const [draft, change] = useState(blank)
  const [following, follow] = useState(true)
  const [taskHint, hint] = useState('')
  const version = useRef<string>('')
  const input = useRef<HTMLTextAreaElement>(null)
  const seen = useRef(0)
  const posts = data?.posts || []
  const last = posts.at(-1)?.seq
  useEffect(() => {
    const key = room?.joined ? room.historyVersion || data?.me : ''
    if (room || error) {
      if (key !== version.current) {
        seen.current = 0
        change(blank())
        setPanel('')
        ask(undefined)
        edit(undefined)
      }
      version.current = key || ''
    }
  }, [room, data?.me, error])
  useEffect(() => {
    if (!following || document.hidden || !room?.joined || tab !== 'chat' || !last || last <= seen.current) return
    seen.current = last
    void postTeam({ op: 'seen', id, seq: last }).catch(() => { seen.current = 0 })
  }, [id, tab, room, last, following])

  const back = <button className="btn" onClick={() => go(host)}><ArrowLeft size={16}/>组队大厅</button>
  if (!room || !data) return <div className="ll-state" role="status">
    {back}{error || '正在核验队伍权限…'}
    {error && <button className="btn" onClick={() => reload()}>重试</button>}
  </div>
  const info = room.title ? room : room.draft!
  const ended = room.finish <= now()
  const open = !ended && !room.closed && now() < info.deadline
  const joined = room.joined, leader = room.leader
  const pin = data.pin
  const quoted = posts.find(p => p.seq === draft.reply && !p.recalled)
  const close = () => { setPanel(''); ask(undefined); edit(undefined) }
  const send = (op: string, body = {}, done = close) => void act({ op, id, ...body }, done)
  function confirmAction(op: keyof typeof states, target?: Author & { id: string }) {
    const title = states[op] + (target ? ' · ' + target.nickname : '')
    return <button className="btn" disabled={busy} onClick={() => {
      if (!confirm(title + '？')) return
      send(op, { target: target?.id }, () => {
        close()
        if (op === 'leave' || (op === 'cancelDraft' && !room?.title)) go(host)
      })
    }}>{states[op]}</button>
  }
  async function addTask() {
    if (!confirm('将「' + info.title + '」加入 ' + when(info.start) + ' 的本机待办？')) return
    try {
      const current = await readTeam('id=' + encodeURIComponent(id) + '&view=members')
      const team = current.team
      if (!team?.joined || team.historyVersion !== room?.historyVersion || current.me !== data?.me ||
          team.title !== info.title || team.start !== info.start || team.finish <= now())
        throw Error('队伍或安排已变化，请重新核对。')
      const added = await host.board.importTeam(id, info.title, info.start)
      hint(added ? '已加入本机待办' : '已添加过，请在待办中核对时间')
    } catch (e) { hint((e as Error).message); reload() }
  }
  const about = <div className="team-info">
    {room.byline ? <Identity author={room.byline}/> : <small>{room.captain}</small>}
    <h2>{info.title}</h2>
    <p>{info.kind} · {room.count} / {info.capacity} 人 · {room.colleges.join('、') || '全校'}</p>
    <p>{info.fields.join(' · ')}</p>
    <div>开始　{when(info.start)}<br/>结束　{when(info.end)}<br/>报名截止　{when(info.deadline)}</div>
    {info.note && <p>{info.note}</p>}
    {joined && taskHint && <small role="status">{taskHint}</small>}
    {room.draft && <p>{room.pending ? '待审核' : '已退回'} · {room.draft.title} {room.noteAdmin}</p>}
    {ended ? <small>只读回顾 · {when(room.finish + 604800)} 后清理</small> : <div className="ll-actions">
      {joined ? <>
        {leader ? <>
          <button className="btn" disabled={busy} onClick={async () => {
            try {
              const setup = await readTeam('view=setup')
              if (setup.me !== data.me) return reload()
              edit(setup)
              setPanel('edit')
            } catch (e) { host.toast((e as Error).message) }
          }}>修改招募</button>
          {room.draft && confirmAction('cancelDraft')}
          {open && room.title && confirmAction('stop')}
          {confirmAction('end')}
        </> : <>
          {room.offered && confirmAction('handover')}
          {confirmAction('leave')}
        </>}
        {room.title && <button className="btn primary" onClick={addTask}>加入我的安排</button>}
        <button className="btn" onClick={() => send('mute')} disabled={busy}>
          {room.muted ? <Bell size={16}/> : <BellOff size={16}/>}{room.muted ? '恢复群聊提醒' : '群聊免打扰'}
        </button>
      </> : !open ? '招募已结束' : room.requested ? <>
        {room.count >= info.capacity ? '候补中' : '待审批'}
        <button className="btn" disabled={busy} onClick={() => send('withdraw', { target: room.requested })}>撤回申请</button>
      </> : room.count >= info.capacity ? '队伍已满' :
        <button className="btn primary" onClick={() => setPanel('join')}>申请加入</button>}
      {!leader && <button className="btn" onClick={() => ask({ op: 'report' })}>举报队伍</button>}
    </div>}
  </div>

  if (leader && !ended && panel === 'edit' && editSetup) return <TeamForm setup={editSetup} original={room}
    close={close} busy={busy} submit={body => void act(body, saved => { close(); host.toast(saved.pending ? '修改已送审' : '招募已更新') })}/>

  let sheet: ReactNode
  if (reason && !ended)
    sheet = <Sheet close={close} title={reason.op === 'report' ? '提交举报' : '拒绝申请'}>
      <form className="team-info" onSubmit={e => {
        e.preventDefault()
        const note = String(new FormData(e.currentTarget).get('reason')).trim()
        if (note) send(reason.op, { ...reason, reason: note }, () => {
          close()
          host.toast(reason.op === 'report' ? '举报已提交' : '已拒绝申请')
        })
      }}>
        <textarea name="reason" maxLength={150} rows={3} required placeholder="请填写原因，最多 150 字"/>
        {reason.seq && <p>被举报的消息将单独提交给管理员核对。</p>}
        <button className="btn primary" disabled={busy}>确认提交</button>
      </form>
    </Sheet>
  else if (panel === 'join' && !joined && !room.requested && open)
    sheet = <Sheet close={close} title={'申请加入 · ' + info.title}>
      <form className="team-info" onSubmit={e => {
        e.preventDefault()
        const form = new FormData(e.currentTarget)
        send('apply', { role: form.get('role'), experience: form.get('experience'), note: form.get('note'), consent: form.has('consent') })
      }}>
        <p>使用已通过的头像与昵称 · {data.college || '学院未核验'} · {data.grade || '年级未核验'}</p>
        <input name="role" placeholder="角色或技能（选填）" maxLength={80}/>
        <input name="experience" placeholder="相关经验" maxLength={80} defaultValue="第一次参加"/>
        <textarea name="note" maxLength={200} placeholder="申请说明（选填）"/>
        <label className="team-check"><input type="checkbox" name="consent" required/>同意仅向队长展示学院、年级、角色、经验与申请说明</label>
        <button className="btn primary" disabled={busy}>提交申请</button>
      </form>
    </Sheet>
  else if (panel === 'info' && joined) sheet = <Sheet title="队伍详情" close={close}>{about}</Sheet>
  if (!joined) return <div className="team-public">{back}<article className="card">{about}</article>{sheet}</div>
  const page = tab
  return <section className="team-room card">
    <header className="team-between">
      {back}<h2>{info.title}（{room.count}）</h2>
      <button className="icon" aria-label="队伍详情" onClick={() => setPanel('info')}><Ellipsis/></button>
    </header>
    <div className="team-switch">
      {(Object.keys(tabs) as View[]).filter(x => x !== 'requests' || leader && !ended).map(key =>
        <button key={key} aria-pressed={key === page} onClick={() => go(host, key + ':' + id)}>{tabs[key]}
          {key === 'chat' && page !== 'chat' && room.unread ? ' ' + room.unread : ''}
          {key === 'requests' && room.waiting ? ' ' + room.waiting : ''}
        </button>)}
    </div>
    {ended && <small>只读回顾 · {when(room.finish + 604800)} 后清理</small>}
    {conversation && pin && <details className="team-pin">
      <summary><Megaphone size={16}/><span>{pin.body}</span>{room.confirmed ? '已确认' : '查看公告'}</summary>
      <p>{pin.body}</p>
      <small>{room.members?.filter(m => m.confirmed).length || 0} / {room.count} 已确认</small>
      {!ended && <>
        {!room.confirmed && <button className="btn" disabled={busy} onClick={() => send('confirm', { seq: pin.seq })}>我知道了</button>}
        {!pin.own && <button className="btn" onClick={() => ask({ op: 'report', seq: pin.seq })}>举报</button>}
      </>}
    </details>}
    {page === 'requests' && (!leader || ended) ? <div className="ll-state">已结束审批，请选择其他页面。</div>
    : page === 'requests' ? <div className="team-directory">
      {!room.requests?.length && <small>暂无待审批申请</small>}
      {room.requests?.map(a => <article key={a.id}>
        <Identity author={a}/>
        <p>{a.college || '学院未核验'} · {a.grade || '年级未核验'}　{a.role} {a.experience}</p>
        <p>{a.note}</p>
        <div className="ll-actions">
          <button className="btn primary" disabled={busy || room.count >= info.capacity} onClick={() => send('accept', { target: a.id })}>
            {room.count >= info.capacity ? '候补中' : '同意申请'}</button>
          <button className="btn" onClick={() => ask({ op: 'reject', target: a.id })}>拒绝</button>
          <button className="btn" onClick={() => ask({ op: 'report', target: a.id })}>举报</button>
        </div>
      </article>)}
      {(!!offset || room.waiting > 20) && <div className="ll-actions">
        <button className="btn" disabled={!offset || busy} onClick={() => move(offset - 20)}>上一页</button>
        <button className="btn" disabled={offset + 20 >= room.waiting || busy} onClick={() => move(offset + 20)}>下一页</button>
      </div>}
    </div> : page === 'members' ? <div className="team-directory">
      {room.members?.map(m => <div key={m.id} className="team-member">
        <Identity author={m}/>{m.leader && <span className="team-tag">队长</span>}{m.id === data.me && '我'}
        {!ended && m.id !== data.me && <>
          {leader && <>{confirmAction('transfer', m)}{confirmAction('remove', m)}</>}
          <button className="btn" onClick={() => ask({ op: 'report', target: m.id })}>举报</button>
        </>}
      </div>)}
    </div> : <>
      <ChatLog last={last} onFollow={follow}>
        <small className="chat-stamp">{tab === 'chat' ? '只能看到本次入队后的消息' : '分工和集合安排留在这里，新成员也能回看。'}</small>
        {data.more && posts.length > 0 && <button className="chat-older" disabled={loading} onClick={() => reload(posts[0].seq)}>加载更早的内容</button>}
        {!posts.length && <small className="chat-stamp">还没有消息</small>}
        {posts.map((p, i) => {
          const parent = p.reply ? posts.find(v => v.seq === p.reply) : undefined
          return <TradeBubble key={p.seq} name={p.byline?.nickname || p.name} version={p.byline?.avatarVersion}
            text={p.body} at={p.created * 1000} group creator={p.isInitiator} toast={host.toast}
            continued={p.own && i > 0 && posts[i-1].own && !posts[i-1].recalled && p.created - posts[i-1].created < 300}
            mine={p.own} recalled={p.recalled} time={!i || p.created - posts[i-1].created >= 300 ? when(p.created) : undefined}
            quote={p.reply ? !parent ? '较早的内容' : parent.recalled ? '消息已撤回' : parent.name + ' · ' + parent.body.slice(0,60) : undefined}
            onReply={!ended && !busy ? () => {
              change({ ...draft, pin: false, reply: p.seq, nonce: crypto.randomUUID() })
              input.current?.focus()
            } : undefined}
            onRecall={!ended && !busy && p.own ? () => send('recall', { seq: p.seq }) : undefined}
            onReport={!ended && !busy && !p.own ? () => ask({ op: 'report', seq: p.seq }) : undefined}/>
        })}
      </ChatLog>
      {!ended && <form className="team-compose" onSubmit={e => {
        e.preventDefault()
        if (!draft.body.trim() || busy || (draft.reply && !quoted)) return
        send(draft.pin && leader && tab === 'board' ? 'pin' : tab, {
          body: draft.body.trim(), nonce: draft.nonce, reply: quoted?.seq,
        }, () => change(blank()))
      }}>
        {quoted && <button type="button" className="team-quoted" onClick={() => change({ ...draft, reply: 0, nonce: crypto.randomUUID() })}>
          回复 {quoted.name} · {quoted.body.slice(0, 36)} <X size={14}/></button>}
        <div className="team-write">
          {leader && tab === 'board' && <button className="btn" type="button" aria-pressed={draft.pin}
            title="设为置顶公告，重新收集确认" onClick={() => change({ ...draft, pin: !draft.pin, reply: 0, nonce: crypto.randomUUID() })}>
            <Megaphone size={16}/>{draft.pin ? '置顶公告' : '公告'}</button>}
          <textarea ref={input} rows={1} maxLength={1200} value={draft.body} disabled={busy}
            placeholder={draft.pin ? '发布公告并重新收集确认' : tab === 'board' ? '写留言' : '发消息'}
            onChange={e => change({ ...draft, body: e.target.value, nonce: crypto.randomUUID() })}
            onKeyDown={e => {
              if (e.key === 'Enter' && !e.nativeEvent.isComposing && !e.shiftKey) {
                e.preventDefault()
                e.currentTarget.form?.requestSubmit()
              }
            }}/>
          <button className="btn primary" disabled={busy || !draft.body.trim()}><Send size={16}/>发送</button>
        </div>
      </form>}
    </>}
    {sheet}
  </section>
}
