import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, rmSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openSessions, cookieId } from './sessions.mjs'

const day = 86400000
const auth = { token: 'a'.repeat(64), refreshToken: 'b'.repeat(64), schoolLogin: true }
test('a browser can return after restart, with a fixed 180-day deadline and single refresh', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'web-session-'))
  const file = join(dir, 'sessions.sqlite')
  let now = Date.now()
  let store = openSessions(file, () => now)
  t.after(() => { store.close(); rmSync(dir, { recursive: true }) })
  const { key, cookie } = store.create(auth)
  assert.match(cookie, /^__Host-wxd=[a-f0-9]{64}; Path=\/; Secure; HttpOnly; SameSite=Lax; Max-Age=15552000$/)
  assert.equal(cookieId(cookie), key)
  assert.notEqual(cookieId('__Host-wxd=' + key), key)
  assert.equal(store.read('', key), undefined)
  assert.equal(store.read(cookie, 'other'), undefined)
  store.close()
  assert.ok(!readFileSync(file).includes(auth.refreshToken))
  store = openSessions(file, () => now)
  const session = store.read(cookie, key)
  assert.equal(session.token, auth.token)
  assert.equal(session.schoolLogin, true)
  let count = 0
  const rotate = async token => {
    assert.equal(token, auth.refreshToken)
    count++
    return { ...auth, token: 'c'.repeat(64), refreshToken: 'd'.repeat(64) }
  }
  await store.renew(cookie, key, session, rotate)
  assert.equal(count, 0)
  now += 120 * day
  await Promise.all([1,2].map(() => store.renew(cookie, key, session, rotate)))
  assert.equal(count, 1)
  assert.equal(store.read(cookie, key).token, 'c'.repeat(64))
  now += 60 * day
  assert.equal(store.read(cookie, key), undefined)
})
test('logout during refresh cannot recreate a session, temporary failures allow retry', async () => {
  const store = openSessions(':memory:')
  const { cookie, key } = store.create(auth)
  const s = store.read(cookie, key)
  s.renewAt = 0
  await assert.rejects(store.renew(cookie, key, s, async () => { throw Error('offline') }))
  assert.ok(store.read(cookie, key))
  await store.renew(cookie, key, s, async () => { store.remove(key); return auth })
  assert.equal(store.read(cookie, key), undefined)
  store.close()
})
