import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
const source=readFileSync(new URL('../entry/src/main/ets/ForegroundSync.ets',import.meta.url),'utf8')
const init=()=>{
  const calls=[]
  const topics=new Set()
  const live={connected:false,consume:topic=>topics.delete(topic),stop(){topics.clear();calls.push('stop')},tick(){}}
  const Sync=Function('appLive','syncTasks','refreshInbox','checkLocal',stripTypeScriptTypes(source.replace(/^import .*$/gm,'').replaceAll('export ',''))+
    '\nreturn ForegroundSync')(live,async()=>calls.push('task'),async()=>calls.push('inbox'),async()=>calls.push('local'))
  const s={account:{token:'x',expiresAt:9999},signedIn:true,school:true,refreshSchedule:()=>calls.push('school')}
  return {s,live,calls,topics,sync:new Sync(s)}
}
test('one foreground timer coalesces hints and checks tasks every 7s offline or 60s when connected',()=>{
  const {sync,live,calls,topics}=init()
  sync.tick(100)
  sync.tick(106)
  assert.equal(calls.filter(c=>c==='task').length,1)
  sync.tick(107)
  live.connected=true
  sync.tick(114)
  assert.equal(calls.filter(c=>c==='task').length,2)
  topics.add('tasks');topics.add('tasks');topics.add('academic')
  sync.tick(115)
  sync.tick(174)
  assert.equal(calls.filter(c=>c==='task').length,3)
  sync.tick(175)
  assert.equal(calls.filter(c=>c==='task').length,4)
  assert.equal(calls.filter(c=>c==='school').length,1)
})
test('guest, demo and expired sessions do not perform remote refresh',()=>{
  for(const state of [{demo:true},{account:undefined},{signedIn:false},{account:{expiresAt:20}}]){
    const {s,sync,calls}=init()
    Object.assign(s,state)
    sync.tick(300)
    assert.ok(calls.every(v=>v==='stop'))
  }
})
test('wait up to three seconds for the first handshake then reconcile even when offline',async()=>{
  const {sync,topics,calls}=init()
  sync.tick(100)
  assert.equal(calls.filter(v=>v==='inbox').length,0)
  topics.add('inbox')
  sync.tick(101)
  await new Promise(resolve=>setImmediate(resolve))
  sync.tick(103)
  assert.equal(calls.filter(v=>v==='inbox').length,1)
  sync.reset()
  sync.tick(201)
  sync.tick(203)
  assert.equal(calls.filter(v=>v==='inbox').length,1)
  sync.tick(204)
  assert.equal(calls.filter(v=>v==='inbox').length,2)
})
