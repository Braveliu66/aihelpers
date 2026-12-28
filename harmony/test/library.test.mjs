import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/LibraryData.ets', import.meta.url), 'utf8'))
const { normalise, searchLibrary, loadLibrary, saveItem, modifyItem, snippet } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
const host = value => new URL(value).hostname
const note = { id: '00000000-0000-4000-8000-000000000001', kind: 'note', title: '微积分', tags: '高数 期中',
  note: '前言\n函数与极限', url: '', deleted: false, favorite: true }
const link = { ...note, id: '00000000-0000-4000-8000-000000000002',
  title: '公开课', kind: 'link', url: 'https://example.org/course', note: '复习', favorite: false }

test('default title comes from first line or website hostname and Android length rules apply', () => {
  assert.equal(normalise({ ...note, title: '  ' }, host).title, '前言')
  assert.equal(normalise({ ...link, title: '' }, host).title, 'example.org')
  assert.throws(() => normalise({ ...note, title: '', note: ' ' }, host))
  assert.throws(() => normalise({ ...note, note: 'x'.repeat(32001) }, host))
  assert.throws(() => normalise({ ...note, tags: 'x'.repeat(301) }, host))
})

test('links restrict scheme, host, credentials and port without any network request', () => {
  for (const url of ['bad', 'https://', 'file:///D:/notes', 'javascript:alert(0)', 'https://a:b@example.org',
    'http://@example.org', 'https://example.org:65536', 'https:///wrong', 'https://space here', 'https://a\\b']) {
    assert.throws(() => normalise({ ...link, url }, host), url)
  }
  assert.equal(normalise({ ...link, url: '  http://localhost:8080/path?q=a  ' }, host).url, 'http://localhost:8080/path?q=a')
})

test('keywords combine across fields and tags, excerpts show the match', () => {
  const items = [note, link]
  assert.deepEqual(searchLibrary(items, '微  期中 极限', '全部'), [note])
  assert.deepEqual(searchLibrary(items, 'EXAMPLE 复习', '链接'), [link])
  assert.deepEqual(searchLibrary(items, '期中', '笔记'), [note])
  assert.deepEqual(searchLibrary(items, '微 example', '全部'), [])
  assert.match(snippet({ ...note, note: 'a'.repeat(200) + '期末' }, '微积分 期末'), /期末/)
})

test('trash excludes even favorites from ordinary queries, restoring preserves edits', () => {
  const removed = modifyItem(note, 'trash')
  for (const filter of ['全部', '收藏', '笔记']) assert.deepEqual(searchLibrary([removed], '', filter), [])
  assert.deepEqual(searchLibrary([removed], '高数', '回收站'), [removed])
  assert.deepEqual(modifyItem(removed, 'restore'), note)
  assert.equal(modifyItem(note, 'favorite').favorite, false)
  assert.equal(note.deleted, false)
})

test('writing index and item together preserves independent notes and rejects stale edits', () => {
  const data = new Map()
  const read = key => data.get(key) ?? ''
  const write = (key, value, key2, value2) => { data.set(key, value); data.set(key2, value2); return true }
  const first = saveItem([], note, read, write)
  const both = saveItem(first, link, read, write)
  assert.deepEqual(loadLibrary(read), [link, note])
  assert.throws(() => saveItem(first, note, read, write))
  const edited = { ...note, note: '更新' }
  saveItem(both, edited, read, write)
  assert.throws(() => saveItem(both, note, read, write))
  assert.deepEqual(loadLibrary(read), [edited, link])
  assert.throws(() => saveItem(loadLibrary(read), link, read, () => false))
  assert.deepEqual(loadLibrary(read), [edited, link])
  assert.deepEqual(loadLibrary(() => ''), [])
  assert.throws(() => loadLibrary(() => 'corrupt'))
})
