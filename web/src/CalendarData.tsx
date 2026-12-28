import {createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode} from 'react'
import {useQuery,request} from './client'
import {useLocal, type Host} from './shared'
import {obj, parseExams, parseWeeks, text, type SchoolRecord, type Slot, type Snapshot} from './academicData'
import {lessonTimes, planTimes, type Hours} from './adviceRules'
import {assess, chinaMinute, defaults, foldSchool, inRange, keyOf, lastDay, ranked, reminder, shift, stamp,
  type Activity, type Listing, type Mark, type Profile, type Session} from './calendarRules'

export const endpoint = '/campus/events'
export const rangePath = (from:string,to=shift(from,30)) => endpoint+'?from='+from+'&to='+to
export const onePath = (id:string,mine=false) => endpoint+'?id='+encodeURIComponent(id)+(mine?'&mine=true':'')
export function post<T=void>(body:object) {
  return request<T>(endpoint,{method:'POST',body:JSON.stringify(body)})
}

const same = (a:Mark,b:Mark) => a.id===b.id && a.session===b.session
const marked = (m:Mark) => !!(m.followed || m.registered || m.attended || m.remind)
const merge = (all:Mark[],next:Mark) => [...all.filter(m=>!same(m,next)),next].filter(marked)

function useTracked(active:boolean, host:Host) {
  const [prefs,setPrefs] = useLocal('activity-settings',defaults)
  const [local,save] = useLocal<Mark[]>('activity-marks',[])
  const synced = useQuery<{items:Mark[]}>(active && prefs.sync ? endpoint+'/marks' : null)
  const marks = useMemo(()=>{
    if (!prefs.sync) return local
    const cloud = synced.checking ? [] : synced.data?.items ?? []
    return [...local.map(m=>({...m,followed:false,registered:false,...cloud.find(x=>same(x,m))})),
      ...cloud.filter(m=>!local.some(x=>same(x,m)))].filter(marked)
  },[local,synced.data,synced.checking,prefs.sync])
  const [iteration,refresh] = useState(0)
  const ids = active ? [...new Set(marks.map(m=>m.id))].sort().join(',') : ''
  const key = ids && ids+':'+iteration
  const [read,receive] = useState<{key:string; items:Activity[]; failed:boolean}>()
  useEffect(()=>{
    if (!key) {receive(undefined);return}
    let current = true
    async function load() {
      const wanted = ids.split(',')
      const items:Activity[] = []
      let failed = false
      // Bound concurrent detail reads. Only resolved, currently visible events can supply times.
      while (current && wanted.length) {
        await Promise.all(wanted.splice(0,4).map(async id=>{
          try {
            const one = await request<Listing>(onePath(id))
            items.push(...one.items)
          } catch { failed = true }
        }))
      }
      if (current) receive({key,items,failed})
    }
    void load()
    return ()=>{current=false}
  },[key,ids])
  const reload = useCallback(()=>refresh(n=>n+1),[])
  useEffect(()=>{
    window.addEventListener('refresh-web',reload)
    return ()=>window.removeEventListener('refresh-web',reload)
  },[reload])
  async function mark(m:Mark,patch:Partial<Mark>) {
    const next = {...m,...patch}
    if (prefs.sync && ('followed' in patch || 'registered' in patch)) {
      if (synced.error || synced.checking) throw Error('同步尚未核实，请重试')
      await post({op:'mark',id:m.id,session:m.session,followed:!!next.followed,registered:!!next.registered})
      synced.reload()
    }
    save(old=>merge(old,next))
    host.toast('场次记录已更新')
  }
  return {prefs,setPrefs,marks,mark,save,synced,reload,tracked:read?.key===key ? read : undefined,waiting:!!key && read?.key!==key}
}

function useCalendar(host:Host) {
  const [settings] = useLocal('activity-settings',defaults)
  const [local] = useLocal<Mark[]>('activity-marks',[])
  const [clock,tick] = useState(Date.now)
  const [denied,deny] = useState(false)
  const active = !!host.live && host.verified && host.online && !denied && !host.identityState
  const personal = active && (host.page==='活动日历' || (host.page==='首页' && settings.allow.includes('首页建议')))
  const alerts = active && local.some(m=>m.remind)
  const records = useTracked(personal || alerts,host)
  const {prefs,marks,tracked,waiting,synced,reload} = records
  useEffect(()=>{
    function block(){deny(true)}
    window.addEventListener('campus-access-denied',block)
    return ()=>window.removeEventListener('campus-access-denied',block)
  },[])
  useEffect(()=>{
    if (!personal && !alerts) return
    const timer = setInterval(()=>tick(Date.now()),30000)
    const refresh = ()=>tick(Date.now())
    document.addEventListener('visibilitychange',refresh)
    refresh()
    return ()=>{
      clearInterval(timer)
      document.removeEventListener('visibilitychange',refresh)
    }
  },[personal,alerts])
  useEffect(()=>{
    if (!alerts) return
    const timer = setInterval(()=>{if (!document.hidden) reload()},5*60000)
    return ()=>clearInterval(timer)
  },[alerts,reload])
  const now = chinaMinute(clock)
  const today = now.slice(0,10)
  const allows = (key:string) => (personal || alerts) && prefs.allow.includes(key)
  const exams = useQuery<SchoolRecord[]>(allows('考试')?'/school/exams':null)
  const schedule = useQuery<Snapshot>(allows('课表')?'/school/schedule/snapshot':null)
  const innovation = useQuery<SchoolRecord[]>(personal && allows('创新记录')?'/school/innovation':null)
  const [hours,setHours] = useLocal<Hours>('advice-hours',{})
  const [slots,saveSlots] = useLocal<Slot[]>('events',[])
  const plans = planTimes(allows('待办时段') && host.board.ready ?
    host.tasks.filter(t=>!host.board.status.conflicts[t.id]) : [],allows('个人日程')?slots:[])
  const weeks = parseWeeks(schedule.checking ? undefined : schedule.data)
  const tests = parseExams(exams.checking ? [] : exams.data || []).filter(x=>
    exams.data?.[Number(x.id.slice(5))]?.data.cancelled!==true && !x.raw.includes('取消'))
  const lessons = weeks.flatMap(w=>w.lessons)
  const recorded = (innovation.checking ? [] : innovation.data || []).flatMap(row=>
    ['课程名称','讲座名称','项目名称','竞赛名称'].map(k=>text(obj(row.data.detail)[k])).filter(Boolean))
  const registrations = (tracked?.items || []).filter(e=>e.state==='published').flatMap(e=>
    e.sessions.filter(s=>marks.some(m=>m.registered && m.id===e.id && m.session===s.id)).map(s=>
      ({id:keyOf(e,s),type:'已报名活动',start:stamp(s.start),end:stamp(s.end)})))
  function assessSession(e:Activity,s:Session,me:Profile) {
    const dates = [...new Set(weeks.flatMap(w=>w.dates).filter(date=>inRange(s,date)))]
    const count = 1+(Date.parse(lastDay(s))-Date.parse(s.start.slice(0,10)))/86400000
    const classes = dates.flatMap(d=>lessonTimes(weeks,d,hours))
    const unknown = [
      (!allows('课表') || dates.length!==count || classes.includes(null)) && '课表',
      (!allows('考试') || exams.checking || !exams.data || tests.some(x=>!x.startAt)) && '考试',
      (!allows('待办时段') || !host.board.ready) && '待办',
      (!allows('已报名活动') || waiting || synced.checking || synced.error || tracked?.failed ||
        registrations.some(b=>!b.end && b.id!==keyOf(e,s))) && '已报名活动',
    ].filter((x):x is string=>!!x)
    return assess(e,s,{now,me,marks,preferences:prefs,recorded,unknown,busy:[
      ...plans,...(allows('已报名活动')?registrations.filter(b=>b.end):[]),
      ...classes.flatMap(c=>c?[{...c,type:'课程'}]:[]),
      ...tests.map(x=>({start:x.startAt,end:x.endAt,type:'考试'}))
    ]})
  }
  return {...records,now,today,denied,retry:()=>deny(false),active,assessSession,tests,lessons,hours,setHours,
    saveSlots,slots,plans,recorded,innovation,schedule,exams}
}

export type CalendarData = ReturnType<typeof useCalendar>
const Context = createContext<CalendarData|null>(null)
export const useActivities = ()=>useContext(Context)!

function Reminders({host:h,data:d}:{host:Host; data:CalendarData}) {
  const [quiet] = useLocal('advice-quiet',false)
  const [focus] = useLocal('focus-session',{end:0})
  const [busy] = useLocal('advice-busy-until',0)
  useEffect(()=>{
    const now = Date.now()
    if (!d.active || quiet || busy>now || focus.end>now || document.hidden || !document.hasFocus()
      || document.querySelector('dialog[open]') || d.plans.some(b=>b.start<=now && now<b.end)
      || d.tests.some(b=>b.startAt<=now && now<b.endAt)) return
    if (d.prefs.allow.includes('课表') && lessonTimes(parseWeeks(d.schedule.data),d.today,d.hours)
      .some(b=>!b || (b.start<=now && now<b.end))) return
    for (const m of d.marks.filter(m=>m.remind)) {
      const e = d.tracked?.items.find(e=>e.id===m.id)
      if (!e) continue
      const s = e.sessions.find(s=>s.id===m.session)
      const alert = reminder(e,s,m,now)
      if (!alert) continue
      let fresh = false
      d.save(old=>old.map(x=>{
        if (!same(x,m) || !x.remind || x.sent?.includes(alert.key)) return x
        fresh = true
        return {...x,sent:[...(x.sent||[]),alert.key]}
      }))
      if (fresh) h.toast(alert.message)
      break
    }
  },[d,h,quiet,busy,focus])
  return null
}
export function CalendarProvider({host,children}:{host:Host; children:ReactNode}) {
  const data = useCalendar(host)
  return <Context.Provider value={data}>
    {data.active && data.marks.some(m=>m.remind) && <Reminders host={host} data={data}/>}
    {children}
  </Context.Provider>
}

export function ActivityAdvice({host:h}:{host:Host}) {
  const d = useActivities()
  const q = useQuery<Listing>(d.active && d.prefs.allow.includes('首页建议') && h.page==='首页'?rangePath(d.today):null)
  if (!q.data || q.checking) return null
  const page = q.data
  const item = foldSchool(page.items.flatMap(e=>e.sessions.filter(s=>inRange(s,d.today,shift(d.today,30)))
    .map(s=>d.assessSession(e,s,page.me)))).filter(c=>c.suggest).sort(ranked)[0]
  return item ? <button className="advice-preview" onClick={()=>h.go('活动日历',item.session.id,item.event.id)}>
    <strong>校园活动 · {item.event.title}</strong>
    <span>{item.session.start.replace('T',' ')} · {item.reason || '查看场次'}</span>
  </button> : null
}
