import { useState } from 'react'
import { CalendarClock, Plus, RefreshCw, Search, UsersRound } from 'lucide-react'
import { type LiveHost } from './client'
import { Avatar } from './TradeMessages'
import { go, now, useTeamPage, when, type Team, type View } from './teamData'
import { TeamRoom } from './TeamRoom'
import { TeamForm } from './TeamForm'
import { stamp, chinaMinute } from './calendarRules'
import './teams.css'

const states: Record<string, string> = {
  pending: '待审批', waiting: '候补中', rejected: '未通过', accepted: '已加入', withdrawn: '已撤回', expired: '已结束',
}
function TeamCard({ t, host }: { t: Team; host: LiveHost }) {
  const info = t.title ? t : t.draft!
  const author = t.byline?.nickname || t.captain || '队长'
  const status = t.finish <= now() ? '已结束' : t.pending ? '待审核' : t.draft ? '已退回' :
    t.closed || info.deadline <= now() ? '停止招募' : t.count >= info.capacity ? '已满员' : '招募中'
  return <button className="team-card card" onClick={() => go(host, t.id)}>
    <span className="team-between"><span className="team-tag">{info.kind}</span><small>{status}</small></span>
    <b>{info.title}</b>
    <span className="team-meta"><CalendarClock size={16}/>{when(info.start)}</span>
    <span className="team-meta"><UsersRound size={16}/>{t.count} / {info.capacity} 人 · {t.colleges.join('、') || '全校'}</span>
    <small>{info.fields.slice(info.kind === '拼车' ? 2 : 1).join(' · ')}</small>
    <span className="team-meta"><Avatar name={author} version={t.byline?.avatarVersion}/>
      {author}{t.byline?.orgVerified && <span className="team-tag">已认证</span>}
      {!!t.waiting && <span className="team-tag">{t.waiting} 待审</span>}
      {!!t.unread && <span className="team-tag">{t.unread} 未读</span>}
    </span>
  </button>
}

function Hall({ host }: { host: LiveHost }) {
  const [mine, toggle] = useState(false)
  const [search, find] = useState(host.query)
  const [params, update] = useState(new URLSearchParams({ view: 'home', q: host.query }))
  const [create, start] = useState(false)
  const { data, error, busy, act, reload, loading } = useTeamPage(host, create ? 'view=setup' : mine ? 'view=mine' : params.toString())
  const offset = Number(params.get('offset'))
  function filter(key: string, value: string) {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    if (key !== 'offset') next.delete('offset')
    update(next)
  }
  if (!data) return <div className="ll-state" role="status">
    {error || '正在核对组队资格…'}
    {error && <button className="btn" onClick={() => reload()}>重新核验</button>}
    {(mine || create) && <button className="btn" onClick={() => { toggle(false); start(false) }}>返回大厅</button>}
  </div>
  if (create) return <TeamForm setup={data} busy={busy} close={() => start(false)}
    submit={body => void act(body, result => {
      start(false)
      host.toast(result.pending ? '招募已送审' : '已发起组队')
      go(host, result.id)
    })}/>
  const items = data.items || []
  const waiting = data.mine?.waiting || 0, unread = data.mine?.unread || 0
  const cards = (group: Team[]) => <div className="team-grid">{group.map(t => <TeamCard key={t.id} t={t} host={host}/>)}</div>
  return <div className="team-hall">
    <div className="team-between">
      <div className="team-switch">
        <button aria-pressed={!mine} onClick={() => toggle(false)}>组队大厅</button>
        <button aria-pressed={mine} onClick={() => toggle(true)}>我的队伍{waiting + unread > 0 && ' · ' + (waiting + unread)}</button>
      </div>
      <button className="icon" title="刷新组队" disabled={loading} onClick={() => reload()}><RefreshCw/></button>
      <button className="btn primary" onClick={() => start(true)}><Plus size={16}/>发起组队</button>
    </div>
    {mine ? <>
      {[true, false].map(leader => <section key={String(leader)}>
        <h2>{leader ? '我负责的' : '我参加的'}</h2>
        {cards(items.filter(t => t.leader === leader))}
        {!items.some(t => t.leader === leader) && <small>暂无队伍</small>}
      </section>)}
      <h2>申请记录</h2>
      {!data.requests?.length && <small>暂无申请</small>}
      {data.requests?.map(r => <button key={r.id} className="card team-between team-list" onClick={() => go(host, r.room)}>
        {r.title}<small>{states[r.state] || r.state}{r.reason && ' · ' + r.reason}</small>
      </button>)}
    </> : <>
      <form className="ll-actions" onSubmit={e => { e.preventDefault(); filter('q', search.trim()) }}>
        <input type="search" maxLength={60} placeholder="搜索队伍、项目或角色" value={search} onChange={e => find(e.target.value)}/>
        <button className="btn" aria-label="搜索队伍"><Search size={17}/></button>
        <select aria-label="组队类型" value={params.get('kind') || ''} onChange={e => filter('kind', e.target.value)}>
          <option value="">全部类型</option>{Object.keys(data.templates || {}).map(t => <option key={t}>{t}</option>)}
        </select>
        <select aria-label="学院" value={params.get('college') || ''} onChange={e => filter('college', e.target.value)}>
          <option value="">全部学院</option>{data.colleges?.map(c => <option key={c}>{c}</option>)}
        </select>
        <select aria-label="排序" value={params.get('sort') || ''} onChange={e => filter('sort', e.target.value)}>
          <option value="">即将截止</option><option value="start">即将开始</option><option value="new">最新发布</option>
        </select>
        <label>开始不晚于<input type="date" value={params.has('until') ? chinaMinute(Number(params.get('until')) * 1000).slice(0, 10) : ''} onChange={e => filter('until',
          e.target.value ? String(stamp(e.target.value + 'T23:59') / 1000 + 59) : '')}/></label>
        <label><input type="checkbox" checked={params.has('full')} onChange={e => filter('full', e.target.checked ? 'true' : '')}/>含满员</label>
      </form>
      {cards(items)}
      {!items.length && <div className="ll-state">还没有符合条件的队伍，试试其他筛选或发起组队。</div>}
      {(!!offset || data.more) && <div className="ll-actions ll-pager">
        <button className="btn" disabled={!offset} onClick={() => filter('offset', String(offset - 20))}>上一页</button>
        第 {offset / 20 + 1} 页
        <button className="btn" disabled={!data.more} onClick={() => filter('offset', String(offset + 20))}>下一页</button>
      </div>}
    </>}
  </div>
}

export function Teams({ host }: { host: LiveHost }) {
  if (!host.id) return <Hall host={host}/>
  const [key, room] = host.id.split(':')
  const tab = (['chat', 'board', 'members', 'requests'].includes(key) ? key : 'board') as View
  return <TeamRoom key={host.id} id={room || key} tab={tab} host={host}/>
}
