import test from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'

const code = readFileSync(new URL('../entry/src/main/ets/SchoolCompletion.ets',import.meta.url),'utf8')
  .replace(/^import .*$/gm,'').replaceAll('export ','')
const factory = Function('request','setTimeout','Date',stripTypeScriptTypes(code)+'\nreturn trackSchoolCompletion')
const ticket = 'd'.repeat(64)
const portal = { state:'portal', identityVerified:true, collecting:'profile' }
const ready = { state:'ready', identityVerified:true, collecting:null }

function setup(states) {
  let now=1000000, calls=0
  const refresh=[], waits=[]
  const s={ account:{ schoolLogin:true, authenticated:true, expiresAt:2000 },
    school:true, signedIn:true, demo:false, schoolRevision:5, refreshSchedule:force=>refresh.push(force) }
  const track=factory(async (path,method,body,token)=>{
    assert.deepEqual([path,method,body],['school/login','GET',''])
    assert.equal(token===ticket,true)
    const value=states[Math.min(calls++,states.length-1)]
    if (value instanceof Error) throw value
    if (typeof value==='function') return value(s)
    return JSON.stringify(value)
  },(done,ms)=>{ waits.push(ms); now+=ms; done() },{now:()=>now})
  return { s, run:(id=ticket)=>track(s,id), waits, refresh, count:()=>calls }
}

test('after exchange poll only the existing ticket, then force exactly one platform refresh at terminal state',async()=>{
  for (const terminal of [ready, { ...ready, collecting:undefined, warning:'term_not_open' },
    { state:'schedule_failed', identityVerified:true, reason:'no_schedule' },
    { state:'schedule_failed', identityVerified:true, reason:'profile_unavailable' }]) {
    const t=setup([portal,{state:'working'},{...portal,collecting:'exams',reason:'no_schedule'},
      {...ready,collecting:'rooms'},terminal])
    await t.run()
    assert.equal(t.count(),5)
    assert.deepEqual(t.refresh,[true])
  }
})

test('demo, expired, normal, unverified and malformed ticket inputs do not make a request',async()=>{
  for (const patch of [s=>s.demo=true,s=>s.signedIn=false,s=>s.school=false,s=>s.account=undefined,
    s=>s.account.schoolLogin=false,s=>s.account.authenticated=false,s=>s.account.expiresAt=10]) {
    const t=setup([ready])
    patch(t.s)
    await t.run()
    assert.equal(t.count(),0)
    assert.deepEqual(t.refresh,[])
  }
  const t=setup([ready])
  await t.run('invalid')
  assert.equal(t.count(),0)
})

test('logout, switch, loss of school permission or deletion during an in-flight poll cannot refresh or poll again',async()=>{
  for (const change of [s=>s.account=undefined,s=>s.account={...s.account},s=>s.schoolRevision++,
    s=>s.account.authenticated=false,s=>s.school=false,s=>s.signedIn=false]) {
    const t=setup([s=>{change(s);return JSON.stringify(ready)}])
    await t.run()
    assert.equal(t.count(),1)
    assert.deepEqual(t.refresh,[])
  }
  const t=setup([portal,ready])
  const operation=t.run()
  t.s.schoolRevision++
  await operation
  assert.equal(t.count(),0)
  assert.deepEqual(t.refresh,[])
})

test('denials, unknown flows and unverified completion never refresh the current account',async()=>{
  for (const state of [new Error('HTTP 401'),new Error('HTTP 403'),new Error('HTTP 429'),
    {state:'failed'}, {state:'password'}, {state:'code'}, {state:'ready'}, { ...ready, section:'rooms' },
    { ...ready, identityVerified:false },{ ...ready, reason:'identity_mismatch' },
    { ...ready, reason:'identity_inactive' },{ ...portal, identityVerified:false },()=>'{']) {
    const t=setup([state,ready])
    await t.run()
    assert.deepEqual(t.refresh,[])
    assert.equal(t.count(),1)
  }
})

test('brief network loss retries, sustained loss stops, and five minutes of ongoing collection gets one final check',async()=>{
  const network=new Error('Network unavailable')
  const t=setup([network,ready])
  await t.run()
  assert.equal(t.count(),2)
  assert.deepEqual(t.refresh,[true])
  const offline=setup([network])
  await offline.run()
  assert.ok(offline.count()<=3)
  assert.deepEqual(offline.refresh,[])
  const slow=setup([portal])
  await slow.run()
  assert.ok(slow.count()>1 && slow.count()<=75)
  assert.equal(slow.waits.reduce((a,b)=>a+b,0),300000)
  assert.deepEqual(slow.refresh,[true])
})
