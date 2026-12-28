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

test('appearance is local only, trimmed, bounded and rejects control characters or remote avatars', () => {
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
const logic = ui.slice(ui.indexOf('  aboutToAppear()'),ui.indexOf('  @Builder'))
const { Panel } = await import(moduleUrl(source + '\n' + stripTypeScriptTypes('export class Panel {\n' + logic + '\n}')))

function panel(api, saved='') {
  const s = { account:{ username:'account', schoolLogin:true, deviceKey:key }, signedIn:true, demo:false,
    name:'教务账号', profileAvatar:'', api, notify:() => {}, readLocal: () => saved, saveLocal:() => true }
  const ui = Object.assign(new Panel(), { s, busy:false, student:'', confirm:'', message:'', selecting:false })
  ui.aboutToAppear()
  return ui
}

test('appearance save is account scoped, cannot write damaged records and never publishes to the network', () => {
  const calls = []
  const view = panel((...args) => calls.push(args))
  const saved = []
  view.s.saveLocal = (...args) => { saved.push(args); return true }
  view.nickname = ' 小满 '
  view.avatar = avatar
  view.save()
  assert.deepEqual(saved,[['appearance',encodeAppearance('小满',avatar)]])
  assert.equal(view.s.name,'小满')
  assert.equal(view.s.profileAvatar,avatar)
  view.s.account = {}
  view.save()
  const bad = panel(() => {}, 'oops')
  bad.s.saveLocal = view.s.saveLocal
  bad.save()
  assert.equal(saved.length,1)
  assert.deepEqual(calls,[])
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

test('save failure leaves active appearance unchanged and reset uses the school fallback', () => {
  const view = panel(() => {})
  view.s.saveLocal = () => false
  view.avatar = avatar
  view.nickname = '未保存'
  view.save()
  assert.equal(view.s.name,'教务账号')
  assert.equal(view.s.profileAvatar,'')
  view.s.saveLocal = () => true
  view.nickname = ''
  view.save()
  assert.equal(view.s.name,'教务账号')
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
