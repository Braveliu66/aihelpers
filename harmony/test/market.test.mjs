import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/MarketData.ets', import.meta.url), 'utf8'))
const { MarketFilter, cents, marketPrice, marketTime, marketGroups, marketHeading, readMarket, marketScope, readGoods,
  marketFavorite, pendingPage } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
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
    saveLocal(k, value) { this.local[k] = value; return true },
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

test('the only market action in this client is the explicit favorite or unfavorite request', async () => {
  const s = session()
  await marketFavorite(s, book.id, false)
  assert.deepEqual(JSON.parse(s.calls[0][2]), { op: 'favorite', item: book.id, favorite: false })
  for (const file of ['Market', 'MarketInbox']) {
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
