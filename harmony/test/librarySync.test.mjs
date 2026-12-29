import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
import { createHash, randomUUID } from 'node:crypto'

const read = name => readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8')
const code = stripTypeScriptTypes(['LibraryData', 'LibraryFiles', 'LibrarySync'].map(read)
  .join('\n').replace(/^import .*$/gm, '')).replace(/^export /gm, '')
const util = {
  generateRandomUUID: randomUUID,
  TextDecoder: { create: name => ({ decodeToString: bytes => new TextDecoder(name).decode(bytes) }) },
  Base64Helper: class {
    async encodeToString(bytes) { return Buffer.from(bytes).toString('base64') }
    async decode(encoded) { return Buffer.from(encoded, 'base64') }
  }
}
const crypto = { createMd: name => {
  const md = createHash(name)
  return { update: async ({ data }) => md.update(data), digest: async () => ({ data: md.digest() }) }
} }
const { libraryStatus, configureLibrary, syncLibrary, pairLibrary, revokeLibrary, downloadLibrary,
  searchLibrary, loadLibrary, saveItem, modifyItem, original, receiveFile } = new Function('util', 'cryptoFramework','url', code +
  '\nreturn {libraryStatus,configureLibrary,syncLibrary,pairLibrary,revokeLibrary,downloadLibrary,' +
  'searchLibrary,loadLibrary,saveItem,modifyItem,original,receiveFile}')(util, crypto,{URL:{parseURL:value=>new URL(value)}})

const note = { id: randomUUID(), kind: 'note', title: '微积分', note: '本机', tags: '期末', url: '', favorite: false, deleted: false }
const live = () => true
const remote = (item, revision) => ({ fileName: '', sha256: '', size: 0, hasFile: false, ...item, revision })
const page = (items, after = 0, more = false) => JSON.stringify({
  items, next: items.at(-1)?.revision ?? after, more, usedBytes: 0, limitBytes: 256 * 1024 ** 2
})

function fixture() {
  const store = new Map()
  const calls = []
  const read = key => store.get(key) ?? ''
  const write = (k, v, k2, v2) => { store.set(k,v); if (k2) store.set(k2,v2); return true }
  const s = {
    account: {}, readRequired: read, readLocal: read, saveLocal: write,
    saveLocalBatch: data => { data.forEach((v,k) => store.set(k,v)); return true },
    api: async (path, method, data, active) => {
      assert.ok(active())
      calls.push({path, method, data})
      return s.reply(path, JSON.parse(data || '{}'))
    },
    reply: path => page([], Number(path.split('=')[1]))
  }
  return { s, calls, store, status: () => libraryStatus(read), entries: () => loadLibrary(read),
    save: (item, accept = false) => saveItem(loadLibrary(read),item,read,write,accept),
    run: () => syncLibrary(s,live) }
}

test('guest and default-off libraries send nothing, only signed-in phones can pair and revoke', async () => {
  const f = fixture()
  f.save(note)
  assert.equal(f.status().enabled, false)
  await assert.rejects(f.run())
  await assert.rejects(pairLibrary(f.s,live))
  f.s.account = undefined
  assert.throws(() => configureLibrary(f.s,true,true))
  await assert.rejects(revokeLibrary(f.s,live))
  assert.deepEqual(f.calls, [])
  f.s.account = {}
  configureLibrary(f.s,true,false)
  f.s.reply = () => '{"code":"1234ABCD5678"}'
  assert.equal(await pairLibrary(f.s,live),'1234ABCD5678')
  assert.ok(!JSON.stringify([...f.store]).includes('1234ABCD5678'))
  configureLibrary(f.s,false,true)
  await revokeLibrary(f.s,live)
  assert.deepEqual(f.calls.map(c=>[c.path,c.method]), [['library/pair','POST'],['library/revoke','POST']])
  assert.equal(f.status().originals,false)
})

test('an entire changes page is validated and committed with the cursor, never skipping a failed batch', async () => {
  const f = fixture()
  configureLibrary(f.s,true,false)
  const first = Array.from({length:100},(_,i)=>remote({...note,id:randomUUID()},i+1))
  const second = remote(note,101)
  const save = f.s.saveLocalBatch
  f.s.saveLocalBatch = () => false
  f.s.reply = () => page(first,0,true)
  await assert.rejects(f.run())
  assert.deepEqual(f.entries(),[])
  f.s.saveLocalBatch = save
  f.s.reply = path => path.endsWith('=0') ? page(first,0,true) : page([second,{...second,id:'wrong',revision:102}])
  await assert.rejects(f.run())
  assert.equal(f.entries().length,100)
  f.s.reply = () => page([second])
  await f.run()
  assert.deepEqual(f.calls.map(c=>c.path.split('=')[1]),['0','0','100','100'])
  assert.equal(f.entries().length,101)
  assert.equal(f.status().pending,0)
  assert.ok(f.status().lastSync > 0)
})

test('a lost first PUT followed by an offline deletion is retried against the acknowledged version', async () => {
  const f = fixture()
  f.save(note)
  configureLibrary(f.s,true,false)
  f.s.reply = path => {
    if (path.includes('changes')) return page([])
    throw new Error('Network unavailable')
  }
  await assert.rejects(f.run(),/Network unavailable/)
  assert.equal(f.status().lastSync,0)
  f.save(modifyItem(f.entries()[0],'trash'))
  f.s.reply = (path,body) => {
    if (path.endsWith('=0')) return page([remote(note,1)])
    if (path.includes('changes')) return page([remote({...note,deleted:true},2)])
    assert.equal(body.base,1)
    assert.equal(body.deleted,true)
    return JSON.stringify(remote({...note,deleted:true},2))
  }
  await f.run()
  assert.equal(f.calls.filter(c=>c.method==='PUT').length,2)
  assert.equal(f.entries()[0].deleted,true)
  assert.equal(f.status().conflicts,0)
  assert.equal(f.status().pending,0)
})

test('two-sided edits and deletion intent are kept in a local-only copy until explicitly accepted', async () => {
  for (const action of ['favorite','trash']) {
    const f = fixture()
    configureLibrary(f.s,true,false)
    f.s.reply = () => page([remote(note,1)])
    await f.run()
    f.save(modifyItem(f.entries()[0],action))
    f.s.reply = () => page([remote({...note,note:'另一端'},2)])
    await f.run()
    assert.equal(f.entries().find(i=>i.id===note.id).note,'另一端')
    const [copy] = searchLibrary(f.entries(),'','待确认')
    assert.ok(copy.id !== note.id && !copy.deleted)
    assert.equal(copy.note,'本机')
    assert.match(copy.title, action === 'trash' ? /待确认删除/ : /冲突副本/)
    assert.equal(f.calls.length,2)
    assert.equal(f.status().conflicts,1)
    f.save(modifyItem(copy,'trash'))
    assert.equal(f.status().pending,0)
    f.save(modifyItem(copy,'restore'))
    assert.equal(f.status().conflicts,1)
    f.save({...copy,title:'保留副本'},true)
    assert.equal(f.status().pending,1)
    assert.equal(f.status().conflicts,0)
  }
})

test('an account switch or consent change during a request blocks its retry, response and next page', async () => {
  for (const change of [s=>{s.account={}}, s=>configureLibrary(s,false,false)]) {
    const f = fixture()
    configureLibrary(f.s,true,true)
    f.s.api = async (path,method,body,active) => {
      change(f.s)
      assert.equal(active(),false)
      return page([remote(note,1)],0,true)
    }
    await assert.rejects(f.run())
    assert.deepEqual(f.entries(),[])
  }
})

test('two phones exchange metadata only until upload consent, then download on demand and verify before indexing', async () => {
  const a = fixture(), b = fixture()
  const data = new TextEncoder().encode('只在本机建立索引'.repeat(24000))
  const file = {name:'讲义.md', size:data.length, hash:createHash('sha256').update(data).digest('hex')}
  const local = await receiveFile({},a.s,file,data.buffer,live)
  a.save({...note,kind:'file',file:local})
  let server, bytes
  a.s.reply = b.s.reply = (path,body) => {
    if (path.startsWith('library/changes')) {
      const after = Number(path.split('=')[1])
      return page(server?.revision > after ? [server] : [],after)
    }
    assert.equal(path,'library/items/'+note.id)
    assert.deepEqual(body,{kind:'file',title:note.title,note:note.note,url:'',tags:note.tags,favorite:false,deleted:false,
      fileName:file.name,size:file.size,sha256:file.hash,base:0})
    const {base,...fields} = body
    server = remote({...fields,id:note.id},1)
    return JSON.stringify(server)
  }
  a.s.libraryUpload = async (id,base,buffer,active) => {
    assert.ok(active())
    assert.equal(id,note.id)
    assert.equal(base,1)
    bytes = buffer
    server = {...server,revision:2,hasFile:true}
    return JSON.stringify(server)
  }
  configureLibrary(a.s,true,false)
  configureLibrary(b.s,true,false)
  await a.run()
  await b.run()
  assert.equal(bytes,undefined)
  assert.equal(b.entries()[0].file.local,false)
  assert.equal(b.entries()[0].file.text,'')
  await assert.rejects(downloadLibrary({},b.s,note.id,live))
  configureLibrary(a.s,true,true)
  assert.equal(a.status().pending,1)
  await a.run()
  await b.run()
  assert.deepEqual(new Uint8Array(bytes),data)
  assert.equal(a.status().pending,0)
  assert.equal(b.entries()[0].file.local,false)
  b.s.libraryDownload = async () => new ArrayBuffer(bytes.byteLength)
  await assert.rejects(downloadLibrary({},b.s,note.id,live),/摘要/)
  assert.ok(![...b.store.keys()].some(k=>k.startsWith('library.bytes.')))
  b.s.libraryDownload = async () => bytes
  await downloadLibrary({},b.s,note.id,live)
  configureLibrary(b.s,false,false)
  assert.equal(searchLibrary(b.entries(),'建立索引','文件').length,1)
  assert.deepEqual(await original(b.s,b.entries()[0].file,live),data)
  assert.equal(b.status().pending,0)
})

test('one 409 response allows remaining edits, then pulls the winning revision and preserves the local draft', async () => {
  const f = fixture()
  const link = {...note,id:randomUUID(),kind:'link',url:'https://example.org'}
  configureLibrary(f.s,true,false)
  f.s.reply = () => page([remote(note,1)])
  await f.run()
  f.save({...f.entries()[0],note:'草稿'})
  f.save(link)
  let sent = false
  f.s.reply = path => {
    if (path.endsWith(note.id)) throw new Error('HTTP 409')
    if (path.endsWith(link.id)) { sent = true; return JSON.stringify(remote(link,3)) }
    return sent ? page([remote({...note,deleted:true},2),remote(link,3)]) : page([],1)
  }
  await assert.rejects(f.run(),/409/)
  assert.equal(f.status().pending,0)
  assert.equal(searchLibrary(f.entries(),'草稿','待确认').length,1)
  assert.equal(searchLibrary(f.entries(),'','回收站').length,1)
  assert.equal(searchLibrary(f.entries(),'','链接').length,1)
})

test('a newer local edit made while PUT was in flight still needs the next revision', async () => {
  const f = fixture()
  f.save(note)
  configureLibrary(f.s,true,false)
  let response
  f.s.reply = (path,body) => {
    if (path.includes('changes')) return page(response ? [response] : [])
    f.save({...note,note:'又修改了'})
    response = remote(note,1)
    return JSON.stringify(response)
  }
  await f.run()
  assert.equal(f.status().pending,1)
  assert.equal(f.status().conflicts,0)
  assert.equal(f.entries()[0].sync.revision,1)
  assert.equal(f.entries()[0].note,'又修改了')
})

test('saving an unchanged item accepts an idempotent reply with the same revision and stops retrying', async () => {
  const f = fixture()
  configureLibrary(f.s,true,false)
  f.s.reply = path => path.endsWith('=0') ? page([remote(note,1)]) :
    path.includes('changes') ? page([],1) : JSON.stringify(remote(note,1))
  await f.run()
  f.save({...note})
  await f.run()
  await f.run()
  assert.equal(f.status().pending,0)
  assert.equal(f.calls.filter(c=>c.method==='PUT').length,1)
})

test('full quota blocks the original but not metadata, and disabling upload drains the queue', async () => {
  const f = fixture()
  const bytes = new TextEncoder().encode('data')
  const file = {name:'资料.txt', size:bytes.length, hash:createHash('sha256').update(bytes).digest('hex')}
  const local = await receiveFile({},f.s,file,bytes.buffer,live)
  f.save({...note,kind:'file',file:local})
  configureLibrary(f.s,true,true)
  let server
  f.s.reply = (path,body) => {
    if (path.includes('changes')) {
      const after = Number(path.split('=')[1])
      const changes = JSON.parse(page(server?.revision > after ? [server] : [],after))
      return JSON.stringify({...changes,usedBytes:changes.limitBytes})
    }
    const {base,...fields} = body
    server = remote({...fields,id:note.id},1)
    return JSON.stringify(server)
  }
  await assert.rejects(f.run(),/507/)
  assert.equal(server.fileName,file.name)
  assert.equal(f.status().pending,1)
  configureLibrary(f.s,true,false)
  await f.run()
  assert.equal(f.status().pending,0)
  assert.deepEqual(await original(f.s,f.entries()[0].file,live),bytes)
})

function panel(f) {
  const source = read('Library')
  const methods = source.slice(source.indexOf('function itemType'),source.indexOf('@Extend')) +
    source.slice(source.indexOf('export struct Library'),source.indexOf('  @Builder'))
      .replace('export struct','class').replace(/@ObjectLink |@State |@StorageProp\('[^']+'\) @Watch\('[^']+'\) /g,'') + '}'
  const timer = {}
  const Library = new Function('util','cryptoFramework','setInterval','clearInterval','setTimeout','clearTimeout',
    code + '\n' + stripTypeScriptTypes(methods) + '\nreturn Library')(util,crypto,
      (fn,delay)=>{timer.tick=fn; timer.period=delay},()=>{timer.tick=null},
      (fn,delay)=>{timer.expire=fn; timer.remaining=delay},()=>{timer.expire=null})
  function open() {
    const ui = new Library()
    ui.s = f.s
    ui.s.notify = () => {}
    ui.param = '同步与电脑配对'
    ui.aboutToAppear()
    return {ui,timer,open}
  }
  return open()
}

test('foreground library schedules one minute intervals and clears the one-use pairing code on background and expiry', async () => {
  const f = fixture()
  const {ui,timer} = panel(f)
  assert.ok(ui.sheet && ui.settings)
  assert.equal(timer.period,60000)
  await timer.tick()
  assert.equal(f.calls.length,0)
  f.s.reply = path => path.endsWith('pair') ? '{"code":"1234ABCD5678"}' : page([])
  ui.configure(true,false)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(f.calls.length,1)
  await ui.computer(false)
  assert.equal(ui.code,'1234 ABCD 5678')
  assert.ok(timer.remaining > 290000 && timer.remaining <= 300000)
  timer.expire()
  assert.equal(ui.code,'')
  await ui.computer(false)
  ui.foreground = false
  ui.visibilityChanged()
  assert.equal(ui.code,'')
  await timer.tick()
  assert.equal(f.calls.length,3)
  ui.foreground = true
  ui.visibilityChanged()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(f.calls.length,4)
  ui.aboutToDisappear()
  assert.equal(timer.tick,null)
})

test('an older editor can keep its text as a local-only copy after another device has changed the item', async () => {
  const f = fixture()
  f.save(note)
  const {ui} = panel(f)
  ui.show(note)
  ui.editing = true
  ui.note = '手机草稿'
  f.save({...note,note:'另一端的修改'})
  let confirm
  ui.getUIContext = () => ({showAlertDialog: options => {confirm=options.secondaryButton.action}})
  ui.save()
  assert.equal(f.entries().length,1)
  confirm()
  assert.equal(ui.category,'待确认')
  assert.equal(f.entries()[0].note,'手机草稿')
  assert.equal(f.entries()[1].note,'另一端的修改')
  assert.equal(f.status().conflicts,1)
  ui.aboutToDisappear()
})

test('a pending trash confirmation cannot replace an update received while the dialog was open', () => {
  const f = fixture()
  f.save(note)
  const {ui} = panel(f)
  ui.show(note)
  let confirm
  ui.getUIContext = () => ({showAlertDialog: options => {confirm=options.secondaryButton.action}})
  ui.remove()
  f.save({...note,note:'其他设备更新'})
  ui.load()
  confirm()
  assert.equal(f.entries()[0].note,'其他设备更新')
  assert.equal(f.entries()[0].deleted,false)
  ui.aboutToDisappear()
})

test('server character limits count Unicode code points and a conflict title never splits a surrogate pair', async () => {
  const f = fixture()
  const title = '😀'.repeat(200)
  const value = {...note,title,note:'中'.repeat(31999)+'😀',tags:'😀'.repeat(300)}
  configureLibrary(f.s,true,false)
  f.s.reply = () => page([remote(value,1)])
  await f.run()
  assert.equal(f.entries()[0].note,value.note)
  f.save({...value,favorite:true})
  f.s.reply = () => page([remote({...value,note:'另一端'},2)])
  await f.run()
  const [copy] = searchLibrary(f.entries(),'','待确认')
  assert.equal(Array.from(copy.title).length,200)
  assert.equal(copy.title.isWellFormed(),true)
  f.s.reply = () => page([remote({...value,title:title+'a'},3)])
  await assert.rejects(f.run())
  assert.equal(f.status().cursor,2)
})

test('a failed stop immediately invalidates uploads and survives ticking and reopening the page until saved', async () => {
  for (const enabled of [true,false]) {
    const f = fixture()
    f.s.account = {username:randomUUID(),gateway:'test'}
    for (const n of [1,2]) {
      const bytes = Uint8Array.of(n)
      const file = {name:'资料.txt', size:1, hash:createHash('sha256').update(bytes).digest('hex')}
      const local = await receiveFile({},f.s,file,bytes.buffer,live)
      f.save({...note,id:randomUUID(),kind:'file',file:local,sync:{revision:n,dirty:false,conflict:false,hasFile:false}})
    }
    configureLibrary(f.s,true,true)
    const completion = Promise.withResolvers()
    let uploads = 0, valid
    f.s.libraryUpload = async (id,base,data,active) => {
      uploads++
      valid = active
      return completion.promise
    }
    const {ui,timer,open} = panel(f)
    await new Promise(resolve=>setImmediate(resolve))
    assert.equal(typeof valid,'function')
    const persist = f.s.saveLocalBatch
    f.s.saveLocalBatch = () => false
    ui.configure(enabled,false)
    assert.equal(valid(),false)
    completion.resolve('{}')
    await new Promise(resolve=>setImmediate(resolve))
    await timer.tick()
    ui.aboutToDisappear()
    const next = open()
    await next.timer.tick()
    assert.equal(uploads,1)
    assert.equal(f.calls.length,1)
    f.s.saveLocalBatch = persist
    next.ui.configure(enabled,false)
    await new Promise(resolve=>setImmediate(resolve))
    assert.equal(f.status().enabled,enabled)
    assert.equal(f.status().originals,false)
    assert.equal(uploads,1)
    next.ui.aboutToDisappear()
  }
})

test('same-account matching originals are usable on each ID without changing names, including after a later download', async () => {
  const bytes = new TextEncoder().encode('同一本机正文')
  const source = {name:'资料.txt',size:bytes.length,hash:createHash('sha256').update(bytes).digest('hex')}
  const row = (name,rev,size=source.size) => remote({...note,id:randomUUID(),kind:'file',fileName:name,
    size,sha256:source.hash,hasFile:true},rev)
  const a = row('a.txt',1), b = row('b.txt',2), mismatch = row('错.txt',3,source.size+1)
  for (const imported of [true,false]) {
    const f = fixture()
    if (imported) {
      const file = await receiveFile({},f.s,source,bytes.buffer,live)
      f.save({...note,kind:'file',file,sync:{revision:4,dirty:false,conflict:false,hasFile:true}})
    }
    configureLibrary(f.s,true,false)
    f.s.reply = () => page([a,b,mismatch])
    await f.run()
    if (!imported) {
      assert.equal(f.entries().find(v=>v.id===b.id).file.local,false)
      f.s.libraryDownload = async () => bytes.buffer
      await downloadLibrary({},f.s,a.id,live)
    }
    const file = f.entries().find(v=>v.id===b.id).file
    assert.equal(file.name,'b.txt')
    assert.notEqual(file.local,false)
    assert.equal(file.text,'同一本机正文')
    assert.deepEqual(await original(f.s,file,live),bytes)
    assert.equal(f.entries().find(v=>v.id===mismatch.id).file.local,false)
  }
})
