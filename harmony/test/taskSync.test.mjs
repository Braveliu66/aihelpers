import {test} from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {stripTypeScriptTypes} from 'node:module'
import {randomUUID,createHash} from 'node:crypto'

const code=['TaskData','TaskMerge','TaskFiles','TaskSync'].map(name=>
  readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
    .replace(/^import .*$/gm,'').replaceAll('export ','')).join('\n')
const util={generateRandomUUID:randomUUID,Base64Helper:class {
  encodeToStringSync(value){return Buffer.from(value).toString('base64')}
  decodeSync(value){return Uint8Array.from(Buffer.from(value,'base64'))}
}}
const cryptoFramework={createMd(){const h=createHash('sha256');return {
  update:async ({data})=>h.update(data), digest:async()=>({data:h.digest()})
}}}
const {taskSync,syncTasks,quickTask,saveTaskFile,loadTaskFile}=Function('util','cryptoFramework','canIUse',
  stripTypeScriptTypes(code)+'\nreturn {taskSync,syncTasks,quickTask,saveTaskFile,loadTaskFile}')(util,cryptoFramework,()=>true)
const date='2026-12-28'
const wire=(id,props={})=>({id,title:id,date,done:false,...props})
const local=(id,props={})=>Object.assign(quickTask(id,id,[],'',date),props)
const page=(items=[],next=0,more=false,reset=false)=>({items,next,more,reset})
function session(docs=[]){
  const data=new Map()
  return {
    data,signedIn:true,demo:false,identityRevision:1,taskEpoch:5,taskDocs:docs,requests:[],
    tasksReady:()=>true,readLocal:key=>data.get(key)??'',
    readRequired(key){return this.readLocal(key)},
    saveLocal(key,value){data.set(key,value);return true},
    commitTaskSync(changes,remove,epoch,state){
      assert.equal(epoch,this.taskEpoch)
      const rows=new Map(this.taskDocs.map(d=>[d.id,d]))
      for(const id of remove) rows.delete(id)
      for(const d of changes) rows.set(d.id,d)
      this.taskDocs=[...rows.values()]
      this.taskEpoch++
      return this.saveLocal('task.sync',state)
    },
    async api(path,method,body,active){
      assert.equal(method,'POST')
      assert.equal(active(),true)
      const payload=JSON.parse(body)
      this.requests.push({path,...payload})
      const response=await this.reply(path,payload,active)
      return JSON.stringify(response)
    },
    rev:0,
    reply(path,payload){
      if(path==='tasks/sync/preview'||path==='tasks/sync/settings')return {
        tasks:2,attachments:1,used:24,limit:268435456,enabled:!!payload.enabled,files:!!payload.files}
      if(path==='tasks/changes')return page([],payload.after)
      if(path==='tasks/mutations')return {rev:++this.rev}
      throw Error(path)
    }
  }
}
async function enable(s,files=false){
  const sync=taskSync(s)
  await sync.showPreview(files)
  assert.ok(sync.preview)
  await sync.configure(true,files)
  return sync
}
const state=s=>JSON.parse(s.readLocal('task.sync'))
const pushes=s=>s.requests.filter(r=>r.path==='tasks/mutations')

test('default off, per-device preview before consent, local identity and private origin stay on device',async()=>{
  const s=session([local('a',{origin:'private',legacy:'sensitive',history:[{date,at:2,deadline:'',available:'',start:'',end:'',skip:false}]})])
  const c=taskSync(s)
  await syncTasks(s)
  await c.configure(true,false)
  assert.deepEqual(s.requests,[])
  await c.showPreview(false)
  assert.match(c.preview,/本机 1 项/)
  assert.match(c.preview,/云端 2 项/)
  assert.deepEqual(Object.keys(s.requests[0]).sort(),['device','path'])
  await c.configure(true,false)
  assert.deepEqual(s.requests.map(r=>r.path),['tasks/sync/preview','tasks/sync/settings','tasks/changes','tasks/mutations'])
  assert.equal(s.requests[1].files,false)
  for(const r of s.requests)assert.equal(r.device,s.requests[0].device)
  const d=pushes(s)[0].doc
  assert.equal(d.id,'a')
  for(const key of ['kind','origin','legacy','deadline','start','end','until'])assert.ok(!(key in d))
  assert.deepEqual(d.history,[{date,at:2,skip:false}])
  for(const flags of [{signedIn:false},{demo:true},{tasksReady:()=>false}]){
    const locked=Object.assign(session(),flags)
    await taskSync(locked).showPreview(false)
    await syncTasks(locked)
    assert.deepEqual(locked.requests,[])
  }
})

test('three-way merge across pages, duplicate names, conflict review and account-bound provenance',async()=>{
  const s=session([local('a',{legacy:'old',origin:'journal'}),local('b')])
  const c=await enable(s)
  s.taskDocs[0].notes='my edit'
  s.taskDocs[1].title='my title'
  s.requests=[]
  s.rev=5
  const send=s.reply.bind(s)
  s.reply=(path,body)=>{
    if(path!=='tasks/changes')return send(path,body)
    if(!body.after)return page([{rev:3,doc:wire('a',{star:true,goal:'web'})},{rev:4,doc:wire('b',{title:'cloud'})}],4,true)
    if(body.after===4)return page([{rev:5,doc:wire('other',{title:'a',deadline:date+'T13:11:12.007',origin:'injected'})}],5)
    return page([],body.after)
  }
  await c.sync()
  assert.equal(c.problem,'')
  assert.deepEqual(s.requests.map(r=>r.path),['tasks/changes','tasks/changes','tasks/mutations'])
  assert.deepEqual(s.taskDocs.map(d=>d.title),['a','my title','a'])
  assert.equal(s.taskDocs[0].origin,'journal')
  assert.equal(s.taskDocs[0].legacy,'old')
  assert.equal(s.taskDocs[2].origin,'')
  assert.equal(pushes(s)[0].doc.notes,'my edit')
  assert.equal(pushes(s)[0].doc.star,true)
  assert.equal(pushes(s)[0].doc.goal,'web')
  assert.equal(pushes(s)[0].base,3)
  const conflict=c.status().conflicts[0]
  assert.equal(conflict.remote.title,'cloud')
  s.taskDocs[1]={...s.taskDocs[1],title:'another edit'}
  await c.resolve(conflict,true)
  assert.equal(c.status().conflicts.length,1)
  await c.resolve(c.status().conflicts[0],true)
  assert.equal(c.status().conflicts.length,0)
  assert.equal(s.taskDocs[1].title,'cloud')
  assert.equal(pushes(s).length,1)
})

test('retry keeps the operation id through restart and edits during a pull survive',async()=>{
  const s=session([local('offline')])
  const send=s.reply.bind(s)
  s.reply=(path,body)=>{if(path==='tasks/mutations')throw Error('Network unavailable');return send(path,body)}
  const c=await enable(s)
  assert.match(c.problem,/本机修改已保留/)
  assert.equal(c.status().pending,1)
  const operation=pushes(s)[0].operation
  s.identityRevision++
  s.reply=send
  await syncTasks(s)
  assert.equal(pushes(s)[1].operation,operation)
  assert.equal(state(s).pending,undefined)
  s.reply=(path,body)=>{
    if(path==='tasks/changes'){
      s.taskDocs[0]={...s.taskDocs[0],notes:'changed in flight'}
      s.taskEpoch++
      return page([{rev:2,doc:wire('offline',{done:true})}],2)
    }
    return send(path,body)
  }
  s.rev=2
  await syncTasks(s)
  assert.equal(s.taskDocs[0].notes,'changed in flight')
  assert.equal(s.taskDocs[0].done,true)
  assert.equal(pushes(s).at(-1).base,2)
})

test('re-enable reconciles every page including purged rows before uploading missing tasks',async()=>{
  const s=session([local('gone'),local('unchanged'),local('missing')])
  const c=await enable(s)
  await c.configure(false,false)
  assert.equal(state(s).enabled,false)
  s.requests=[]
  await c.sync()
  assert.equal(s.requests.length,0)
  const send=s.reply.bind(s)
  s.reply=(path,body)=>{
    if(path!=='tasks/changes')return send(path,body)
    if(!body.after)return page([{rev:4,doc:wire('unchanged')}],4,true)
    return page([{rev:5,doc:{id:'gone',purged:true}}],5)
  }
  s.rev=5
  await enable(s)
  assert.equal(c.problem,'')
  assert.deepEqual(s.requests.map(r=>r.path),['tasks/sync/preview','tasks/sync/settings','tasks/changes','tasks/changes','tasks/mutations'])
  assert.deepEqual(s.taskDocs.map(d=>d.id),['unchanged','missing'])
  assert.deepEqual(pushes(s).map(r=>[r.doc.id,r.base]),[['missing',0]])
  assert.equal(state(s).after,5)
})

test('offline stop cancels an in-flight page, persists revocation and never sends another document',async()=>{
  const s=session([local('private')])
  const c=await enable(s)
  const send=s.reply.bind(s)
  s.requests=[]
  const wait=Promise.withResolvers()
  let guard
  s.reply=(path,body,active)=>{
    if(path==='tasks/changes'){guard=active;return wait.promise}
    throw Error('Network unavailable')
  }
  const pull=c.sync()
  await c.configure(false,false)
  assert.equal(guard(),false)
  wait.resolve(page([{rev:2,doc:wire('ignored')}],2))
  await pull
  assert.deepEqual(s.taskDocs.map(d=>d.id),['private'])
  assert.equal(state(s).enabled,false)
  assert.equal(state(s).settingsPending,true)
  s.identityRevision++
  s.reply=send
  await syncTasks(s)
  assert.equal(state(s).settingsPending,false)
  assert.deepEqual(s.requests.map(r=>r.path),['tasks/changes','tasks/sync/settings','tasks/sync/settings'])
})

test('late response from a previous account cannot update tasks, grants or cursors',async()=>{
  const s=session()
  const c=await enable(s)
  const wait=Promise.withResolvers()
  let guard
  s.reply=(path,body,active)=>{guard=active;return wait.promise}
  const pending=c.sync()
  const oldDevice=state(s).device
  s.identityRevision++
  s.data.clear()
  s.taskDocs=[local('next account')]
  assert.equal(guard(),false)
  wait.resolve(page([{rev:2,doc:wire('private')}],2))
  await pending
  assert.equal(s.readLocal('task.sync'),'')
  assert.deepEqual(s.taskDocs.map(d=>d.id),['next account'])
  assert.equal(taskSync(s).status().enabled,false)
  s.reply=session().reply
  await taskSync(s).showPreview(false)
  assert.notEqual(state(s).device,oldDevice)
})

test('a failed page transaction never advances the persisted cursor, and 403 stops sync',async()=>{
  const s=session()
  const c=await enable(s)
  s.commitTaskSync=()=>false
  s.reply=()=>page([{rev:1,doc:wire('a')}],1)
  await c.sync()
  assert.equal(state(s).after,0)
  assert.match(c.problem,/读写失败/)
  assert.equal(s.taskDocs.length,0)
  s.reply=()=>{throw Error('HTTP 403')}
  await c.sync()
  assert.equal(state(s).enabled,false)
  assert.equal(state(s).files,false)
  s.requests=[]
  await c.sync()
  assert.equal(s.requests.length,0)
})

test('deleting offline moves to bin before purge; cloud purge against a local edit restores under a new id',async()=>{
  const s=session([local('delete'),local('restore')])
  const c=await enable(s)
  s.taskDocs.shift()
  s.requests=[]
  await c.sync()
  assert.equal(pushes(s)[0].base,1)
  assert.ok(pushes(s)[0].doc.removed)
  assert.deepEqual(pushes(s)[1].doc,{id:'delete',purged:true})
  assert.equal(pushes(s)[1].base,3)
  s.taskDocs[0].notes='updated'
  const send=s.reply.bind(s)
  s.reply=(path,body)=>path==='tasks/changes' && !body.after ? page([{rev:5,doc:{id:'restore',purged:true}}],5) : send(path,body)
  s.rev=5
  await c.sync()
  assert.equal(c.status().conflicts.length,1)
  await c.resolve(c.status().conflicts[0],false)
  assert.equal(c.status().conflicts.length,0)
  assert.equal(s.taskDocs[0].notes,'updated')
  assert.notEqual(s.taskDocs[0].id,'restore')
  assert.equal(pushes(s).at(-1).doc.id,s.taskDocs[0].id)
  assert.equal(pushes(s).at(-1).base,0)
})

const block=512*1024
const attachment=bytes=>({size:bytes.length,name:'报告.pdf',hash:createHash('sha256').update(bytes).digest('hex')})
test('originals need separate consent, upload in 512 KiB chunks and invalidate receipts after relinking',async()=>{
  const bytes=Buffer.alloc(block+9,29)
  const file=attachment(bytes)
  const s=session([local('report',{attachments:[file]})])
  saveTaskFile(s,file,bytes)
  const c=await enable(s)
  assert.equal(pushes(s)[0].doc.attachments[0].hash,file.hash)
  assert.deepEqual(s.requests.filter(r=>r.path==='tasks/attachments'),[])
  await c.configure(true,true)
  assert.equal(state(s).files,false)
  const send=s.reply.bind(s)
  s.reply=(path,body)=>path==='tasks/attachments'?{ready:body.last}:send(path,body)
  await enable(s,true)
  assert.equal(c.problem,'')
  const uploads=()=>s.requests.filter(r=>r.path==='tasks/attachments')
  assert.deepEqual(uploads().map(r=>[r.part,r.last,Buffer.from(r.data,'base64').length]),[[0,false,block],[1,true,9]])
  await c.sync()
  assert.equal(uploads().length,2)
  s.taskDocs=[local('replacement',{attachments:[file]})]
  await c.sync()
  assert.equal(uploads().length,4)
  await c.configure(true,false)
  assert.equal(state(s).enabled,true)
  assert.equal(state(s).files,false)
  assert.equal(uploads().length,4)
  assert.deepEqual(Buffer.from(await c.file(file,()=>true)),bytes)
})

test('fetch only referenced originals; verify length and SHA-256 before caching or exporting',async()=>{
  const bytes=Buffer.from('hello world')
  const file=attachment(bytes)
  const s=session([local('report',{attachments:[file]})])
  const c=await enable(s)
  await assert.rejects(c.file(file,()=>true),/task disabled/)
  await enable(s,true)
  const send=s.reply.bind(s)
  let content=Buffer.from('hello WORLD')
  s.reply=(path,body)=>path==='tasks/attachments'?{ready:true,last:true,data:content.toString('base64')}:send(path,body)
  await assert.rejects(c.file(file,()=>true),/task checksum/)
  assert.equal(await loadTaskFile(s,file,()=>true),undefined)
  content=bytes
  await assert.rejects(c.file(attachment(Buffer.from('other')),()=>true),/task disabled/)
  assert.deepEqual(Buffer.from(await c.file(file,()=>true)),bytes)
  s.requests=[]
  assert.deepEqual(Buffer.from(await c.file(file,()=>true)),bytes)
  assert.equal(s.requests.length,0)
})

test('revocation aborts a chunked upload before another part can be sent',async()=>{
  const bytes=Buffer.alloc(block+3,1)
  const file=attachment(bytes)
  const s=session([local('a',{attachments:[file]})])
  saveTaskFile(s,file,bytes)
  const c=await enable(s)
  const send=s.reply.bind(s)
  const started=Promise.withResolvers()
  const wait=Promise.withResolvers()
  s.reply=(path,body,active)=>{
    if(path==='tasks/attachments'){started.resolve(active);return wait.promise}
    return send(path,body)
  }
  const upload=enable(s,true)
  const active=await started.promise
  await c.configure(true,false)
  assert.equal(active(),false)
  wait.resolve({ready:false})
  await upload
  assert.equal(state(s).files,false)
  assert.equal(state(s).settingsPending,false)
  assert.equal(s.requests.filter(r=>r.path==='tasks/attachments').length,1)
})

test('cloud reset keeps older edits for review, and cyclic edges do not block the rest of a page',async()=>{
  const s=session([local('a'),local('b')])
  const c=await enable(s)
  const send=s.reply.bind(s)
  s.reply=(path,body)=>path==='tasks/changes'?page([{rev:3,doc:wire('a')},{rev:4,doc:wire('b')}],4):send(path,body)
  await c.sync()
  s.reply=(path,body)=>path==='tasks/changes'?page([{rev:1,doc:wire('b',{title:'older'})},{rev:2,doc:wire('a')}],2,false,true):send(path,body)
  await c.sync()
  assert.equal(state(s).after,2)
  assert.equal(c.status().conflicts.length,1)
  assert.equal(s.taskDocs[1].title,'b')
  s.taskDocs[0].parents=['c']
  s.rev=4
  s.reply=(path,body)=>path==='tasks/changes'?page([{rev:3,doc:wire('c',{parents:['a']})},{rev:4,doc:wire('ok')}],4):send(path,body)
  await c.sync()
  assert.equal(c.status().conflicts.length,2)
  assert.deepEqual(s.taskDocs.find(d=>d.id==='c').parents,[])
  assert.ok(s.taskDocs.some(d=>d.id==='ok'))
})

test('stale preview cannot consent for different local data',async()=>{
  const s=session([local('a')])
  const c=taskSync(s)
  await c.showPreview(false)
  s.taskDocs.push(local('b'))
  s.taskEpoch++
  await c.configure(true,false)
  assert.equal(state(s).enabled,false)
  assert.equal(c.preview,'')
  assert.deepEqual(s.requests.map(r=>r.path),['tasks/sync/preview'])
})

test('attachment permission denial stops originals without dropping task sync or retrying rejected transfers',async()=>{
  const bytes=Buffer.from('hello')
  const file=attachment(bytes)
  const s=session([local('a',{attachments:[file]})])
  saveTaskFile(s,file,bytes)
  const c=await enable(s)
  const send=s.reply.bind(s)
  s.reply=(path,body)=>{if(path==='tasks/attachments')throw Error('HTTP 403');return send(path,body)}
  await enable(s,true)
  assert.equal(state(s).enabled,true)
  assert.equal(state(s).files,false)
  await c.sync()
  assert.equal(s.requests.filter(r=>r.path==='tasks/attachments').length,1)
})

test('a failed local revocation write blocks subsequent automatic uploads',async()=>{
  const s=session([local('a')])
  const c=await enable(s)
  s.requests=[]
  const save=s.saveLocal
  s.saveLocal=()=>false
  await c.configure(false,false)
  s.saveLocal=save
  s.taskDocs.push(local('private'))
  await c.sync()
  assert.equal(pushes(s).length,0)
  assert.equal(state(s).enabled,false)
})

test('a lost acknowledgement followed by a local edit retains the newer edit',async()=>{
  const s=session([local('own')])
  const send=s.reply.bind(s)
  s.reply=(path,body)=>{if(path==='tasks/mutations')throw Error('Network unavailable');return send(path,body)}
  const c=await enable(s)
  const sent=pushes(s)[0].doc
  s.taskDocs[0]={...s.taskDocs[0],title:'after upload'}
  s.rev=1
  s.reply=(path,body)=>path==='tasks/changes'?page([{rev:1,doc:sent}],1):send(path,body)
  await c.sync()
  assert.equal(c.status().conflicts.length,0)
  assert.equal(pushes(s).at(-1).base,1)
  assert.equal(pushes(s).at(-1).doc.title,'after upload')
})

test('server JSON key ordering inside attachment metadata cannot create a false conflict',async()=>{
  const file={name:'a.pdf',hash:'1'.repeat(64),size:12}
  const s=session([local('a',{attachments:[file]})])
  const c=await enable(s)
  s.taskDocs[0]={...s.taskDocs[0],attachments:[{...file,name:'renamed.pdf'}]}
  const send=s.reply.bind(s)
  s.rev=2
  s.reply=(path,body)=>path==='tasks/changes'?page([{rev:2,doc:wire('a',{star:true,
    attachments:[{hash:file.hash,name:file.name,size:file.size}]})}],2):send(path,body)
  await c.sync()
  assert.equal(c.status().conflicts.length,0)
  assert.equal(s.taskDocs[0].star,true)
  assert.equal(pushes(s).at(-1).doc.attachments[0].name,'renamed.pdf')
})

test('denied authorization never retries enabling in the background',async()=>{
  const s=session([local('a')])
  const send=s.reply.bind(s)
  s.reply=(path,body)=>{if(path==='tasks/sync/settings')throw Error('HTTP 403');return send(path,body)}
  const c=await enable(s)
  assert.equal(c.status().enabled,false)
  await c.sync()
  assert.deepEqual(s.requests.map(r=>r.path),['tasks/sync/preview','tasks/sync/settings'])
})

test('a failed first read during file-only revocation cancels the next chunk before retry',async()=>{
  const bytes=Buffer.alloc(block+3,2)
  const file=attachment(bytes)
  const s=session([local('a',{attachments:[file]})])
  saveTaskFile(s,file,bytes)
  const c=await enable(s)
  const send=s.reply.bind(s)
  const started=Promise.withResolvers()
  const wait=Promise.withResolvers()
  s.reply=(path,body,active)=>{
    if(path==='tasks/attachments'){started.resolve(active);return wait.promise}
    return send(path,body)
  }
  const upload=enable(s,true)
  const active=await started.promise
  const read=s.readRequired
  s.readRequired=()=>{throw Error('Storage')}
  await c.configure(true,false)
  s.readRequired=read
  const stopped=!active()
  wait.resolve({ready:false})
  await upload
  await c.sync()
  assert.equal(stopped,true)
  assert.equal(state(s).files,false)
  assert.equal(state(s).enabled,true)
  assert.equal(state(s).settingsPending,false)
  assert.equal(s.requests.filter(r=>r.path==='tasks/attachments').length,1)
  assert.ok(s.requests.some(r=>r.path==='tasks/sync/settings' && r.enabled && !r.files))
})

test('quota or checksum failure on one original does not strand later small files',async()=>{
  for (const reason of ['HTTP 507','task checksum']) {
    const bytes=Buffer.from('large')
    const first=attachment(bytes)
    const tiny=Buffer.from('s')
    const next=attachment(tiny)
    const s=session([local('a',{attachments:[first,next]})])
    saveTaskFile(s,first,reason==='HTTP 507'?bytes:Buffer.from('wrong'))
    saveTaskFile(s,next,tiny)
    const c=await enable(s)
    const send=s.reply.bind(s)
    s.reply=(path,body)=>{
      if(path==='tasks/attachments'){
        if(body.hash===first.hash)throw Error(reason)
        return {ready:true}
      }
      return send(path,body)
    }
    await enable(s,true)
    assert.ok(c.problem.includes(reason==='HTTP 507'?'已满':'校验失败'))
    assert.equal(state(s).uploaded[first.hash],undefined)
    assert.equal(state(s).uploaded[next.hash],1)
  }
})

test('network failure halts the original queue until retry',async()=>{
  const first=Buffer.from('one')
  const next=Buffer.from('two')
  const s=session([local('a',{attachments:[attachment(first),attachment(next)]})])
  saveTaskFile(s,attachment(first),first)
  saveTaskFile(s,attachment(next),next)
  const send=s.reply.bind(s)
  s.reply=(path,body)=>{
    if(path==='tasks/attachments')throw Error('Network unavailable')
    return send(path,body)
  }
  const c=await enable(s)
  await enable(s,true)
  assert.match(c.problem,/网络/)
  assert.equal(s.requests.filter(r=>r.path==='tasks/attachments').length,1)
  assert.deepEqual(state(s).uploaded,{})
})

test('a lost first upload and a local purge conflict with another device editing that id',async()=>{
  const s=session([local('a')])
  const send=s.reply.bind(s)
  s.reply=(path,body)=>{if(path==='tasks/mutations')throw Error('Network unavailable');return send(path,body)}
  const c=await enable(s)
  assert.equal(state(s).pending.doc.id,'a')
  s.taskDocs=[]
  s.rev=2
  s.reply=(path,body)=>path==='tasks/changes' && !body.after ?
    page([{rev:2,doc:wire('a',{title:'other device'})}],2) : send(path,body)
  await c.sync()
  assert.equal(s.taskDocs.length,0)
  const conflict=c.status().conflicts[0]
  assert.equal(conflict.local.purged,true)
  assert.equal(conflict.remote.title,'other device')
  await c.resolve(conflict,true)
  assert.equal(s.taskDocs[0].title,'other device')
  assert.equal(c.status().conflicts.length,0)
})
