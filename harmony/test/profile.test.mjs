import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'

const read = file => readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
const source = stripTypeScriptTypes(read('ProfileData'))
const moduleUrl = code => 'data:text/javascript;base64,' + Buffer.from(code).toString('base64')
const { restoreAppearance, encodeAppearance, verificationBody, parseVerification, avatarSquare } =
  await import(moduleUrl(source))
const avatar = 'data:image/jpeg;base64,/9j/2Q=='
const key = 'e'.repeat(64)
const status = { bound:true, authorized:true, pending:false, verified:true, gender:'female' }

test('cached appearance is trimmed, bounded and rejects control characters or remote avatars', () => {
  assert.deepEqual(JSON.parse(encodeAppearance('  小满  ', avatar)), { nickname:'小满', avatar })
  assert.equal(restoreAppearance('').valid, true)
  assert.equal(restoreAppearance(encodeAppearance('', '')).nickname, '')
  for (const nickname of ['长'.repeat(21), 'A\u202eB', 'A\u2067B', 'A\u0080B', 'A\nB']) {
    assert.throws(() => encodeAppearance(nickname, ''))
  }
  for (const invalid of ['https://example.org/test.jpg', 'data:image/jpeg;base64,AAAA', avatar.repeat(2000)]) {
    assert.throws(() => encodeAppearance('',invalid))
  }
  for (const invalid of ['{','null','{}','{"nickname":1,"avatar":""}']) {
    const restored = restoreAppearance(invalid)
    assert.equal(restored.valid,false)
    assert.equal(restored.nickname,'')
    assert.equal(restored.avatar,'')
  }
})

test('avatar crop is centered for both orientations', () => {
  assert.deepEqual(avatarSquare(641,320), {x:160,y:0,size:{width:320,height:320}})
  assert.deepEqual(avatarSquare(129,201), {x:0,y:36,size:{width:129,height:129}})
})

test('only explicitly granting a direct school account sends student and device, never on revoke', () => {
  assert.deepEqual(JSON.parse(verificationBody(true,true,' 1234 ',key)), {authorized:true, student:'1234', deviceKey:key})
  assert.deepEqual(JSON.parse(verificationBody(true,false,'1234',key)), {authorized:true})
  assert.deepEqual(JSON.parse(verificationBody(false,true,'1234',key)), {authorized:false})
  assert.throws(() => verificationBody(true,true,'abc',key))
  assert.throws(() => verificationBody(true,true,'1234','bad'))
  assert.equal(parseVerification(JSON.stringify(status)).verified,true)
  assert.throws(() => parseVerification('{"bound":"yes"}'))
})

const ui = read('ProfilePanel')
const shared = ui.slice(ui.indexOf('function applyProfile('),ui.indexOf('@Component'))
const panelCode = ui.slice(ui.indexOf('export struct ProfilePanel'))
const logic = panelCode.slice(panelCode.indexOf('  aboutToAppear()'),panelCode.indexOf('  @Builder'))
const { Panel, refreshProfile } = await import(moduleUrl(source + '\n' + stripTypeScriptTypes(shared + 'export class Panel {\n' + logic + '\n}')))

const original = { nickname:'校园同学', avatar:'', version:null, draft:null }
const revision = '00000000-0000-4000-8000-000000000001'
const publicName = { ...original, nickname:'小满', avatar, version:revision }
const pending = { ...publicName, draft:{ nickname:'小鱼', avatar:'', state:'pending', reason:null,
  version:revision.replace(/1$/, '2') } }
function panel(api, saved='', appearance=async () => JSON.stringify(original)) {
  const s = { account:{ username:'account', schoolLogin:true, deviceKey:key }, signedIn:true, demo:false,
    name:'教务账号', profileRequest:0, profileReview:'', profileAvatar:'', api: (path,...args) => path === 'me/appearance' ? appearance(path,...args) : api(path,...args), notify:() => {}, readLocal: () => saved, saveLocal:() => true }
  const ui = Object.assign(new Panel(), { s, busy:false, student:'', confirm:'', message:'', selecting:false })
  ui.aboutToAppear()
  return ui
}

test('local migration is opt-in and a damaged record cannot be overwritten or published', async () => {
  const calls = []
  const saved = []
  const send = async (...args) => { calls.push(args); return JSON.stringify(original) }
  const view = panel(null,encodeAppearance('旧昵称',avatar),send)
  view.s.saveLocal = (...args) => { saved.push(args); return true }
  await Promise.resolve()
  assert.equal(view.nickname, '旧昵称')
  assert.equal(view.avatar, avatar)
  assert.equal(calls.length,1)
  assert.equal(calls[0][1],'GET')
  assert.ok(!JSON.stringify(calls).includes('旧昵称'))
  view.s.account = {}
  await view.sync(true)
  const bad = panel(null,'oops',send)
  bad.s.saveLocal = view.s.saveLocal
  await bad.sync(true)
  assert.equal(calls.length,1)
  assert.deepEqual(saved,[])
})

test('a pending or rejected draft is editable but only approved bylines reach the local cache', async () => {
  for (const state of ['pending','rejected']) {
    const data = { ...pending, draft:{ ...pending.draft, state, reason:state==='rejected'?'需调整':null } }
    const saved = []
    const calls = []
    const view = panel(null,'',async (...args) => { calls.push(args); return JSON.stringify(data) })
    view.s.saveLocal = (...args) => { saved.push(args); return true }
    await Promise.resolve()
    assert.equal(view.s.name,'小满')
    assert.equal(view.s.profileAvatar,avatar)
    assert.deepEqual(saved,[['appearance',encodeAppearance('小满',avatar)]])
    assert.equal(view.nickname,'小鱼')
    assert.equal(view.avatar,'')
    assert.match(view.review, state==='pending'? /审核中/:/需调整/)
    await view.sync(true)
    assert.deepEqual(calls.at(-1),['me/appearance','PUT',
      JSON.stringify({nickname:'小鱼',version:pending.draft.version,avatar:''})])
  }
})

test('first submit is versioned, reuses approved avatar and requires reloading after conflict', async () => {
  const calls = []
  const view = panel(null,'',async (path, method, body) => {
    calls.push([path,method,body])
    if (method==='PUT') throw new Error('HTTP 409')
    return JSON.stringify(original)
  })
  await Promise.resolve()
  view.nickname = ' 小满 '
  await view.sync(true)
  assert.deepEqual(JSON.parse(calls.at(-1)[2]),{nickname:'小满',version:null})
  assert.match(view.review,/刷新/)
  await view.sync(true)
  assert.equal(calls.length,2)
})

test('no second request or late profile write after switching accounts or closing the page', async () => {
  for (const done of [p => {p.s.account = {}},p => p.aboutToDisappear(),p => {p.s.signedIn = false}]) {
    let finish, calls = 0, saved = 0
    const view = panel(null,'',() => new Promise(resolve => { calls++; finish = resolve }))
    view.s.saveLocal = () => { saved++; return true }
    await view.sync()
    await view.sync(true)
    done(view)
    finish(JSON.stringify(publicName))
    await Promise.resolve()
    assert.equal(calls,1)
    assert.equal(saved,0)
    assert.equal(view.s.name,'教务账号')
  }
})

test('invalid response or failed network never unlocks submit, invalid drafts stop before upload', async () => {
  for (const raw of [{}, {...publicName,version:'bad'}, {...pending,draft:{...pending.draft,version:null}},
    {...pending,draft:{...pending.draft,state:'approved'}}, {...publicName,avatar:'https://example.org'}]) {
    const calls = []
    const view = panel(null,'',async (...args) => { calls.push(args);return JSON.stringify(raw) })
    await Promise.resolve()
    await view.sync(true)
    assert.equal(calls.length,1)
    assert.equal(view.s.name,'教务账号')
  }
  const calls=[]
  const view = panel(null,'',async (...args) => { calls.push(args);return JSON.stringify(original) })
  await Promise.resolve()
  view.nickname = 'bad\nname'
  await view.sync(true)
  assert.equal(calls.length,1)
})

test('verification opens without granting, requires explicit confirmation, then allows revocation', async () => {
  const calls = []
  const view = panel(async (path, method='GET', body='') => {
    calls.push([path, method, body])
    return JSON.stringify(body === '{"authorized":false}' ? {...status,verified:false,authorized:false} : status)
  })
  assert.equal(calls.length,0)
  await view.verify()
  await view.verify(true)
  assert.equal(calls.length,1)
  view.student = '1234'
  view.confirm = 'grant'
  await view.verify(true)
  assert.equal(view.student,'')
  view.confirm = 'revoke'
  await view.verify(false)
  assert.equal(view.status.authorized,false)
  assert.deepEqual(calls, [
    ['school/profile/verification','GET',''],
    ['school/profile/verification','PUT',verificationBody(true,true,'1234',key)],
    ['school/profile/verification','PUT','{"authorized":false}']
  ])
})

test('pending requests are single-flight and ignored after logout, switch, or closing the panel', async () => {
  for (const end of [p => { p.s.signedIn = false },p => { p.s.account = {} },p => p.aboutToDisappear()]) {
    let done
    let calls = 0
    const view = panel(() => { calls++; return new Promise(resolve => { done = resolve }) })
    const first = view.verify()
    await view.verify()
    end(view)
    done(JSON.stringify(status))
    await first
    await view.verify()
    assert.equal(view.status,undefined)
    assert.equal(calls,1)
  }
})

test('cache write failure leaves current account intact, retry with a valid fresh profile succeeds', async () => {
  const view = panel(null,'',async () => JSON.stringify(publicName))
  view.s.saveLocal = () => false
  await Promise.resolve()
  assert.equal(view.s.name,'教务账号')
  assert.equal(view.s.profileAvatar,'')
  view.s.saveLocal = () => true
  await view.sync()
  assert.equal(view.s.name,'小满')
  assert.equal(view.s.profileAvatar,avatar)
})

test('refresh checks me without leaking usernames or altering appearance on mismatch', async () => {
  const calls = []
  const view = panel(async path => {
    calls.push(path)
    return JSON.stringify({username:'different'})
  })
  await view.refreshAccount()
  assert.match(view.lastCheck,/未能确认/)
  assert.doesNotMatch(view.lastCheck,/different/)
  assert.equal(view.s.name,'教务账号')
  view.s.api = async () => JSON.stringify({username:'account'})
  await view.refreshAccount()
  assert.match(view.lastCheck,/验证通过/)
  assert.deepEqual(calls,['me'])
})

test('malformed verification or missing binding blocks grant, revoking is still available with prior authorization', async () => {
  const calls = []
  const view = panel(async (path, method) => {
    calls.push(method)
    if (calls.length === 1) return '{}'
    return JSON.stringify({...status,bound:false,verified:false})
  })
  await view.verify()
  assert.equal(view.status,undefined)
  await view.verify()
  view.confirm = 'grant'
  view.student = '1234'
  await view.verify(true)
  view.confirm = 'revoke'
  await view.verify(false)
  assert.deepEqual(calls,['GET','GET','PUT'])
})

test('public avatar reads approved IDs only and never trusts remote image URLs', async () => {
  const { publicAvatar } = await import(moduleUrl(source))
  const id = '00000000-0000-4000-8000-000000000001'
  const calls = []
  const request = async path => { calls.push(path); return JSON.stringify({jpeg:'/9j/2Q=='}) }
  assert.equal(await publicAvatar(id, request), avatar)
  for (const version of ['', '../me', 'remote', id + '/bad']) assert.equal(await publicAvatar(version, request), '')
  assert.deepEqual(calls, ['avatars/' + id])
  assert.equal(await publicAvatar(id, async () => '{"jpeg":"https://invalid.local/"}'), '')
  assert.equal(await publicAvatar(id, async () => { throw new Error('HTTP 404') }), '')
})

test('a late identity refresh cannot replace newer review state or cross account and guest boundaries', async () => {
  const writes = []
  const pending = []
  const s = { account:{}, signedIn:true, demo:false, profileRequest:0, readLocal:() => '',
    saveLocal:(key,value) => { writes.push([key,value]); return true },
    api:() => new Promise(resolve => pending.push(resolve)) }
  const first = refreshProfile(s)
  const second = refreshProfile(s)
  pending[1](JSON.stringify(publicName))
  await second
  pending[0](JSON.stringify({...publicName,nickname:'过时'}))
  await first
  const third = refreshProfile(s)
  s.account = {}
  pending[2](JSON.stringify({...publicName,nickname:'其他用户'}))
  await third
  s.demo = true
  await refreshProfile(s)
  s.demo = false
  s.signedIn = false
  await refreshProfile(s)
  assert.equal(pending.length,3)
  assert.equal(s.name,'小满')
  assert.match(s.profileReview,/通过/)
  assert.deepEqual(writes,[['appearance',encodeAppearance('小满',avatar)]])
})

test('a new photo is submitted as a thumbnail on user action, status refresh never repeats the write', async () => {
  const calls = []
  const view = panel(null,'',async (path,method,body) => {
    calls.push([path,method,body])
    return JSON.stringify(method==='GET' ? original : {...original, draft:{ ...pending.draft,avatar }})
  })
  await Promise.resolve()
  view.avatar = avatar
  view.nickname = '小鱼'
  await view.sync(true)
  assert.deepEqual(JSON.parse(calls.at(-1)[2]),{nickname:'小鱼',version:null,avatar})
  assert.equal(view.s.name,'校园同学')
  assert.equal(view.s.profileAvatar,'')
  assert.match(view.review,/审核中/)
  await view.sync()
  assert.deepEqual(calls.map(row => row[1]), ['GET','PUT','GET'])
})
