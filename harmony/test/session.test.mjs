import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'
import { DatabaseSync } from 'node:sqlite'
const model = ['Timetable','RoomBoardData','ContentCache','ProfileData','TaskData','HomeLayout'].map(name=>readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
  .replace(/^import .*$/gm,'').replaceAll('export ','')).join('\n')
const code = model + '\n' + readFileSync(new URL('../entry/src/main/ets/Session.ets',import.meta.url),'utf8')
  .split('@Observed')[1].replace('export class','class').replace('export function','function')
const fixture = (request, refresh) => {
  const db = new DatabaseSync(':memory:')
  db.exec("CREATE TABLE tasks(owner TEXT,body TEXT,done INTEGER,PRIMARY KEY(owner,body)); INSERT INTO tasks VALUES('test/legacy','legacy',1)")
  const store = {
    beginTransaction:()=>db.exec('BEGIN'),commit:()=>db.exec('COMMIT'),rollBack:()=>db.exec('ROLLBACK'),
    executeSync: (sql, values=[]) => db.prepare(sql).run(...values),
    querySqlSync: (sql, values=[]) => {
      const rows = db.prepare(sql).all(...values)
      let i = -1
      return {goToNextRow:()=> ++i < rows.length, getString:j=>Object.values(rows[i])[j], getBlob:j=>Object.values(rows[i])[j], getLong:j=>Object.values(rows[i])[j], close:()=>{}}
    }
  }
  const Session = Function('util','lunarYears','cards','groups','PreviewSource','NavPathStack','endpoint','request','refreshAccount',
    'logoutAccount', stripTypeScriptTypes(code)+'\nreturn Session')({generateRandomUUID:()=>crypto.randomUUID()},[],[], [['课程表']], class { page(){ return {rows:['demo']} } },
      class { clear(){} },'test',request,refresh,async()=>{})
  const s = new Session()
  s.busy = false
  s.attachStore(store)
  return s
}
test('sync cursors commit with data and late or failed writes leave both unchanged',()=>{
  const s=fixture()
  s.accept({username:'a'})
  assert.ok(s.tasksReady())
  assert.ok(s.saveLocalBatch(new Map([['library.item','a'],['library.cursor','1']])))
  assert.equal(s.readRequired('library.item'),'a')
  assert.equal(s.readRequired('library.cursor'),'1')
  const epoch=s.taskEpoch
  assert.ok(s.addTask('本机修改'))
  const item=s.taskDocs[0]
  assert.equal(s.commitTaskSync([],[],epoch,'late'),false)
  assert.equal(s.readRequired('task.sync'),'')
  assert.ok(s.commitTaskSync([item],[],s.taskEpoch,'first'))
  const execute=s.store.executeSync
  s.store.executeSync=(sql,values)=>{if (values?.includes('rejected')) throw Error('storage'); return execute(sql,values)}
  assert.equal(s.commitTaskSync([],[item.id],s.taskEpoch,'rejected'),false)
  assert.equal(s.readRequired('task.sync'),'first')
  s.accept({username:'b'})
  assert.equal(s.readRequired('library.item'),'')
  assert.equal(s.readRequired('task.sync'),'')
  s.accept({username:'a'})
  assert.equal(s.taskDocs[0].id,item.id)
  s.store=undefined
  assert.throws(()=>s.readRequired('library.cursor'))
})
test('interactive inbox sources are eligible only after success on this account and stop after denial',async()=>{
  let allowed=false
  const s=fixture(async()=>{if(!allowed)throw Error('HTTP 403');return '{}'})
  s.accept({username:'a'})
  await assert.rejects(s.api('experiences/me'))
  assert.notEqual(s.readLocal('experience.opened'),'1')
  allowed=true
  await s.api('experiences/me')
  await s.api('friendship/status')
  assert.equal(s.readLocal('experience.opened'),'1')
  assert.equal(s.readLocal('friendship.opened'),'1')
  allowed=false
  await assert.rejects(s.api('friendship/sync?after=0'))
  assert.notEqual(s.readLocal('friendship.opened'),'1')
  s.accept({username:'b'})
  assert.notEqual(s.readLocal('experience.opened'),'1')
})
test('background worker cannot rotate a foreground token or persist past cancellation',async()=>{
  let refreshes=0, ok=true
  const s=fixture(async()=>{throw Error('HTTP 401')},async()=>{refreshes++})
  s.accept({username:'a',token:'first'})
  s.runAllowed=()=>ok
  await assert.rejects(s.api('notices'),/HTTP 401/)
  assert.equal(refreshes,0)
  ok=false
  assert.equal(s.saveLocal('messages.notices','stale'),false)
  await assert.rejects(s.api('notices'),/Session changed/)
  assert.equal(s.readLocal('messages.notices'),'')
})
test('sync consent revoked before renewal cannot replay the old request',async()=>{
  let enabled=true, calls=0
  const s=fixture(async()=>{calls++;throw Error('HTTP 401')},async()=>{
    enabled=false
    return {token:'second',refreshToken:'new'}
  })
  s.accept({username:'a',token:'first'})
  await assert.rejects(s.api('tasks/mutations','POST','{}',()=>enabled),/Session changed/)
  assert.equal(s.account.token,'second')
  assert.equal(calls,1)
  await assert.rejects(s.api('library/changes','GET','',()=>enabled))
  assert.equal(calls,1)
})
test('model tool approval is invalidated by score hiding, clearing data or switching identity',()=>{
  const s=fixture()
  s.accept({username:'a'})
  const v=s.modelRevision
  s.setGradesHidden(true)
  s.clearCache('school')
  s.accept({username:'b'})
  assert.ok(s.modelRevision>=v+3)
})
test('pinned tools keep empty selections and order by account without changing guest and demo',async()=>{
  const s=fixture()
  assert.ok(s.savePins([]))
  s.accept({username:'a'})
  assert.deepEqual(s.pins,['课程表'])
  assert.ok(s.savePins([]))
  s.accept({username:'b'})
  assert.deepEqual(s.pins,['课程表'])
  s.accept({username:'a'})
  assert.deepEqual(s.pins,[])
  s.logout()
  await new Promise(resolve=>setImmediate(resolve))
  s.enterDemo()
  assert.ok(s.demo)
  assert.ok(s.savePins(['课程表']))
  s.logout()
  assert.deepEqual(s.pins,[])
})
test('real tasks persist by owner, logout, demo and guest cannot mix records',async()=>{
  const s = fixture()
  const task = "物理作业'|今天"
  assert.deepEqual(s.rows('待办清单'),[])
  assert.ok(s.addTask(task))
  s.check(task)
  s.enterDemo()
  assert.deepEqual(s.rows('待办清单'),['demo'])
  s.logout()
  assert.deepEqual(s.done,[task])
  s.accept({username:'a'})
  assert.deepEqual(s.rows('待办清单'),[])
  assert.ok(s.addTask(task))
  s.accept({username:'b'})
  assert.deepEqual(s.rows('待办清单'),[])
  s.accept({username:'a'})
  assert.deepEqual(s.rows('待办清单'),[task])
  assert.deepEqual(s.done,[])
  assert.ok(s.deleteTask(task))
  s.accept({username:'a'})
  assert.deepEqual(s.rows('待办清单'),[])
})
test('school completion rechecks same-day data and respects hidden scores and revocation',async()=>{
  const s=fixture()
  s.accept({username:'a',schoolLogin:true})
  const calls=[]
  s.cache.currentDay=()=>true
  s.gradesHidden=true
  s.api=async path=>{calls.push(path); if(path==='school/profile')s.clearCache('school')}
  await s.prepareSchool()
  assert.deepEqual(calls,[])
  await s.prepareSchool(true)
  assert.deepEqual(calls,['school/exams','school/profile'])
})
test('an old response cannot cross logout or restart token renewal', async()=>{
  let release
  let refreshes=0
  const s = fixture(()=>new Promise(resolve=>release=resolve),()=>refreshes++)
  s.accept({username:'a',token:'old'})
  const pending=s.api('school/scores')
  s.logout()
  release('private')
  await assert.rejects(pending,/Session changed/)
  assert.equal(refreshes,0)
})
test('a delayed 401 retries using the already rotated access token',async()=>{
  let fail, refreshes=0
  const s = fixture((path,method,body,token)=>token==='new' ? 'ok' : new Promise((_,reject)=>fail=reject),()=>refreshes++)
  s.accept({username:'a',token:'old'})
  const pending=s.api('me')
  s.account.token='new'
  fail(Error('HTTP 401'))
  assert.equal(await pending,'ok')
  assert.equal(refreshes,0)
})

test('v0.2 upgrade preserves untimed completions, saves time and edit atomically', () => {
  const s = fixture()
  const legacy = {username:'legacy'}
  s.accept(legacy)
  assert.deepEqual(s.done,['legacy'])
  assert.equal(s.finishedAt('legacy'),0)
  s.check('legacy')
  const start=Date.now()
  s.check('legacy')
  assert.ok(s.finishedAt('legacy') >= start)
  assert.ok(s.editTask('legacy','new|tomorrow'))
  assert.ok(s.addTask('other'))
  assert.ok(!s.editTask('other','new|tomorrow'))
  s.accept({username:'second'})
  assert.equal(s.finishedAt('new|tomorrow'),0)
  s.accept(legacy)
  assert.deepEqual(s.done,['new|tomorrow'])
  assert.ok(s.finishedAt('new|tomorrow')>=start)
  s.check('new|tomorrow')
  assert.equal(s.finishedAt('new|tomorrow'),0)
  s.deleteTask('new|tomorrow')
  assert.equal(s.finishedAt('new|tomorrow'),0)
})
test('local storage is scoped to owner, never shared with demo', () => {
  const s = fixture()
  assert.equal(s.readLocal('draft'),'')
  assert.equal(s.saveLocal('draft',"guest's draft"),true)
  s.enterDemo()
  assert.equal(s.saveLocal('draft','demo'),false)
  assert.equal(s.readLocal('draft'),'')
  s.logout()
  s.accept({username:'a'})
  assert.equal(s.readLocal('draft'),'')
  assert.ok(s.saveLocal('draft','new'))
  s.accept({username:'b'})
  assert.equal(s.readLocal('draft'),'')
  s.accept({username:'a'})
  assert.equal(s.readLocal('draft'),'new')
  s.logout()
  assert.equal(s.readLocal('draft'),"guest's draft")
})
test('task ids survive edits and reopen, but cannot follow a replacement or another owner',()=>{
  const s=fixture()
  s.addTask('A|original')
  const id=s.taskId('A|original')
  assert.ok(id)
  s.editTask('A|original','B|edited')
  assert.equal(s.taskId('B|edited'),id)
  s.accept({username:'a'})
  assert.equal(s.taskId('B|edited'),'')
  s.logout()
  assert.equal(s.taskId('B|edited'),id)
  s.deleteTask('B|edited')
  s.addTask('B|edited')
  assert.notEqual(s.taskId('B|edited'),id)
})
test('an unreadable draft cannot be overwritten as empty, failed paired write also preserves the index',()=>{
  const s=fixture()
  assert.ok(s.saveLocal('index','v1','note','private'))
  const read=s.store.querySqlSync
  s.store.querySqlSync=()=>{throw Error('offline')}
  assert.equal(s.readLocal('note'),'')
  assert.equal(s.saveLocal('index','v2','note',''),false)
  s.store.querySqlSync=read
  assert.equal(s.readLocal('note'),'private')
  assert.equal(s.readLocal('index'),'v1')
  assert.ok(s.saveLocal('index','v2','note','updated'))
})
test('a rejected delayed request never starts renewal for a different account',async()=>{
  let fail, rotations=0
  const s=fixture(()=>new Promise((_,reject)=>fail=reject),()=>rotations++)
  s.accept({username:'a',token:'old'})
  const old=s.api('notices')
  s.accept({username:'b',token:'new'})
  fail(Error('HTTP 401'))
  await assert.rejects(old,/401/)
  assert.equal(rotations,0)
  assert.equal(s.account.token,'new')
})
test('school snapshot survives offline, checks version and is invalidated by denial',async()=>{
  const version='a'.repeat(64)
  const saved=JSON.stringify({version,weeks:[{scope:'2026秋',key:'第1周',checkedAt:'2026-08-23T08:00:00Z',
    data:{term:'2026秋',week:'第1周',entries:[]}}]})
  let respond=()=>saved
  const s=fixture(path=>respond(path))
  s.accept({username:'school',schoolLogin:true})
  const route='school/schedule/snapshot'
  assert.equal(await s.api(route),saved)
  assert.equal(s.schoolCopy(route),saved)
  respond=path=>{assert.equal(path,route+'?version='+version); return JSON.stringify({version,weeks:null})}
  assert.equal(await s.api(route),saved)
  respond=()=>{throw Error('Network unavailable')}
  await assert.rejects(s.api(route))
  assert.equal(s.schoolCopy(route),saved)
  respond=()=>{throw Error('HTTP 403')}
  await assert.rejects(s.api(route))
  assert.equal(s.schoolCopy(route),'')
  assert.equal(s.school,false)
})
test('clearing and logout cancel late data, preserving unrelated owner records',async()=>{
  let release
  const s=fixture(()=>new Promise(resolve=>release=resolve))
  s.accept({username:'a',schoolLogin:true})
  s.saveLocal('draft','ok')
  const pending=s.api('school/exams')
  s.clearCache('school')
  release('[{"data":{"pending":true}}]')
  await assert.rejects(pending)
  assert.equal(s.schoolCopy('school/exams'),'')
  assert.equal(s.readLocal('draft'),'ok')
})
test('browse content is conditional, scoped, and limited to allowed modules',async()=>{
  const calls=[]
  const s=fixture((path,method,body,token,check)=>{
    calls.push(check?.tag)
    if(check)check.received='"v1"'
    return '{"items":[]}'
  })
  s.accept({username:'a'})
  for(const path of ['shares','shares','notices','market/inbox','campus/events','friendship/profile'])await s.api(path)
  assert.equal(calls[1],'"v1"')
  assert.deepEqual(s.cache.stats().map(v=>v.module),['shares'])
  s.accept({username:'b'})
  assert.deepEqual(s.cache.stats(),[])
  await s.api('shares')
  assert.ok(!calls.at(-1))
  s.clearCache()
  assert.deepEqual(s.cache.stats(),[])
})
test('seen posts render directly, cached JPEG needs its own live page, denial invalidates both',async()=>{
  const photo='shares/photos/11111111-1111-4111-a111-111111111111'
  const post=JSON.stringify({items:[{photos:[photo.split('/').pop()]}]})
  let denied=false
  const s=fixture((path,method,body,token,check)=>{
    if(denied)throw Error('HTTP 403')
    check.received='"p"'
    return post
  })
  s.accept({username:'a'})
  assert.equal(s.cache.preview('shares'),'')
  await s.api('shares')
  assert.ok(s.cache.write(photo,'','',new Uint8Array([255,216,255,217])))
  assert.equal(s.cache.preview('shares'),post)
  assert.deepEqual(Array.from(new Uint8Array(await s.photo(photo))),[255,216,255,217])
  assert.equal(s.cache.stats()[0].images,4)
  assert.equal(s.cache.preview('shares?other'),'')
  denied=true
  await assert.rejects(s.api('shares'))
  assert.equal(s.cache.preview('shares'),'')
  assert.equal(s.cache.allows(photo),false)
  assert.equal(s.cache.stats().length,0)
})
test('clearing browse data does not remove school, drafts or study records',async()=>{
  const s=fixture()
  s.accept({username:'a'})
  s.cache.write('school/exams','[]','')
  s.cache.write('campus/articles','{}','"test"')
  s.saveLocal('draft','ready')
  assert.ok(s.clearCache())
  assert.equal(s.schoolCopy('school/exams'),'[]')
  assert.equal(s.readLocal('draft'),'ready')
  assert.equal(s.cache.stats().length,1)
})
test('session restart and disconnect require successful conditional check before previews',async()=>{
  const page='campus/articles?activeOnly=true'
  const s=fixture((p,m,b,t,c)=>{c.received='"ok"';return '{"items":[]}'})
  s.accept({username:'a'})
  await s.api(page)
  assert.ok(s.cache.preview(page))
  s.cache.disconnected()
  assert.equal(s.cache.preview(page),'')
  assert.ok(s.cache.read(page).tag)
  await s.api(page)
  assert.ok(s.cache.preview(page))
  s.cache.select('test/a')
  assert.equal(s.cache.preview(page),'')
  assert.ok(s.cache.read(page).tag)
})
test('saved academic sections roll over at 05:00 Beijing, explicit refresh bypasses reuse',async()=>{
  const s=fixture(()=> '[]')
  s.accept({username:'first',schoolLogin:true})
  const real=Date.now
  try {
    let moment=Date.parse('2026-12-28T04:59:00+08:00')
    Date.now=()=>moment
    await s.api('school/exams')
    assert.ok(s.cache.currentDay('school/exams'))
    moment+=60000
    assert.equal(s.cache.currentDay('school/exams'),false)
  } finally {Date.now=real}
})
test('grade masking is per account and is not reset by clearing browse data',()=>{
  const s=fixture()
  s.accept({username:'first'})
  s.setGradesHidden(true)
  s.clearCache()
  assert.ok(s.gradesHidden)
  s.accept({username:'second'})
  assert.equal(s.gradesHidden,false)
  s.accept({username:'first'})
  assert.ok(s.gradesHidden)
})
test('first grade import is silent, later changes do not reveal marks and masking removes the alert',async()=>{
  const s=fixture(()=>JSON.stringify([{scope:'2026秋',checkedAt:stamp,data:{course:{课程名称:'高数',成绩:score}}}]))
  let stamp='2026-12-27',score=87
  s.accept({username:'a',schoolLogin:true})
  await s.api('school/scores')
  assert.equal(s.cache.changeTime('school/scores'),0)
  stamp='2026-12-28'
  await s.api('school/scores')
  assert.equal(s.cache.changeTime('school/scores'),0)
  score=90
  await s.api('school/scores')
  assert.ok(s.cache.changeTime('school/scores')>0)
  s.clearCache('school')
  assert.equal(s.cache.changeTime('school/scores'),0)
})
test('only differences between identified weeks trigger a schedule change',async()=>{
  let current='实验楼', checked=new Date().toISOString()
  const today=Date.now()+28800000
  const monday=today-((new Date(today).getUTCDay()+6)%7)*86400000
  const dates=Array.from({length:7},(_,i)=>new Date(monday+i*86400000).toISOString().slice(5,10).replace('-','/'))
  const s=fixture(()=>JSON.stringify({version:'b'.repeat(64),weeks:[{scope:'学期',key:'第1周',checkedAt:checked,
    data:{term:'学期',week:'第1周',dates,entries:[{name:'数学',day:7,period:'1-2',sessions:[{place:current}]}]}}]}))
  const path='school/schedule/snapshot'
  s.accept({username:'a',schoolLogin:true})
  await s.api(path)
  assert.equal(s.cache.changeTime(path),0)
  current='教学楼'
  await s.api(path)
  assert.ok(s.cache.changeTime(path)>0)
})
test('invalid partial room batches never replace a complete offline copy, jobs are not school records',async()=>{
  let reply=JSON.stringify({first_week:1,last_week:1,rooms:[{week:1,room:'M102',building:'M楼'}]})
  const s=fixture(async()=>reply)
  s.accept({username:'a',schoolLogin:true})
  const previous=await s.api('school/rooms')
  reply=JSON.stringify({...JSON.parse(previous),last_week:2})
  await assert.rejects(s.api('school/rooms'))
  assert.equal(s.schoolCopy('school/rooms'),previous)
  reply='[{"state":"done","section":"progress"}]'
  assert.equal(await s.api('school/jobs'),reply)
  assert.equal(s.schoolCopy('school/jobs'),reply)
})
test('extended tasks keep the prior id, batch writes are atomic, old references cannot write across accounts',()=>{
 const s=fixture()
 s.accept({username:'legacy'})
 const legacy=s.taskDocs[0]
 const a={...legacy,title:'课题',done:false,legacy:'',repeat:'每天'}
 const b={...a,id:'next',parents:[a.id]}
 assert.equal(s.saveTasks([a,b]),true)
 assert.equal(s.rows('待办清单').length,2)
 assert.equal(s.rows('待办清单').map(r=>s.taskId(r)).includes('next'),true)
 assert.equal(s.saveTasks([{...a,parents:['next']}]),false)
 assert.equal(s.saveTasks([{...a,title:'不会写入'},{...b,title:''}]),false)
 s.check(s.rows('待办清单').find(r=>s.taskId(r)===a.id))
 assert.equal(s.taskFinishes().length,1)
 const epoch=s.taskEpoch
 s.accept({username:'other'})
 assert.equal(s.saveTasks([b],epoch),false)
 assert.deepEqual(s.taskDocs,[])
 s.accept({username:'legacy'})
 assert.equal(s.taskFinishes().length,1)
 assert.equal(s.taskDocs.find(d=>d.id===a.id).title,'课题')
 assert.ok(s.saveTasks([{...b,removed:123}]))
 assert.equal(s.rows('待办清单').length,1)
 assert.ok(s.purgeTasks(['next'],s.taskEpoch))
 s.accept({username:'legacy'})
 assert.equal(s.taskDocs.length,1)
 assert.equal(s.taskDocs[0].id,legacy.id)
})
test('a storage conflict rolls back earlier rows and cannot silently replace an existing task',()=>{
  const s=fixture()
  s.accept({username:'legacy'})
  const original=s.taskDocs[0]
  const first={...original,id:'draft-1',legacy:'first',title:'first'}
  const conflict={...original,id:'draft-2'}
  assert.equal(s.saveTasks([first,conflict]),false)
  assert.deepEqual(s.rows('待办清单'),['legacy'])
  s.logout()
  s.accept({username:'legacy'})
  assert.deepEqual(s.rows('待办清单'),['legacy'])
  assert.equal(s.taskDocs[0].id,original.id)
})
test('home excludes waiting and paused items, reopens the same journal link and preserves the time slot',()=>{
  const s=fixture()
  s.addTask('实验|2020-01-01 10:00–11:00 · 考试 2020-01-06','2019-12-31')
  const d=s.taskDocs[0]
  assert.deepEqual([d.start,d.end],['2020-01-01T10:00','2020-01-01T11:00'])
  const next={...d,id:'next',title:'复盘',parents:[d.id],legacy:'',origin:''}
  assert.ok(s.saveTasks([next,{...d,paused:true}]))
  assert.equal(s.nextTasks().length,0)
  assert.ok(s.saveTasks([d]))
  assert.deepEqual(s.nextTasks(),[d.legacy])
  s.check(d.legacy)
  assert.equal(s.taskId(s.nextTasks()[0]),next.id)
  s.accept({username:'other'})
  s.logout()
  assert.equal(s.taskDocs.find(t=>t.id===d.id).origin,'2019-12-31')
})
test('home drafts, widths, empty layouts and shortcuts are isolated by owner and demo never persists',async()=>{
  const s=fixture()
  s.logout()
  assert.equal(s.manualHome,false)
  assert.ok(s.saveHome(['今日课程','快捷入口'],['今日课程'],['课程表']))
  s.accept({username:'home-a'})
  assert.deepEqual(s.links,[])
  assert.ok(s.saveHome(['每日复盘'],[],[]))
  s.accept({username:'home-b'})
  assert.equal(s.manualHome,false)
  assert.ok(s.saveHome([],[],[]))
  s.logout()
  assert.equal(s.manualHome,true)
  assert.deepEqual(s.small,['今日课程'])
  assert.deepEqual(s.links,['课程表'])
  await new Promise(resolve=>setImmediate(resolve))
  s.enterDemo()
  assert.equal(s.demo,true)
  assert.ok(s.saveHome(['学习统计'],[],[]))
  s.logout()
  assert.deepEqual(s.layout,['今日课程','快捷入口'])
  s.accept({username:'home-a'})
  assert.deepEqual(s.layout,['每日复盘'])
  s.accept({username:'home-b'})
  assert.equal(s.manualHome,true)
  assert.deepEqual(s.layout,[])
})
