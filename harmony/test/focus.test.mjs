import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
const code = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/FocusLogic.ets',import.meta.url),'utf8'))
const { Clock, run, remaining, syncClock } = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))
const min=60000
const initial=new Date(2026,11,28,8).getTime()
const newClock = (mode=0) => {
  const c=new Clock()
  c.mode=mode
  c.minutes=[1,1,2]
  c.every=2
  run(c,'primary',initial)
  return c
}
test('pause and restore exclude gaps, overdue pause cannot affect automatic break',()=>{
  let c=newClock()
  run(c,'primary',initial+12000)
  c=JSON.parse(JSON.stringify(c))
  assert.equal(remaining(c,initial+50000),48000)
  run(c,'primary',initial+min)
  const entries=run(c,'primary',initial+min+50000)
  assert.equal(entries.length,1)
  assert.equal(entries[0].seconds,60)
  assert.ok(entries[0].complete)
  assert.equal(c.phase,1)
  assert.equal(c.status,'run')
  assert.equal(remaining(c,initial+min+50000),58000)
  assert.deepEqual(run(c,'check',initial+4*min),[])
  assert.equal(c.status,'idle')
})
test('group completes up to long break, delayed checks never restart it',()=>{
  const c=newClock(2)
  const entries=run(c,'check',initial+86400000)
  assert.deepEqual(entries.map(e=>e.end),[initial+min,initial+3*min])
  assert.equal(c.status,'idle')
  assert.equal(c.rounds,0)
  assert.deepEqual(run(c,'check',initial+86400001),[])
})
test('manual mode waits for explicit start, stopping a focus counts duration only',()=>{
  const c=newClock(1)
  run(c,'check',initial+2*min)
  assert.equal(c.status,'wait')
  run(c,'skip',initial+2*min)
  assert.equal(c.status,'wait')
  run(c,'primary',initial+3*min)
  const entries=run(c,'stop',initial+3*min+45000)
  assert.equal(entries[0].seconds,45)
  assert.equal(entries[0].complete,false)
})
test('midnight splits time but counts completion once',()=>{
  const start=new Date(2026,11,31,23,59,45).getTime()
  const c=new Clock()
  c.minutes=[1,2,3]
  run(c,'primary',start)
  const entries=run(c,'check',start+min)
  assert.deepEqual(entries.map(e=>e.seconds),[15,45])
  assert.deepEqual(entries.map(e=>e.complete),[false,true])
  assert.equal(new Date(entries[0].end).getDate(),31)
})
test('restoring for statistics commits state and history together exactly once',()=>{
  const saved={focusTimer:JSON.stringify(newClock(2))}
  let writes=0
  const s={readLocal:k=>saved[k]??'', saveLocal:(k,v,other,data)=>{writes++;saved[k]=v;saved[other]=data;return true}}
  syncClock(s,initial+6*min)
  syncClock(s,initial+7*min)
  assert.equal(writes,1)
  assert.equal(JSON.parse(saved.focusHistory).length,2)
})
const { clockText, focusRounds, withoutRound, applySettings, unassigned, validProgress } =
  await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))

test('Android displays hours, rounds up seconds and applies changed durations on next stage',()=>{
  assert.deepEqual([1,59999,3599001,10800000].map(clockText),['00:01','01:00','1:00:00','3:00:00'])
  const c=newClock()
  c.rounds=1
  const draft=new Clock()
  draft.every=1
  draft.minutes=[90,5,10]
  applySettings(c,draft)
  assert.equal(c.rounds,0)
  assert.equal(remaining(c,initial+20000),40000)
  run(c,'check',initial+min)
  assert.equal(c.phase,2)
  assert.equal(remaining(c,initial+min),10*min)
  run(c,'skip',initial+min)
  assert.equal(c.status,'idle')
})

test('paused midnight is one removable round with exact start, while old history stays readable',()=>{
  const start=new Date(2026,11,31,23,59,30).getTime()
  const c=new Clock()
  for(const delta of [0,20000,50000])run(c,'primary',start+delta)
  const rows=run(c,'stop',start+65000)
  assert.deepEqual(rows.map(e=>e.seconds),[20,15])
  const old={end:initial,seconds:10,complete:false}
  const all=[old,...rows]
  const rounds=focusRounds(all)
  assert.equal(rounds.length,2)
  const r=rounds[1]
  assert.deepEqual([r.start,r.end,r.seconds,r.complete],[start,start+65000,35,false])
  assert.deepEqual(withoutRound(all,r),[old])
  assert.deepEqual(withoutRound(all,rounds[0]),rows)
})

test('Android study allocation retains leftover seconds and validates paired counts',()=>{
  assert.equal(unassigned(125,[1,1]),5)
  for(const minutes of [[0],[-1],[0.5],[1,2]])assert.equal(unassigned(125,minutes),-1)
  assert.ok(validProgress('',''))
  assert.ok(validProgress('0','10'))
  for(const pair of [['5',''],['2','1'],['0','0'],['.5','2']])assert.equal(validProgress(...pair),false)
})
test('invalid clock fields cannot start the timer or replace saved history',()=>{
 for(const clock of [{...new Clock(),minutes:[0,5,10]},{...new Clock(),phase:-1},{...new Clock(),portions:null}]){
   let writes=0
   const store={readLocal:k=>k==='focusTimer'?JSON.stringify(clock):'[]',saveLocal:()=>{writes++;return true}}
   assert.throws(()=>syncClock(store,initial,'primary'))
   assert.equal(writes,0)
 }
})
test('a wall clock jump during an active run never creates free focus time or loses elapsed time',()=>{
  for(const offset of [3600000,-3600000]){
    const saved={focusTimer:JSON.stringify(Object.assign(new Clock(),{minutes:[1,2,3]}))}
    let elapsed=1000
    const store={focusSession:'one',uptime:()=>elapsed,readLocal:k=>saved[k]??'',saveLocal:(k,v,k2,v2)=>{
      saved[k]=v;if(k2)saved[k2]=v2;return true}}
    syncClock(store,initial,'primary')
    elapsed+=15000
    const jump=initial+15000+offset
    assert.equal(remaining(syncClock(store,jump),jump),45000)
    elapsed+=45000
    assert.equal(syncClock(store,jump+45000).phase,1)
    assert.equal(JSON.parse(saved.focusHistory).reduce((n,e)=>n+e.seconds,0),60)
  }
})
