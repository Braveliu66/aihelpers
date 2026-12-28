import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const code = ['InboxModel','InboxRules','InboxService'].map(name =>
  readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
    .replace(/^import .*$/gm,'').replaceAll('export ','')).join('\n')
const create = Function('notificationManager','messageKey',stripTypeScriptTypes(code)+
  '\nreturn {refreshInbox,checkLocal,inboxRows,changes,attachInbox,tapNotice}')
function setup() {
  const db = new Map(), posts = [], pages = []
  const api = create({isNotificationEnabled:async()=>false,cancel:async()=>{}},k=>k)
  const s = {
    account:{expiresAt:Date.now()/1000+864000},signedIn:true,school:false,demo:false,
    taskDocs:[],inboxEpoch:0,inboxUnread:0,schoolRevision:0,
    open:(...args)=>pages.push(args),
    saveLocal:(key,value)=>{db.set(key,value);return true},
    readLocal:key=>db.get(key)??'',
    api:async(path,method,body)=>{
      if(method==='POST') { posts.push([path,JSON.parse(body)]);return '{}' }
      if(path==='notices') return JSON.stringify({targeting:true,activities:[],items:[
        {id:'test',title:'test',body:'',created:Date.now(),read:false,delivered:false}
      ]})
      if(path==='message-states') return '{"items":[]}'
      if(path==='ai-daily/subscription') return '{"subscribed":false}'
      throw Error(path)
    }
  }
  return {s,db,posts,pages,...api}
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
