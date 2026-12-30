import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/FriendsData.ets', import.meta.url), 'utf8'))
const { readFriends, friendError, FriendDraft, loadEditor, submitFriend, preferredGender } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))

const current = 'friendship/status'
const mine = 'friendship/rounds/2027-01-01/registration'
const history = 'friendship/history'
const replies = {
  [current]: { authenticated: true, eligible: true, paused: false, registered: true, roundId: '2027-01-01', resultState: 'matched',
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

test('school sign-in or binding replaces separate verification, gender is required for matching', async () => {
  for (const [state, hint] of [[{ authenticated:false }, /登录/], [{ authenticated:undefined }, /登录/],
    [{ gender:null }, /同步/], [{ gender:'unknown' }, /同步/]]) {
    const calls = []
    const data = await readFriends(fetcher(calls, { [current]: { ...replies[current], ...state } }), () => true)
    assert.match(data.reason, hint)
    assert.deepEqual(calls, [current])
  }
})

test('current status reuses its own registration without an extra read', async () => {
  const calls = []
  const status = { ...replies[current], registration:replies[mine], resultState:'none' }
  const data = await readFriends(fetcher(calls, { [current]: status }), () => true)
  assert.match(data.registration, /散步/)
  assert.deepEqual(calls,[current])
  const form = editor({ [current]:status })
  await loadEditor('register', status.roundId, form.send, active)
  assert.ok(form.calls.every(([path]) => path !== mine))
})

test('paused or ineligible accounts cannot fetch registration or history', async () => {
  for (const block of [{ eligible: false }, { paused: true }]) {
    const calls = []
    const data = await readFriends(fetcher(calls, { ...replies, [current]: { ...replies[current], ...block } }), () => true)
    assert.ok(data.reason)
    assert.deepEqual(calls, [current])
  }
})

test('own registration and history preserve Beijing times and discard unrelated fields', async () => {
  const calls = []
  const data = await readFriends(fetcher(calls), () => true)
  assert.deepEqual(calls, [current, mine, history])
  assert.equal(data.cutoff, '01-01 19:00')
  assert.equal(data.reveal, '01-01 20:00')
  assert.match(data.registration, /综合/)
  assert.match(data.registration, /散步/)
  assert.deepEqual(data.history, ['2026-12-25 · 已互选 · 找搭子'])
  assert.doesNotMatch(JSON.stringify(data), /unused|female|unread/)
})

test('not registered with no history performs only the status read', async () => {
  const calls = []
  const status = { ...replies[current], registered: false, resultState: 'none' }
  const data = await readFriends(fetcher(calls, { ...replies, [current]: status }), () => true)
  assert.equal(data.registered, false)
  assert.deepEqual(calls, [current])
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
  for (let step = 0; step <= 3; step++) {
    const calls = []
    await assert.rejects(readFriends(fetcher(calls), () => calls.length < step), /Session changed/)
    assert.equal(calls.length, step)
  }
})

const profile = { nickname: '测试', avatar: 'avatar_01', intro: '', showCollege: false, showGrade: false,
  showInterests: false, paused: false, interests: ['散步'], revision: 3, review: 'pending' }
const activity = { id: 'walk', slots: ['any'], level: 2, desiredLevel: 0, goal: '散步', frequency: 2, longTerm: true, confirmed: true }
const items = Array.from({ length: 10 }, (_, i) => ({ id: 'q' + (i + 1), dimension: i < 4 ? 'values' : 'pace',
  core: i < 8, group: i < 8 ? '认识一下' : '校园日常', options: ['甲', '乙', '丙'] }))
function editor(changes = {}) {
  const calls = []
  const data = { ...replies, 'friendship/profile': profile,
    'friendship/questions': { tags: ['散步'], version: 1, items: [], weeklyQuestion: '', weeklyOptions: [],
      activities: [{ id: 'walk', name: '散步' }] },
    'friendship/portrait': { revision: 7 }, 'friendship/answers': { version: 1, answers: {} },
    'friendship/activities': { activities: [activity] }, ...changes }
  const send = async (path, method, body) => {
    calls.push([path, method, body ? JSON.parse(body) : null])
    return JSON.stringify(method === 'GET' ? data[path] : { ok: true })
  }
  return { send, calls, data }
}
const active = () => true
const round = '2027-01-01'
test('resume at first gap, save only two answered priorities and clear them explicitly', async () => {
  const { send, calls } = editor({ 'friendship/questions': { version: 2, items },
    'friendship/answers': { version: 2, answers: { q1: 0, q3: 1 }, important: ['q1'] } })
  const d = await loadEditor('answers', round, send, active)
  assert.equal(d.firstGap(), 1)
  assert.equal(d.groupEnd(3), true)
  assert.equal(d.groupEnd(7), true)
  assert.equal(d.groupEnd(8), false)
  assert.deepEqual(d.important, ['q1'])
  d.important = ['q1', 'q2', 'q3', 'q1']
  await submitFriend(d, send, active)
  assert.deepEqual(calls.at(-1)[2], { version: 2, answers: { q1: 0, q3: 1 }, important: ['q1', 'q3'] })
  d.important = []
  await submitFriend(d, send, active)
  assert.deepEqual(calls.at(-1)[2].important, [])
})

test('registration requires four answers in two dimensions except partners, preferences do not carry consent', async () => {
  const { send, calls } = editor({ [current]: { ...replies[current], registered: false,
      lastPreferences: { mode: 'combined', targetGender: 'male', allowLowerScore: true } },
    'friendship/questions': { version: 1, items },
    'friendship/answers': { version: 1, answers: { q1: 0, q2: 1, q3: 1, q4: 2 } } })
  const d = await loadEditor('register', round, send, active)
  assert.equal(d.mode, 'combined')
  assert.equal(d.choice, 'male')
  assert.equal(d.lower, false)
  assert.equal(d.display, false)
  assert.match(d.missing(), /4 题/)
  d.display = true
  await assert.rejects(submitFriend(d, send, active))
  assert.ok(calls.every(c => c[1] === 'GET'))
  d.answers.q5 = 0
  assert.equal(d.missing(), '')
  d.mode = 'partner'
  d.answers = {}
  assert.equal(d.missing(), '')
  d.activities[0].confirmed = false
  assert.match(d.missing(), /活动/)
})

test('the two optional prompts skip old answers and stop after completion', async () => {
  const all = items.concat([{ ...items[9], id: 'q11' }, { ...items[9], id: 'q12' }])
  const { send } = editor({ 'friendship/questions': { version: 1, items: all } })
  const d = await loadEditor('answers', round, send, active)
  assert.deepEqual(d.extraQuestions(), [])
  d.answers = Object.fromEntries(items.slice(0, 8).map(q => [q.id, 0]))
  d.answers.q10 = 0
  assert.deepEqual(d.extraQuestions(), [8, 10])
  d.answers.q9 = 0
  d.answers.q11 = 2
  assert.deepEqual(d.extraQuestions(), [11])
  d.answers.q12 = 1
  assert.deepEqual(d.extraQuestions(), [])
})

test('completing this round’s suggestions does not replace them with other unanswered questions', async () => {
  const all = items.concat([{ ...items[9], id: 'q11' }]).map((q, i) => ({ ...q, weekly: i === 8 || i === 9 }))
  const { send } = editor({ 'friendship/questions': { version: 1, items: all } })
  const d = await loadEditor('answers', round, send, active)
  assert.equal(d.supportsImportant, false)
  d.answers = Object.fromEntries(items.map(q => [q.id, 0]))
  assert.deepEqual(d.extraQuestions(), [])
  assert.equal(d.firstGap(), 10)
})

test('unconfirmed activity fails before a write and stale question versions are not used', async () => {
  const { send, calls, data } = editor({ 'friendship/activities': { activities: [{ ...activity, confirmed: false }] } })
  const d = await loadEditor('activities', round, send, active)
  await assert.rejects(submitFriend(d, send, active), /400/)
  data['friendship/answers'].version = 2
  await assert.rejects(loadEditor('answers', round, send, active), /409/)
  assert.ok(calls.every(c => c[1] === 'GET'))
})

test('registration requires current display consent and sends only confirmed versions and activities', async () => {
  const { send, calls } = editor({ 'friendship/questions': { version: 1, items },
    'friendship/answers': { version: 1, answers: { q1: 0, q2: 1, q3: 1, q5: 2 } } })
  const draft = await loadEditor('register', round, send, active)
  assert.equal(draft.mode, 'combined')
  assert.equal(draft.display, false)
  await assert.rejects(submitFriend(draft, send, active))
  assert.ok(calls.every(c => c[1] === 'GET'))
  draft.display = true
  await submitFriend(draft, send, active)
  assert.deepEqual(calls.at(-1), [mine, 'PUT', { mode: 'combined', targetGender: 'any', allowLowerScore: true,
    profileRevision: 3, portraitRevision: 7, activityIds: ['walk'], weeklyAnswer: '散步',
    confirmDisplay: true, confirmThree: true }])
  assert.ok(calls.every(([path]) => !/generate|candidates|messages/.test(path)))
  assert.equal(preferredGender('combined', 'male'), 'female')
  assert.equal(preferredGender('partner', 'female'), 'female')
  assert.equal(preferredGender('friendship', 'female'), 'any')
})

test('stale date, pause, lost eligibility, missing activity or account change stop before writes', async () => {
  for (const patch of [{ roundId: '2027-01-08' }, { paused: true }, { eligible: false }, { authenticated: false }, { gender: null }, { cutoffAt: 1 }]) {
    const { data, send, calls } = editor()
    const draft = await loadEditor('register', round, send, active)
    draft.display = true
    data[current] = { ...data[current], ...patch }
    await assert.rejects(submitFriend(draft, send, active))
    assert.ok(calls.every(c => c[1] === 'GET'))
  }
  const { send, calls } = editor({ 'friendship/activities': { activities: [] } })
  const draft = await loadEditor('register', round, send, active)
  draft.display = true
  await assert.rejects(submitFriend(draft, send, active))
  await assert.rejects(loadEditor('profile', round, send, () => false))
  assert.ok(calls.every(c => c[1] === 'GET'))
})

test('profile update retains revision and excludes moderation and other server fields', async () => {
  const { send, calls } = editor()
  const draft = await loadEditor('profile', round, send, active)
  draft.card.nickname = '  测试  '
  draft.card.paused = true
  await submitFriend(draft, send, active)
  const { review, nickname, avatar, ...allowed } = profile
  assert.deepEqual(calls.at(-1), ['friendship/profile', 'PUT', { ...allowed, paused: true }])
  assert.ok(calls.every(c => !/portrait|answers|activities/.test(c[0])))
})

test('exit and cancel are independent explicit writes', async () => {
  for (const [action, path, method, body] of [['exit', 'friendship/profile', 'DELETE', null],
    ['cancel', mine, 'DELETE', null]]) {
    const { send, calls } = editor()
    const draft = new FriendDraft(action, round)
    await assert.rejects(submitFriend(draft, send, active))
    draft.confirmed = true
    await submitFriend(draft, send, active)
    assert.deepEqual(calls.filter(c => c[1] !== 'GET'), [[path, method, body]])
  }
})

test('answers and activity preferences are separate from registration and require valid times', async () => {
  const { send, calls } = editor()
  const questions = await loadEditor('answers', round, send, active)
  await submitFriend(questions, send, active)
  assert.deepEqual(calls.at(-1), ['friendship/answers', 'PUT', { version: 1, answers: {} }])
  const prefs = await loadEditor('activities', round, send, active)
  await submitFriend(prefs, send, active)
  assert.deepEqual(calls.at(-1), ['friendship/activities', 'PUT', { activities: [activity] }])
  prefs.activities[0].slots = []
  await assert.rejects(submitFriend(prefs, send, active))
  assert.equal(calls.filter(c => c[1] === 'PUT').length, 2)
})

test('friendship never collects school credentials or changes separate student verification', async () => {
  const { send, calls } = editor()
  for (const action of ['authorize','revoke']) {
    const d = new FriendDraft(action, '')
    d.confirmed = true
    await assert.rejects(submitFriend(d, send, active))
  }
  assert.equal(calls.length, 0)
  const d = new FriendDraft('exit', '')
  d.confirmed = true
  await assert.rejects(submitFriend(d, async () => '{"ok":false}', active))
})

test('a changed session during status recheck prevents a pending save', async () => {
  const { send, calls } = editor()
  const d = await loadEditor('profile', round, send, active)
  const until = calls.length + 1
  await assert.rejects(submitFriend(d, send, () => calls.length < until), /Session changed/)
  assert.ok(calls.every(c => c[1] === 'GET'))
})
