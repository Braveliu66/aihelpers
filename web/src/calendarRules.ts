export type Scope = {colleges:string[]; grades:string[]}
export type Profile = Scope & {
  college:string; grade:string; orgs:{id:string; name:string}[]
}
export type Session = {
  id:string; start:string; end:string; place:string; limit:number; full:boolean
  opens:string; deadline:string; signup:string; instructions:string
}
export const benefitTypes = {culture:'文化素质',innovation:'创新学分',volunteer:'志愿服务',other:'其他认定'}
export const kinds = ['学术讲座','文化艺术','创新创业','竞赛','志愿服务','体育运动','社团活动','实践交流','其他']
export const states = {published:'已发布',pending:'待审核',rejected:'已退回',cancelled:'已取消'}
export type Benefit = {
  type:keyof typeof benefitTypes; amount:string; unit:string; label:string; condition:string; scope:Scope
}
export type Draft = {
  nickname:string; orgId:string; title:string; summary:string; kind:string; host:string; link:string
  visible:Scope; eligible:Scope; sessions:Session[]; benefits:Benefit[]
  avatar?:string; poster?:string; qr?:string
}
export type Activity = Draft & {
  id:string; version:number; state:keyof typeof states; source:'school'|'org'|'student'
  owned:boolean; verified:boolean; creditVerified:boolean; note:string
}
export type Listing = {items:Activity[]; more:boolean; version:string; me:Profile}
export type Mark = {
  id:string; session:string; followed?:boolean; registered?:boolean; attended?:boolean
  remind?:boolean; version?:number; sent?:string[]
}
export type Goal = {type:string; amount:string; unit:string}
export type Preferences = {goals:Goal[]; interests:string[]; time:string; allow:string[]; sync:boolean}
export const defaults:Preferences = {goals:[], interests:[], time:'', allow:[], sync:false}
type Check = {
  now:string; me:Profile; marks:Mark[]; preferences:Preferences
  busy:{start:number; end:number; type:string; id?:string}[]
  unknown:string[]; recorded:string[]
}
export const all:Scope = {colleges:[],grades:[]}
export const chinaMinute = (time:number) => new Date(time+8*3600000).toISOString().slice(0,16)
export const stamp = (value:string) => Date.parse(value+':00+08:00')
export const shift = (date:string,n:number) => new Date(Date.parse(date)+n*86400000).toISOString().slice(0,10)
export const lastDay = (s:Session) => s.end?.endsWith('T00:00') ? shift(s.end.slice(0,10),-1) : (s.end || s.start).slice(0,10)
export const inRange = (s:Session,from:string,to=from) => s.start.slice(0,10)<=to && lastDay(s)>=from
export function calendarDays(date:string, month:boolean) {
  const first = month ? date.slice(0,7)+'-01' : date
  const offset = (new Date(first).getUTCDay()+6)%7
  return Array.from({length:month?42:7},(_,i)=>shift(first,i-offset))
}
export function fits(scope:Scope, me:Profile): 'yes'|'no'|'unknown' {
  const match = (options:string[],value:string) => !options.length ? 'yes' : !value ? 'unknown' :
    options.includes(value) ? 'yes' : 'no'
  const tests = [match(scope.colleges,me.college),match(scope.grades,me.grade)]
  return tests.includes('no') ? 'no' : tests.includes('unknown') ? 'unknown' : 'yes'
}
export const scopeText = (s:Scope) => [s.colleges.join('、'),s.grades.join('、')].filter(Boolean).join(' · ') || '全校'
export const keyOf = (e:Activity,s:Session) => 'activity-'+e.id+'-'+s.id
export function sessionState(e:Activity,s:Session,now:string) {
  if (e.state !== 'published') return states[e.state]
  if (s.end && s.end <= now) return '已结束'
  if (s.start <= now) return '已开始'
  if (s.full) return '名额已满'
  if (s.deadline && s.deadline <= now) return '报名截止'
  if (s.opens && s.opens > now) return '尚未开放'
  return ''
}
export function signupMode(e:Activity,s:Session,now:string) {
  if (sessionState(e,s,now)) return ''
  if (/无需报名|不用报名|免报名/.test(s.instructions)) return '无需报名'
  return s.signup || s.deadline || s.opens || e.qr ? '报名中' : ''
}
export function reminder(e:Activity,s:Session|undefined,m:Mark,now:number) {
  if (!m.remind) return
  const alert = (key:string,message:string) => m.sent?.includes(key)?undefined:{key,message}
  if (m.version!==e.version || !s || e.state==='cancelled')
    return alert('change-'+e.version+'-'+e.state,'关注场次有变动，请在活动日历核对')
  const start=stamp(s.start), end=stamp(s.end), deadline=stamp(s.deadline)
  if (start>now && start-now<=1800000) return alert('start','活动即将开始，请在活动日历核对安排')
  if (!m.registered && deadline>now && deadline-now<=86400000 && start>now && !s.full)
    return alert('deadline','活动报名即将截止，请核对报名方式')
  if ((m.attended || m.registered) && e.benefits.length && end<=now && now-end<=86400000)
    return alert('credit','活动已结束，请核对签到和认定材料')
}
export const benefitText = (b:Benefit) => benefitTypes[b.type]+' · '+(b.amount ? b.amount+b.unit : '数量未注明')
export const evidence = (e:Activity) => e.creditVerified ? '认定依据已核实' :
  e.verified ? '组织声明 · 待核实' : e.source==='school' ? '官网说明 · 待核实' : '同学线索 · 待核实'

export function assess(e:Activity,s:Session,p:Check) {
  const start = stamp(s.start), end = stamp(s.end)
  const mark = p.marks.find(m=>m.id===e.id && m.session===s.id) ?? {id:e.id,session:s.id}
  const state = sessionState(e,s,p.now)
  const eligibility:ReturnType<typeof fits> = e.source==='school' && !e.eligible.colleges.length && !e.eligible.grades.length
    ? 'unknown' : fits(e.eligible,p.me)
  const other = p.busy.filter(b=>b.id!==keyOf(e,s))
  const clash = other.find(b=>b.start<(end || start+1) && b.end>start)?.type
  const unknown = p.unknown.length>0 || !s.end
  const uncertain = unknown || eligibility==='unknown'
  const suggest = !state && !clash && eligibility==='yes' && !mark.registered && !mark.attended
  const pref = p.preferences
  const same = p.recorded.includes(e.title)
  const possible = pref.goals.flatMap(g=>e.benefits.filter(b=>fits(b.scope,p.me)==='yes' &&
    b.type===g.type && b.unit && b.unit===g.unit && Number(b.amount)>0 && Number(g.amount)>0)
    .map(b=>Number(b.amount)/Number(g.amount)))
  const fraction = !same && eligibility==='yes' ? Math.min(1,Math.max(0,...possible)) : 0
  const matched = e.creditVerified && fraction>0
  const declared = !matched && fraction>0 && e.verified
  const goal = matched ? 20+fraction : declared ? 10+fraction : 0
  const interest = pref.interests.includes(e.kind)
  const hour = Number(s.start.slice(11,13))
  const time = pref.time === (hour<12 ? '上午' : hour<18 ? '下午' : '晚上')
  const reason = [state,eligibility==='no'?'不符合参加范围':eligibility==='unknown'?'资格待核对':'',
    clash && '与'+clash+'冲突',mark.registered && '已报名',mark.attended && '已参加',
    same && '创新记录有同名项目，请核对',matched && '符合目标，须满足认定条件',
    declared && '组织声明与目标相关，尚未核实',
    interest && '符合兴趣',time && '偏好时段',unknown && '时段待核对'].filter(Boolean).join(' · ')
  const score = Number(suggest)*1000 + Number(!uncertain)*100 + goal +
    (e.benefits.length ? (e.creditVerified?6:e.verified?3:0) : 0) + Number(interest) + Number(time)
  return {event:e, session:s, mark, state, eligibility, clash, uncertain, matched, suggest, score, reason}
}
export type Choice = ReturnType<typeof assess> & {official?:ReturnType<typeof assess>}
export function foldSchool(items:Choice[]) {
  const signature = ({event:e,session:s}:Choice) => JSON.stringify([e.link,e.title,s.start,s.end])
  const official = new Map(items.filter(c=>c.event.source==='school' && c.event.link && c.event.state==='published')
    .map(c=>[signature(c),c]))
  const folded = new Set<Choice>()
  return items.map(c=>{
    if (c.event.source==='school' || c.event.state!=='published') return c
    const match = official.get(signature(c))
    if (!match) return c
    folded.add(match)
    return {...c,official:match}
  }).filter(c=>!folded.has(c))
}
export const ranked = (a:Choice,b:Choice) => b.score-a.score || a.session.start.localeCompare(b.session.start)
export function safeUrl(value:string) {
  try {
    const url = new URL(value)
    return ['http:','https:'].includes(url.protocol) && !url.username && !url.password
  } catch { return false }
}
export function validate(e:Draft) {
  if (!e.title.trim()) return '请填写活动标题'
  if (e.link && !safeUrl(e.link)) return '来源链接须使用 HTTP 或 HTTPS'
  if (new Set(e.sessions.map(s=>s.id)).size!==e.sessions.length) return '场次编号重复，请重新添加'
  for (const [i,s] of e.sessions.entries()) {
    const name = '第 '+(i+1)+' 场'
    if (!s.start || (s.end && s.end<=s.start)) return name+'的结束时间须晚于开始时间'
    if ((s.opens && s.deadline && s.opens>s.deadline) || (s.deadline||s.opens)>(s.end||s.start))
      return name+'的报名时间与活动时间不符'
    if (s.signup && !safeUrl(s.signup)) return name+'的报名链接须使用 HTTP 或 HTTPS'
  }
  return ''
}
