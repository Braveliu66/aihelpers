import {useEffect, useState, type ReactNode} from 'react'
import {BadgeCheck, Camera, Check, Plus, X} from 'lucide-react'
import {imageUrl} from './client'
import {jpeg} from './TradeMessages'
import {endpoint,post, type CalendarData} from './CalendarData'
import {all, benefitTypes, kinds, scopeText, validate, type Activity, type Benefit,
  type Draft, type Profile, type Scope, type Session} from './calendarRules'
import {periods} from './academicData'
import {useLocal} from './shared'

export function Popup({title,children,close,locked}:{title:string;children:ReactNode;close:()=>void;locked?:boolean}) {
  return <dialog className="ac-dialog" aria-label={title} ref={el=>{if (el && !el.open) el.showModal()}}
    onCancel={e=>{e.preventDefault();if (!locked) close()}}>
    <header className="ac-row"><h2>{title}</h2>
      <button className="icon" aria-label="关闭" onClick={close} disabled={locked}><X/></button>
    </header>
    {children}
  </dialog>
}

export function Photo({id,alt}:{id:string; alt:string}) {
  const [src,set] = useState('')
  useEffect(()=>{
    let current=true,href=''
    set('')
    imageUrl(endpoint+'/photos/'+encodeURIComponent(id)).then(url=>{
      href=url
      if (current) set(url)
      else URL.revokeObjectURL(url)
    }).catch(()=>{if (current) set('error')})
    return ()=>{current=false;if (href) URL.revokeObjectURL(href)}
  },[id])
  if (src==='error') return <small>图片不可用</small>
  return src ? <img src={src} alt={alt} onError={()=>set('error')}/> : <span aria-label="载入图片">…</span>
}
export function Author({event:e}:{event:Activity}) {
  return <span className="ac-author">
    <span className="ac-avatar">{e.avatar ? <Photo id={e.avatar} key={e.avatar} alt="发布者头像"/> : Array.from(e.nickname)[0] || '校'}</span>
    {e.nickname || '校园官网'}
    {e.verified && <span className="ac-certified" title="组织身份已认证，学分认定另行核对"><BadgeCheck size={16}/>认证组织</span>}
    {e.source==='school' && <span className="ac-certified">官网讲座</span>}
  </span>
}
const toggle = (list:string[],name:string) => list.includes(name) ? list.filter(s=>s!==name) : [...list,name]
function ScopePicker({label,scope,me,set}:{label:string;scope:Scope;me:Profile;set:(s:Scope)=>void}) {
  return <details className="ac-scope">
    <summary>{label} · {scopeText(scope)}</summary>
    {(['colleges','grades'] as const).map(k=><div key={k}>
      <small>{k==='colleges'?'学院':'年级'} · 不选为不限</small>
      <div className="ac-wrap">
        {[...new Set([...me[k],...scope[k]])].map(v=><label key={v}><input type="checkbox"
          checked={scope[k].includes(v)} onChange={()=>set({...scope,[k]:toggle(scope[k],v)})}/>{v}</label>)}
      </div>
    </div>)}
  </details>
}
const newSession = (day:string):Session => ({id:crypto.randomUUID(),start:day+'T18:30',end:'',place:'',limit:0,
  full:false,opens:'',deadline:'',signup:'',instructions:''})
const benefitOptions = Object.entries(benefitTypes).map(([k,v])=><option key={k} value={k}>{v}</option>)
export function Editor({me,original:o,day,close,done}:{me?:Profile;original?:Activity;day:string;close:()=>void;done:(state:string)=>void}) {
  const [draft,edit] = useState<Draft>(()=>({
    nickname:o?.nickname??'',orgId:o?.orgId??'',title:o?.title??'',summary:o?.summary??'',
    kind:o?.kind??kinds[0],host:o?.host??'',link:o?.link??'',visible:o?.visible??all,
    eligible:o?.eligible??all,sessions:o?.sessions??[newSession(day)],benefits:o?.benefits??[]
  }))
  const [error,report] = useState('')
  const [busy,lock] = useState(false)
  const update = (patch:Partial<Draft>)=>edit(prev=>({...prev,...patch}))
  const org = me?.orgs.find(org=>org.id===draft.orgId)
  const session = (i:number,value:Partial<Session>)=>update({sessions:draft.sessions.map((s,j)=>i===j?{...s,...value}:s)})
  const benefit = (i:number,value:Partial<Benefit>)=>update({benefits:draft.benefits.map((b,j)=>i===j?{...b,...value}:b)})
  async function upload(file:File,k:'poster'|'qr'|'avatar') {
    lock(true)
    report('')
    try { update({[k]:await jpeg(file,k==='avatar'?128:1024)}) }
    catch { report('无法读取图片，请选用较小的 JPEG、PNG 或 WebP 图片') }
    finally { lock(false) }
  }
  function photo(k:'poster'|'qr'|'avatar',name:string) {
    const current = draft[k], old = o?.[k]
    return <div className="ac-upload">
      {current ? <img src={'data:image/jpeg;base64,'+current} alt={name}/> :
        current===undefined && old && <Photo id={old} alt={name}/>}
      <label className="btn"><Camera size={16}/>{name}
        <input type="file" accept="image/jpeg,image/png,image/webp" onChange={e=>{
          const f=e.target.files?.[0]
          if (f) void upload(f,k)
          e.target.value=''
        }}/>
      </label>
      {(current??old) && <button type="button" className="ghost" aria-label={'删除'+name} onClick={()=>update({[k]:''})}><X size={15}/></button>}
    </div>
  }
  async function submit() {
    const problem=validate(draft)
    if (problem) return report(problem)
    if (busy) return
    lock(true)
    report('')
    try {
      const result = await post<{state:string}>({op:'submit',id:o?.id,version:o?.version,...draft,
        nickname:org?.name || draft.nickname.trim()})
      done(result.state)
    } catch(e) {report((e as Error).message)}
    finally {lock(false)}
  }
  if (!me) return <Popup title="核验活动" close={close}><p className="ac-empty">正在核验当前身份和权限…</p></Popup>
  return <Popup title={o?'编辑活动':'发布活动'} close={close} locked={busy}>
    <form onSubmit={e=>{e.preventDefault();void submit()}}>
      <fieldset disabled={busy} className="ac-fields">
        <section>
          <h3>发布身份</h3>
          <div className="ac-pair">
            <label>以谁的名义发布<select disabled={!!o} value={draft.orgId} onChange={e=>update({orgId:e.target.value})}>
              <option value="">个人投稿</option>
              {me.orgs.map(item=><option key={item.id} value={item.id}>{item.name} · 认证组织</option>)}
            </select></label>
            <label>公开昵称<input required maxLength={30} disabled={!!org} value={org?.name??draft.nickname}
              placeholder="请勿填写学号或联系方式" onChange={e=>update({nickname:e.target.value})}/></label>
          </div>
          <div className="ac-wrap">{photo('avatar','头像')}{photo('poster','海报')}{photo('qr','报名二维码')}</div>
          <small>图片将对可见范围内的同学公开。请确认有权发布，并移除私人信息。</small>
        </section>
        <section>
          <h3>活动信息</h3>
          <label>活动标题<input required maxLength={100} value={draft.title} onChange={e=>update({title:e.target.value})}/></label>
          <div className="ac-pair">
            <label>活动类型<select value={draft.kind} onChange={e=>update({kind:e.target.value})}>
              {kinds.map(k=><option key={k}>{k}</option>)}</select></label>
            <label>主办方<input maxLength={100} value={draft.host} onChange={e=>update({host:e.target.value})}/></label>
          </div>
          <label>活动介绍<textarea maxLength={3000} rows={3} value={draft.summary}
            placeholder="内容、参加要求与注意事项" onChange={e=>update({summary:e.target.value})}/></label>
          <label>来源链接<input type="url" placeholder="https://" value={draft.link} onChange={e=>update({link:e.target.value})}/></label>
          <ScopePicker me={me} label="可见范围" scope={draft.visible} set={visible=>update({visible})}/>
          <ScopePicker me={me} label="参加范围" scope={draft.eligible} set={eligible=>update({eligible,benefits:draft.benefits.map(b=>
            b.scope===draft.eligible ? {...b,scope:eligible} : b)})}/>
          <small>同时限制学院和年级时，需满足两项。可见、参加与认定范围分别设置。</small>
        </section>
        {draft.sessions.map((s,i)=><section key={s.id}>
          <div className="ac-row"><h3>第 {i+1} 场 · 北京时间</h3>
            {draft.sessions.length>1 && <button className="ghost" type="button"
              onClick={()=>update({sessions:draft.sessions.filter(v=>v!==s)})}>移除此场</button>}</div>
          <div className="ac-pair">
            {([['start','开始时间'],['end','结束时间'],['opens','报名开放'],['deadline','报名截止']] as const).map(([k,name])=>
              <label key={k}>{name}<input type="datetime-local" value={s[k]} required={k==='start'} onChange={e=>session(i,{[k]:e.target.value})}/></label>)}
            <label>地点<input value={s.place} onChange={e=>session(i,{place:e.target.value})}/></label>
            <label>总名额<input type="number" min="0" step="1" value={s.limit||''} placeholder="不填为未说明" onChange={e=>session(i,{limit:Number(e.target.value)})}/></label>
          </div>
          <label><input type="checkbox" checked={s.full} onChange={()=>session(i,{full:!s.full})}/>名额已满</label>
          <label>报名链接<input type="url" value={s.signup} placeholder="https://" onChange={e=>session(i,{signup:e.target.value})}/></label>
          <label>报名说明<input value={s.instructions} placeholder="无需报名，或说明具体方式" onChange={e=>session(i,{instructions:e.target.value})}/></label>
        </section>)}
        <button type="button" className="btn" disabled={draft.sessions.length>=20}
          onClick={()=>update({sessions:[...draft.sessions,newSession(day)]})}><Plus size={16}/>添加场次</button>
        {draft.benefits.map((b,i)=><section key={i}>
          <div className="ac-row"><h3>认定 {i+1}</h3>
            <button type="button" className="ghost" onClick={()=>update({benefits:draft.benefits.filter(v=>v!==b)})}>移除认定</button></div>
          <div className="ac-pair">
            <label>认定类型<select value={b.type} onChange={e=>benefit(i,{type:e.target.value as Benefit['type']})}>{benefitOptions}</select></label>
            <label>模块<input value={b.label} onChange={e=>benefit(i,{label:e.target.value})}/></label>
            <label>数量<input placeholder="未说明可留空" value={b.amount} onChange={e=>benefit(i,{amount:e.target.value})}/></label>
            <label>单位<input placeholder="学分、小时或次" value={b.unit} onChange={e=>benefit(i,{unit:e.target.value})}/></label>
          </div>
          <label>认定条件<textarea rows={2} value={b.condition} placeholder="签到、获奖、能否兼得及依据" onChange={e=>benefit(i,{condition:e.target.value})}/></label>
          <label><input type="checkbox" checked={b.scope===draft.eligible} onChange={()=>benefit(i,{scope:b.scope===draft.eligible?{...b.scope}:draft.eligible})}/>跟随参加范围</label>
          {b.scope!==draft.eligible && <ScopePicker label="认定范围" scope={b.scope} me={me} set={scope=>benefit(i,{scope})}/>}
        </section>)}
        <button type="button" className="btn" disabled={draft.benefits.length>=10} onClick={()=>update({
          benefits:[...draft.benefits,{type:'culture',amount:'',unit:'学分',label:'',condition:'',scope:draft.eligible}]
        })}><Plus size={16}/>添加认定条件</button>
        <p className="muted">{org?'组织负责人可直接发布。':'个人投稿审核后公开。修改待审期间，原发布版本仍可见。'}认定依据单独核实，修改后需重新核实。</p>
      </fieldset>
      <footer>{error && <p role="alert">{error}</p>}
        <button className="btn primary" disabled={busy || (!!draft.orgId && !org)}><Check size={15}/>{busy?'处理中…':org?'确认发布':'提交审核'}</button>
      </footer>
    </form>
  </Popup>
}

export function PreferencesPanel({data:d,close}:{data:CalendarData;close:()=>void}) {
  const {prefs:p,setPrefs} = d
  const [quiet,mute] = useLocal('advice-quiet',false)
  return <Popup title="推荐与同步" close={close}>
    <div className="ac-fields">
      <section>
        <h3>我的目标</h3>
        {p.goals.map((g,i)=>{
          const set = (patch:Partial<typeof g>)=>setPrefs({...p,goals:p.goals.map((v,j)=>i===j?{...v,...patch}:v)})
          return <div key={i} className="ac-pair">
            <label>目标类型<select value={g.type} onChange={e=>set({type:e.target.value})}>{benefitOptions}</select></label>
            <label>还差多少<input type="number" min="0" step="any" value={g.amount} onChange={e=>set({amount:e.target.value})}/></label>
            <label>单位<input value={g.unit} maxLength={15} onChange={e=>set({unit:e.target.value})}/></label>
            <button className="ghost" onClick={()=>setPrefs({...p,goals:p.goals.filter(v=>v!==g)})}>移除目标</button>
          </div>
        })}
        <button className="btn" onClick={()=>setPrefs({...p,goals:[...p.goals,{type:'culture',amount:'',unit:'学分'}]})}>添加目标</button>
        <small>优先推荐符合目标且依据已核实的场次。组织声明仅作线索，目标不会自动扣减。</small>
        <h3>兴趣</h3>
        <label>偏好时段<select value={p.time} onChange={e=>setPrefs({...p,time:e.target.value})}>
          <option value="">不限</option><option>上午</option><option>下午</option><option>晚上</option></select></label>
        <div className="ac-wrap">{kinds.map(k=><button key={k} className="btn" aria-pressed={p.interests.includes(k)}
          onClick={()=>setPrefs({...p,interests:toggle(p.interests,k)})}>{k}</button>)}</div>
      </section>
      <section>
        <h3>允许本机比对</h3>
        <small>仅在本机使用，不发给外部模型。课考叠加在日期旁。创新记录仅用于提示同名项目，未核实的时间仍须自行确认。</small>
        {['课表','考试','待办时段','个人日程','已报名活动','创新记录','首页建议'].map(k=>
          <label key={k} className="ac-row">{k}<input type="checkbox" role="switch" checked={p.allow.includes(k)}
            onChange={()=>setPrefs({...p,allow:toggle(p.allow,k)})}/></label>)}
        {p.allow.includes('课表') && <details><summary>课程作息 · 与奶蛙建议共用</summary>
          {periods.map(period=><div key={period} className="ac-row">{period} 节
            {(['start','end'] as const).map(k=><input type="time" key={k} aria-label={period+(k==='start'?'开始':'结束')}
              value={d.hours[period]?.[k]??''} onChange={e=>d.setHours({...d.hours,[period]:{...d.hours[period],[k]:e.target.value}})}/>)}
          </div>)}
        </details>}
        {p.allow.includes('创新记录') && <small>{d.innovation.error || (d.innovation.checking?'核对中…':'已有 '+d.recorded.length+' 项具名创新记录可比对')}</small>}
        <label className="ac-row">免打扰 · 与奶蛙建议共用<input type="checkbox" role="switch" checked={quiet} onChange={()=>mute(!quiet)}/></label>
      </section>
      <section>
        <h3>跨端同步</h3>
        <p>开启后显示云端的关注和报名，此后的更改会同步。已有本机记录不会自动上传，关闭后使用本机记录。</p>
        <small>参加、提醒、目标、兴趣与授权仅保存在当前浏览器。</small>
        <label className="ac-row">同步关注与报名<input type="checkbox" role="switch" checked={p.sync}
          onChange={()=>setPrefs({...p,sync:!p.sync})}/></label>
        {p.sync && d.synced.error && <button className="btn" onClick={d.synced.reload}>{d.synced.error} · 重试</button>}
      </section>
      <button className="btn primary" onClick={close}>完成</button>
    </div>
  </Popup>
}
