import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'

const source = name => readFileSync(new URL('../entry/src/main/ets/'+name+'.ets', import.meta.url),'utf8')
const modules = new Map()
const asModule = source => {
  let script = stripTypeScriptTypes(source)
  for (const [name, uri] of modules) script = script.replaceAll("'./"+name+"'","'"+uri+"'")
  return 'data:text/javascript;base64,'+Buffer.from(script).toString('base64')
}
for (const name of ['Timetable','SchoolTrendsData','ExamBoardData','GoalData','Feed','DailyData','FollowData','ModelData','ModelTools']) {
  modules.set(name,asModule(source(name)))
}
const { toolsFor, toolQueries, readFact, manualQueries, availableTool } = await import(modules.get('ModelTools'))
const session = () => ({account:{expiresAt:Date.now()/1000+3600},school:true,gradesHidden:false,signedIn:true,
  schoolCopy:()=>'',api:async path=>{throw Error(path)}})
const proposal = (name,args={}) => ({id:'c1',type:'function',function:{name,arguments:JSON.stringify(args)}})
const query = (name,args={},question='安排学习') => toolQueries([proposal(name,args)],[name],question)[0]
const read = (s,name,args,question='安排学习') => readFact(s,query(name,args,question),question,()=>true)
const all = ['get_tasks','get_schedule','get_gpa','get_grades','get_exams','get_rooms','search_notices','search_lectures','search_jobs','get_daily']

test('only selected read-only tools with recognized fields are proposed for this question',()=>{
  const schemas = toolsFor(all)
  assert.equal(schemas.length,10)
  assert.deepEqual(toolsFor([]),[])
  assert.ok(schemas.every(tool=>tool.function.parameters.additionalProperties===false))
  assert.throws(()=>toolQueries([proposal('get_grades')],['get_tasks'],'今日安排'))
  for (const args of [{limit:0},{limit:101},{limit:1.3},{all:true},{keyword:1},{order:'DESC'},{operation:'drop'},{url:'host'}]) {
    assert.throws(()=>query('get_tasks',args))
  }
  assert.throws(()=>query('write_task'))
  assert.throws(()=>query('get_tasks',{},'别查待办'))
  assert.throws(()=>query('get_grades',{all:true},'我的数学成绩'))
  assert.throws(()=>query('get_grades',{all:true},'查数学成绩，不要列出全部成绩'))
  assert.throws(()=>query('get_grades',{course:'英语'},'我的数学成绩'))
  assert.throws(()=>query('get_gpa',{scope:'courses'}))
  assert.throws(()=>manualQueries(['get_gpa'],'不要查成绩'))
})

test('no school data after withdrawal, identity change, hiding grades or rejection by the platform',async()=>{
  let calls = 0
  const s = session()
  s.api = async()=>{calls++;throw Error('HTTP 403')}
  await assert.rejects(read(s,'get_exams'),/403/)
  s.school=false
  for(const name of all.slice(1,6)) await assert.rejects(read(s,name))
  assert.equal(calls,1)
  s.school=true
  s.gradesHidden=true
  assert.ok(!availableTool(s,'get_grades')&&!availableTool(s,'get_gpa'))
  await assert.rejects(read(s,'get_grades'))
  s.api = async()=>{s.account={};return '[]'}
  await assert.rejects(read(s,'get_exams'))
  assert.equal(calls,1)
})

test('course and term restrictions prevent broad disclosure, ambiguity is resolved before releasing marks',async()=>{
  const s = session()
  const data = [['数学','2026秋','92'],['数学','2025秋','72'],['英语','2026秋','86']].map(([title,scope,score])=>({
    scope,checkedAt:'2026-12-28T00:00:00Z',data:{course:{课程名称:title,最终成绩:score,备注:'不发送'}}}))
  s.schoolCopy=path=>path==='school/scores'?JSON.stringify(data):''
  const ambiguous = await read(s,'get_grades',{course:'数学'},'数学成绩')
  assert.doesNotMatch(ambiguous.text,/92|72|英语|86|不发送/)
  assert.match(ambiguous.text,/学期/)
  const q = '查询2026秋数学成绩'
  const one = await read(s,'get_grades',{course:'数学',term:'2026秋'},q)
  assert.match(one.text,/数学.*92/)
  assert.doesNotMatch(one.text,/英语|86|72|不发送/)
  const manual = await readFact(s,manualQueries(['get_grades'],q)[0],q,()=>true)
  assert.equal(manual.text,one.text)
  assert.match((await read(s,'get_grades',{all:true},'查看全部成绩')).text,/英语/)
  assert.doesNotMatch((await read(s,'get_grades',{all:true},'查看2026年秋季学期全部成绩')).text,/72/)
  s.api=async()=>{throw Error('HTTP 403')}
  await assert.rejects(read(s,'get_grades',{course:'数学'},'刷新数学成绩'),/403/)
})

test('tasks omit notes, hidden records and other dates, ranking history is separate, cancelled exams disappear',async()=>{
  const s=session()
  const today = new Date(Date.now()+28800000).toISOString().slice(0,10)
  s.taskDocs=[{title:'写报告',date:today,notes:'私密'},{title:'已完成',done:true},{title:'以后',date:'2099-01-01'},{title:'删除',removed:1}]
  assert.match((await read(s,'get_tasks')).text,/写报告/)
  assert.doesNotMatch((await read(s,'get_tasks')).text,/私密|已完成|以后|删除/)
  assert.doesNotMatch((await read(s,'get_tasks',{operation:'count'})).text,/写报告/)
  s.schoolCopy=path=>JSON.stringify(path==='school/exams'?
    [{data:{课程名称:'取消场次',cancelled:true}},{data:{课程名称:'高数',pending:true}}]:
    [{scope:'semester',data:{from:'2025秋',rank:[42,51]}},{scope:'semester',data:{from:'2026春',rank:[11,51]}},
      {scope:'cumulative',data:{from:'2025秋',rank:[32,51]}}])
  const gpa = await read(s,'get_gpa',{scope:'semester'})
  assert.equal(gpa.trend.length,2)
  assert.match(gpa.text,/42 \/ 51/)
  assert.doesNotMatch(gpa.text,/32 \/ 51/)
  const exams = (await read(s,'get_exams')).text
  assert.match(exams,/高数/)
  assert.doesNotMatch(exams,/取消场次/)
})

test('a specific exam and next sitting only include the requested record',async()=>{
  const s=session()
  const exam=(name,n)=>({data:{课程名称:name,考试具体时间:new Date(Date.now()+86400000*n).toISOString().slice(0,10),
    start:'09:00',end:'11:00',考试地点:'主楼'}})
  s.schoolCopy=()=>JSON.stringify([exam('数学',2),exam('英语',4),{data:{课程名称:'日语',pending:true}}])
  const next=(await read(s,'get_exams',{},'下一场考试')).text
  assert.match(next,/数学/)
  assert.doesNotMatch(next,/英语|日语/)
  const specific=(await read(s,'get_exams',{},'英语什么时候考')).text
  assert.match(specific,/英语/)
  assert.doesNotMatch(specific,/数学|日语/)
})

test('grade summaries are opt-in, filter subjects and never disclose individual names, raw marks or hidden fields',async()=>{
  const s=session()
  const grade=(name,mark,credit,kind='期末',scope='2026秋')=>({scope,data:{kind,course:{
    课程名称:name,最终成绩:mark,学分:credit,成绩备注:'不发送'}}})
  s.schoolCopy=()=>JSON.stringify([grade('数学','95',3),grade('数学','55',1,'重修'),
    grade('数学','21',6,'期中'),grade('物理','96',9),grade('数学','合格',2)])
  const question='统计数学成绩的加权平均分'
  const result=await read(s,'get_grades',{operation:'weighted_average'},question)
  assert.match(result.text,/85\.00/)
  assert.doesNotMatch(result.text,/95|55|物理|不发送/)
  const manual=await readFact(s,manualQueries(['get_grades'],question)[0],question,()=>true)
  assert.equal(manual.text,result.text)
  const report=await read(s,'get_grades',{operation:'summary'},'统计各学期成绩')
  assert.match(report.text,/2026秋.*不及格 1 次/)
  assert.doesNotMatch(report.text,/数学|物理/)
  assert.throws(()=>query('get_grades',{operation:'average'},'数学成绩'))
  assert.throws(()=>query('get_grades',{operation:'list',all:true},'统计全部成绩的均分'))
})

test('only verified dates, matching term, non-ambiguous rooms covering all requested periods',async()=>{
  const s=session()
  const today=new Date(Date.now()+28800000)
  const i=(today.getUTCDay()+6)%7
  const dates=Array.from({length:7},(_,j)=>new Date(today.getTime()+(j-i)*86400000).toISOString().slice(5,10).replace('-','/'))
  const schedule={weeks:[{scope:'本学期',key:'第1周',checkedAt:new Date().toISOString(),data:{term:'本学期',week:'第1周',
    entries:[{name:'高数',period:'1-2',day:i+1,sessions:[{place:'A楼',teacher:'身份'}]}],dates}}]}
  const room=(name,slots,ambiguous=false)=>({week:1,building:'A楼',room:name,ambiguous,availableMondayToSunday:Array(7).fill(slots)})
  const rooms={term:'本学期',checked_at:new Date().toISOString(),rooms:[room('101',['1,2','3,4']),
    room('102',['1,2']),room('103',['1,2','3,4'],true)]}
  s.schoolCopy=path=>JSON.stringify(path==='school/rooms'?rooms:schedule)
  const courses=await read(s,'get_schedule')
  assert.match(courses.text,/高数/)
  assert.doesNotMatch(courses.text,/身份/)
  const free=async()=> (await read(s,'get_rooms',{text:'今天第1-4节'},'今天第1-4节空教室')).text
  assert.match(await free(),/101/)
  assert.doesNotMatch(await free(),/102|103/)
  rooms.term='其他学期'
  assert.doesNotMatch(await free(),/101/)
  schedule.weeks[0].data.dates=[]
  await assert.rejects(read(s,'get_schedule'), /dates/)
  delete schedule.weeks[0].data.dates
  assert.doesNotMatch((await read(s,'get_schedule')).text,/高数/)
})

test('public tools must check ready channels and remove withdrawn articles and daily entries',async()=>{
  const s=session()
  const id='00000000-0000-4000-b000-000000000011'
  const rows=[{id,title:'资料',channel:'notice',facts:{},publishedAt:'2026-12-21T00:00:00Z'}]
  let state='ready'
  s.api=async path=>{
    if(path==='campus/sources') return JSON.stringify({items:[{channel:'notice',state}]})
    if(path==='ai-daily/latest') return JSON.stringify({state,report:{date:'2026-12-22',title:'头条',summary:'',
      items:[{id:'1',title:'日报摘要'},{id:'2',title:'已撤回',withdrawn:true}]}})
    assert.match(path,/^campus\/articles\?/)
    return JSON.stringify({items:rows,nextCursor:null})
  }
  assert.match((await read(s,'search_notices')).text,/资料/)
  assert.doesNotMatch((await read(s,'search_jobs')).text,/资料/)
  assert.doesNotMatch((await read(s,'search_lectures')).text,/资料/)
  const daily=await read(s,'get_daily')
  assert.match(daily.text,/日报摘要/)
  assert.doesNotMatch(daily.text,/已撤回/)
  state='disabled'
  assert.doesNotMatch((await read(s,'search_notices')).text,/资料/)
  assert.doesNotMatch((await read(s,'get_daily')).text,/日报摘要/)
})

const ui = source('ModelPanel')
const fields = ui.slice(ui.indexOf('  private owner:'), ui.indexOf('  async aboutToAppear()')).replaceAll('@State ','')
const methods = ui.slice(ui.indexOf('  async aboutToAppear()'),ui.indexOf('  @Builder'))
const header = [
  "import {campusTools, toolsFor, toolQueries, manualQueries, availableTool, readFact, refusesTools} from './ModelTools'",
  "import {presets, recordCall, modelInfo, chatBody} from './ModelData'",
  "const Scroller=class {}; const info=modelInfo('https://test.example/v1','demo')",
  "const loadModel = async()=>({info,key:'secret'}); let send, picture; export function setup(v,photo){send=v;picture=photo}",
  "const pickJpeg=async()=>await picture",
  "class ModelRequest { cancel(){} async send(...args){this.started=true;return send(...args)} }"
]
const {Panel,setup}=await import(asModule([...header,'export class Panel {',fields,methods,'}'].join('\n')))
async function panel() {
  const logs=[]
  const s={...session(), modelRevision:0, taskEpoch:0, taskDocs:[{title:'模拟题',notes:'备注'}],
    readLocal:()=>'',saveLocal:(k,v)=>logs.push([k,v]),notify(){}}
  const p=Object.assign(new Panel(),{s,logs,page:'聊一聊',param:'安排复习'})
  await p.aboutToAppear()
  return p
}
const confirm=async p=>{p.openReview();p.consent=true;await p.send()}
const response = {text:'完成',tokens:8,input:4,output:4}

test('preloaded campus facts need separate preview, never enter the next chat or usage, and expire on withdrawal',async()=>{
  const p=await panel(), sent=[]
  setup(async(...args)=>{sent.push(args);return response})
  p.selectTool('get_tasks')
  await confirm(p)
  assert.equal(sent.length,0)
  await p.readTools()
  assert.match(p.facts[0].text,/模拟题/)
  assert.equal(sent.length,0)
  p.revokeTools()
  assert.equal(p.facts.length,0)
  p.selectTool('get_tasks')
  await p.readTools()
  p.openReview()
  p.s.modelRevision++
  p.consent=true
  await p.send()
  assert.equal(sent.length,0)
  assert.equal(p.facts.length,0)
  p.question='安排复习'
  p.selectTool('get_tasks')
  await p.readTools()
  await confirm(p)
  assert.match(JSON.stringify(sent[0][5].additions),/模拟题/)
  assert.doesNotMatch(JSON.stringify(sent),/备注/)
  assert.deepEqual(p.turns,[])
  assert.deepEqual(p.temporary,['安排复习','完成'])
  assert.doesNotMatch(JSON.stringify(p.logs),/模拟题|完成|复习/)
  p.question='普通聊天'
  await confirm(p)
  assert.doesNotMatch(JSON.stringify(sent[1]),/模拟题|完成|复习/)
  p.aboutToDisappear()
})

test('a provider proposal cannot read or resubmit on its own and round four has no tools',async()=>{
  const p=await panel(), sent=[]
  let reads=0
  Object.defineProperty(p.s,'taskDocs',{get(){reads++;return [{title:'模拟题'}]}})
  setup(async(...args)=>{
    sent.push(args[5])
    return sent.length===4 ? response : {...response,text:'',calls:[proposal('get_tasks',{limit:sent.length})]}
  })
  p.selectTool('get_tasks')
  p.automatic=true
  await confirm(p)
  assert.equal(reads,0)
  assert.equal(sent.length,1)
  await confirm(p)
  assert.equal(sent.length,1)
  for(let i=1;i<=3;i++) {
    await p.readTools()
    assert.equal(reads,i)
    assert.equal(sent.length,i)
    await confirm(p)
    assert.equal(sent[i].additions.at(-1).tool_call_id,'c1')
  }
  assert.equal(sent.length,4)
  assert.ok(!sent[3].tools?.length)
  assert.equal(p.logs.length,4)
  p.aboutToDisappear()
})

test('photo requires its own review, leaving during picker and withdrawal during reply discard late data',async()=>{
  const p=await panel(), sent=[]
  setup(async(...args)=>{sent.push(args);p.s.modelRevision++;return response},'/9j/4AAQ')
  await p.choosePicture()
  assert.equal(p.photo,'/9j/4AAQ')
  assert.equal(sent.length,0)
  await confirm(p)
  assert.equal(sent[0][5].photo,'/9j/4AAQ')
  assert.equal(p.photo,'')
  assert.deepEqual(p.temporary,[])
  assert.doesNotMatch(JSON.stringify(p.logs),/9j|完成/)
  let done
  setup(null,new Promise(resolve=>done=resolve))
  const choosing=p.choosePicture()
  p.aboutToDisappear()
  done('/9j/4AAQ')
  await choosing
  assert.equal(p.photo,'')
})

test('without model credentials one can preview a local photo and campus fact, but cannot send',async()=>{
  let calls=0
  setup(async()=>{calls++;return response},'/9j/4AAQ')
  const p=await panel()
  p.info=undefined
  await p.choosePicture()
  assert.equal(p.photo,'/9j/4AAQ')
  p.selectTool('get_tasks')
  await p.readTools()
  assert.match(p.facts[0].text,/模拟题/)
  await confirm(p)
  assert.equal(calls,0)
  p.aboutToDisappear()
})

test('a consent flag alone, a changed draft or a newer school sync cannot release an unreviewed request',async()=>{
  let calls=0
  setup(async()=>{calls++;return response},'/9j/4AAQ')
  const p=await panel()
  p.consent=true
  await p.send()
  assert.equal(calls,0)
  p.openReview()
  p.question='变更后的新问题'
  p.consent=true
  await p.send()
  assert.equal(calls,0)
  p.selectTool('get_exams')
  p.s.api=async()=>JSON.stringify([{data:{课程名称:'高数',pending:true}}])
  await p.readTools()
  p.openReview()
  p.s.schoolUpdate=1
  p.consent=true
  await p.send()
  assert.equal(calls,0)
  assert.deepEqual(p.facts,[])
  p.aboutToDisappear()
})

test('a revoked query never completes late, stale public data is dropped before any paid call',async()=>{
  const p=await panel()
  let done
  p.s.api=()=>new Promise(resolve=>done=resolve)
  p.selectTool('get_exams')
  const read = p.readTools()
  p.s.modelRevision++
  done('[]')
  await read
  assert.equal(p.busy,false)
  assert.deepEqual(p.facts,[])
  let calls=0
  setup(async()=>{calls++;return response})
  p.question='今天AI日报'
  p.selectTool('get_daily')
  let title='早报'
  p.s.api=async()=>JSON.stringify({state:'ready',report:{date:'2026-12-22',title:'头条',summary:'',
    items:[{id:'1',title,source:'站点'}]}})
  await p.readTools()
  assert.match(p.facts[0].text,/早报/)
  title='已更正'
  await confirm(p)
  assert.equal(calls,0)
  assert.deepEqual(p.facts,[])
  p.aboutToDisappear()
})
