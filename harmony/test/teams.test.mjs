import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const code = ['TaskData','TeamData'].map(name =>
  readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8').replace(/^import .*$/gm, '')).join('\n')
const { TeamData, TeamFilter, teamDraft, teamProblem, teamSubmit, teamTime, teamMessage, teamStatus, mergePosts } =
  await import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(code)).toString('base64'))
const now = 1800000000
const id = '00000000-0000-4000-8000-000000000001'
const org = id.slice(0,-1) + '2'
const setup = { organizations: { [org]: '组织' }, colleges: ['甲','乙'], templates: {
  比赛: [['建模'],['论文'],['不限经验'],['冲击奖项']],
  课设: [['电路'],['硬件'],['线上'],['不限专业']],
  运动: [['跑步'],['操场'],['水平不限'],['休闲'],['自带装备']],
  拼车: [['学校'],['威海站','学校'],['轻装'],['准时出发']] } }
const row = { ...teamDraft(setup,'比赛',now), id, title:'建模', joined:true, leader:true,
  count:2, finish:now+200000000, colleges:['甲'], byline:{ orgId:org } }
function mock() {
  const calls = []
  const data = { team:row, posts:[{ seq:3, body:'私密' }], pin:{ seq:1, body:'集合' } }
  const s = { active:true, taskDocs:[], taskEpoch:3,
    async api(path,method,body) {
      calls.push([path,method,body ? JSON.parse(body) : null])
      if (s.stop) s.active = false
      return JSON.stringify(method === 'POST' ? {id} : data)
    },
    saveTasks(docs) { s.taskDocs.push(...docs); return true } }
  return { calls,s,data,repo:new TeamData(s,() => s.active) }
}

test('hall encodes filters and uses combined setup only on the first page', () => {
  const f = new TeamFilter()
  f.query=' a&b '
  f.hours=24
  assert.equal(f.path(0,now),'teams?kind=&q=a%26b&sort=&college=&until=1800086400&full=false&offset=0&view=home')
  assert.match(f.path(20,now),/offset=20$/)
})

test('all four templates default to valid fields and Beijing time with locked enrollment limits', () => {
  for (const kind of Object.keys(setup.templates)) {
    const draft = teamDraft(setup,kind,now)
    assert.equal(draft.capacity,kind==='比赛'?3:4)
    assert.equal(teamProblem(draft,now), '')
    assert.ok(draft.deadline<=draft.start && draft.end>draft.start)
    draft.capacity=51
    assert.ok(teamProblem(draft,now))
  }
  const ride = teamDraft(setup,'拼车',now)
  ride.fields[1]=ride.fields[0]
  assert.ok(teamProblem(ride,now))
  assert.equal(teamTime(1704038400),'2024-01-01 00:00')
  assert.equal(teamStatus(row,row.finish),'已结束')
  assert.equal(teamStatus(row,row.deadline),'招募已结束')
  assert.equal(teamStatus({...row,count:3},now),'已满员')
})

test('editing retains original identity and scope, never reposts private detail', () => {
  const info=teamDraft(setup,'比赛',now,row)
  const cmd=teamSubmit(info,['乙'],'',row)
  assert.deepEqual(cmd,{op:'edit',id,info,colleges:['甲']})
  assert.equal(info.byline,undefined)
  assert.deepEqual(teamSubmit(info,['甲'],org),{op:'create',info,colleges:['甲'],orgId:org})
  assert.ok(teamProblem(info,now,{...row,count:4}))
})

test('detail discards old private sections after removal or transfer and checks room id', async() => {
  const {repo,data} = mock()
  data.team={...row,joined:false,leader:false,requests:[{id}],members:[{id}]}
  let r=await repo.detail(id,'chat')
  assert.doesNotMatch(JSON.stringify(r),/私密|集合|"members":\[\{|"requests":\[\{/)
  data.team={...row,leader:false,requests:[{id}]}
  r=await repo.detail(id,'requests')
  assert.equal(r.team.requests?.length || 0,0)
  data.team={...row,id:org}
  await assert.rejects(repo.detail(id,'board'))
})

test('a late response, missing consent or an inactive owner never creates an application', async () => {
  const {repo,s,calls}=mock()
  await assert.rejects(repo.send({op:'apply',id,consent:false}))
  assert.equal(calls.length,0)
  s.stop=true
  await assert.rejects(repo.detail(id,'board'))
  await assert.rejects(repo.send({op:'apply',id,consent:true}))
  assert.equal(calls.length,1)
})

test('chat retries reuse nonce, quotes are scoped and pages merge in sequence order', async () => {
  const {repo,calls}=mock()
  const cmd=teamMessage(id,'chat',' 今晚 ',org,35)
  await repo.send(cmd)
  await repo.send(cmd)
  assert.deepEqual(calls[0],['teams','POST',{op:'chat',id,nonce:org,body:'今晚',reply:35}])
  assert.deepEqual(calls[1],calls[0])
  assert.equal(teamMessage(id,'pin','公告',org,35).reply,undefined)
  assert.deepEqual(mergePosts([{seq:4},{seq:5}],[{seq:3},{seq:4}]).map(p=>p.seq),[3,4,5])
})

test('import rechecks team membership, start and task snapshot and deduplicates by team',async () => {
  const {repo,data,s}=mock()
  await assert.rejects(repo.addTask(row,2,org,now))
  for (const change of [{joined:false},{start:row.start+60},{finish:now}]) {
    data.team={...row,...change}
    await assert.rejects(repo.addTask(row,3,org,now))
  }
  data.team=row
  assert.equal(await repo.addTask(row,3,org,now),true)
  assert.equal(await repo.addTask(row,3,org,now),false)
  assert.equal(s.taskDocs.length,1)
  assert.equal(s.taskDocs[0].origin,'team:'+id)
  assert.equal(s.taskDocs[0].date,teamTime(row.start).slice(0,10))
})

const view = name => readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
function component(name) {
  const ui=view(name)
  return ui.slice(ui.indexOf('export struct '+name),ui.indexOf('  @Styles'))
    .replace('export struct','class').replace(/@ObjectLink |@State |@StorageProp\('[^']+'\) @Watch\('[^']+'\) /g,'')+'\n}'
}
const widgets = stripTypeScriptTypes((code+'\n'+view('Teams').slice(view('Teams').indexOf('const views:'),view('Teams').indexOf('@Extend'))+'\n'+
  component('Teams')+'\n'+component('TeamForm')).replaceAll('export ',''))
const {Teams,TeamForm}=Function('Scroller','forgetTeamAlerts','util','appLive',widgets+'\nreturn {Teams,TeamForm}')(
  class {},()=>{},{generateRandomUUID:()=>org},{dirty:false})
function liveRoom() {
  const {s,data,calls}=mock()
  s.account={expiresAt:Math.floor(Date.now()/1000)+3600}
  s.signedIn=true
  const ui=Object.assign(new Teams(),{s,live:{dirty:false},present:true,owner:s.account,teamId:id,page:'队伍详情',tab:1,
    detail:data,text:'待发送',body:JSON.stringify(['chat','待发送','0']),nonce:org})
  return {s,data,calls,ui}
}
test('live team hints catch up chat once across all pages without posting or losing older messages',async()=>{
  const {ui,s,data}=liveRoom()
  const calls=[]
  s.api=async(path,method)=>{
    calls.push([path,method])
    return JSON.stringify({...data,team:{...row,unread:2},posts:[{seq:calls.length+2},{seq:calls.length+3}],more:calls.length===1})
  }
  ui.stamp=now
  ui.live.dirty=true
  ui.tick(now+1)
  ui.tick(now+2)
  await new Promise(resolve=>setImmediate(resolve))
  assert.deepEqual(calls,[['teams?id='+id+'&view=chat&after=2','GET'],['teams?id='+id+'&view=chat&after=3','GET']])
  assert.deepEqual(ui.detail.posts.map(p=>p.seq),[3,4,5])
  assert.equal(ui.text,'待发送')
  assert.equal(ui.nonce,org)
  assert.equal(ui.live.dirty,false)
})
test('a changed chat boundary drops prior membership history and quotes even if still joined',async()=>{
  const {ui,s,data}=liveRoom()
  ui.quote=data.posts[0]
  s.api=async()=>JSON.stringify({...data,posts:[{seq:8}]})
  await ui.load(false,true)
  assert.deepEqual(ui.detail.posts,[{seq:8}])
  assert.equal(ui.quote,undefined)
  assert.equal(ui.nonce,'')
})
test('background cancels pagination and resume reads the current membership before showing chat',async()=>{
  const {ui,s,data}=liveRoom()
  const calls=[]
  s.api=async(path)=>{
    calls.push(path)
    return JSON.stringify({...data,posts:calls.length===1?[{seq:3},{seq:4}]:[{seq:8}],more:calls.length===1})
  }
  const request=ui.load(false,true)
  ui.foreground=false
  ui.visibilityChanged()
  await request
  assert.equal(calls.length,1)
  assert.equal(ui.detail,undefined)
  assert.equal(ui.text,'')
  ui.foreground=true
  ui.visibilityChanged()
  await new Promise(resolve=>setImmediate(resolve))
  assert.equal(calls[1],'teams?id='+id+'&view=chat')
  assert.deepEqual(ui.detail.posts,[{seq:8}])
})
test('hall signal updates counters without resetting the current pagination',async()=>{
  const {ui,s}=liveRoom()
  ui.page='大厅'
  ui.pageSize=40
  ui.list={items:Array.from({length:40},(_,i)=>({id:String(i)})),more:true}
  s.api=async()=>JSON.stringify({items:ui.list.items.slice(0,20),mine:{waiting:5},more:true})
  await ui.load(false,true)
  assert.equal(ui.pageSize,40)
  assert.equal(ui.list.items.length,40)
  assert.equal(ui.list.mine.waiting,5)
})
test('signals wait for ongoing work, skip edits and stop on background, identity changes or denials',async()=>{
  for(const mode of ['edit','background','denied','account','sending','busy']){
    const {ui,calls}=liveRoom()
    ui.live.dirty=true
    ui.stamp=now
    if (mode==='edit') ui.page='修改招募'
    if (mode==='background') {ui.foreground=false;ui.visibilityChanged()}
    if (mode==='denied') ui.failed('HTTP 403')
    if (mode==='account') ui.s.account=undefined
    if (mode==='sending'||mode==='busy') ui[mode]=true
    ui.tick(now+30)
    assert.equal(calls.length,0)
    if (mode==='sending'||mode==='busy') {
      ui[mode]=false
      ui.tick(now+1)
      assert.equal(calls.length,1)
    }
  }
})
test('transient room errors hide sensitive details and throttle read-only retries without losing draft or nonce',async()=>{
  for(const reason of ['Network unavailable','HTTP 503']) {
    const {ui,data,calls}=liveRoom()
    data.team={...row,unread:1}
    ui.failed(reason)
    assert.equal(ui.detail,undefined)
    assert.equal(ui.text,'待发送')
    assert.equal(ui.nonce,org)
    ui.tick(ui.stamp+14)
    assert.equal(calls.length,0)
    ui.tick(ui.stamp+15)
    await new Promise(resolve=>setImmediate(resolve))
    assert.ok(ui.detail?.team.joined)
    assert.equal(ui.nonce,org)
    assert.equal(ui.text,'待发送')
    assert.deepEqual(calls,[['teams?id='+id+'&view=chat','GET',null]])
  }
})
test('denial erases drafts and stops polling, and loss of membership after reconnection drops private data',async()=>{
  for (const reason of ['HTTP 403','HTTP 404']) {
    const {ui,calls}=liveRoom()
    ui.failed(reason)
    ui.tick(ui.stamp+60)
    assert.equal(ui.detail,undefined)
    assert.equal(ui.text,'')
    assert.equal(ui.nonce,'')
    assert.deepEqual(calls,[])
  }
  const {ui,data}=liveRoom()
  ui.failed('HTTP 503')
  data.team={...row,joined:false,leader:false}
  ui.tick(ui.stamp+15)
  await new Promise(resolve=>setImmediate(resolve))
  assert.equal(ui.text,'')
  assert.equal(ui.nonce,'')
  assert.deepEqual(ui.detail.posts,[])
})
test('revoked organizational signatures keep attribution but no longer permit editing',()=>{
  const {ui}=liveRoom()
  const inactive={...row,byline:{orgId:org,nickname:'组织',orgVerified:false}}
  assert.equal(ui.canEdit(inactive),false)
  assert.equal(ui.bylineText(inactive.byline),'组织 · 发布时已认证')
  assert.equal(ui.canEdit({...row,byline:{...inactive.byline,orgVerified:true}}),true)
  assert.equal(ui.canEdit({...row,byline:{nickname:'同学'}}),true)
  const form=Object.assign(new TeamForm(),{setup,row:inactive})
  form.aboutToAppear()
  assert.match(form.problem(),/组织/)
})
test('recruitment confirmation distinguishes public signature and arrangements from team-only information',()=>{
  let message=''
  const form=Object.assign(new TeamForm(),{setup,getUIContext:()=>({showAlertDialog:r=>{message=r.message}})})
  form.aboutToAppear()
  form.preview()
  assert.match(message,/署名.*招募安排.*补充说明.*公开/)
  assert.match(message,/精确集合点.*联系方式/)
  assert.match(message,/其他成员.*公告.*留言.*仅队内可见/)
})
