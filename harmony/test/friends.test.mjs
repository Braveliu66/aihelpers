import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/FriendsData.ets', import.meta.url), 'utf8'))
const { readFriends, friendError } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))

const check = 'school/profile/verification'
const current = 'friendship/status'
const mine = 'friendship/rounds/2027-01-01/registration'
const history = 'friendship/history'
const replies = {
  [check]: { bound: true, authorized: true, verified: true },
  [current]: { eligible: true, paused: false, registered: true, roundId: '2027-01-01', resultState: 'matched',
    serverTime: Date.parse('2026-12-31T16:00Z'), cutoffAt: Date.parse('2027-01-01T11:00Z'),
    revealAt: Date.parse('2027-01-01T12:00Z'), gender: 'female', college: 'unused', unread: 42 },
  [mine]: { mode: 'combined', targetGender: 'any', weeklyAnswer: '散步', allowLowerScore: true,
    activityIds: ['unused'], confirmDisplay: true, confirmThree: true },
  [history]: { items: [{ roundId: '2026-12-25', state: 'matched', resultMode: 'partner', matchId: 'unused' }] }
}
function fetcher(calls, data = replies) {
  return async (path, method) => {
    calls.push(path)
    assert.equal(method, 'GET')
    if (data[path] instanceof Error) throw data[path]
    return JSON.stringify(data[path])
  }
}

test('only existing authorization and verified enrollment may request weekly status', async () => {
  for (const state of [{ bound: false }, { bound: true, authorized: false },
    { bound: true, authorized: true, pending: true }, { bound: true, authorized: true, verified: false }]) {
    const calls = []
    const data = await readFriends(fetcher(calls, { [check]: state }), () => true)
    assert.ok(data.reason)
    assert.deepEqual(calls, [check])
  }
})

test('paused or ineligible accounts cannot fetch registration or history', async () => {
  for (const block of [{ eligible: false }, { paused: true }]) {
    const calls = []
    const data = await readFriends(fetcher(calls, { ...replies, [current]: { ...replies[current], ...block } }), () => true)
    assert.ok(data.reason)
    assert.deepEqual(calls, [check, current])
  }
})

test('own registration and history preserve Beijing times and discard unrelated fields', async () => {
  const calls = []
  const data = await readFriends(fetcher(calls), () => true)
  assert.deepEqual(calls, [check, current, mine, history])
  assert.equal(data.cutoff, '01-01 19:00')
  assert.equal(data.reveal, '01-01 20:00')
  assert.match(data.registration, /综合/)
  assert.match(data.registration, /散步/)
  assert.deepEqual(data.history, ['2026-12-25 · 已互选 · 找搭子'])
  assert.doesNotMatch(JSON.stringify(data), /unused|female|unread/)
})

test('not registered with no history performs only the two status reads', async () => {
  const calls = []
  const status = { ...replies[current], registered: false, resultState: 'none' }
  const data = await readFriends(fetcher(calls, { ...replies, [current]: status }), () => true)
  assert.equal(data.registered, false)
  assert.deepEqual(calls, [check, current])
})

test('malformed round, cancelled registration, or permission failure yields no partial result', async () => {
  for (const changed of [{ [current]: { ...replies[current], roundId: 'bad/candidates' } },
    { [mine]: {} }, { [mine]: new Error('HTTP 401') }, { [mine]: new Error('HTTP 403') }]) {
    const calls = []
    await assert.rejects(readFriends(fetcher(calls, { ...replies, ...changed }), () => true))
    assert.equal(calls.includes(history), false)
    assert.equal(calls.some(path => path.includes('candidates')), false)
  }
  assert.match(friendError('HTTP 401'), /登录/)
  assert.match(friendError('HTTP 403'), /资格/)
})

test('account changes stop every subsequent call and discard even a late final response', async () => {
  for (let step = 0; step <= 4; step++) {
    const calls = []
    await assert.rejects(readFriends(fetcher(calls), () => calls.length < step), /Session changed/)
    assert.equal(calls.length, step)
  }
})
