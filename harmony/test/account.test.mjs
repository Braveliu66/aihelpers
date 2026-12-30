import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'
import { runInNewContext } from 'node:vm'

// Exercise the actual handler methods. The compiler and device checks cover ArkUI layout.
const read = name => readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8')
const form = read('SignIn').replace(/@CustomDialog[\s\S]*?function loginError/, 'function loginError')
  .replace(/@Component|@State |@ObjectLink /g, '').replace('export struct', 'export class').split('  build()')[0] + '}'
const source = stripTypeScriptTypes((read('Account') + form).replace(/^import .*$/gm, '').replace(/^export /gm, ''))
const ticket = 'f'.repeat(64)
const session = { username: 'test', token: 'a'.repeat(64), refreshToken: 'b'.repeat(64),
  expiresAt: Math.floor(Date.now() / 1000) + 1000, schoolLogin: true, authenticated: true, profileVersion: 0 }

function setup(stages = []) {
  const completions = []
  let saved
  const calls = []
  const asset = {
    Tag: { SECRET: 1, ALIAS: 2, RETURN_TYPE: 3, CONFLICT_RESOLUTION: 4, ACCESSIBILITY: 5, SYNC_TYPE: 6 },
    ConflictResolution: { OVERWRITE: 0 }, Accessibility: { DEVICE_UNLOCKED: 2 },
    SyncType: { NEVER: 0 }, ReturnType: { ALL: 0 }, ErrorCode: { NOT_FOUND: 1 },
    async add(data) { saved = data }, async query() { return saved ? [saved] : [] }, async remove() { saved = undefined }
  }
  const next = { ...session, token: 'c'.repeat(64), refreshToken: 'd'.repeat(64) }
  const request = async (path, method, body, token) => {
    calls.push({ path, method, data: body ? JSON.parse(body) : null, token })
    if (path === 'school/login') return JSON.stringify(method === 'POST' ? { token: ticket } : stages.shift())
    if (path === 'auth/school-session') return JSON.stringify(session)
    if (path === 'auth/register' || path === 'auth/login') return JSON.stringify({ ...session, schoolLogin: false })
    if (path === 'auth/refresh') return JSON.stringify(next)
    return '{}'
  }
  const api = runInNewContext(source + '\n;({SignIn, loginError, restoreAccount, logoutAccount, refreshAccount})', {
    request, asset, endpoint: 'example.org:8443', canIUse: () => true, setTimeout: resolve => resolve(),
    trackSchoolCompletion:async(s,t)=>completions.push([s.account?.username,t]),
    util: { TextEncoder: { create: () => ({ encodeInto: s => Buffer.from(s) }) },
      TextDecoder: { create: () => ({ decodeToString: bytes => bytes.toString() }) } },
    cryptoFramework: { createRandom: () => ({ generateRandomSync: n => ({ data: new Uint8Array(n) }) }) }
  })
  const login = new api.SignIn()
  login.s = { accept: account => { login.s.account = account } }
  login.name = '123456'
  login.password = 'fake-test'
  login.school = true
  login.consent = true
  return { ...api, login, calls, next, asset, completions, saved: () => saved }
}

test('consent and matching registration passwords are required before sending credentials', async () => {
  const { login, calls } = setup()
  login.consent = false
  await login.submit()
  login.school = false
  login.register = true
  login.confirmation = 'other'
  await login.submit()
  assert.equal(calls.length, 0)
  login.confirmation = login.password
  await login.submit()
  assert.equal(calls[0].path, 'auth/register')
  assert.deepEqual(calls[0].data, { username: login.name, password: 'fake-test' })
  assert.equal(login.s.account.deviceKey, '')
})

test('successful feedback sign-in returns to feedback without accepting arbitrary destinations',async()=>{
  for (const target of ['问题反馈','账号注册','']) {
    const {login}=setup()
    login.school=false
    const destinations=[]
    login.afterLogin=target
    login.s.open=page=>destinations.push(page)
    await login.submit()
    assert.deepEqual(destinations,target==='问题反馈'?['问题反馈']:[])
  }
})

test('school sends password once, respects the verification sequence and exchanges a verified ticket', async () => {
  const { login, calls, saved, restoreAccount } = setup([{ state: 'password' }, { state: 'choose' },
    { state: 'selected', hint: 'masked' }, { state: 'code' }, { state: 'portal' }, { state: 'portal', identityVerified: true }])
  login.verify = async stage => JSON.stringify({ choose: { action: 'sms' }, selected: { action: 'send' },
    code: { action: 'submit', code: '654321' } }[stage.state])
  await login.submit()
  assert.deepEqual(calls[0].data, { student: login.name, deviceKey: '0'.repeat(64) })
  assert.ok(calls.slice(1).every(c => c.token === ticket))
  assert.deepEqual(calls.filter(c => c.path === 'school/login/verify').map(c => c.data), [
    { action: 'password', password: 'fake-test' }, { action: 'sms' }, { action: 'send' }, { action: 'submit', code: '654321' }])
  assert.equal(calls.filter(c => c.method === 'GET').length, 6)
  assert.equal(calls.at(-1).path, 'auth/school-session')
  assert.equal(login.password, '')
  assert.doesNotMatch(saved().get(1).toString(), /fake-test|654321|123456/)
  assert.equal(saved().get(5), 2)
  assert.equal(saved().get(6), 0)
  assert.deepEqual(await restoreAccount(), login.s.account)
})

test('only school login timeouts suggest completing a slider on a personal computer', async () => {
  for (const reason of ['login_page_timeout', 'login_controls_timeout', 'login_unconfirmed']) {
    const { login, calls, loginError } = setup([{ state: 'failed', reason }])
    await login.submit()
    assert.match(login.message, /教务登录超时.*自己的电脑.*重新登录学校教务处网站.*如出现滑块验证码.*完成验证.*回到 App 重试/)
    assert.doesNotMatch(loginError(reason, false), /滑块/)
    assert.equal(calls.at(-1).path, 'auth/logout')
    assert.equal(login.s.account, undefined)
  }
  for (const reason of ['timeout', 'queue_timeout', 'school_network_timeout', 'login_form_unavailable', 'browser_closed']) {
    const { login } = setup([{ state: 'failed', reason }])
    await login.submit()
    assert.doesNotMatch(login.message, /滑块/)
  }
})

test('cancelled starts, duplicate password requests and unverified failures close the ticket', async () => {
  for (const stages of [[], [{ state: 'password' }, { state: 'password' }], [{ state: 'schedule_failed' }],
    [{ state: 'selected', hint: '' }]]) {
    const { login, calls, restoreAccount } = setup(stages)
    const pending = login.submit()
    if (!stages.length) login.cancel()
    await pending
    assert.ok(calls.filter(c => c.data?.action === 'password').length <= 1)
    assert.equal(calls.at(-1).path, 'auth/logout')
    assert.equal(calls.at(-1).token, ticket)
    assert.equal(await restoreAccount(), undefined)
  }
})

test('exchange follows the original ticket only while school data is still being collected',async()=>{
  for(const state of [{state:'portal'},{state:'ready',collecting:'exams'},{state:'ready'},{state:'schedule_failed'}]) {
    const {login,completions}=setup([{...state,identityVerified:true}])
    await login.submit()
    assert.deepEqual(completions,state.state==='portal'||state.collecting?[[session.username,ticket]]:[])
    assert.equal(login.ticket,'')
  }
})

test('unverified ready and inactive identities cannot exchange a ticket', async () => {
  for (const stage of [{state:'ready'}, {state:'ready',identityVerified:false},
    {state:'portal',identityVerified:true,reason:'identity_inactive'}]) {
    const {login,calls} = setup([stage])
    await login.submit()
    assert.equal(login.s.account,undefined)
    assert.equal(calls.some(c=>c.path==='auth/school-session'),false)
    assert.equal(calls.at(-1).path,'auth/logout')
    assert.match(login.message,/身份|门户/)
  }
})

test('profile version zero survives login and a revoked binding is cleared on refresh', async () => {
  const {login,next,restoreAccount,refreshAccount} = setup([{state:'ready',identityVerified:true}])
  await login.submit()
  const owner = await restoreAccount()
  assert.equal(owner.authenticated,true)
  assert.equal(owner.profileVersion,0)
  Object.assign(next,{authenticated:false,profileVersion:null})
  await refreshAccount(owner)
  assert.equal((await restoreAccount()).authenticated,false)
  assert.equal((await restoreAccount()).profileVersion,undefined)
})

test('secure storage failure revokes the new session without signing in', async () => {
  const { login, asset, calls } = setup([{ state: 'ready', identityVerified: true }])
  asset.add = async () => { throw Error() }
  await login.submit()
  assert.ok(calls.some(c => c.path === 'auth/logout' && c.token === session.refreshToken))
  assert.equal(login.s.account, undefined)
})

test('concurrent rotation is single-use and logout revokes the new device session', async () => {
  const { login, calls, next, restoreAccount, refreshAccount, logoutAccount } =
    setup([{ state: 'schedule_failed', identityVerified: true }])
  await login.submit()
  const account = await restoreAccount()
  const [a, b] = await Promise.all([refreshAccount(account), refreshAccount(account)])
  assert.deepEqual(calls.filter(c => c.path === 'auth/refresh').map(c => c.data), [{ refreshToken: session.refreshToken }])
  assert.equal(a.refreshToken, next.refreshToken)
  assert.deepEqual(b, await restoreAccount())
  await logoutAccount(a)
  assert.equal(calls.at(-1).token, next.refreshToken)
  assert.deepEqual(calls.at(-1).data, { deviceKey: account.deviceKey })
  assert.equal(await restoreAccount(), undefined)
})

test('rotation must preserve the user, school status and original deadline', async () => {
  for (const change of [{ username: 'other' }, { schoolLogin: false }, { expiresAt: session.expiresAt + 1 }]) {
    const { login, next, restoreAccount, refreshAccount } = setup([{ state: 'ready', identityVerified: true }])
    await login.submit()
    Object.assign(next, change)
    await assert.rejects(refreshAccount(login.s.account))
    assert.deepEqual(await restoreAccount(), login.s.account)
  }
})

test('failed secure writes after rotation or removal still attempt remote revocation', async () => {
  const { login, asset, calls, next, refreshAccount, logoutAccount } = setup([{ state: 'ready', identityVerified: true }])
  await login.submit()
  asset.add = async () => { throw Error() }
  await assert.rejects(refreshAccount(login.s.account))
  assert.equal(calls.at(-1).path, 'auth/logout')
  assert.equal(calls.at(-1).token, next.refreshToken)
  asset.remove = async () => { throw Error() }
  await assert.rejects(logoutAccount(login.s.account))
  assert.equal(calls.at(-1).token, session.refreshToken)
})
