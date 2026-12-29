import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const code = ['Timetable','ExamBoardData','FocusLogic','InboxModel','InboxRules','LocalReminder','InboxService'].map(name =>
  readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
    .replace(/^import .*$/gm,'').replaceAll('export ','')).join('\n')
const create = Function('notificationManager','messageKey','reminderAgentManager','wantAgent',stripTypeScriptTypes(code)+
  '\nreturn {InboxPrefs,refreshInbox,checkLocal,checkBackgroundInbox,inboxRows,changes,attachInbox,tapNotice,forgetTeamAlerts,forgetSchoolInbox,setInboxForeground,reminderStatus}')
function setup() {
  const db = new Map(), posts = [], pages = []
  const active = new Map(), ordinary = [], published = []
  const notifications = {enabled:false,isNotificationEnabled:async()=>notifications.enabled,cancel:async()=>{},
    ContentType:{NOTIFICATION_CONTENT_BASIC_TEXT:0},publish:async row=>ordinary.push(row)}
  const agent = {
    ReminderType:{REMINDER_TYPE_CALENDAR:1},TimeZoneType:{FIXED_TIME_ZONE:1},
    getAllValidReminders:async()=>[...active].map(([reminderId,reminderReq])=>({reminderId,reminderReq})),
    publishReminder:async request=>{const id=published.push(request);active.set(id,request);return id},
    cancelReminder:async id=>active.delete(id),cancelAllReminders:async()=>active.clear()
  }
  const api = create(notifications,k=>k,agent,{getWantAgent:async()=>({}),OperationType:{},WantAgentFlags:{}})
  const s = {
    account:{expiresAt:Date.now()/1000+864000},signedIn:true,school:false,demo:false,remindersAvailable:true,
    taskDocs:[],inboxEpoch:0,inboxUnread:0,schoolRevision:0,
    open:(...args)=>pages.push(args),
    saveLocal:(key,value)=>{db.set(key,value);return true},
    readLocal:key=>db.get(key)??'',
    api:async(path,method,body)=>{
      if(method==='POST') { posts.push([path,JSON.parse(body)]);return '{}' }
      if(path==='notices') return JSON.stringify({targeting:true,activities:[],items:[
        {id:'test',title:'test',body:'',created:Date.now(),read:false,delivered:false}
      ]})
      if(path==='teams?view=alerts') return '{"items":[]}'
      if(path==='message-states') return '{"items":[]}'
      if(path==='ai-daily/subscription') return '{"subscribed":false}'
      throw Error(path)
    }
  }
  return {s,db,posts,pages,active,ordinary,published,agent,notifications,...api}
}
test('inbox never acknowledges undurable notice data',async()=>{
  const {s,refreshInbox,posts}=setup()
  s.saveLocal=()=>false
  await assert.rejects(refreshInbox(s),/Local write/)
  assert.deepEqual(posts,[])
})
test('inbox separates delivery, mark and detail receipts',async()=>{
  const {s,refreshInbox,posts,changes,inboxRows}=setup()
  assert.equal(await refreshInbox(s,[],true),true)
  assert.deepEqual(posts,[['notices/state',{ids:['test'],action:'delivered'}]])
  const rows=inboxRows(s,true)
  assert.equal(s.inboxUnread,1)
  await refreshInbox(s,changes(rows,'mark'))
  assert.deepEqual(posts[1],['message-states',{keys:['system/notice:test'],action:'read'}])
  await refreshInbox(s,changes(rows,'read'))
  assert.deepEqual(posts[3],['notices/state',{ids:['test'],action:'read'}])
})
test('revoked notice access immediately removes previously synced messages and badge',async()=>{
  const {s,refreshInbox,inboxRows,checkLocal}=setup()
  await refreshInbox(s)
  s.api=async()=>{throw Error('HTTP 403')}
  await assert.rejects(refreshInbox(s),/403/)
  checkLocal(s)
  assert.deepEqual(inboxRows(s,true),[])
  assert.equal(s.inboxUnread,0)
})
test('account change during notice fetch cannot deliver or save to new user',async()=>{
  const {s,refreshInbox,posts,db}=setup()
  const original=s.api
  s.api=async(...args)=>{s.account={...s.account};return original(...args)}
  await assert.rejects(refreshInbox(s),/Session changed/)
  assert.equal(db.size,0)
  assert.deepEqual(posts,[])
})
test('external notification intent can open only the list, never a specific message',async()=>{
  const {s,attachInbox,tapNotice,pages,refreshInbox,posts}=setup()
  attachInbox(s)
  tapNotice('a'.repeat(64))
  await refreshInbox(s)
  assert.deepEqual(pages,[['消息中心']])
  assert.ok(posts.every(([,body])=>body.action==='delivered'))
})
test('idle inbox checks do not rewrite unchanged local records',()=>{
  const {s,checkLocal}=setup()
  let writes=0
  const save=s.saveLocal
  s.saveLocal=(...args)=>{writes++;return save(...args)}
  checkLocal(s)
  const before=writes
  checkLocal(s)
  assert.equal(writes,before)
})

test('team alerts preserve delivery time, clear on access loss and never block administrator messages',async()=>{
  const {s,db,refreshInbox,inboxRows,posts}=setup()
  const original=s.api
  let denied=''
  s.api=async(...args)=>{
    if(args[0]!=='teams?view=alerts')return original(...args)
    if(denied)throw Error(denied)
    return JSON.stringify({items:[{id:31,room:'c8df8a71-20ec-457a-89af-a4e62e08595d',label:'收到入队申请',body:'hidden'}]})
  }
  for (const status of ['HTTP 403','HTTP 404']) {
    denied=''
    await refreshInbox(s)
    const team=()=>inboxRows(s,true).find(m=>m.type==='teams')
    assert.equal(team().title,'收到入队申请')
    const first=team().created
    await new Promise(resolve=>setTimeout(resolve,5))
    await refreshInbox(s)
    assert.equal(team().created,first)
    assert.equal(s.inboxUnread,2)
    assert.doesNotMatch(db.get('messages.notices'),/hidden/)
    denied=status
    await refreshInbox(s)
    assert.equal(team(),undefined)
    assert.equal(s.inboxUnread,1)
    assert.doesNotMatch(db.get('messages.notices'),/收到入队申请/)
    assert.deepEqual(posts.at(-1),['notices/state',{ids:['test'],action:'delivered'}])
  }
})

test('team alerts never cross a session change or a simultaneous permission revocation',async()=>{
  for (const revoke of [false,true]) {
    const {s,refreshInbox,db,posts,inboxRows,forgetTeamAlerts}=setup()
    const original=s.api
    s.api=async(...args)=>{
      if(args[0]!=='teams?view=alerts')return original(...args)
      if(revoke)forgetTeamAlerts(s)
      else s.account={...s.account}
      return JSON.stringify({items:[{id:32,room:'c8df8a71-20ec-457a-89af-a4e62e08595d',label:'已转候补'}]})
    }
    if(revoke)await refreshInbox(s)
    else await assert.rejects(refreshInbox(s),/Session changed/)
    assert.equal(inboxRows(s,true).some(m=>m.type==='teams'),false)
    assert.doesNotMatch(db.get('messages.notices')??'',/已转候补/)
    if(!revoke)assert.deepEqual(posts,[])
  }
})

test('revoked team events stay hidden when the replacement snapshot cannot be saved',async()=>{
  const {s,refreshInbox,inboxRows}=setup()
  const original=s.api
  let denied=false
  s.api=async(...args)=>{
    if(args[0]!=='teams?view=alerts')return original(...args)
    if(denied)throw Error('HTTP 403')
    return JSON.stringify({items:[{id:33,room:'c8df8a71-20ec-457a-89af-a4e62e08595d',label:'已转候补'}]})
  }
  await refreshInbox(s)
  assert.equal(s.inboxUnread,2)
  denied=true
  s.saveLocal=()=>false
  await assert.rejects(refreshInbox(s),/Local write/)
  assert.deepEqual(inboxRows(s,true),[])
  assert.equal(s.inboxUnread,0)
})

const minute = 60000
function plan(t) {
  let now = Date.parse('2026-12-28T07:00:00+08:00')
  t.mock.method(Date,'now',()=>now)
  const api = setup()
  const prefs = new api.InboxPrefs()
  prefs.enabled.push('task','course')
  api.notifications.enabled = true
  const save = ()=>api.db.set('messages.options',JSON.stringify(prefs))
  save()
  const times = ()=>[...api.active.values()].map(({dateTime:d})=>
    new Date(d.year,d.month-1,d.day,d.hour,d.minute,d.second).getTime()).sort((a,b)=>a-b)
  const task = (minutes,id='task-secret')=>{
    const at = new Date(now+minutes*minute)
    const deadline = new Date(at.getTime()-at.getTimezoneOffset()*minute).toISOString().slice(0,16)
    return {id,deadline,title:'不应显示在锁屏'}
  }
  return {...api,prefs,save,times,task,advance:m=>{now+=m*minute}}
}

test('calendar reminders merge equal timestamps, reconcile edits, and never expose private data',async t=>{
  const {s,task,times,checkLocal,published,notifications}=plan(t)
  s.taskDocs=[task(60),task(60,'second')]
  const expected=[Date.now()+30*minute,Date.now()+60*minute]
  await checkLocal(s)
  assert.deepEqual(times(),expected)
  assert.equal(published[0].wantAgent.uri,'wenxiaodong://inbox')
  assert.doesNotMatch(JSON.stringify(published),/task-secret|不应显示在锁屏/)
  await checkLocal(s)
  assert.equal(published.length,2)
  s.taskDocs=[task(90)]
  await checkLocal(s)
  assert.deepEqual(times(),[expected[1],Date.now()+90*minute])
  assert.equal(published.length,3)
  s.taskDocs[0].done=true
  await checkLocal(s)
  assert.deepEqual(times(),[])
  s.taskDocs=[task(60)]
  notifications.enabled=false
  await checkLocal(s,true)
  assert.deepEqual(times(),[])
  notifications.enabled=true
  await checkLocal(s,true)
  assert.deepEqual(times(),expected)
  notifications.enabled=false
  await checkLocal(s,true)
  assert.deepEqual(times(),[])
})
test('scheduled alarms leave inbox rows without duplicate foreground alerts, unavailable agent falls back',async t=>{
  const {s,task,checkLocal,advance,ordinary,inboxRows,agent,active,reminderStatus}=plan(t)
  s.taskDocs=[task(60)]
  await checkLocal(s)
  active.clear()
  advance(31)
  agent.publishReminder=async()=>{throw Object.assign(Error('restricted'),{code:1700002})}
  await checkLocal(s)
  assert.deepEqual(inboxRows(s,false).map(m=>m.title),['待办即将截止'])
  assert.match(reminderStatus(),/受限/)
  assert.equal(ordinary.length,0)
  advance(30)
  await checkLocal(s)
  assert.equal(inboxRows(s,false).length,2)
  assert.equal(ordinary.length,1)
})
test('only verified school times are scheduled, muting checks the due time and revocation keeps tasks',async t=>{
  const {s,task,times,checkLocal,prefs,save,db,forgetSchoolInbox}=plan(t)
  s.school=true
  s.cache={changeTime:()=>0}
  const course={name:'保密课',day:1,period:'1-2',sessions:[{place:'保密地点'}]}
  const snapshot={weeks:[{scope:'a',key:'第1周',checkedAt:'2026-12-27T00:00:00Z',data:{term:'a',week:'第1周',
    dates:['12/28','12/29','12/30','12/31','01/01','01/02','01/03'],entries:[course]}}]}
  const exam={'课程名称':'保密考试','考试具体时间':'2026年12月28日',start:'10:30',end:'11:30'}
  s.schoolCopy=path=>JSON.stringify(path==='school/exams'?[{data:exam},{data:{...exam,cancelled:true,start:'10:00'}}]:snapshot)
  db.set('class-times','08:00-09:45')
  s.taskDocs=[task(120),task(210,'other')]
  prefs.inClass=true
  save()
  await checkLocal(s)
  assert.deepEqual(times(),[45,180].map(n=>Date.now()+n*minute))
  prefs.urgent=true
  save()
  db.set('focusTimer',JSON.stringify({status:'run',phase:0,anchor:Date.now(),left:55*minute}))
  await checkLocal(s)
  assert.deepEqual(times(),[90,180].map(n=>Date.now()+n*minute))
  s.school=false
  await forgetSchoolInbox(s)
  assert.deepEqual(times(),[90,120,180,210].map(n=>Date.now()+n*minute))
})
test('pending agent request is cancelled when logout races publication',async t=>{
  const {s,task,checkLocal,agent,attachInbox,active}=plan(t)
  s.taskDocs=[task(60)]
  const send=agent.publishReminder
  agent.publishReminder=async request=>{
    s.account=undefined
    s.signedIn=false
    attachInbox(s)
    return send(request)
  }
  await checkLocal(s)
  assert.equal(active.size,0)
  assert.equal(s.signedIn,false)
})
test('completing a task still withdraws its system reminders if updating the inbox fails',async t=>{
  const {s,task,times,checkLocal}=plan(t)
  s.taskDocs=[task(60)]
  await checkLocal(s)
  assert.equal(times().length,2)
  const save=s.saveLocal
  s.saveLocal=(key,value)=>key!=='messages.local'&&save(key,value)
  s.taskDocs[0].done=true
  await checkLocal(s)
  assert.deepEqual(times(),[])
})
test('background pass suppresses work after cancellation and checks only local schedules and public service state',async t=>{
  const {s,task,times,posts,ordinary,setInboxForeground,checkBackgroundInbox,notifications,prefs,save,db}=plan(t)
  s.taskDocs=[task(60)]
  prefs.enabled.push('system')
  save()
  const api=s.api, paths=[]
  s.api=async(...args)=>{paths.push(args[0]);return api(...args)}
  let allowed=false
  s.runAllowed=()=>allowed
  setInboxForeground(false)
  await checkBackgroundInbox(s)
  assert.deepEqual(paths,[])
  assert.deepEqual(times(),[])
  allowed=true
  notifications.publish=async row=>{await new Promise(resolve=>setImmediate(resolve));ordinary.push(row)}
  await checkBackgroundInbox(s)
  assert.deepEqual(times(),[30,60].map(n=>Date.now()+n*minute))
  assert.equal(ordinary.length,1)
  assert.deepEqual(posts,[['notices/state',{ids:['test'],action:'delivered'}]])
  assert.ok(paths.includes('ai-daily/subscription'))
  assert.ok(paths.every(path=>!path.startsWith('school/')))
  const before=db.get('messages.notices')
  s.api=async(...args)=>{allowed=false;return api(...args)}
  await assert.rejects(checkBackgroundInbox(s),/Session changed/)
  assert.equal(db.get('messages.notices'),before)
  assert.equal(posts.length,1)
})
test('earliest 64 distinct times roll forward without scheduling beyond sign-in expiry',async t=>{
  const {s,task,times,active,advance,checkLocal,published}=plan(t)
  s.taskDocs=Array.from({length:72},(_,i)=>({...task(72-i,'item-'+i),alerts:[0]}))
  await checkLocal(s)
  assert.deepEqual(times(),Array.from({length:64},(_,i)=>Date.now()+(i+1)*minute))
  active.delete(1)
  advance(1)
  await checkLocal(s)
  assert.equal(published.length,65)
  assert.equal(times().at(-1),Date.now()+64*minute)
  s.account.expiresAt=(Date.now()+5*minute)/1000
  await checkLocal(s)
  assert.deepEqual(times(),[1,2,3,4].map(n=>Date.now()+n*minute))
})
test('night settings and category opt-out cancel future slots, missing task data preserves them',async t=>{
  const {s,task,times,checkLocal,prefs,save,db}=plan(t)
  s.taskDocs=[task(60)]
  await checkLocal(s)
  const saved=times()
  const original=db.get('messages.local')
  s.remindersAvailable=false
  s.taskDocs=[]
  await checkLocal(s)
  assert.deepEqual(times(),saved)
  assert.equal(db.get('messages.local'),original)
  s.taskDocs=[task(60)]
  s.remindersAvailable=true
  prefs.night=true
  const at=new Date(Date.now()+30*minute)
  prefs.start=at.getHours()*60+at.getMinutes()
  prefs.end=(prefs.start+30)%1440
  save()
  await checkLocal(s)
  assert.deepEqual(times(),[saved[1]])
  prefs.enabled=prefs.enabled.filter(type=>type!=='task')
  save()
  await checkLocal(s)
  assert.deepEqual(times(),[])
})
test('longer semester schedules include verified later weeks and reject inconsistent dates',async t=>{
  const {s,db,times,checkLocal}=plan(t)
  s.school=true
  s.account.expiresAt+=45*86400
  s.cache={changeTime:()=>0}
  const lesson={name:'保密课',day:1,period:'1-2',sessions:[{place:'保密地点'}]}
  const weeks=Array.from({length:4},(_,i)=>{
    const key='第'+(i+1)+'周'
    const dates=Array.from({length:7},(_,n)=>new Date(Date.now()+(7*i+n)*86400000+28800000).toISOString().slice(5,10).replace('-','/'))
    return {scope:'a',key,checkedAt:'2026-12-27T00:00:00Z',data:{term:'a',week:key,dates,entries:[lesson]}}
  })
  weeks[1].data.dates[5]='03/11'
  s.schoolCopy=path=>path==='school/exams'?'[]':JSON.stringify({weeks})
  db.set('class-times','08:00-09:45')
  await checkLocal(s)
  assert.deepEqual(times(),[0,14,21].map(n=>Date.now()+n*86400000+45*minute))
})
test('background pass preserves offline reminders when service sync fails',async t=>{
  const {s,task,times,checkBackgroundInbox,advance,inboxRows,ordinary}=plan(t)
  s.taskDocs=[task(60)]
  s.api=async()=>{throw Error('Network unavailable')}
  await assert.rejects(checkBackgroundInbox(s),/Network unavailable/)
  assert.equal(times().length,2)
  advance(61)
  await assert.rejects(checkBackgroundInbox(s),/Network unavailable/)
  assert.deepEqual(inboxRows(s,false).map(m=>m.title),['待办已到截止时间'])
  assert.equal(ordinary.length,0)
})

test('interaction alerts require prior entry and read only safe metadata, never chat, receipts or profiles',async()=>{
  const {s,db,checkBackgroundInbox,inboxRows,posts}=setup()
  const api=s.api, reads=[]
  const thread='c8df8a71-20ec-457a-89af-a4e62e08595d'
  const other='ffffffff-20ec-457a-89af-a4e62e08595d'
  const order={id:thread,title:'private goods',state:'pending',mode:'normal',blocked:false,selling:false}
  let deny=false
  s.api=async(path,method,body)=>{
    if (!/^(market|experiences|friendship)\//.test(path)) return api(path,method,body)
    reads.push([method,path])
    if(deny)throw Error('HTTP 403')
    if(path==='market/inbox')return JSON.stringify({threads:[order,{...order,id:other,mode:'mute',selling:true}]})
    if(path==='experiences/me')return JSON.stringify({messages:[{id:other,post:thread,title:'private post',seen:false,kind:'answer'}]})
    if(path==='friendship/sync?after=0')return JSON.stringify({events:[{id:23,type:'message',ref:'private friend'}],more:false,cursor:23})
    if(path==='friendship/sync?after=23')return JSON.stringify({events:[],more:false,cursor:23})
    throw Error(path)
  }
  await checkBackgroundInbox(s)
  assert.deepEqual(reads,[])
  for(const key of ['experience','market','friendship'])db.set(key+'.opened','1')
  await checkBackgroundInbox(s)
  const list=()=>inboxRows(s,true).filter(m=>!m.admin)
  assert.deepEqual(list().map(m=>m.id).sort(),['exp:'+other,'friend:23'])
  Object.assign(order,{state:'accepted',unread:1,lastAt:Date.now(),lastId:other})
  await checkBackgroundInbox(s)
  assert.deepEqual(list().map(m=>m.id).sort(),['exp:'+other,'friend:23','market:'+thread+':'+other,'market:'+thread+':联系申请已通过'].sort())
  assert.doesNotMatch(db.get('messages.notices'),/private/)
  assert.ok(reads.every(([method,path])=>method==='GET'&&['market/inbox','experiences/me','friendship/sync?after=0','friendship/sync?after=23'].includes(path)))
  assert.equal(reads.filter(([,path])=>path==='friendship/sync?after=23').length,1)
  assert.ok(posts.every(([path,body])=>path==='notices/state'&&body.action==='delivered'))
  order.blocked=true
  await checkBackgroundInbox(s)
  assert.ok(!list().some(m=>m.type==='market'))
  deny=true
  await checkBackgroundInbox(s)
  assert.deepEqual(list(),[])
  assert.equal(s.inboxUnread,1)
})
test('friend cursor follows a durable snapshot, respects shared flags and discards revoked pages',async()=>{
  const {s,db,checkBackgroundInbox,inboxRows,posts}=setup()
  db.set('friendship.opened','1')
  const api=s.api
  let deny=false
  s.api=async(path,...args)=>{
    if(path==='message-states')return JSON.stringify({items:[{key:'friend/friend:5',deleted:true},{key:'friend/friend:6',read:true}]})
    if(path==='friendship/sync?after=0')return '{"events":[{"id":5,"type":"match"}],"cursor":5,"more":true}'
    if(path==='friendship/sync?after=5'&&!deny)return '{"events":[{"id":6,"type":"mutual"}],"cursor":6,"more":false}'
    if(path.startsWith('friendship/'))throw Error('HTTP 403')
    return api(path,...args)
  }
  const save=s.saveLocal
  s.saveLocal=(key,value)=>key!=='messages.notices'&&save(key,value)
  await assert.rejects(checkBackgroundInbox(s),/Local write/)
  assert.equal(db.has('messages.notices'),false)
  assert.deepEqual(posts,[])
  s.saveLocal=save
  await checkBackgroundInbox(s)
  assert.deepEqual(inboxRows(s,true).filter(m=>!m.admin).map(m=>[m.id,m.read]),[['friend:6',true]])
  deny=true
  await checkBackgroundInbox(s)
  assert.ok(inboxRows(s,true).every(m=>m.admin))
})
test('switching accounts while reading experience alerts prevents subsequent requests and writes',async()=>{
  const {s,db,refreshInbox,posts}=setup()
  db.set('experience.opened','1')
  db.set('market.opened','1')
  const api=s.api, paths=[]
  s.api=async(path,...args)=>{
    paths.push(path)
    if(path!=='experiences/me')return api(path,...args)
    s.account={...s.account}
    return '{"messages":[]}'
  }
  await assert.rejects(refreshInbox(s),/Session changed/)
  assert.equal(paths.at(-1),'experiences/me')
  assert.equal(db.has('messages.notices'),false)
  assert.deepEqual(posts,[])
})
