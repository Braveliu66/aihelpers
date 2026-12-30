import { useState } from 'react'
import { ArrowLeft } from 'lucide-react'
import { stamp, chinaMinute } from './calendarRules'
import { now, type Team, type TeamPage } from './teamData'

const labels: Record<string, string[]> = {
  比赛: ['赛事', '需要的角色', '参赛经验', '目标'],
  课设: ['课程', '分工', '协作方式', '专业'],
  运动: ['项目', '区域', '水平', '强度', '装备'],
  拼车: ['出发区域', '目的区域', '行李', '出发时间弹性'],
}
type Props = { setup: TeamPage; original?: Team; close: () => void; busy: boolean; submit: (body: object) => void }

export function TeamForm({ setup, original, close, busy, submit }: Props) {
  const base = original?.draft || original
  const [kind, choose] = useState(base?.kind || '比赛')
  const [begin] = useState(() => (Math.floor(now() / 3600) + 2) * 3600)
  const groups = setup.templates![kind]
  const [scope, limit] = useState<string[]>(original?.colleges || [])
  const [limited, toggle] = useState(!!scope.length)
  const [orgId, organization] = useState(original?.byline?.orgId || '')
  const [error, warn] = useState('')
  const blocked = !!orgId && !setup.organizations?.[orgId]
  const minute = (v: number) => chinaMinute(v * 1000)

  return <form className="card team-form" onSubmit={e => {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const value = (key: string) => String(form.get(key) || '').trim()
    const fields = groups.map((_, i) => value('field' + i))
    const deadline = stamp(value('deadline')) / 1000, start = stamp(value('start')) / 1000, end = stamp(value('end')) / 1000
    const capacity = Number(value('capacity'))
    if (limited && !scope.length) return warn('请至少选择一个学院。')
    if (kind === '拼车' && fields[0] === fields[1]) return warn('出发与目的区域不能相同。')
    if (!(now() < deadline && deadline <= start && start < end)) return warn('请核对截止、开始和结束时间。')
    const custom = value('custom'), note = value('note')
    const moderation = !orgId && (custom || note)
    const name = custom || (kind === '拼车' ? fields.slice(0,2).join(' → ') : fields[0])
    if (!confirm([name + ' · ' + capacity + ' 人', '范围 · ' + (scope.join('、') || '全校'),
      '开始 · ' + minute(start).replace('T', ' '), moderation ? '个人自填内容需先审核，确认提交？' : '确认发布？'].join('\n'))) return
    submit({ op: original ? 'edit' : 'create', id: original?.id, orgId: !original && orgId ? orgId : undefined,
      colleges: scope, info: { kind, fields, deadline, start, end, capacity, custom, note } })
  }}>
    <div className="team-between"><button type="button" className="btn" onClick={close}><ArrowLeft size={16}/>返回</button>
      <h2>{original ? '修改招募' : '发起组队'}</h2></div>
    {!original && <div className="team-switch">{Object.keys(labels).map(type =>
      <button type="button" aria-pressed={kind === type} key={type} onClick={() => { choose(type); warn('') }}>{type}</button>)}</div>}
    <fieldset disabled={busy} key={kind}>
      <div className="team-fields">
        <label>发布身份<select disabled={!!original} value={orgId} onChange={e => organization(e.target.value)}>
          <option value="">个人 · 使用已通过的资料</option>
          {blocked && <option value={orgId}>原组织已失效</option>}
          {Object.entries(setup.organizations || {}).map(([id, name]) => <option key={id} value={id}>{name}</option>)}
        </select></label>
        <label>人数（含队长）<input type="number" name="capacity" min={Math.max(2, original?.count || 0)} max={50}
          defaultValue={base?.capacity || (kind === '比赛' ? 3 : 4)} required/></label>
        {groups.map((options, i) => <label key={i}>{labels[kind][i]}
          <select name={'field' + i} defaultValue={base?.fields[i] || options[0]}>
            {options.map(item => <option key={item}>{item}</option>)}
          </select></label>)}
      </div>
      {kind !== '拼车' && <label>自定义名称（选填）<input name="custom" defaultValue={base?.custom} maxLength={60}/></label>}
      <label>公开说明（选填）<textarea name="note" defaultValue={base?.note} maxLength={500} rows={2}
        placeholder="具体集合地点请在队内讨论，勿公开联系方式或招揽付费乘客。"/></label>
      <div className="team-fields">
        <label>报名截止<input name="deadline" required type="datetime-local" defaultValue={minute(base?.deadline || begin - 1800)}/></label>
        <label>开始时间<input name="start" required type="datetime-local" defaultValue={minute(base?.start || begin)}/></label>
        <label>结束时间<input name="end" required type="datetime-local"
          defaultValue={minute(base?.end || begin + (['课设','比赛'].includes(kind) ? 604800 : 7200))}/></label>
      </div>
      <small>时间按北京时间填写。发布后不能修改可见范围与署名。</small>
      {original ? <div>可见范围 · {scope.join('、') || '全校'}</div> : <>
        <label className="team-check"><input type="checkbox" checked={limited}
          onChange={e => { toggle(e.target.checked); limit([]) }}/>仅指定学院可见（默认全校）</label>
        {limited && <div className="team-fields">{setup.colleges?.map(c =>
          <label key={c} className="team-check"><input type="checkbox" checked={scope.includes(c)}
            onChange={e => limit(e.target.checked ? [...scope,c] : scope.filter(x => x !== c))}/>{c}</label>)}</div>}
      </>}
      {(blocked || error) && <p role="alert">{blocked ? '原组织授权已失效，暂不能修改。' : error}</p>}
      <button className="btn primary" disabled={blocked}>核对并发布</button>
    </fieldset>
  </form>
}
