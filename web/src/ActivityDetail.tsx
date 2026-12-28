import {useState} from 'react'
import {Bell,Bookmark,CalendarPlus,Check,ExternalLink,Flag,MapPin,Pencil} from 'lucide-react'
import {type Host} from './shared'
import {type Slot} from './academicData'
import {post,type CalendarData} from './CalendarData'
import {Author,Photo,Popup} from './CalendarEditor'
import {benefitText,evidence,fits,keyOf,safeUrl,scopeText,stamp,states,type Activity,type Choice,type Mark,type Profile,type Session} from './calendarRules'

const display = (value:string)=>value.replace('T',' ')
export const sessionText = (s:Session)=>display(s.start)+(s.end?' – '+(s.start.slice(0,10)===s.end.slice(0,10)?s.end.slice(11):display(s.end)):'')
const scopeStatus = {yes:'符合范围',unknown:'资格待核对',no:'不符合范围'}
function slotFor(e:Activity,s:Session):Slot {
  const local = new Date(stamp(s.start))
  const date = local.toLocaleDateString('sv-SE')
  const end = new Date(stamp(s.end))
  const time = (d:Date)=>d.toTimeString().slice(0,5)
  return {id:keyOf(e,s),kind:2,title:'校园活动',date,time:time(local),
    end:s.end && end.toLocaleDateString('sv-SE')===date ? time(end) : undefined}
}
export function ActivityDetail({data:d,host:h,me,choice:c,close,pick,edit,done,mine,official}:{
  data?:CalendarData;host?:Host;me:Profile;choice:Choice;close:()=>void;pick:(s:Session)=>void
  edit:()=>void;done:(s:string)=>void;mine:boolean;official?:()=>void
}) {
  const {event:e,session:s,mark:m} = c
  const [action,set] = useState('')
  const [note,write] = useState('')
  const [error,fail] = useState('')
  const [busy,lock] = useState(false)
  const [message,say] = useState('')
  const published = e.state==='published'
  const added = d?.slots.find(x=>x.id===keyOf(e,s))
  const slot = slotFor(e,s)
  const allowed = published && c.eligibility!=='no'
  const changed = m.version!==undefined && e.version!==m.version
  const asAuthor = e.owned && mine && e.state!=='cancelled'
  const current = {id:e.id,version:e.version}
  async function run(job:()=>Promise<void>) {
    lock(true);fail('');say('')
    try {await job();set('')}
    catch(err) {fail((err as Error).message)}
    finally {lock(false)}
  }
  function mark(patch:Partial<Mark>) {
    if (!d) return
    void run(async()=>{await d.mark(m,{version:m.version??e.version,...patch});say('已更新本场记录')})
  }
  function add() {
    if (!d || !h) return
    d.saveSlots(prev=>[...prev.filter(x=>x.id!==slot.id),slot])
    h.dirty('日程')
    set('')
    say('已保存到个人日程')
  }
  return <Popup title="活动详情" close={close} locked={busy}>
    <div className="ac-fields">
      <section>
        <Author event={e}/>
        <h2>{e.title}</h2>
        <small>{e.kind} · {e.host||'主办方未注明'} · {states[e.state]}</small>
        {e.note && <p className="ac-warn">审核反馈 · {e.note}</p>}
        {changed && <div className="ac-warn">活动信息已更新，请核对地点、时间和报名要求。个人日程不会自动调整。
          <button className="btn" disabled={busy} onClick={()=>mark({version:e.version,sent:[]})}>已核对变更</button></div>}
        <p className="ac-pre">{e.summary}</p>
        {safeUrl(e.link) && <a href={e.link} target="_blank" rel="noreferrer">查看来源原文 <ExternalLink size={15}/></a>}
        {official && <button className="btn" onClick={official}>查看同场官网讲座 · 投稿内容请比对原文</button>}
        {e.poster && <div className="ac-poster"><Photo key={e.poster} id={e.poster} alt="活动海报"/></div>}
      </section>
      <section>
        <h3>场次 · 北京时间</h3>
        {e.sessions.length>1 && <div className="ac-wrap">{e.sessions.map((v,i)=>
          <button key={v.id} className="btn" disabled={busy} aria-pressed={v.id===s.id}
            onClick={()=>pick(v)}>第 {i+1} 场 · {display(v.start).slice(5)}</button>)}</div>}
        <strong>{sessionText(s)}</strong>
        <p><MapPin size={16}/> {s.place||'地点待确认'} · {s.limit?'总名额 '+s.limit+' 人':'名额未注明'}</p>
        <p>可见范围 · {scopeText(e.visible)}</p>
        <p>参加范围 · {e.source==='school'?'请核对官网原文':scopeText(e.eligible)} · {scopeStatus[c.eligibility]}</p>
        {c.reason && <strong className={c.clash || c.state || c.eligibility==='no'?'ac-warn':''}>{c.reason}</strong>}
        {s.opens && <p>开放报名 · {display(s.opens)}</p>}
        {s.deadline && <p>报名截止 · {display(s.deadline)}</p>}
        {s.instructions && <p className="ac-pre">{s.instructions}</p>}
        {d && safeUrl(s.signup) && allowed && !c.state && <a className="btn primary" href={s.signup}
          target="_blank" rel="noreferrer">前往报名 · {new URL(s.signup).host}<ExternalLink size={15}/></a>}
        {d && e.qr && allowed && !c.state && <div className="ac-qr"><Photo key={e.qr} id={e.qr} alt="报名二维码"/></div>}
        <small>外部报名请先核实主办方和链接。标记已报名只记录本人状态，不会向主办方报名或占用名额。</small>
      </section>
      <section>
        <h3>认定条件</h3>
        {e.benefits.length?<><strong>{evidence(e)}</strong>
          {e.benefits.map((b,i)=><div key={i} className="ac-credit">
            <b>{benefitText(b)} {b.label}</b>
            <p>{scopeText(b.scope)} · {scopeStatus[fits(b.scope,me)]}</p>
            <small>{b.condition||'具体条件未注明，请核实能否认定和兼得'}</small>
          </div>)}
          <small>最终以校方认定为准。标记已参加不会增加学分。</small>
        </>:<p>未注明学分或时长，请以主办方说明为准。</p>}
      </section>
      {d && h && <fieldset disabled={busy} className="ac-actions">
        {asAuthor ? <>
          <button className="btn primary" onClick={edit}><Pencil size={16}/>编辑活动</button>
          <button className="btn" onClick={()=>set('cancel')}>取消活动</button>
        </>:<>
          {e.owned && <small>如需编辑或取消，请从「我的 → 我发布的」进入最新版本。</small>}
          {(published || m.followed || m.registered || m.attended || m.remind) && <>
            <div className="ac-wrap">
              <button className="btn" aria-pressed={!!m.followed} disabled={!published && !m.followed} onClick={()=>mark({followed:!m.followed})}>
                <Bookmark size={15}/>{m.followed?'取消关注':'关注场次'}</button>
              <button className="btn" aria-pressed={!!m.registered} disabled={!allowed && !m.registered}
                onClick={()=>mark({registered:!m.registered})}>{m.registered?'取消报名标记':'标记已报名'}</button>
              <button className="btn" aria-pressed={!!m.attended} disabled={!m.attended && (!published || s.start>d.now)}
                onClick={()=>mark({attended:!m.attended})}><Check size={15}/>{m.attended?'取消参加标记':'标记已参加'}</button>
              <button className="btn" disabled={!m.remind && (!published || s.start<=d.now)} aria-pressed={!!m.remind}
                onClick={()=>mark({remind:!m.remind,sent:[]})}><Bell size={15}/>{m.remind?'关闭提醒':'开启提醒'}</button>
              {allowed && <button className="btn" onClick={()=>set('plan')}><CalendarPlus size={15}/>{added?'更新日程':'加入日程'}</button>}
              {added && <button className="btn" onClick={()=>h.go('学习规划','日历',added.id)}>查看日程</button>}
            </div>
            <small>开始后可标记参加。网页前台提醒遵循免打扰，包含场次变动、报名截止前一天内、开始前 30 分钟内及结束后一天内的认定核对。</small>
          </>}
          {!e.owned && published && <button className="ghost" onClick={()=>set('report')}><Flag size={15}/>举报或纠错</button>}
        </>}
        {action==='plan' && <div className="ac-confirm">
          <p>将以「校园活动」保存到本机日程，仅记录本地时间 {slot.date} {slot.time}{slot.end?' – '+slot.end:' 和开始时刻'}。{added?'现有同场日程会被替换。':''}</p>
          <button className="btn primary" onClick={add}>确认加入</button>
        </div>}
        {action==='cancel' && <div className="ac-confirm">
          <p>取消后全部场次停止发布，已发布的版本也将撤回。</p>
          <button className="btn primary" onClick={()=>run(async()=>{await post({op:'cancel',...current});done('cancelled')})}>确认取消活动</button>
        </div>}
        {action==='report' && <div className="ac-confirm">
          <label>反馈理由<textarea rows={3} maxLength={1000} value={note} onChange={ev=>write(ev.target.value)}/></label>
          <button className="btn primary" disabled={!note.trim()} onClick={()=>run(async()=>{
            await post({op:'report',...current,note:note.trim()});say('反馈已提交')
          })}>提交反馈</button>
        </div>}
        {action && <button className="ghost" onClick={()=>set('')}>返回</button>}
        {error && <p role="alert">{error}</p>}
        {message && <p role="status">{message}</p>}
      </fieldset>}
      {!d && <p>访客仅可预览虚构内容。登录并核验身份后可查看真实活动和报名方式。</p>}
    </div>
  </Popup>
}
