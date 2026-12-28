import { createContext, useContext, useEffect, useState, type ReactNode } from 'react'
import { Check, ChevronRight, Send } from 'lucide-react'
import { day, isLive, useLocal, type Host } from './shared'
import { request, useQuery } from './client'
import { countdown, obj, parseExams, parseWeeks, periods, text, today, type SchoolRecord, type Slot, type Snapshot } from './academicData'
import { busyReason, lessonTimes, overlap, planTimes, type Hours } from './adviceRules'
import { HomeTile } from './HomePlacement'
import { Sheet } from './Discussion'
import { FrogAvatar } from './FrogAvatar'
import { ActivityAdvice } from './CalendarData'
import { FrogEditor, useFrogLook } from './FrogEditor'

type Change = { version: string; changed: number }
type History = Record<string, Change>
type Article = { id:string; title:string; channel:string; revision:number; publishedAt:string; activeUntil?:string; facts?: { deadline?:string; eventDate?:string } }
type Event = {
  id:string; title:string; summary:string; page:string; sub:string; link?:string
  source:string; content?:string; due?:number; changed:number; watched?:boolean; advice:string
  examEnd?:number; lessonDate?:string; overrun?:number
}
const planTime = new Intl.DateTimeFormat('zh-CN',{dateStyle:'short',timeStyle:'short'})

// UI fingerprints only. Keep titles, grades, course details and article bodies out of browser storage.
function fingerprint(value: unknown) {
  let a = 0x811c9dc5, b = 5381
  for (const ch of JSON.stringify(value)) {
    a = Math.imul(a ^ ch.charCodeAt(0),16777619)
    b = Math.imul(b,33) ^ ch.charCodeAt(0)
  }
  return (a >>> 0).toString(36) + '-' + (b >>> 0).toString(36)
}

function useEvents(h: Host, active: boolean) {
  const live = active && isLive && h.online && h.verified
  const [hideGrades] = useLocal('grade-hidden', false)
  const exams = useQuery<SchoolRecord[]>(live ? '/school/exams' : null)
  const scores = useQuery<SchoolRecord[]>(live && !hideGrades ? '/school/scores' : null)
  const schedule = useQuery<Snapshot>(live ? '/school/schedule/snapshot' : null)
  const noticePath = '/campus/articles?channel=notice&activeOnly=true&limit=100'
  type Page = { items: Article[]; nextCursor?: string }
  const notices = useQuery<Page>(live ? noticePath : null, true)
  const [watches] = useLocal<Record<string,number>>('watched-articles',{})
  const [followed, follow] = useState<Article[]>([])
  useEffect(() => {
    if (!live || !notices.data) { follow([]); return }
    if (notices.preview) return
    let valid = true
    async function remaining(first:Page) {
      const found = new Map(first.items.map(x => [x.id,x]))
      let cursor = first.nextCursor
      while (valid && cursor) {
        const page = await request<Page>(noticePath+'&cursor='+encodeURIComponent(cursor))
        for (const x of page.items) found.set(x.id,x)
        cursor = page.nextCursor
      }
      if (!valid) return
      const ids = Object.keys(watches).filter(id => !found.has(id))
      const results = await Promise.allSettled(ids.map(id => request<Article>('/campus/articles/'+encodeURIComponent(id))))
      for (const r of results) if (r.status === 'fulfilled') found.set(r.value.id,r.value)
      for (const x of first.items) found.delete(x.id)
      if (valid) follow([...found.values()])
    }
    void remaining(notices.data).catch(() => { if (valid) follow([]) })
    return () => { valid = false }
  // 第一页返回 304 时，后续页与单独关注的文章仍需分别核验。
  },[h.account,live,watches,notices.data,notices.checked,notices.preview])
  const [history, save] = useLocal<History>('event-versions',{})
  const [clock, tick] = useState(Date.now)
  useEffect(() => {
    // Exam times have minute precision. Recheck immediately after a background tab resumes.
    let timer: number
    function refresh() {
      window.clearTimeout(timer)
      const now = Date.now()
      tick(now)
      timer = window.setTimeout(refresh, 30000 - now % 30000)
    }
    refresh()
    document.addEventListener('visibilitychange', refresh)
    window.addEventListener('focus', refresh)
    return () => {
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', refresh)
      window.removeEventListener('focus', refresh)
    }
  },[])
  const next = {...history}
  const events: Event[] = []
  function observe(ref: string, content: unknown, seen=false) {
    const key = fingerprint(ref), version = fingerprint(content)
    const old = history[key]
    const changed = old?.version === version ? old.changed : old || seen ? clock : 0
    next[key] = {version,changed}
    return { id:key+'-'+version+'-'+changed, changed }
  }
  const data = exams.data ?? []
  for (const x of parseExams(data)) {
    const row = data[Number(x.id.slice(5))]
    const cancel = row.data.cancelled === true || x.raw.includes('取消')
    const change = observe('exam:'+row.scope+':'+row.key,[x.title,x.startAt,x.endAt,x.room,x.seat,cancel],!!history.exams)
    if (cancel ? !change.changed : !x.startAt || x.endAt <= clock) continue
    events.push({...change, title:x.title+' · 考试',page:'教务',sub:'考试安排',link:x.id,source:'考试',
      due:cancel ? undefined : x.startAt,examEnd:cancel ? undefined : x.endAt,summary:cancel ? '考试已取消' :
        [countdown(x,clock)+(x.startAt>clock?'后开考':''),x.raw,x.room,x.seat && '座位 '+x.seat].filter(Boolean).join(' · '),
      advice:cancel ? '请核对新的考试安排，再调整复习计划。' : x.startAt <= clock ? '考试正在进行，结束后再复盘。' :
        x.startAt-clock <= 7200000 ? '临近开考，请核对考场、座位和证件，留足路上时间。' : '先确认考场和时间，再按剩余天数分配复习与模拟练习。'})
  }
  if (exams.data) next.exams = {version:'1',changed:0}
  for (const row of scores.data || []) {
    const c = obj(row.data.course)
    if (!c.课程名称 || ![c.最终成绩,c.总成绩,c.成绩].some(x => text(x).trim())) continue
    const change = observe('score:'+row.scope+':'+row.key,(row as SchoolRecord & {revision:number}).revision,!!history.scores)
    if (change.changed) events.push({...change,title:text(c.课程名称)+' · 成绩更新',summary:'点击查看本次成绩',content:row.scope+' · '+(text(c.最终成绩) || text(c.成绩) || text(c.总成绩)),
      page:'教务',sub:'成绩',source:'成绩',advice:'核对成绩后，可以把薄弱章节记入下一阶段计划。'})
  }
  if (scores.data) next.scores = {version:'1',changed:0}
  const weeks = parseWeeks(schedule.data)
  for (const week of weeks) for (const date of week.dates) {
    if (date < today()) continue
    const items = week.lessons.filter(l => l.date===date).map(l => [l.title,l.period,l.room].filter(Boolean).join(' · ')).sort()
    const change = observe('course:'+week.term+date,items)
    if (change.changed) events.push({...change,title:date+' 课表调整',summary:items.join('，') || '当天没有课程',
      page:'教务',sub:'课程表',source:'课表',lessonDate:date,due:Date.parse(date+'T00:00:00+08:00'),advice:'请核对最新节次和教室，留意与已有安排的冲突。'})
  }
  const seen = new Set<string>()
  for (const x of live && notices.data ? [...notices.data.items,...followed] : []) {
    if (seen.has(x.id)) continue
    seen.add(x.id)
    const end = Date.parse(x.activeUntil || '')
    if (end <= clock || x.channel !== 'notice' && !(x.id in watches)) continue
    const watched = x.id in watches && x.revision > watches[x.id]
    const deadline = x.facts?.eventDate ? NaN : end
    const change = observe('notice:'+x.id,x.revision)
    if (!watched && (x.channel !== 'notice' || (!/重要|紧急|停课|调课/.test(x.title) && !(deadline-clock <= 48*3600000)))) continue
    const channel = ({notice:'通知公告',lecture:'学术讲座',abroad:'留学咨询',disclosure:'信息公开'} as Record<string,string>)[x.channel] || '校招信息'
    events.push({...change,changed:change.changed || Date.parse(x.publishedAt),title:x.title,
      summary:x.facts?.deadline ? '截止 '+x.facts.deadline : x.publishedAt.slice(0,10)+' · 学校通知',watched,
      due:deadline || undefined,page:'校园',sub:channel,link:x.id,source:x.channel==='notice'?'学校通知':'关注更新',advice:'请核对通知里的适用范围与办理时间，避免错过截止日期。'})
  }
  if (!isLive && h.verified) events.push({id:'demo-math',title:'高等数学 · 考试',summary:'还有 5 天 · '+day(5),
    due:clock+5*86400000,changed:0,page:'教务',sub:'考试安排',source:'考试',advice:'还有 5 天，可以先梳理薄弱章节，留出最后两天做模拟题。'})
  const preview = exams.preview || scores.preview || schedule.preview || notices.preview
  useEffect(() => {
    if (!preview && JSON.stringify(next)!==JSON.stringify(history)) save(next)
  },[preview,history, exams.data,scores.data,schedule.data,notices.data,followed,clock,save])
  const urgent = (e:Event,hours:number) => Number(e.due !== undefined && e.due-clock <= hours*3600000)
  events.sort((a,b) => urgent(b,24)-urgent(a,24) || Number(!!b.watched)-Number(!!a.watched)
    || urgent(b,48)-urgent(a,48) || b.changed-a.changed || (a.due??Infinity)-(b.due??Infinity) || a.id.localeCompare(b.id))
  const examsReady = live && !exams.checking && !!exams.data
  const scheduleReady = live && !schedule.checking && !!schedule.data
  return {items:events,preview,clock,weeks,examsReady,scheduleReady}
}

const Events = createContext<ReturnType<typeof useEvents> | null>(null)

// 网页在侧栏与正文之间切换时继续使用同一组已授权的查询。
export function HomeEventProvider({host,active,children}: {host:Host; active:boolean; children:ReactNode}) {
  const items = useEvents(host,active)
  return <Events.Provider value={items}>{children}</Events.Provider>
}

function LocalCalendar({render}: {render:(slots:Slot[]) => ReactNode}) {
  const [slots] = useLocal<Slot[]>('events',[])
  return render(slots)
}

function RiskReminder({id,expires,now,toast,pause,deadline}: {
  id:string; expires:number; now:number; toast:Host['toast']; pause:string; deadline:boolean
}) {
  const [focus] = useLocal('focus-session',{end:0})
  const [,save] = useLocal<string[]>('advice-warnings',[])
  const reason = pause || (focus.end > now ? '专注中' : '')
  useEffect(() => {
    if (document.hidden || !document.hasFocus() || document.querySelector('dialog[open],.home-edit-bar')
      || reason || expires <= Date.now()) return
    let fresh = false
    try {
      save(previous => {
        if (previous.includes(id)) return previous
        fresh = true
        return [...previous,id].slice(-128)
      })
    } catch {
      // useLocal reports storage-full. Stay quiet if this warning cannot be deduplicated.
      return
    }
    if (fresh) toast(deadline ? '有安排晚于截止时间，请查看奶蛙建议' : '已有安排发生时间冲突，请查看奶蛙建议')
  },[id,expires,now,reason,deadline,toast,save])
  return reason ? <p className="muted">{reason}，暂不弹出提醒。</p> : null
}

export function HomeEvents({host:h,show}: {host:Host; show:boolean}) {
  const {items,preview,clock,weeks,examsReady,scheduleReady} = useContext(Events)!
  const [look, saveLook] = useFrogLook()
  const [reading, read] = useState('')
  const [hidden, hide] = useLocal<string[]>('event-hidden',[])
  const [ignored, ignore] = useLocal<string[]>('event-advice-hidden',[])
  const [sources, permit] = useLocal<string[]>('home-advice',isLive ? [] : ['考试'])
  const [strong, setStrong] = useLocal('advice-strong',false)
  const [quiet, setQuiet] = useLocal('advice-quiet',false)
  const [busyUntil, setBusyUntil] = useLocal('advice-busy-until',0)
  const [hours, setHours] = useLocal<Hours>('advice-hours',{})
  const [archive, toggle] = useState(false)
  const [all, list] = useState(false)
  const [settings, manage] = useState(false)
  const [selected, select] = useState('')
  const [undo, remember] = useState<string[]>([])
  const active = items.filter(x => !hidden.includes(x.id))
  const current = items.find(x => x.id === selected)
  const tasks = sources.includes('待办时段') && h.board.ready
    ? h.tasks.filter(t => !h.board.status.conflicts[t.id]) : []
  const taskPlans = planTimes(tasks,[])
  const overruns: Event[] = []
  for (const plan of taskPlans) {
    if (!plan.deadline || plan.deadline <= clock || plan.end <= plan.deadline) continue
    overruns.push({id:fingerprint(['overrun',plan]),title:'待办时段需核对',source:'待办时段',
      page:'学习规划',sub:'待办清单',link:plan.id,changed:0,overrun:plan.deadline,
      summary:'计划结束 '+planTime.format(plan.end)+' · 截止 '+planTime.format(plan.deadline),
      advice:'计划结束晚于截止时间。请核对时段，原安排未改动。'})
  }
  overruns.sort((a,b) => a.overrun!-b.overrun!)
  const permitted = [...overruns,...items.filter(x => sources.includes(x.source))]
  const allowed = permitted.filter(x => !ignored.includes(x.id))
  const dismissed = permitted.filter(x => ignored.includes(x.id))
  useEffect(() => {
    if (!undo.length) return
    const timer = setTimeout(() => remember([]),5000)
    return () => clearTimeout(timer)
  },[undo])
  function dismiss(ids:string[]) {
    hide(old => [...new Set([...old,...ids])])
    remember(ids)
  }
  function toggleEvent(id:string) {
    if (hidden.includes(id)) hide(old => old.filter(x => x !== id))
    else dismiss([id])
  }
  function row(x:Event, detail:boolean) {
    const archived = hidden.includes(x.id)
    return <div className="wx-event" key={x.id}>
      <button disabled={preview} aria-label={(archived ? '恢复 ' : '关闭事项 ')+x.title}
        title={archived ? '恢复此事项' : '关闭此事项'}
        onClick={() => toggleEvent(x.id)}>
        {archived ? '↶' : <Check size={15}/>}
      </button>
      <button onClick={() => detail ? select(x.id) : list(true)}>
        <strong>{x.title}</strong><small>{x.summary}</small>
      </button>
    </div>
  }
  const clear = <button className="ghost" disabled={preview} onClick={() => dismiss(active.map(x => x.id))}>一键清空</button>
  function card(personal: Slot[]) {
    const plans = [...taskPlans,...planTimes([],personal)]
    const suggestions = allowed.map(x => {
      const times = examsReady && x.due && x.examEnd ? [{start:x.due,end:x.examEnd}] :
        scheduleReady && x.lessonDate ? lessonTimes(weeks,x.lessonDate,hours) : []
      const clash = overlap(times,plans,clock)
      return {...x,clash,advice:clash ? x.source+'与已安排的'+clash.plan.type+'时段重叠。请核对时间，再决定是否调整。' : x.advice}
    })
    const advice = suggestions.find(x => x.clash) ?? suggestions[0]
    const detail = suggestions.find(x => x.id === reading)
    const conflict = detail?.clash?.plan
    const clash = advice?.clash
    const expires = clash?.item.start ?? advice?.overrun
    const alert = strong && expires && examsReady && scheduleReady && !preview && !settings && !all && !detail &&
      !hidden.includes(advice.id) && sources.includes('课表') && sources.includes('考试')
    const pause = !alert ? '' : quiet ? '免打扰' : busyUntil > clock ? '忙碌中' :
      items.some(x => x.examEnd && x.due! <= clock) ? '考试中' :
      busyReason(plans,lessonTimes(weeks,today(),hours),clock)
    return <>
      <button className="ask-tile" onClick={() => advice ? read(advice.id) : h.panel('奶蛙')}>
        <FrogAvatar look={look} size={40} animate={false} scene={advice ? 'advice' : 'idle'} />{advice ? '奶蛙建议' : '问问奶蛙'}{advice ? <ChevronRight size={16}/> : <Send size={16}/>}
      </button>
      <FrogEditor compact look={look} save={saveLook} />
      <button className="ghost" aria-label="管理奶蛙建议" onClick={() => manage(true)}>···</button>
      {!advice && <ActivityAdvice host={h}/>}
      {advice && <div>
        <button className="advice-preview" onClick={() => read(advice.id)}>
          <strong>{advice.title}</strong><span>{advice.advice}</span>
        </button>
        {alert && <RiskReminder id={clash ? fingerprint([advice.source,clash.item,clash.plan]) : advice.id}
          expires={expires} now={clock} toast={h.toast} pause={pause} deadline={!!advice.overrun}/>}
        <button className="ghost" onClick={() => read(advice.id)}>查看详情</button>
        <button className="ghost" disabled={preview} onClick={() => ignore([...ignored,advice.id])}>忽略</button>
      </div>}
      {detail && <Sheet title="奶蛙建议" close={() => read('')}>
        <div className="wx-list">
          <h3>{detail.title}</h3>
          <p>{detail.content || detail.summary}</p>
          <p>{detail.advice}</p>
          <button className="btn primary" onClick={() => {
            read(''); h.go(detail.page,detail.sub,detail.link)
          }}>查看{detail.sub}</button>
          {conflict && <button className="btn" onClick={() => {
            read(''); h.go('学习规划',conflict.type==='待办'?'待办清单':'日历',conflict.id)
          }}>查看冲突{conflict.type}</button>}
        </div>
      </Sheet>}
    </>
  }
  return <>
    {show && !!active.length && <HomeTile name="重要事情"><section className="wx-events">
      <button className="side-title" onClick={() => list(true)}>重要事情 <small>全部 {active.length}</small><ChevronRight/></button>
      {active.slice(0,2).map(x => row(x,false))}
      {clear}
    </section></HomeTile>}
    <HomeTile name="奶蛙助手"><div className="wx-assistant">
      {sources.includes('个人日程') ? <LocalCalendar render={card}/> : card([])}
    </div></HomeTile>
    {(!show || !active.length || !!undo.length) && <div className="wx-history">
      {(!show || !active.length) && <button className="ghost" onClick={() => list(true)}>全部重要事情</button>}
      {!!undo.length && <button className="ghost" onClick={() => { hide(old => old.filter(x => !undo.includes(x))); remember([]) }}>撤销收起</button>}
    </div>}
    {settings && <Sheet title="奶蛙主动建议" full close={() => manage(false)}>
      <div className="wx-list">
      <h3>陪伴模式</h3>
      <label className="setting-row">弱陪伴<input type="radio" name="mode" checked={!strong} onChange={() => setStrong(false)}/></label>
      <label className="setting-row">强提醒<input type="radio" name="mode" checked={strong} onChange={() => setStrong(true)}/></label>
      <p>{strong ? '课考冲突、待办计划结束晚于截止时间时，网页前台提示一次。专注、上课、考试和已授权的个人安排期间保持安静，结束后再核对。' : '建议只在卡片里显示，不弹出提示。'}</p>
      {strong && <>
        <label className="setting-row">免打扰<input type="checkbox" checked={quiet} onChange={() => setQuiet(!quiet)}/></label>
        {busyUntil > clock
          ? <div className="setting-row">忙碌至 {new Date(busyUntil).toLocaleTimeString('zh-CN',{hour:'2-digit',minute:'2-digit'})}
              <button className="btn" onClick={() => setBusyUntil(0)}>结束忙碌</button></div>
          : <button className="btn" onClick={() => setBusyUntil(Date.now()+30*60000)}>忙碌 30 分钟</button>}
      </>}
      <h3>允许本机分析</h3>
      <p>仅在本机比对，不发给外部模型。待办时段包含计划起止时间和明确的截止时间。强提醒需开启考试、课表和至少一种个人安排。无法确定上课时间时只显示卡片。</p>
      {['考试','课表','待办时段','个人日程','成绩','学校通知','关注更新'].map(source =>
        <label className="setting-row" key={source}>{source}<input type="checkbox" checked={sources.includes(source)}
          onChange={() => permit(sources.includes(source) ? sources.filter(x => x!==source) : [...sources,source])}/></label>)}
      {sources.includes('课表') && <details>
        <summary>课程作息</summary>
        <p>按北京时间填写每节课的开始和结束时间。未填或结束不晚于开始时，该节作息待核实。</p>
        {periods.map(period => <div className="setting-row" key={period}>
          {period} 节
          {(['start','end'] as const).map(k => <input key={k} type="time" aria-label={period+' 节'+(k==='start'?'开始':'结束')}
            value={hours[period]?.[k] ?? ''} onChange={e => setHours({...hours,[period]:{...hours[period],[k]:e.target.value}})}/>)}
        </div>)}
      </details>}
      {!!dismissed.length && <>
        <h3>已忽略的建议</h3>
        {dismissed.map(x => <button className="btn" key={x.id} disabled={preview}
          onClick={() => ignore(old => old.filter(id => id !== x.id))}>恢复 {x.overrun ? x.summary : x.title}</button>)}
      </>}
      </div>
    </Sheet>}
    {all && <Sheet title="重要事情" full close={() => { list(false); select(''); toggle(false) }}>
      <div className="wx-list">
        {current ? <>
          <button className="ghost" onClick={() => select('')}>‹ 返回列表</button>
          <h3>{current.title}</h3><p>{current.content || current.summary}</p>
          <button className="ghost" disabled={preview} onClick={() => {
            toggleEvent(current.id)
            select('')
          }}>{hidden.includes(current.id) ? '恢复此事项' : '关闭此事项'}</button>
          <button className="btn primary" onClick={() => {
            list(false); select(''); h.go(current.page,current.sub,current.link)
          }}>查看{current.sub}</button>
        </> : <>
          <div className="tabs">
            <button className={!archive?'active':''} onClick={() => toggle(false)}>待查看 {active.length}</button>
            <button className={archive?'active':''} onClick={() => toggle(true)}>已收起 {items.length-active.length}</button>
          </div>
          {items.filter(x => hidden.includes(x.id)===archive).map(x => row(x,true))}
          {!archive && !!active.length && clear}
          {(archive ? items.length===active.length : !active.length) && <p>暂无事件</p>}
        </>}
      </div>
    </Sheet>}
  </>
}
