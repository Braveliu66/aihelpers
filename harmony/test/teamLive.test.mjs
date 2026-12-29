import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

function fixture() {
  const clients=[]
  const http={RequestMethod:{GET:'GET'},createHttp(){
    const c={on(name,fn){this[name]=fn},destroy(){this.stopped=true},
      requestInStream(url,options){this.url=url;this.options=options;return new Promise(resolve=>this.done=resolve)},
      send(str){this.dataReceive(new TextEncoder().encode(str).buffer)}}
    clients.push(c)
    return c
  }}
  const src=readFileSync(new URL('../entry/src/main/ets/TeamLive.ets',import.meta.url),'utf8')
  const TeamLive=Function('http','endpoint',stripTypeScriptTypes(src.replace(/^import .*$/gm,'').replaceAll('export ',''))+'\nreturn TeamLive')(http,'https://local.invalid')
  const live=new TeamLive()
  live.tick('first',100)
  return {live,clients,c:clients[0]}
}
test('only successful live topics can wake a room, even when lines are split or combined',()=>{
  const {live,c,clients}=fixture()
  assert.equal(c.url,'https://local.invalid/api/v1/live')
  assert.equal(c.options.header.Authorization,'Bearer first')
  assert.equal(c.options.maxRedirects,0)
  assert.equal(c.options.usingCache,false)
  assert.ok(c.options.readTimeout>45000)
  c.send('data: teams\n\n')
  assert.equal(live.dirty,false)
  c.headersReceive({'content-type':'text/event-stream; charset=utf-8'})
  c.send(': ping\n\ndata: market\n\ndata: tea')
  assert.equal(live.dirty,false)
  c.send('ms\r\n\r\n')
  assert.equal(live.dirty,true)
  live.dirty=false
  c.send('data: teams-fake\n\n')
  assert.equal(live.dirty,false)
  c.send('data:ready\n\n')
  assert.equal(live.dirty,true)
  live.tick('first',101)
  assert.equal(clients.length,1)
  live.tick('second',102)
  assert.equal(c.stopped,true)
  c.send('data: teams\n\n')
  assert.equal(live.dirty,false)
  assert.equal(clients[1].options.header.Authorization,'Bearer second')
  live.stop()
  assert.equal(clients[1].stopped,true)
})
test('shared live connection coalesces only known topics and resets on identity change',()=>{
  const {live,c}=fixture()
  c.headersReceive({'content-type':'text/event-stream'})
  c.send('data: ready\n\n')
  assert.ok(live.connected && live.consume('tasks') && live.consume('inbox'))
  assert.equal(live.consume('inbox'),false)
  c.send('data: tasks\n\ndata: tasks\n\ndata: noti')
  assert.equal(live.consume('tasks'),true)
  assert.equal(live.consume('tasks'),false)
  assert.equal(live.consume('inbox'),false)
  c.send('ces\n\ndata: academic\n\n')
  assert.ok(live.consume('inbox') && live.consume('academic'))
  c.send('data: market_message\n\ndata: tasks\n\n')
  live.tick('next',102)
  assert.equal(live.connected,false)
  assert.equal(live.consume('tasks'),false)
  assert.equal(live.consume('inbox'),false)
})
test('friendship views refresh independently of inbox consumption and coalesce duplicate signals',()=>{
  const {live,c}=fixture()
  c.headersReceive({'content-type':'text/event-stream'})
  c.send('data: ready\n\n')
  assert.ok(live.consume('friendship'))
  c.send('data: friendship\n\ndata: friendship\n\n')
  assert.ok(live.consume('inbox'))
  assert.ok(live.consume('friendship'))
  assert.equal(live.consume('friendship'),false)
  c.send('data: notices\n\n')
  assert.equal(live.consume('friendship'),false)
})
test('denied or broken streams cannot spin or authorize a refresh after stop',async()=>{
  for (const code of [401,403,404,429,503]) {
    const {live,c,clients}=fixture()
    c.headersReceive({'Content-Type':'text/html'})
    c.send('data: teams\n\n')
    assert.equal(live.dirty,false)
    c.done(code)
    await new Promise(resolve=>setImmediate(resolve))
    assert.equal(c.stopped,true)
    live.tick('first',101)
    assert.equal(clients.length,1)
    live.tick('first',200)
    assert.equal(clients.length,code===429||code===503?2:1)
  }
})
