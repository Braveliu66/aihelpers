import {useEffect,useState} from 'react'
import {Bell,CalendarDays,ChevronLeft,ChevronRight,Clock3,MapPin,Plus,RefreshCw,Search,SlidersHorizontal,Sparkles} from 'lucide-react'
import {type Host} from './shared'
import {today,weekDays} from './academicData'
import {request,useQuery} from './client'
import {endpoint,onePath,rangePath,useActivities,type CalendarData} from './CalendarData'
import {ActivityDetail,sessionText} from './ActivityDetail'
import {Author,Editor,Popup,PreferencesPanel} from './CalendarEditor'
import {all,assess,benefitText,benefitTypes,calendarDays,chinaMinute,defaults,evidence,foldSchool,inRange,keyOf,kinds,ranked,signupMode,
  shift,states,type Activity,type Choice,type Listing,type Profile,type Session} from './calendarRules'
import './activities.css'

function samples(day:string):Listing {
  const entries = [
    ['海上观星夜 · 把冬季星空带回家','天文与摄影社','文化艺术','蓝湾观景台',1,'19:00','21:00','从猎户座出发，用星图寻找夜空里的冬季大三角。现场提供望远镜与简易星盘，记得穿暖一点。'],
    ['一小时海岸清洁行动','蓝湾志愿队','志愿服务','东门集合',2,'09:00','10:00','沿海岸步道分组清理垃圾，手套和垃圾袋由志愿队提供。'],
    ['纸上造船 · 结构设计挑战','创客空间','创新创业','实践楼 203',2,'14:00','16:00','用有限材料做出承重最高的小船，现场自由组队。'],
    ['周末飞盘开放场','小屿','体育运动','西操场',3,'16:00','17:30','欢迎第一次接触飞盘的同学。'],
    ['胶片与光影 · 校园漫步','拾光摄影社','社团活动','图书馆南门',4,'15:30','17:00','一起练习构图和自然光。'],
    ['深海声学与鲸歌','虚构校园官网','学术讲座','蓝湾报告厅',6,'18:30','20:00','从一段声谱认识海洋里的远距离通信。'],
  ] as const
  const items = entries.map(([title,nickname,kind,place,n,start,end,summary],i):Activity=>({
    id:'demo'+i,title,nickname,kind,summary,version:1,state:'published',source:i===5?'school':i===3?'student':'org',
    owned:false,verified:i!==3 && i!==5,creditVerified:i===0 || i===1,orgId:'',host:nickname,eligible:all,visible:all,link:'',note:'',
    sessions:[{id:'one',start:shift(day,n)+'T'+start,end:shift(day,n)+'T'+end,place,limit:i===5?0:30,full:i===4,opens:'',
      deadline:i===5?'':shift(day,n)+'T08:00',signup:'',instructions:'这是预览场次，无法实际报名。'}],
    benefits:i<3?[{scope:all,type:i===0?'culture':i===1?'volunteer':'innovation',amount:i===2?'0.5':'1',unit:['次','小时','学分'][i],
      label:'',condition:'全程参与并完成签到，以最终审核为准。'}]:[]
  }))
  return {items,more:false,version:'',me:{...all,grade:'',college:'',orgs:[]}}
}

function NightSky() {
  return <svg className="ac-night" viewBox="0 0 420 240" preserveAspectRatio="xMaxYMax slice" aria-hidden="true">
    <g className="ac-stars" fill="#fffdef">
      {Array.from({length:48},(_,i)=><circle key={i} cx={(i*111)%418} cy={9+(i*i*83)%152} r={i%5===0?1.6:.8}/>)}
      <path d="M202 30l2 7 7 2-7 2-2 7-2-7-7-2 7-2ZM381 95l2 7 7 2-7 2-2 7-2-7-7-2 7-2Z"/>
    </g>
    <circle cx="317" cy="89" r="61" fill="#fee5ab" opacity=".08"/>
    <circle cx="317" cy="89" r="47" fill="#ffda8a"/>
    <path d="M0 181Q102 110 191 150T306 136Q345 96 420 122V240H0Z" fill="#418c95"/>
    <path d="M0 168H420V240H0Z" fill="#4ca0a6"/>
    <path d="M336 174h-47m-6 5h41m-18 5h27m-36 8h17m7 5h10M122 176h63m-13 12h34m-63 15h20" stroke="#ffe6ac" strokeWidth="2" strokeLinecap="round"/>
    <path d="M420 152Q361 174 356 206Q287 226 208 240H420Z" fill="#103f52"/>
    <g className="ac-sail">
      <path d="M235 184v-46l-25 46Zm4 0v-32l18 32Z" fill="#fff3ce"/>
      <path d="M206 187h55l-9 8h-36Z" fill="#183b49"/>
    </g>
  </svg>
}
function EventCard({c,open,featured}:{c:Choice;open:()=>void;featured:boolean}) {
  const {event:e,session:s,mark:m}=c
  return <button className={'ac-card'+(featured?' ac-featured':'')} onClick={open}>
    {featured && <NightSky/>}
    <span className="ac-tagline">
      {featured && <span><Sparkles size={15}/>为你推荐</span>}
      <span>{e.kind}</span>
      {c.official && <span>关联官网</span>}
      {e.state!=='published' || e.owned ? <span>{states[e.state]}</span> : null}
      {!!m.remind && <Bell size={15} aria-label="已开启提醒"/>}
      {!featured && <ChevronRight size={18}/>}
    </span>
    <strong className="ac-title">{e.title}</strong>
    <Author event={e}/>
    <span className="ac-time"><Clock3 size={15}/>{sessionText(s).slice(5)}</span>
    <span className="ac-time"><MapPin size={15}/>{s.place||'地点待确认'}{s.limit>0?' · 总名额 '+s.limit+' 人':''}</span>
    {!!e.benefits.length && <span className="ac-tagline"><b>{benefitText(e.benefits[0])}{e.benefits.length>1?' 等':''}</b>{evidence(e)}</span>}
    {c.reason && <span className="ac-reason">{c.reason}</span>}
    {e.note && <span className="ac-warn">{e.note}</span>}
  </button>
}

function useFeed(path:string|null) {
  const first = useQuery<Listing>(path)
  const [more,save] = useState<{key:string;list:Listing}>()
  const [busy,wait] = useState(false)
  const [error,fail] = useState('')
  const key = path+':'+first.checked+':'+first.data?.version
  const data = first.checking || !first.data ? undefined : more?.key===key ? more.list : first.data
  useEffect(()=>{save(undefined);fail('')},[path,first.checked])
  async function load() {
    if (!path || !data || busy) return
    wait(true)
    fail('')
    try {
      const next = await request<Listing>(path+'&offset='+data.items.length)
      save({key,list:{...next,items:[...data.items,...next.items]}})
    } catch(e) {fail((e as Error).message)}
    finally {wait(false)}
  }
  return {...first,data,load,busy,moreError:error}
}
function dateLabel(date:string) {
  return Number(date.slice(5,7))+' 月 '+Number(date.slice(8))+' 日'
}
function Dates({date,set,days,list,month,d,now}:{date:string;set:(s:string)=>void;days:string[];list:Choice[];month:boolean;d?:CalendarData;now:string}) {
  const slots = [...d?.lessons||[],...d?.tests||[]]
  const move = (delta:number) => set(month ? shift(date.slice(0,7)+'-01',delta>0?32:-1).slice(0,7)+'-01' : shift(date,delta*7))
  return <div className="ac-dates">
    <div className="ac-row">
      <h3>{date.slice(0,4)} 年 {Number(date.slice(5,7))} 月</h3>
      <div className="ac-wrap">
        <button className="icon" aria-label="上一页日期" onClick={()=>move(-1)}><ChevronLeft/></button>
        <button className="ghost" onClick={()=>set(now)}>今天</button>
        <button className="icon" aria-label="下一页日期" onClick={()=>move(1)}><ChevronRight/></button>
      </div>
    </div>
    <div className="ac-days">
      {weekDays.map(n=><small key={n}>{n}</small>)}
      {days.map(day=>{
        const count = list.filter(x=>inRange(x.session,day)).length
        return <button key={day} aria-label={day+' · '+count+' 场'} aria-pressed={date===day}
          className={day===now?'ac-today':day.slice(5,7)!==date.slice(5,7)?'muted':''} onClick={()=>set(day)}>
          {Number(day.slice(8))}
          <span>
            {count>0 && <i title={count+' 场活动'}/>}
            {slots.some(x=>x.kind===0 && x.date===day) && <i className="ac-class"/>}
            {slots.some(x=>x.kind===1 && x.date===day) && <i className="ac-test"/>}
          </span>
        </button>
      })}
    </div>
    <div className="ac-legend"><i/>活动<i className="ac-class"/>课程<i className="ac-test"/>考试</div>
    {slots.filter(s=>s.date===date).map(s=><p key={s.id}>{s.kind===0?'课 · '+s.period+' 节':'考 · '+s.time}　{s.title}</p>)}
    {d && !d.prefs.allow.includes('课表') && <small>可在「推荐与同步」开启课考叠加。</small>}
    {d && (d.schedule.error || d.exams.error) && <small>部分课考记录未能核实</small>}
  </div>
}
const mineTabs = {followed:'关注',registered:'已报名',attended:'已参加',remind:'提醒',owned:'我发布的'}
export function CampusCalendar({host,exit}:{host?:Host;exit?:()=>void}) {
  const d = useActivities()
  if (host?.live && host.online && !host.verified && !host.identityState)
    return <div className="page"><h1>活动日历</h1>
      <p className="ac-empty">登录并核验本校教务身份后即可查看活动。</p>
      <button className="btn" onClick={()=>host.go('个人设置','账号与身份')}>核验身份</button>
    </div>
  if (host?.live && (!host.online || d.denied || host.identityState))
    return <div className="page"><h1>活动日历</h1>
      <p className="ac-empty">{host.identityState || (!host.online?'当前离线，联网后可重新核验活动。':'活动权限已变化，请重新核验。')}</p>
      <button className="btn" disabled={!host.online} onClick={()=>{d.retry();window.dispatchEvent(new Event('refresh-web'))}}>重新核验</button>
    </div>
  const live = !!host && d.active
  return <Calendar key={live?'live':'demo'} d={live?d:undefined} h={live?host:undefined} exit={exit}/>
}

function Calendar({h,d,exit}:{h?:Host;d?:CalendarData;exit?:()=>void}) {
  const now = d?.today||today()
  const [view,tab] = useState('推荐')
  const [mine,show] = useState<keyof typeof mineTabs>('followed')
  const [date,setDate] = useState(now)
  const [word,search] = useState('')
  const [kind,choose] = useState('')
  const [credit,setCredit] = useState('')
  const [source,setSource] = useState('')
  const [dateFilter,setDateFilter] = useState('')
  const [signup,setSignup] = useState('')
  const [available,only] = useState(false)
  const [panel,open] = useState('')
  const [selected,pick] = useState({id:h?.id||'',session:h?.sub||''})
  const [draft,edit] = useState<Activity>()
  const [demo] = useState(()=>d?undefined:samples(now))
  const calendar = view==='月历' || view==='周历'
  const owned = view==='我的' && mine==='owned'
  const tracked = view==='我的' && !owned
  const days = calendarDays(date,view==='月历')
  const from = calendar?days[0]:now
  const to = calendar?days[days.length-1]:shift(now,30)
  const path = owned ? endpoint+'?mine=true' : rangePath(from,to)
  const feed = useFeed(d?path:null)
  const page = d?feed.data:demo
  const one = useQuery<Listing>(d && selected.id ? onePath(selected.id,owned) : null)
  const detail = d ? one.checking?undefined:one.data?.items[0] : demo?.items.find(e=>e.id===selected.id)
  const viewer = d ? one.data?.me : demo?.me
  const current = detail?.sessions.find(s=>s.id===selected.session)
  const assessOne = (e:Activity,s:Session,me:Profile)=>d?d.assessSession(e,s,me):
    assess(e,s,{me,now:chinaMinute(Date.now()),preferences:defaults,marks:[],busy:[],unknown:['课表'],recorded:[]})
  const items = !page ? [] : tracked ? d?.tracked?.items||[] : page.items
  const weekend = new Date(now).getUTCDay()
  const saturday = shift(now,weekend===0?-1:6-weekend)
  const choices = items.filter(e=>(!source || e.source===source) && (!kind || e.kind===kind) && (!credit || e.benefits.some(b=>b.type===credit)))
    .flatMap(e=>e.sessions.filter(s=>(view==='我的' || inRange(s,from,to))
      && (!signup || signupMode(e,s,d?.now||chinaMinute(Date.now()))===signup)
      && (!dateFilter || (dateFilter==='周末'?inRange(s,saturday,shift(saturday,1)):inRange(s,shift(now,dateFilter==='明天'?1:0))))
      && [e.title,e.nickname,e.host,e.summary,s.place].join(' ').toLowerCase().includes(word.trim().toLowerCase()))
      .map(s=>assessOne(e,s,page!.me)))
  const list = (view==='我的' ? choices : foldSchool(choices))
    .filter(c=>(!available || c.suggest) && (mine==='owned' || !tracked || c.mark[mine]))
    .sort(view==='推荐'?ranked:(a,b)=>a.session.start.localeCompare(b.session.start))
  const visible = calendar?list.filter(x=>inRange(x.session,date)):list
  const related = detail && current && detail.source!=='school' && detail.link && page?.items.find(e=>
    e.source==='school' && e.link===detail.link && e.title===detail.title && e.sessions.some(s=>s.start===current.start && s.end===current.end))
  const missing = tracked?d?.marks.filter(m=>mine!=='owned' && m[mine] && !d.tracked?.items.some(e=>
    e.id===m.id && e.sessions.some(s=>s.id===m.session))) : []
  function close() {
    pick({id:'',session:''})
    open('')
    if (h?.id) h.go('活动日历')
  }
  function reset() {search('');choose('');setCredit('');setSource('');setSignup('');setDateFilter('');only(false)}
  function refresh() {feed.reload();d?.reload();if(d?.prefs.sync) d.synced.reload()}
  function done(state:string) {
    close();reset();tab('我的');show('owned');refresh()
    h?.toast(states[state as Activity['state']] || '操作成功')
  }
  return <div className="page ac-page">
    <div className="ac-head">
      <div>
        <h1>活动日历</h1>
        <p>{d ? [page?.me.college,page?.me.grade,'北京时间'].filter(Boolean).join(' · ') : '访客预览 · 全部为虚构样例'}</p>
      </div>
      <div className="ac-wrap">
        {exit && <button className="btn" onClick={exit}>返回登录</button>}
        {d && <>
          <button className="icon" aria-label="刷新活动" onClick={refresh}><RefreshCw size={17}/></button>
          <button className="btn" onClick={()=>open('settings')}><SlidersHorizontal size={16}/>推荐与同步</button>
          <button className="btn primary" disabled={!page} onClick={()=>{edit(undefined);open('edit')}}><Plus size={17}/>发布活动</button>
        </>}
      </div>
    </div>
    <div className="ac-nav">
      <div className="ac-switch">
        {['推荐','月历','周历',...(d?['我的']:[])].map(v=><button key={v} aria-pressed={v===view} onClick={()=>tab(v)}>{v}</button>)}
      </div>
      <label className="ac-search"><Search size={16}/><input type="search" placeholder="活动、主办方或地点" value={word} onChange={e=>search(e.target.value)}/></label>
      <select aria-label="筛选类型" value={kind} onChange={e=>choose(e.target.value)}><option value="">全部类型</option>{kinds.map(k=><option key={k}>{k}</option>)}</select>
      <select aria-label="筛选认定" value={credit} onChange={e=>setCredit(e.target.value)}><option value="">全部认定</option>
        {Object.entries(benefitTypes).map(([k,v])=><option value={k} key={k}>{v}</option>)}</select>
      <details className="ac-more">
        <summary>更多筛选{(available || source || dateFilter || signup) && ' · 已选'}</summary>
        <div>
          <select aria-label="筛选来源" value={source} onChange={e=>setSource(e.target.value)}>
            <option value="">全部来源</option><option value="org">认证组织</option><option value="student">同学投稿</option><option value="school">官网讲座</option>
          </select>
          <select aria-label="快捷时间" value={dateFilter} onChange={e=>setDateFilter(e.target.value)}>
            <option value="">全部日期</option><option>今天</option><option>明天</option><option value="周末">本周末</option>
          </select>
          <select aria-label="报名方式" value={signup} onChange={e=>setSignup(e.target.value)}>
            <option value="">全部报名方式</option><option>报名中</option><option>无需报名</option>
          </select>
          <label><input type="checkbox" checked={available} onChange={()=>only(!available)}/>仅看可选</label>
          <button className="ghost" onClick={reset}>清除筛选</button>
        </div>
      </details>
    </div>
    {view==='我的' && <div className="ac-wrap ac-sub">{(Object.keys(mineTabs) as (keyof typeof mineTabs)[]).map(k=>
      <button className="btn" key={k} aria-pressed={mine===k} onClick={()=>show(k)}>{mineTabs[k]}</button>)}</div>}
    {d?.synced.error && <p role="alert">同步状态未核实 · {d.synced.error} <button className="btn" onClick={d.synced.reload}>重试</button></p>}
    {feed.error ? <p className="ac-empty">{feed.error} <button className="btn" onClick={refresh}>重试</button></p> :
      (!page || (tracked && d?.waiting)) ? <p className="ac-empty">正在核验活动…</p> :
      <div key={view} className={calendar?'ac-calendar':'ac-feed'}>
        {calendar && <Dates date={date} set={setDate} days={days} list={list} month={view==='月历'} now={now} d={d}/>}
        <section>
          <div className="ac-caption">
            <h3>{calendar?dateLabel(date):view==='我的'?mineTabs[mine]:'未来 30 天'}</h3><small>{visible.length} 场</small>
            {d && view==='推荐' && <button className="ghost" onClick={()=>open('settings')}>设置目标与兴趣 <ChevronRight size={14}/></button>}
          </div>
          {!!missing?.length && d && <div className="ac-warn">有 {missing.length} 个场次已移除或暂时不可见。请先刷新核对。
            <button className="btn" onClick={refresh}>刷新</button>
            <button className="ghost" onClick={()=>open('clear')}>清理本机记录</button></div>}
          {!visible.length && <div className="ac-empty"><CalendarDays size={30}/>
            <h3>{calendar?'当天没有匹配的活动':'暂无符合条件的活动'}</h3>
            {(word || kind || credit || available || source || dateFilter || signup) && <button className="btn" onClick={reset}>清除筛选</button>}
            {calendar && list.length>0 && <button className="btn" onClick={()=>setDate(list[0].session.start.slice(0,10))}>查看本页首场活动</button>}
          </div>}
          <div className="ac-grid">
            {visible.map((c,i)=><EventCard key={keyOf(c.event,c.session)} c={c} featured={i===0 && view==='推荐' && c.suggest}
              open={()=>pick({id:c.event.id,session:c.session.id})}/>)}
          </div>
          {page.more && !tracked && <div className="ac-load">
            <small>{feed.moreError || '当前仅筛选已载入的活动'}</small>
            <button className="btn" disabled={feed.busy} onClick={feed.load}>{feed.busy?'正在加载…':'加载更多活动'}</button>
          </div>}
        </section>
      </div>}
    {selected.id && (detail && current && viewer ?
      <ActivityDetail key={selected.id+selected.session} choice={assessOne(detail,current,viewer)}
        data={d} host={h} me={viewer} close={close} pick={s=>pick({id:selected.id,session:s.id})}
        official={related ? ()=>pick({id:related.id,session:related.sessions.find(s=>s.start===current.start && s.end===current.end)!.id}) : undefined}
        edit={()=>{edit(detail);close();open('edit')}} done={done} mine={owned}/>
      : <Popup title="活动详情" close={close}><p className="ac-empty">{one.checking?'核验中…':one.error||'场次已移除，请刷新活动'}</p></Popup>)}
    {panel==='settings' && d && <PreferencesPanel data={d} close={close}/>}
    {panel==='edit' && d && !feed.error && <Editor me={page?.me} original={draft} day={calendar?date:shift(now,1)} close={close} done={done}/>}
    {panel==='clear' && d && <Popup title="清理本机记录" close={close}><div className="ac-fields">
      <p>将清除这些不可见场次的关注、报名、提醒和已参加记录。不会删除云端记录。</p>
      <button className="btn" onClick={()=>{d.save(prev=>prev.filter(m=>!missing?.some(x=>x.id===m.id && x.session===m.session)));close()}}>确认清理</button>
    </div></Popup>}
  </div>
}
