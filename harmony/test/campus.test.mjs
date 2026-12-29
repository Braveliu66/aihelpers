import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/Feed.ets', import.meta.url), 'utf8'))
const { articlePath, readFeed, readDetail, sourceHint } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))

const id = '00000000-0000-0000-0000-000000000001'
const next = '00000000-0000-0000-0000-000000000002'
const article = { id, revision: 2, channel: 'job', site: 'employment', title: '招聘',
  publishedAt: '2026-12-31T16:15:00Z', publisher: null, summary: '摘要',
  facts: { positions: ['开发', '测试'], degrees: '本科' } }

test('job search escapes query and keeps its channel and cursor', () => {
  const path = articlePath(true, 'job', ' C++ & ? ', true, next)
  assert.equal(path, 'campus/articles?site=employment&activeOnly=true&channel=job&q=C%2B%2B%20%26%20%3F&cursor=' + next)
  assert.equal(articlePath(false, '', '  ', true, ''), 'campus/articles?site=today&activeOnly=false')
  assert.throws(() => articlePath(true, '', '', true, '../invalid'))
})
test('metadata, arrays and Beijing date survive paging, overlapping ids display once', () => {
  const page = readFeed(JSON.stringify({ items: [article], nextCursor: next }), [])
  assert.equal(page.items[0].date, '2027-01-01')
  assert.equal(page.items[0].facts[0].value, '开发 · 测试')
  assert.equal(page.nextCursor, next)
  assert.equal(readFeed(JSON.stringify({ items: [article], nextCursor: null }), page.items).items.length, 1)
  assert.throws(() => readFeed('{}', []))
})
test('article detail checks identity and prioritizes public body with line breaks', () => {
  assert.equal(readDetail(JSON.stringify({ ...article, body: '段一\n段二' }), id).body, '段一\n段二')
  assert.equal(readDetail(JSON.stringify(article), id).body, '摘要')
  assert.throws(() => readDetail(JSON.stringify(article), next))
})
test('unavailable sources are distinct from empty results and scoped by channel', () => {
  const data = JSON.stringify({ items: [{ channel: 'job', state: 'disabled' }, { channel: 'lecture', state: 'failed' }] })
  assert.equal(sourceHint(data, true, ''), '就业信息 · 未启用')
  assert.equal(sourceHint(data, false, 'notice'), '')
  assert.equal(sourceHint(data, false, 'lecture'), '学术讲座 · 更新失败，显示上次内容')
})
