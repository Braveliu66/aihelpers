import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const read = name => readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
const source = read('AcademicData').replace(/^import .*$/gm,'').replaceAll('export ','')
const mock = (request=()=>{throw Error('unexpected call')}) => Function('request','checkedTime',stripTypeScriptTypes(source)+
  '\nreturn {sections,schoolJobStatus,schoolInfo,profileFields,cetRows,syncSection,schoolError}')(request,
  date=>date?new Date(Date.parse(date)+28800000).toISOString().slice(0,16).replace('T',' '):'')
const {sections,schoolInfo,schoolJobStatus,profileFields,cetRows,schoolError}=mock()

test('the hub, profile and CET are separate Android destinations, newest task determines the empty state',()=>{
  assert.equal(sections['教务个人数据'],'jobs')
  assert.equal(sections['个人信息'],'profile')
  assert.equal(sections['四六级成绩'],'cet')
  const jobs=[{section:'progress',state:'done'},{section:'progress',state:'failed'}]
  assert.equal(schoolInfo('progress','[]',jobs).empty,'校方暂无记录')
  assert.equal(schoolInfo('innovation','[]',jobs).empty,'暂未获取到完整记录')
  assert.equal(schoolInfo('exams','[{"checkedAt":"2026-12-27T17:20:00Z"}]',[]).caption,'最近核实 12-28 01:20')
  assert.equal(schoolJobStatus({section:'exams',reason:'term_not_open'}),'相邻学期补考未开放，已保留本学期考试')
  assert.match(schoolError('HTTP 429'),/频繁/)
})
test('profile keeps nine rows, CET keeps exact marks in reverse date order',()=>{
  const profile=profileFields('[{"data":{"姓名":"  示例  ","学号":"007","年级":0}}]')
  assert.equal(profile.length,9)
  assert.deepEqual(profile.map(p=>p.value).slice(0,3),['示例','007','未提供'])
  const cet=cetRows('[{"data":{"date":"2024-12","score":0}},{"data":{"date":"2026-06","score":"510.00"}},{"data":{}}]')
  assert.deepEqual(cet.map(c=>c.value),['510.00','0','未公布'])
})
test('manual sync only requests a refreshable section, bound account can receive a task number',async()=>{
  let calls=0
  const s={school:true,account:{schoolLogin:false},api:async (path,method,body)=>{
    calls++
    assert.deepEqual([path,method,body],['school/exams/refresh','POST','{}'])
    return '{"id":12}'
  }}
  const run=section=>mock().syncSection(s,section,()=>true,()=>{},async()=>'',async()=>{})
  await assert.rejects(run('rooms'))
  await assert.rejects(run('jobs'))
  assert.match(await run('exams'),/已提交/)
  assert.equal(calls,1)
})
test('device refresh checks the returned ticket, pauses for verification, never sends a second refresh',async()=>{
  const token='c'.repeat(64), key='d'.repeat(64)
  let posts=0, step=0
  const s={school:true,account:{schoolLogin:true,deviceKey:key},api:async (path,method,body)=>{
    posts++
    assert.deepEqual([path,method,JSON.parse(body)],['school/gpa/refresh','POST',{deviceKey:key}])
    return JSON.stringify({token})
  }}
  const states=[{state:'queued',position:1},{state:'choose'},{state:'ready',section:'gpa'}]
  const calls=[]
  const model=mock(async (path,method,body,t)=>{
    assert.equal(t,token)
    if(method==='GET')return JSON.stringify(states[step++])
    calls.push([path,body])
  })
  const result=await model.syncSection(s,'gpa',()=>true,()=>{},async()=> '{"action":"sms"}',async()=>{})
  assert.equal(posts,1)
  assert.equal(step,3)
  assert.match(result,/完成/)
  assert.deepEqual(calls,[['school/login/verify','{"action":"sms"}']])
})
test('cancellation during verification closes only the short-lived flow and blocks later submit',async()=>{
  const s={school:true,account:{schoolLogin:true,deviceKey:'a'.repeat(64)},api:async()=>JSON.stringify({token:'b'.repeat(64)})}
  const paths=[]
  const model=mock(async path=>{paths.push(path);return '{"state":"code"}'})
  await assert.rejects(model.syncSection(s,'profile',()=>true,()=>{},async()=>{s.account=undefined;return '{"action":"send"}'},async()=>{}))
  assert.deepEqual(paths,['school/login','auth/logout'])
})

function academicReader(session, section, needsSync) {
  const file = read('Academic')
  const method = file.slice(file.indexOf('  private async readData('),file.indexOf('  @Builder', file.indexOf('  private async readData(')))
  const Controller=Function('schoolError','roomSnapshotNeedsSync',stripTypeScriptTypes('class Reader {\n'+method+'\n}')+'\nreturn Reader')(schoolError,needsSync)
  return Object.assign(new Controller(),{s:session,section,requestId:0,username:'reader',revision:1,
    raw:'old',caption:'old',empty:'old',weeks:[1],fields:[1],jobs:[1],gpaRaw:'old'})
}
test('a failed reread after revocation cannot redisplay the old school records',async()=>{
  const session={account:{username:'reader'},signedIn:true,schoolRevision:2,schoolCopy:()=>'',api:async()=>{throw Error('Network unavailable')}}
  const page=academicReader(session,'profile')
  await page.readData(true)
  assert.equal(page.revision,2)
  assert.deepEqual([page.raw,page.caption,page.empty],['','',''])
  assert.equal(page.gpaRaw,'')
  for (const prop of ['weeks','fields','jobs']) assert.deepEqual(page[prop],[])
  assert.doesNotMatch(page.error,/显示已保存/)
})
test('returning to sync management refreshes the job list even with a same-day copy',async()=>{
  const calls=[]
  const session={account:{username:'reader'},signedIn:true,schoolRevision:1,schoolCopy:()=>'[]',cache:{currentDay:()=>true},
    api:async path=>{calls.push(path);return '[]'}}
  const page=academicReader(session,'jobs')
  page.display=()=>{}
  await page.readData()
  assert.deepEqual(calls,['school/jobs'])
})

test('only an explicit direct-school refresh requests rooms, cached or filtered views never do', async () => {
  for (const [manual, direct, needsSync, expected] of [
    [false,true,true,0], [true,false,true,0], [true,true,false,0], [true,true,true,1]
  ]) {
    const calls = []
    const session = { account:{ username:'reader', schoolLogin:direct }, school:true, signedIn:true, schoolRevision:1,
      schoolCopy:()=>'', cache:{currentDay:()=>false},
      api:async path=>{calls.push(path); return needsSync?'null':'fresh'} }
    const page = academicReader(session,'rooms',raw=>raw==='null')
    page.display = (_,raw)=>{page.raw = raw}
    page.sync = async section=>{assert.equal(page.busy,false); calls.push('sync:'+section)}
    await page.readData(manual, manual)
    assert.equal(calls[0],'school/rooms')
    assert.equal(calls.filter(p=>p==='sync:rooms').length,expected)
    if (needsSync) assert.equal(page.raw,'old')
    else assert.equal(page.raw,'fresh')
  }
})

test('a revoked session, switching identity or a failed rooms read never initiates collection', async () => {
  for (const event of ['switch','revoked','offline']) {
    const s = { account:{username:'reader', schoolLogin:true}, school:true, signedIn:true, schoolRevision:1,
      schoolCopy:()=>'', api:async()=>{
        if (event==='switch') s.account = {username:'someone else'}
        if (event==='revoked') s.schoolRevision++
        if (event==='offline') throw Error('Network unavailable')
        return 'null'
      }}
    const page = academicReader(s,'rooms',()=>true)
    let requests = 0
    page.sync = async ()=>{ requests++ }
    await page.readData(true,true)
    assert.equal(requests,0)
  }
})

test('direct room refresh passes just the device key and reports classroom, JWTS and identity failures',async()=>{
  const key = 'd'.repeat(64)
  for (const [reason,label] of [['rooms_busy',/正在更新/], ['rooms_unavailable',/暂时无法获取/],
    ['outside_term',/教学期/], ['jwts_connection_closed',/关闭/], ['jwts_browser_error',/浏览器/],
    ['jwts_unavailable',/新教务/], ['identity_inactive',/停用/], ['school_tls_error',/证书/]]) {
    const calls = []
    const s = { school:true, account:{schoolLogin:true,deviceKey:key}, api:async (path,method,body)=>{
      calls.push([path,method,JSON.parse(body)])
      return JSON.stringify({token:'a'.repeat(64)})
    }}
    const model = mock(async () => JSON.stringify({state:'failed',reason}))
    await assert.rejects(model.syncSection(s,'rooms',()=>true,()=>{},async()=>'',async()=>{}),
      err => label.test(model.schoolError(err.message)))
    assert.deepEqual(calls,[['school/rooms/refresh','POST',{deviceKey:key}]])
  }
})
