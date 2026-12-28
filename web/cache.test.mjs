import test from 'node:test'
import assert from 'node:assert/strict'
import { BrowseCache, expiresAt, MAX_BYTES } from './src/browseCache.ts'

test('calendar updates keep article validators and invalidate event details and photos', () => {
  const c = new BrowseCache()
  c.put('/campus/articles?channel=lecture','lecture',{},4)
  c.put('/campus/events?id=1','details',{},4)
  c.put('/campus/events/photos/1','photo',{},4)
  c.purge('/campus/events')
  assert.equal(c.get('/campus/articles?channel=lecture')?.tag,'lecture')
  assert.equal(c.get('/campus/events?id=1'),undefined)
  assert.equal(c.get('/campus/events/photos/1'),undefined)
})

test('absolute TTL, Beijing month end and exact query separation', () => {
  const t = Date.parse('2028-01-31T00:00:00+08:00')
  assert.equal(MAX_BYTES, 500 * 1024 * 1024)
  for (const [path, days] of [['/shares?a=1',7], ['/market/items',7], ['/experiences',7], ['/campus/articles/1',3], ['/campus/job-options',29], ['/school/rooms',1]]) {
    assert.equal(expiresAt(path,t), t + 86400000*days)
  }
  const c = new BrowseCache(8)
  c.put('/shares?a=1','x',{},4,t)
  assert.equal(c.get('/shares?a=2',t), undefined)
  assert.equal(c.get('/shares?a=1',t + 7*86400000 - 1).tag, 'x')
  assert.equal(c.get('/shares?a=1',t + 7*86400000), undefined)
  assert.equal(c.bytes,0)
})

test('LRU, module purge, replacement, oversized entry and clear', () => {
  const c = new BrowseCache(8)
  c.put('/market/items','a',{},4)
  c.put('/shares','b',{},4)
  c.get('/market/items')
  c.put('/market/photo/1','c',{},4)
  assert.equal(c.get('/shares'),undefined)
  assert.equal(c.bytes,8)
  c.purge('/market')
  assert.equal(c.bytes,0)
  c.put('/shares','a',{},3)
  c.put('/shares','b',{},9)
  assert.equal(c.get('/shares'),undefined)
  c.put('/shares','c',{},4)
  c.clear()
  assert.equal(c.bytes,0)
})
