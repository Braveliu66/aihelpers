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
