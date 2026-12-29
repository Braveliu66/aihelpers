import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
import { DatabaseSync } from 'node:sqlite'

function fixture(){
  const db=new DatabaseSync(':memory:')
  db.exec('create table local_data(owner text,name text,body text,primary key(owner,name))')
  const store={
    executeSync(sql,params){db.prepare(sql).run(...params)},
    querySqlSync(sql,params){const row=db.prepare(sql).get(...params);return {goToNextRow:()=>!!row,getString:()=>row.body,close(){}}}
  }
  const work=[]
  const scheduler={ NetworkType:{NETWORK_TYPE_ANY:0},obtainAllWorks:async()=>work.slice(),
    startWork:w=>work.push(w),stopWork:w=>work.splice(work.indexOf(w),1) }
  const source=readFileSync(new URL('../entry/src/main/ets/BackgroundInbox.ets',import.meta.url),'utf8')
  const mod=Function('util','workScheduler',stripTypeScriptTypes(source.replace(/^import .*$/gm,'').replaceAll('export ',''))+
    '\nreturn {watchInbox,appVisible,workerAccess} ')({generateRandomUUID:()=>crypto.randomUUID()},scheduler)
  return {...mod,work,store,owner:{username:'a',expiresAt:Math.floor(Date.now()/1000)+90}}
}
test('one network job for the signed-in device, with no username or credential in scheduler parameters',async()=>{
  const {work,store,watchInbox,owner}=fixture()
  await watchInbox(store,owner)
  await watchInbox(store,owner)
  assert.equal(work.length,1)
  assert.equal(work[0].isRepeat,true)
  assert.ok(work[0].repeatCycleTime>=1200000)
  assert.equal(work[0].parameters,undefined)
  assert.equal(work[0].networkType,0)
  await watchInbox(store,undefined)
  assert.equal(work.length,0)
})
test('foreground, stop and session replacement invalidate older workers before a write',async()=>{
  const {work,store,watchInbox,owner,appVisible,workerAccess}=fixture()
  await watchInbox(store,owner)
  assert.equal(workerAccess(store,owner)(),false)
  appVisible(false)
  const current=workerAccess(store,owner)
  assert.equal(current(),true)
  assert.equal(workerAccess(store,{...owner,username:'b'})(),false)
  appVisible(true)
  assert.equal(current(),false)
  appVisible(false)
  assert.equal(current(),false)
  const next=workerAccess(store,owner)
  await watchInbox(store,undefined)
  assert.equal(next(),false)
  assert.equal(work.length,0)
})

test('worker records only successful checks, closes its own database and leaves the next run registered',async()=>{
  const src=readFileSync(new URL('../entry/src/main/ets/MessageWorker.ets',import.meta.url),'utf8')
  const code=stripTypeScriptTypes(src.replace(/^import .*$/gm,'').replace('export default class','class'))
  let done,stop,permit=true
  const work={workId:706}
  const calls=[]
  class Session {
    attachStore() {}
    accept() {}
    tasksReady(){return true}
    saveLocal(key,value){calls.push([key,Number(value)])}
  }
  const db={getRdbStore:async()=>({close:async()=>calls.push('close')}),SecurityLevel:{S3:3}}
  const scheduler={stopWork(w,cancel){stop=cancel;done()}}
  const Worker=Function('WorkSchedulerExtensionAbility','workScheduler','inboxWork','restoreAccount','relationalStore',
    'workerAccess','Session','checkBackgroundInbox',code+'\nreturn MessageWorker')(class{},scheduler,work,
    async()=>({}),db,()=>()=>permit,Session,async()=>calls.push('received'))
  const worker=new Worker()
  await new Promise(resolve=>{done=resolve;worker.onWorkStart(work);setTimeout(resolve,80)})
  assert.equal(stop,false)
  assert.equal(calls[0],'received')
  assert.equal(calls[1][0],'messages.workerLast')
  assert.ok(calls[1][1]>0)
  assert.equal(calls[2],'close')
  permit=false
  await new Promise(resolve=>{done=resolve;worker.onWorkStart(work);setTimeout(resolve,80)})
  assert.deepEqual(calls.slice(3),['close'])
})
