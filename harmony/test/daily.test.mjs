import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/DailyData.ets', import.meta.url), 'utf8'))
const { loadDailyCard, dailySections, dailyTabs, validDailyLink, dailySync, changeFavorite, readLatest, readFavorites, updateDailyCard } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))

const date = '2026-12-25'
const reader = { date, readDate: null, subscribed: true, ready: true }
const story = { id: 'one', title: '模型', section: '行业动态', source: '示例', summary: '摘要', url: '', original: '' }
const report = { date, title: story.title, summary: '导读', url: 'https://aihot.news/daily', items: [story] }
function session(status = reader) {
  return {
    account: {}, signedIn: true, demo: false, calls: [], local: {}, rows: [],
    readLocal(key) { return this.local[key] || '' },
    saveLocal(key, value) { this.local[key] = value; return true },
    replace(name, rows) { assert.equal(name, 'AI 日报'); this.rows = rows },
    async api(path, method = 'GET', body = '') {
      this.calls.push([path, method, body])
      if (path === 'ai-daily/latest') return JSON.stringify({ state: 'ready', report })
      if (path.startsWith('ai-daily/favorites/')) return '{"ok":true}'
      if (path === 'ai-daily/read') return JSON.stringify({ ...status, readDate: JSON.parse(body).date })
      return JSON.stringify(status)
    }
  }
}

test('home is read-only and fetches latest only for confirmed unread subscriptions', async () => {
  for (const change of [{ subscribed: false }, { date: null }, { ready: false }, { readDate: date }]) {
    const s = session({ ...reader, ...change })
    await loadDailyCard(s)
    assert.deepEqual(s.rows, [])
    assert.deepEqual(s.calls, [['ai-daily/subscription', 'GET', '']])
  }
  const s = session()
  await loadDailyCard(s)
  assert.deepEqual(s.rows, ['模型|导读'])
  assert.deepEqual(s.calls.at(-1), ['ai-daily/latest', 'GET', ''])
  for (const change of [{ demo: true }, { account: undefined }]) {
    const other = Object.assign(session(), change)
    await loadDailyCard(other)
    assert.equal(other.calls.length, 0)
  }
})

test('only an explicit finish queues progress and later checks retry that issue for the same user', async () => {
  const s = session()
  const online = s.api
  s.api = async () => { throw Error('offline') }
  await assert.rejects(dailySync(s, date))
  s.api = online
  await loadDailyCard(s)
  assert.deepEqual(s.calls, [['ai-daily/read', 'PUT', JSON.stringify({ date })]])
  assert.deepEqual(s.rows, [])
  await dailySync(s, '', false)
  assert.deepEqual(s.calls.at(-1), ['ai-daily/subscription', 'PUT', '{"subscribed":false}'])
})

test('a changed identity never receives an old response or a subsequent operation', async () => {
  const s = session()
  const online = s.api
  s.api = async (...args) => { s.account = {}; return online.apply(s, args) }
  await loadDailyCard(s)
  assert.equal(s.calls.length, 1)
  assert.deepEqual(s.rows, [])
})

test('lead reuses its bookmark id and keeps distinct entries by section, including highlights', () => {
  const issue = { ...report, items: [story, { ...story, section: '今日看点' }, { ...story, section: '其他', id: 'two' }] }
  assert.deepEqual(dailySections(issue, '头条').map(v => v.id), ['one', 'two'])
  assert.equal(dailySections(issue, '头条')[0].summary, '导读')
  assert.deepEqual(dailySections(issue, '行业动态'), [story])
  assert.equal(dailySections({ ...report, items: [] }, '头条')[0].id, '')
  assert.equal(dailyTabs('头条,头条').length, 6)
  const order = dailyTabs('').reverse()
  assert.deepEqual(dailyTabs(order.join(',')), order)
})

test('withdrawn bookmarks expose no previous content and mutations send only alphanumeric ids', async () => {
  const s = session()
  const [hidden] = readFavorites(JSON.stringify({ items: [{ ...story, withdrawn: true }] }))
  assert.equal(hidden.title, '原内容已撤回')
  assert.equal(hidden.original, '')
  assert.equal(hidden.summary, '')
  await changeFavorite(s, story.id, true)
  await changeFavorite(s, story.id, false)
  await assert.rejects(changeFavorite(s, '../bad', true))
  assert.deepEqual(s.calls, [['ai-daily/favorites/one', 'PUT', ''], ['ai-daily/favorites/one', 'DELETE', '']])
})

test('stale editions and unsafe external links are not presented', () => {
  for (const state of ['disabled', 'pending', 'failed']) {
    assert.ok(!readLatest(JSON.stringify({ state, report })).report)
  }
  assert.ok(validDailyLink('https://aihot.news:443/daily/2026-12-25'))
  for (const url of ['http://example.org', 'javascript:alert(1)', 'https://user@example.org', 'https://example.org:5000',
    'https://example.org\\@other.org', 'intent://example.org']) assert.ok(!validDailyLink(url))
})

test('late home responses cannot restore a card already dismissed by the reader', async () => {
  const s = session()
  const gate = Promise.withResolvers()
  const started = Promise.withResolvers()
  const api = s.api
  s.api = async (path, ...args) => {
    if (path === 'ai-daily/latest') {
      started.resolve()
      await gate.promise
    }
    return api.call(s, path, ...args)
  }
  const home = loadDailyCard(s)
  await started.promise
  const status = await dailySync(s, date)
  updateDailyCard(s, status, report)
  gate.resolve()
  await home
  assert.deepEqual(s.rows, [])
})

test('an older pending issue cannot hide a newer edition, even if the headline changed', async () => {
  const s = session()
  const status = await dailySync(s, '2026-12-24')
  const edited = { ...report, title: '更新|标题', summary: '更新|摘要' }
  updateDailyCard(s, status, edited)
  assert.deepEqual(s.rows, ['更新｜标题|更新｜摘要'])
  const corrected = readLatest(JSON.stringify({ state: 'ready', report: edited }))
  assert.equal(corrected.report.title, edited.title)
})

test('a reader change during pending upload does not update the new subscription', async () => {
  const s = session()
  const online = s.api
  s.api = async (...args) => { s.account = {}; return online.apply(s, args) }
  await assert.rejects(dailySync(s, date, true))
  assert.deepEqual(s.calls, [['ai-daily/read', 'PUT', JSON.stringify({ date })]])
})
