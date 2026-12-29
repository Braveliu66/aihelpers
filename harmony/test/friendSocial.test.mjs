import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const code = ['TaskData', 'FriendsData', 'FriendSocialData'].map(name =>
  readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8').replace(/^import .*$/gm, '')).join('\n')
const { FriendSocialData, FriendPlan } = await import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(code)).toString('base64'))
const id = '00000000-0000-4000-8000-000000000001'
const mid = id.slice(0,-1) + '2'
const cid = id.slice(0,-1) + '3'
const round = '2027-01-01'
const peer = { id: cid, publicId: cid, nickname: '晨光', gender: 'female', authenticated: true, avatarVersion: mid,
  college: 'hidden', showCollege: false, phone: 'secret', notes: { run: '晨跑', other: 'secret' } }
const card = { matchId: id, state: 'ready', decision: 'pending', decisionUntil: 5000, resultMode: 'partner',
  commonActivities: [{ id: 'run', name: '跑步', time: '周日' }], peer }
const receipt = { id: mid, thread: id, clientId: cid, at: 1400 }
const path = 'friendship/conversations/' + id + '/messages'
function setup() {
  const data = {
    'friendship/status': { authenticated: true, gender: 'male', eligible: true, paused: false, serverTime: 1000 },
    ['friendship/rounds/' + round + '/candidates']: { items: [card] },
    'friendship/conversations': { items: [{ id, peer, friendship: 'received', partner: 'sent', unread: 1 }] },
    'friendship/messages/pending': { messages: [{ ...receipt, text: '好' }], expired: [] },
    [path]: receipt
  }
  const calls = [], store = new Map()
  const s = { active: true, writable: true,
    readLocal: key => store.get(key) || '',
    saveLocal(key, val) { if (s.writable) store.set(key,val); return s.writable },
    async api(p, method, body) {
      calls.push([p, method, body ? JSON.parse(body) : null])
      if (p === s.stop) s.active = false
      if (p === s.fail) throw new Error('offline')
      return JSON.stringify(data[p] ?? { ok: true })
    }
  }
  return { repo: new FriendSocialData(s, () => s.active), data, calls, s, store }
}

test('candidates show only public fields and common notes, reject expired and locked decisions', async () => {
  const { repo, data, calls } = setup()
  const cards = await repo.cards(round)
  assert.match(JSON.stringify(cards), /晨跑/)
  assert.equal(cards[0].avatarVersion, mid)
  assert.match(cards[0].name, /教务已认证/)
  assert.equal((await repo.threads())[0].avatarVersion, mid)
  assert.doesNotMatch(JSON.stringify(cards), /secret|hidden/)
  await repo.choose(round, id, 'accept')
  assert.deepEqual(calls.at(-1), ['friendship/matches/' + id + '/decision', 'PUT', { decision: 'accept' }])
  data['friendship/status'].serverTime = 5000
  assert.equal((await repo.cards(round)).length, 0)
  await assert.rejects(repo.choose(round, id, 'accept'))
  data['friendship/rounds/' + round + '/candidates'].items = [{ ...card, state: 'matched' }]
  await assert.rejects(repo.choose(round, id, 'pending'))
  assert.equal(calls.filter(c => c[1] === 'PUT').length, 1)
})

test('only an explicit view records seen and cards expose two reasons and common count', async () => {
  const { repo, data, calls } = setup()
  data['friendship/rounds/' + round + '/candidates'].items = [{ ...card, scores: { friendship: 65, partner: 75 },
    commonCount: 8, relaxed: true, reasons: ['活动', '节奏', '第三条'] }]
  const [c] = await repo.cards(round)
  assert.ok(calls.every(c => c[1] === 'GET'))
  assert.match(c.scores, /同频 65 分.*搭子 75 分/)
  assert.match(c.lines.join(' '), /放宽.*活动.*节奏/)
  assert.doesNotMatch(c.lines.join(' '), /第三条/)
  assert.match(c.basis.join(' '), /共同回答 8 题/)
  await repo.seen(c)
  assert.deepEqual(calls.at(-1).slice(0, 2), ['friendship/matches/' + id + '/seen', 'POST'])
})

test('null source categories from old rounds do not prevent viewing a card', async () => {
  const { repo, data } = setup()
  data['friendship/rounds/' + round + '/candidates'].items = [{ ...card, sourceCategories: null, mySourceCategories: null }]
  const [c] = await repo.cards(round)
  assert.deepEqual(c.basis, ['我 · 仅基本条件', '对方 · 仅基本条件'])
})

test('three editable openers use current public fields, without fetching or sending any message', async () => {
  const { repo, data, calls } = setup()
  const row = data['friendship/conversations'].items[0]
  row.commonActivities = card.commonActivities
  row.peer = { ...peer, interests: ['摄影'] }
  row.weeklyAnswer = '散步'
  const tips = (await repo.thread(id)).openers
  assert.equal(new Set(tips).size, 3)
  assert.match(tips.join(' '), /跑步.*摄影.*散步/)
  row.peer.showInterests = false
  row.weeklyAnswer = ''
  const fresh = (await repo.thread(id)).openers
  assert.equal(new Set(fresh).size, 3)
  assert.doesNotMatch(fresh.join(' '), /摄影|散步|secret/)
  assert.ok(calls.every(([p, method]) => !p.includes('messages') && method === 'GET'))
})

test('old enrollment badges cannot grant current academic access to a profile', async () => {
  const { repo, data } = setup()
  data['friendship/conversations'].items[0].peer = { ...peer, authenticated:false, verifiedStudent:true }
  await assert.rejects(repo.threads(),/403/)
})

test('pause, invalid verification, closed conversations and account changes prevent sends', async () => {
  for (const key of ['paused','verified','closed','changed']) {
    const { s, data, repo, calls } = setup()
    if (key === 'paused') data['friendship/status'].paused = true
    if (key === 'verified') data['friendship/status'].authenticated = false
    if (key === 'closed') data['friendship/conversations'].items = []
    if (key === 'changed') s.stop = 'friendship/conversations'
    await assert.rejects(repo.send(id, '你好', cid))
    assert.ok(calls.every(c => c[1] === 'GET'))
  }
})

test('only received relationships can be accepted', async () => {
  const { calls, repo } = setup()
  await assert.rejects(repo.relate(id, 'accept', 'partner'))
  await repo.relate(id, 'accept', 'friendship')
  assert.deepEqual(calls.at(-1), ['friendship/relationships/' + id,'PUT',{ action: 'accept', kind: 'friendship' }])
})

test('outgoing message persists before sending and retries the same clientId after bad receipt', async () => {
  const { repo, calls, data, s } = setup()
  s.writable = false
  await assert.rejects(repo.send(id, '你好', cid))
  assert.ok(calls.every(c => c[1] === 'GET'))
  s.writable = true
  data[path] = { ...receipt, thread: mid }
  await assert.rejects(repo.send(id, '你好', cid))
  assert.equal(repo.local(id).pending.clientId, cid)
  data[path] = receipt
  await repo.send(id, '你好', mid)
  assert.deepEqual(calls.at(-1), [path,'POST',{ text:'你好', clientId: cid }])
  assert.equal(repo.local(id).pending, undefined)
  assert.equal(repo.local(id).messages.length, 1)
})

test('ack only after durable storage, redelivery merges, switched session cannot save or ack', async () => {
  const { repo, calls, s, store } = setup()
  s.writable = false
  await assert.rejects(repo.receive())
  assert.ok(calls.every(c => c[1] === 'GET'))
  s.writable = true
  s.fail = 'friendship/messages/ack'
  await assert.rejects(repo.receive())
  assert.equal(repo.local(id).messages.length, 1)
  s.fail = ''
  await repo.receive()
  assert.deepEqual(calls.at(-1), ['friendship/messages/ack', 'POST', { ids: [mid] }])
  assert.equal(repo.local(id).messages.length, 1)
  s.stop = 'friendship/messages/pending'
  store.clear()
  await assert.rejects(repo.receive())
  assert.equal(store.size, 0)
  assert.equal(calls.at(-1)[1], 'GET')
})

test('invitation replies recheck the same thread, pending proposal and exact revision', async () => {
  const { repo, calls, data } = setup()
  const c = data['friendship/conversations'].items[0]
  c.commonActivities = card.commonActivities
  const invite = { thread: id, id: mid, revision: 2, state: 'pending', mine: false, activity: 'run',
    at: Date.now() + 3600000, end: Date.now() + 5400000, place: '操场' }
  c.invitations = [invite]
  await assert.rejects(repo.respond(id, mid, 1, 'accept'))
  invite.mine = true
  await assert.rejects(repo.respond(id, mid, 2, 'accept'))
  invite.mine = false
  await repo.respond(id, mid, 2, 'decline')
  assert.deepEqual(calls.filter(c => c[1] !== 'GET'), [['friendship/invitations/' + mid, 'PUT',
    { action: 'decline', revision: 2 }]])
})

test('feedback, voluntary evidence and blocks are explicit disjoint writes', async () => {
  const { repo, calls } = setup()
  await assert.rejects(repo.feedback(id, 0, '建议', false))
  await repo.feedback(id, 4, '建议', false)
  await repo.safety(cid, '举报', '骚扰', '自愿提交')
  await repo.safety(cid, '拉黑', '未提交内容')
  assert.deepEqual(calls.filter(c => c[1] !== 'GET'), [
    ['friendship/feedback', 'POST', { matchId: id, rating: 4, comment: '建议', met: false }],
    ['friendship/reports', 'POST', { peer: cid, reason: '骚扰', evidence: '自愿提交' }],
    ['friendship/blocks/' + cid, 'PUT', { blocked: true }]
  ])
})

test('only stored incoming bodies may advance read position and expired entries never replace bodies', async () => {
  const { repo, data, calls } = setup()
  await assert.rejects(repo.markRead(id))
  await repo.receive()
  data['friendship/messages/pending'] = { messages: [], expired: [receipt] }
  await repo.receive()
  assert.equal(repo.local(id).messages[0].text, '好')
  await repo.markRead(id)
  assert.deepEqual(calls.at(-1), ['friendship/relationships/' + id, 'PUT', { action: 'read', lastId: mid }])
})

test('account switch after post or local receipt failure retains the original outbox', async () => {
  for (const changed of [true, false]) {
    const { s, repo } = setup()
    if (changed) s.stop = path
    else {
      const save = s.saveLocal
      s.saveLocal = (key, raw) => JSON.parse(raw).messages.length === 0 && save(key, raw)
    }
    await assert.rejects(repo.send(id, '你好', cid))
    s.active = true
    assert.equal(repo.local(id).pending.clientId, cid)
    assert.equal(repo.local(id).messages.length, 0)
  }
})

test('invalid conversation or partially stored batch must not be acknowledged', async () => {
  for (const invalid of [true, false]) {
    const { s, repo, calls, data } = setup()
    data['friendship/messages/pending'].messages.push({ ...receipt, id: cid, thread: invalid ? mid : id, text: '另一条' })
    const save = s.saveLocal
    s.saveLocal = (key, raw) => JSON.parse(raw).messages.length < 2 && save(key, raw)
    await assert.rejects(repo.receive())
    assert.ok(calls.every(c => c[1] === 'GET'))
  }
})

test('redelivery cannot silently replace an already stored message body', async () => {
  const { repo, calls, data } = setup()
  await repo.receive()
  data['friendship/messages/pending'].messages[0].text = '变更后的正文'
  await assert.rejects(repo.receive())
  assert.equal(repo.local(id).messages[0].text, '好')
  assert.equal(calls.filter(c => c[1] === 'POST').length, 1)
})

function planning() {
  const env = setup()
  const c = env.data['friendship/conversations'].items[0]
  c.commonActivities = card.commonActivities
  c.resultMode = 'partner'
  const at = Date.parse('2030-01-02T00:15:00+08:00')
  c.invitations = [{ id: mid, thread: id, revision: 2, activity: 'run', at, end: at + 3600000,
    place: '操场', state: 'accepted', mine: false }]
  env.data['friendship/status'].serverTime = Date.parse('2030-01-01T09:00:00+08:00')
  return { ...env, c, at }
}

test('new invitation uses Beijing future same-day times and only shared activities', async () => {
  const { repo, calls, at } = planning()
  const plan = Object.assign(new FriendPlan(cid, 'run'), { day: '2030-01-02', begin: '00:15', finish: '01:15', place: ' 操场 ' })
  for (const patch of [{ day: '2030-02-30' }, { day: '2030-01-01' }, { activity: 'other' }, { finish: '00:01' },
    { begin: '24:00' }, { place: '  ' }]) await assert.rejects(repo.plan(id, { ...plan, ...patch }))
  await repo.plan(id,plan)
  assert.deepEqual(calls.filter(c => c[1] !== 'GET'), [['friendship/invitations','POST',
    { id: cid, thread: id, activity: 'run', at, end: at + 3600000, place: '操场' }]])
})

test('edited invitation sends revision and time without changing the activity or tasks', async () => {
  const { repo, calls, c, at } = planning()
  const invite = (await repo.thread(id)).invites[0]
  const plan = new FriendPlan(mid, 'run', invite)
  assert.equal(plan.day, '2030-01-02')
  assert.equal(plan.begin, '00:15')
  plan.place = '东门'
  await repo.plan(id, plan)
  c.invitations[0].revision++
  await assert.rejects(repo.plan(id, plan))
  assert.deepEqual(calls.filter(c => c[1] !== 'GET'), [['friendship/invitations/' + mid, 'PUT',
    { action: 'edit', revision: 2, at, end: at + 3600000, place: '东门' }]])
})

test('explicit task import checks confirmation, end, revision, epoch and unique origin including trashed tasks', async () => {
  const { repo, s, c, calls, data } = planning()
  s.taskDocs = []
  s.taskEpoch = 5
  s.saveTasks = (docs, epoch) => { assert.equal(epoch, 5); s.taskDocs.push(...docs); return true }
  const invite = (await repo.thread(id)).invites[0]
  const add = () => repo.addTask(id, invite, 5, cid)
  await assert.rejects(repo.addTask(id, invite, 4, cid))
  c.invitations[0].state = 'pending'
  await assert.rejects(add())
  c.invitations[0].state = 'accepted'
  assert.equal(s.taskDocs.length, 0)
  assert.equal(await add(), true)
  assert.equal(s.taskDocs[0].origin, 'friend:' + mid)
  assert.equal(s.taskDocs[0].date, '2030-01-02')
  assert.match(s.taskDocs[0].title, /跑步.*00:15.*操场/)
  s.taskDocs[0].removed = 1
  assert.equal(await add(), false)
  c.invitations[0].revision++
  await assert.rejects(add())
  c.invitations[0].revision--
  data['friendship/status'].serverTime = c.invitations[0].end
  await assert.rejects(add())
  assert.equal(s.taskDocs.length, 1)
  assert.ok(calls.every(c => c[1] === 'GET'))
})

test('unblocking checks the current list and uses only the public ID', async () => {
  const { repo, calls, data } = setup()
  data['friendship/blocks'] = { items: [peer] }
  assert.deepEqual(await repo.blocks(), [{ publicId: cid, nickname: peer.nickname }])
  await assert.rejects(repo.unblock(mid))
  await repo.unblock(cid)
  assert.deepEqual(calls.filter(c => c[1] === 'PUT'), [['friendship/blocks/' + cid, 'PUT', { blocked: false }]])
})

test('lost authorization, a failed task store or account change cannot be reported as successful import', async () => {
  for (const failure of ['paused', 'storage', 'session']) {
    const { repo, s, data } = planning()
    const invite = (await repo.thread(id)).invites[0]
    s.taskEpoch = 7
    s.taskDocs = []
    let writes = 0
    s.saveTasks = () => { writes++; return false }
    if (failure === 'session') s.stop = 'friendship/conversations'
    if (failure === 'paused') data['friendship/status'].paused = true
    await assert.rejects(repo.addTask(id, invite, 7, cid))
    assert.equal(writes, failure === 'storage' ? 1 : 0)
  }
})

test('declined or stale invitations and friendship-only matches are not editable', async () => {
  const { repo, c, calls } = planning()
  const invite = (await repo.thread(id)).invites[0]
  const plan = new FriendPlan(mid, 'run', invite)
  c.invitations[0].state = 'declined'
  await assert.rejects(repo.plan(id, plan))
  c.resultMode = 'friendship'
  const draft = new FriendPlan(cid, 'run', undefined, invite.at)
  draft.place = '操场'
  await assert.rejects(repo.plan(id, draft))
  assert.ok(calls.every(c => c[1] === 'GET'))
})
