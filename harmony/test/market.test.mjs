import { test } from 'node:test'
import { runInNewContext } from 'node:vm'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/MarketData.ets', import.meta.url), 'utf8'))
const { MarketFilter, cents, marketPrice, marketTime, marketGroups, marketHeading, readMarket, marketScope, readGoods,
  marketMeeting, marketInvitation, marketFavorite, pendingPage, TradeActions, tradeHistory, contactThread } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
const id = n => '00000000-0000-0000-0000-' + String(n).padStart(12, '0')
const now = Date.parse('2026-12-31T16:02:03Z')
const me = { id: id(1), name: '测试', school: '甲校', label: '本校学生', student: true }
const seller = { ...me, id: id(2) }
const book = { id: id(3), title: '英语教材', description: 'PDF', category: '教材', price: 250, seller,
  createdAt: now - 1, place: '校门', condition: '全新', scope: 'campus', favorite: false }
const thread = { id: id(4), item: book.id, peer: seller, mode: 'normal', blocked: false, state: 'accepted',
  lastAt: now, lastId: id(11), unread: 2, selling: true, folded: false }
function session() {
  return {
    account: {}, calls: [], local: {},
    readLocal(k) { return this.local[k] || '' },
    saveLocal(k, value, k2, value2) { this.local[k] = value; if (k2) this.local[k2] = value2; return true },
    async api(path, method = 'GET', body = '') {
      this.calls.push([path, method, body])
      if (path === 'market/inbox') return JSON.stringify({ me, threads: [thread], schoolsReady: true, relations: [] })
      if (path.startsWith('market/items?')) return JSON.stringify({ items: [book] })
      if (path === 'market/action') return '{"ok":true}'
      const message = { id: id(11), thread: thread.id, text: '示例', at: now }
      return JSON.stringify({ messages: [message, message], partial: false, more: true })
    }
  }
}

test('the first market visit requires a tap before server profile initialization; no automatic delivery', async () => {
  const s = session()
  assert.equal(await readMarket(s, false), undefined)
  assert.equal(s.calls.length, 0)
  assert.deepEqual((await readMarket(s, true)).me, me)
  assert.equal((await readMarket(s, false)).threads.length, 1)
  assert.deepEqual(s.calls.map(c => c[0]), ['market/inbox', 'market/inbox'])
  assert.ok(s.calls.every(c => c[1] === 'GET'))
})

test('market permissions follow the market profile even for temporary access', () => {
  assert.equal(marketScope({ ...me, temporary: true }, ''), 'campus')
  assert.equal(marketScope({ ...me, student: false }, 'mine'), 'city')
  assert.equal(marketScope({ ...me, student: false }, 'favorites'), 'favorites')
  assert.equal(marketScope(me, 'unknown'), 'campus')
})

test('exact prices and Beijing timestamps agree with Android', () => {
  assert.equal(cents('1.09'), 109)
  assert.equal(cents('0'), 0)
  assert.equal(marketPrice(120), '1.2')
  assert.equal(marketPrice(999999999), '9999999.99')
  assert.equal(marketTime(now), '2027-01-01 00:02')
  for (const value of ['1e3', '0.009', '10000000', '', '-5']) assert.equal(cents(value), -1)
})

test('combine school, price, category, condition, text, recency and sort without changing input', () => {
  const other = { ...book, price: 100 }
  const items = [book, other, { ...book, price: 251 }, { ...book, category: '数码' }, { ...book, seller: { school: '乙校' } },
    { ...book, createdAt: now - 86400001 }, { ...book, place: '图书馆' }, { ...book, condition: '需维修' }]
  const f = Object.assign(new MarketFilter(), { term: '校门', school: '甲校', period: 1, max: '2.50',
    category: '教材', condition: '全新', sort: 1 })
  assert.deepEqual(f.apply(items, now), [other, book])
  assert.equal(items[0], book)
  f.min = '2.51'
  assert.equal(f.valid(), false)
  assert.deepEqual(f.apply(items, now), [])
  assert.deepEqual(Object.assign(new MarketFilter(), { term: ' pdf ' }).apply([book], now), [book])
})

test('only a user favorite operation posts; item and image identifiers cannot inject paths', async () => {
  const s = session()
  assert.deepEqual(await readGoods(s, 'campus'), [book])
  await marketFavorite(s, book.id, true)
  assert.deepEqual(s.calls, [['market/items?scope=campus', 'GET', ''],
    ['market/action', 'POST', JSON.stringify({ op: 'favorite', item: book.id, favorite: true })]])
  await assert.rejects(marketFavorite(s, '../bad', true))
  await assert.rejects(readGoods(s, 'city&scope=mine'))
  assert.equal(s.calls.length, 2)
  s.api = async () => JSON.stringify({ items: [{ ...book, id: '../bad', photo: true }] })
  await assert.rejects(readGoods(s, 'campus'))
})

test('message groups hide blocked, muted and closed contacts, order by last visible item, keep requests distinct', () => {
  const sold = { ...thread, item: id(5), ended: 'sold', lastAt: now + 1, selling: false, folded: true, unread: 0 }
  const groups = marketGroups([thread, sold, { ...thread, id: id(6), lastAt: 1 }, { ...thread, mode: 'mute' },
    { ...thread, blocked: true }, { ...thread, state: 'pending' }, { ...thread, state: 'closed' }], 0)
  assert.deepEqual(groups.map(g => g.length), [1, 2])
  assert.equal(marketHeading(groups[0][0]), '已售出 · 测试')
  assert.deepEqual(marketGroups([thread, sold], 1), [[sold]])
  assert.deepEqual(marketGroups([thread, sold], 3), [[thread]])
})

test('explicit pending preview is paginated by thread, deduplicated and never sends a receipt', async () => {
  const s = session()
  const page = await pendingPage(s, thread, id(10))
  assert.equal(page.messages.length, 1)
  assert.equal(page.more, true)
  assert.deepEqual(s.calls, [['market/inbox', 'GET', ''],
    ['market/pending?images=true&thread=' + thread.id + '&after=' + id(10), 'GET', '']])
  await assert.rejects(pendingPage(s, { ...thread, mode: 'mute' }, ''))
  await assert.rejects(pendingPage(s, thread, 'bad'))
  assert.equal(s.calls.length, 2)
  const online = s.api
  s.api = async path => path === 'market/inbox' ? online.call(s, path) : JSON.stringify({ messages: [{ thread: id(99), text: '示例', id: id(12) }] })
  await assert.rejects(pendingPage(s, thread, ''))
})

test('a late first-visit response cannot consent for a newly active account', async () => {
  const s = session()
  const original = s.api
  s.api = async (...args) => {
    const reply = await original.apply(s, args)
    s.account = {}
    return reply
  }
  await assert.rejects(readMarket(s, true))
  assert.deepEqual(s.local, {})
  assert.equal(await readMarket(s, false), undefined)
  assert.deepEqual(s.calls, [['market/inbox', 'GET', '']])
})

test('market writes including favorite share one transport outside the UI', async () => {
  const s = session()
  await marketFavorite(s, book.id, false)
  assert.deepEqual(JSON.parse(s.calls[0][2]), { op: 'favorite', item: book.id, favorite: false })
  for (const file of ['Market', 'MarketInbox', 'MarketComposer']) {
    const ui = readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
    assert.doesNotMatch(ui, /\.api\(|market\/action|\.saveLocal\(/)
  }
  assert.equal((source.match(/market\/action/g) || []).length, 1)
})

test('hidden contacts are excluded before any UI counts or opens the mailbox', async () => {
  const s = session()
  s.api = async () => JSON.stringify({ me, threads: [thread, { ...thread, mode: 'mute' },
    { ...thread, state: 'closed' }, { ...thread, blocked: true }], schoolsReady: true, relations: [] })
  assert.deepEqual((await readMarket(s, true)).threads, [thread])
})

test('a stale thread is rechecked before preview, including when another device has muted its peer', async () => {
  const s = session()
  for (const change of [{ mode: 'mute' }, { blocked: true }, { state: 'closed' }, { item: id(90) }]) {
    const seen = []
    s.api = async path => {
      seen.push(path)
      return JSON.stringify({ me, threads: [{ ...thread, ...change }] })
    }
    await assert.rejects(pendingPage(s, thread, ''))
    assert.deepEqual(seen, ['market/inbox'])
  }
})

test('closing a preview or switching users during revalidation stops the message request', async () => {
  const s = session()
  await assert.rejects(pendingPage(s, thread, '', () => false))
  const api = s.api
  s.api = async (...args) => {
    const result = await api.apply(s, args)
    s.account = {}
    return result
  }
  await assert.rejects(pendingPage(s, thread, ''))
  assert.deepEqual(s.calls.map(call => call[0]), ['market/inbox', 'market/inbox'])
})

function channel(row = thread) {
  const s = session()
  s.post = []
  s.row = row
  s.reply = { ok: true, thread: thread.id, id: id(66), at: now }
  s.api = async (path, method, body) => {
    if (path === 'market/inbox') return JSON.stringify({ me, threads: [s.row], relations: [] })
    if (path === 'market/items?scope=campus') return JSON.stringify({ items: s.stock ?? [book] })
    assert.equal(path, 'market/action')
    assert.equal(method, 'POST')
    s.post.push(JSON.parse(body))
    if (s.fail) throw new Error('network')
    return JSON.stringify(s.reply)
  }
  return s
}

test('seller contact checks reservations and identity, handles existing thread without inventing a sent message', async () => {
  const s = channel()
  const a = new TradeActions(s, me.id)
  assert.equal(contactThread([thread], book), undefined)
  const buying = { ...thread, selling: false }
  assert.equal(contactThread([buying], book), buying)
  await assert.rejects(a.send('hi', id(10), undefined, { ...book, reserved: true }))
  await assert.rejects(a.send('hi', id(10), undefined, { ...book, seller: me }))
  s.reply = { ok: true, thread: thread.id }
  const result = await a.send(' hi ', id(10), undefined, book)
  assert.equal(result.id, undefined)
  assert.deepEqual(s.post, [{ op: 'ask', item: book.id, text: 'hi', clientId: id(10) }])
  assert.deepEqual(tradeHistory(s, me.id, thread.id), [])
})

test('a confirmed message is saved once, retry survives reopening and uses original id and body', async () => {
  const s = channel()
  const a = new TradeActions(s, me.id)
  s.fail = true
  await assert.rejects(a.send(' hello ', id(10), thread))
  assert.deepEqual(s.post, [{ op: 'send', thread: thread.id, text: 'hello', clientId: id(10) }])
  const b = new TradeActions(s, me.id)
  assert.equal(b.draft(thread.id), 'hello')
  await assert.rejects(b.send('changed', id(11), thread))
  s.fail = false
  await b.send('hello', id(12), thread)
  assert.deepEqual(s.post, [s.post[0], s.post[0]])
  assert.equal(b.draft(thread.id), '')
  assert.equal(tradeHistory(s, me.id, thread.id)[0].text, 'hello')
  assert.deepEqual(tradeHistory(s, id(22), thread.id), [])
})

test('prevent concurrent sends, malformed replies, failed storage, permission and account changes', async () => {
  const s = channel()
  const a = new TradeActions(s, me.id)
  for (const text of ['   ', 'x'.repeat(1001), '\0hi']) await assert.rejects(a.send(text, id(10), thread))
  for (const patch of [{ mode: 'mute' }, { blocked: true }, { state: 'pending' }, { peer: me }]) {
    s.row = { ...thread, ...patch }
    await assert.rejects(a.send('hi', id(10), thread))
  }
  s.row = thread
  const save = s.saveLocal
  s.saveLocal = () => false
  await assert.rejects(a.send('hi', id(10), thread))
  s.saveLocal = save
  assert.equal(s.post.length, 0)
  s.reply.thread = id(88)
  const first = a.send('hi', id(10), thread)
  await assert.rejects(a.send('hi', id(11), thread))
  await assert.rejects(first)
  assert.deepEqual(tradeHistory(s, me.id, thread.id), [])
  s.account = {}
  await assert.rejects(a.send('hi', id(10), thread))
  assert.equal(s.post.length, 1)
})

test('respond only to visible seller requests, read and finish are explicit with a current cursor', async () => {
  const pending = { ...thread, state: 'pending' }
  const s = channel(pending)
  const a = new TradeActions(s, me.id)
  await assert.rejects(a.act('accept', { ...pending, selling: false }))
  await assert.rejects(a.act('ack', pending))
  await a.act('accept', pending)
  await a.act('ignore', pending)
  s.row = thread
  await assert.rejects(a.act('read', { ...thread, lastId: id(6) }))
  await a.act('read', thread)
  await a.act('finish', thread)
  assert.deepEqual(s.post, [{ op: 'accept', thread: thread.id }, { op: 'ignore', thread: thread.id },
    { op: 'read', thread: thread.id, lastId: thread.lastId }, { op: 'finish', item: book.id, lastId: thread.lastId }])
})

test('a photo can only be sent alone to an accepted contact and is recovered from this account', async () => {
  const s = channel()
  const a = new TradeActions(s, me.id)
  const photo = '/9j/AA=='
  await assert.rejects(a.send('', id(1), undefined, book, photo))
  await assert.rejects(a.send('caption', id(1), thread, undefined, photo))
  await a.send('', id(1), thread, undefined, photo)
  assert.deepEqual(s.post, [{ op: 'send', thread: thread.id, clientId: id(1), photo }])
  assert.equal(tradeHistory(s, me.id, thread.id)[0].photo, photo)
})

test('only an explicit receipt archives the displayed page before acknowledgement, even after failed writes', async () => {
  const s = channel()
  const a = new TradeActions(s, me.id)
  const page = [{ id: id(1), thread: thread.id, text: 'hi', at: now },
    { id: id(2), thread: thread.id, text: '[图片]', photo: '/9j/AA==', at: now + 1 }]
  await assert.rejects(a.receive(thread, [{ ...page[0], thread: id(22) }]))
  const save = s.saveLocal
  s.saveLocal = () => false
  await assert.rejects(a.receive(thread, page))
  s.saveLocal = save
  assert.deepEqual(s.post, [])
  await a.receive(thread, page)
  assert.deepEqual(s.post, [{ op: 'ack', ids: [id(1), id(2)] }])
  assert.equal(tradeHistory(s, me.id, thread.id)[1].photo, page[1].photo)
})

test('changing account during validation or POST does not write into the new account', async () => {
  for (const at of ['market/inbox', 'market/action']) {
    const s = channel()
    const a = new TradeActions(s, me.id)
    const api = s.api
    s.api = async (...args) => {
      const reply = await api(...args)
      if (args[0] === at) { s.account = {}; s.local = {} }
      return reply
    }
    await assert.rejects(a.send('original', id(10), thread))
    assert.equal(s.post.length, at === 'market/inbox' ? 0 : 1)
    assert.deepEqual(s.local, {})
  }
})

test('an old item page cannot contact a seller muted elsewhere or a different account profile', async () => {
  for (const box of [{ me, relations: [{ peer: seller, mode: 'mute' }], threads: [] },
    { me: seller, relations: [], threads: [] }, { me, relations: [], threads: [{ ...thread, blocked: true }] }]) {
    const s = channel()
    const api = s.api
    s.api = async (...args) => args[0] === 'market/inbox' ? JSON.stringify(box) : api(...args)
    await assert.rejects(new TradeActions(s, me.id).send('hi', id(1), undefined, book))
    assert.equal(s.post.length, 0)
  }
})

test('Beijing meeting picker checks actual calendar days, future minutes and trimmed place', () => {
  assert.equal(marketMeeting('2027-01-01 00:03', ' 校门 ', now), '2027-01-01 00:03 · 校门')
  assert.equal(marketMeeting('2028-02-29 23:59', '校门', now), '2028-02-29 23:59 · 校门')
  for (const when of ['2027-01-01 00:02', '2027-02-29 00:01', '2027-12-29 24:10', 'bad']) {
    assert.equal(marketMeeting(when, '校门', now), '')
  }
  for (const place of [' ', '啊'.repeat(81), 'a\nb']) assert.equal(marketMeeting('2027-01-02 12:00', place, now), '')
})

test('only latest incoming invitation may be answered while the item is active', async () => {
  const detail = '2027-01-01 00:03 · 校门'
  const invitation = { id: thread.lastId, thread: thread.id, text: '面交邀请 · ' + detail, at: now }
  assert.equal(marketInvitation(thread, invitation, now), detail)
  for (const change of [{ mine: true }, { id: id(50) }, { thread: id(20) }, { text: '面交邀请 · 假消息' }]) {
    assert.equal(marketInvitation(thread, { ...invitation, ...change }, now), '')
  }
  assert.equal(marketInvitation({ ...thread, ended: 'sold' }, invitation, now), '')
  const s = channel({ ...thread, lastId: id(21) })
  await assert.rejects(new TradeActions(s, me.id).send('确认面交 · ' + detail, id(9), thread))
  s.row = { ...thread, ended: 'sold' }
  await assert.rejects(new TradeActions(s, me.id).send('面交邀请 · ' + detail, id(9), thread))
  assert.deepEqual(s.post, [])
})

test('chat details resolve only the current seller listing, stop on closed contact or account change', async () => {
  const s = session()
  const buying = { ...thread, selling: false }
  const api = s.api
  s.api = async path => path === 'market/inbox' ? JSON.stringify({ me, threads: [buying] }) : api.call(s, path)
  const actions = new TradeActions(s, me.id)
  assert.deepEqual(await actions.item(buying), book)
  await assert.rejects(actions.item(thread))
  s.api = async path => {
    if (path === 'market/inbox') return JSON.stringify({ me, threads: [buying] })
    s.account = {}
    return JSON.stringify({ items: [book] })
  }
  await assert.rejects(actions.item(buying))
})

test('report and relationship changes bind exactly one current target to explicit user action', async () => {
  const s = session()
  const a = new TradeActions(s, me.id)
  await a.moderate('reportItem', seller, 'normal', ' 描述问题 ', book)
  await a.moderate('report', seller, 'normal', ' 骚扰 ', undefined, thread)
  await a.moderate('mute', seller, 'normal', '', undefined, thread)
  const posted = s.calls.filter(c => c[1] === 'POST').map(c => JSON.parse(c[2]))
  assert.deepEqual(posted, [{ op: 'report', item: book.id, reason: '描述问题' },
    { op: 'report', peer: seller.id, reason: '骚扰' }, { op: 'relation', peer: seller.id, mode: 'mute' }])
  for (const reason of ['', 'a'.repeat(301)]) await assert.rejects(a.moderate('report', seller, 'normal', reason, book))
  await assert.rejects(a.moderate('block', me, 'normal', '', book))
  await assert.rejects(a.moderate('normal', seller, 'mute', ''))
  await assert.rejects(a.moderate('mute', seller, 'normal', '', { ...book, id: id(98) }))
  assert.equal(s.calls.filter(c => c[1] === 'POST').length, 3)
})

test('muted peers can be unmuted only when the fresh directory still matches', async () => {
  const s = channel()
  const api = s.api
  s.api = async (...args) => args[0] === 'market/inbox' ?
    JSON.stringify({me, threads: [], relations: [{peer: seller, mode: 'mute'}]}) : api(...args)
  const a = new TradeActions(s, me.id)
  await assert.rejects(a.moderate('normal', seller, 'block', ''))
  await a.moderate('normal', seller, 'mute', '')
  assert.deepEqual(s.post, [{op: 'relation', peer: seller.id, mode: 'normal'}])
})

test('stale item removal, reservation or seller change blocks a new request before saving a draft', async () => {
  const s = channel()
  for (const stock of [[], [{...book, reserved: true}], [{...book, seller: me}]]) {
    s.stock = stock
    await assert.rejects(new TradeActions(s, me.id).send('你好', id(1), undefined, book))
  }
  assert.deepEqual(s.local, {})
  assert.deepEqual(s.post, [])
})

test('restricted chat records stay separate from visible groups and unread counts', async () => {
  const s = session()
  const muted = { ...thread, id: id(6), mode: 'mute' }
  const blocked = { ...thread, id: id(7), blocked: true }
  s.api = async () => JSON.stringify({ me, threads: [thread, muted, blocked, {...thread, state:'closed'}], relations: [] })
  const box = await readMarket(s, true)
  assert.deepEqual(box.threads, [thread])
  assert.deepEqual(box.restricted, [muted, blocked])
  assert.deepEqual(marketGroups(box.restricted, 0), [])
})

test('preview verifies expected market profile before fetching a single message', async () => {
  const s = session()
  await assert.rejects(pendingPage(s, thread, '', () => true, seller.id))
  assert.deepEqual(s.calls.map(c => c[0]), ['market/inbox'])
})

test('a storage layer accepting a write without retaining its body cannot acknowledge a page', async () => {
  const s = channel()
  s.saveLocal = () => true
  await assert.rejects(new TradeActions(s, me.id).receive(thread, [{ id: id(1), thread: thread.id, text: 'hi', at: now }]))
  assert.equal(s.post.length, 0)
})

test('advanced filters use an independent draft and count the price range once', () => {
  const original = Object.assign(new MarketFilter(), { category: '教材', term: '校门', min: '1', max: '2' })
  const draft = original.copy()
  assert.equal(draft.count(), 1)
  assert.equal(draft.category, '教材')
  assert.equal(draft.term, '校门')
  Object.assign(draft, { period: 1, sort: 2, condition: '全新', school: '甲校', max: '0' })
  assert.equal(draft.count(), 5)
  assert.equal(draft.valid(), false)
  assert.equal(original.count(), 1)
  assert.equal(original.valid(), true)
})

const composerSource = readFileSync(new URL('../entry/src/main/ets/MarketComposer.ets', import.meta.url), 'utf8')
const composerMethods = stripTypeScriptTypes('class Composer {\n' + composerSource.slice(
  composerSource.indexOf('  aboutToAppear()'), composerSource.indexOf('  @Builder')) + '\n}')
function composer(s) {
  const Composer = runInNewContext(composerMethods + '\nComposer', {
    TradeActions, util: { generateRandomUUID: () => id(77) }
  })
  const view = Object.assign(new Composer(), {
    s, me: me.id, row: thread, sent() { this.confirmed = true }, confirmed: false
  })
  view.aboutToAppear()
  return view
}

test('meeting quick actions never auto-send, preserve unsent input, and post once even on a double tap', async () => {
  const s = channel()
  const view = composer(s)
  view.text = '草稿'
  assert.deepEqual(s.post, [])
  const invite = '面交邀请 · 2028-02-29 23:59 · 校门'
  await Promise.all([view.submit(invite), view.submit(invite)])
  assert.deepEqual(s.post, [{op: 'send', thread: thread.id, text: invite, clientId: id(77)}])
  assert.equal(view.text, '草稿')
  assert.equal(view.confirmed, true)
  view.aboutToDisappear()
  await view.submit(invite)
  assert.equal(s.post.length, 1)
})

test('a failed meeting quick reply remains an explicit retry, including after reopening', async () => {
  const s = channel()
  s.fail = true
  const view = composer(s)
  const reply = '这个安排不方便，暂不接受面交邀请。'
  await view.submit(reply)
  assert.equal(view.retry, true)
  view.aboutToDisappear()
  const restored = composer(s)
  assert.equal(restored.text, reply)
  assert.equal(s.post.length, 1)
  s.fail = false
  await restored.submit()
  assert.deepEqual(s.post, [s.post[0], s.post[0]])
})
