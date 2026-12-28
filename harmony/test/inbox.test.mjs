import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'

const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/InboxModel.ets', import.meta.url), 'utf8'))
const { messages, changes, filtered, syncInbox } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
const hash = s => createHash('sha256').update(s).digest('hex')
const notice = { id: 'a', title: '公告', body: '公告正文', created: 1, read: false, deleted: false, favorite: false }
const activity = { id: 'b', title: '互动', body: '收到评论', created: 2, type: 'share' }
const notices = { targeting: true, items: [notice], activities: [activity] }
const rows = messages(notices, [], hash)
const adminKey = hash('system/notice:a')
const shareKey = hash('share/activity:share:b')

test('Android keys merge list read status separately from notice receipt and favorite', () => {
  const list = messages(notices, [
    { key: adminKey, read: true, favorite: true }, { key: shareKey, favorite: true }
  ], hash)
  assert.deepEqual(list.map(m => m.key), [shareKey, adminKey])
  assert.equal(list[1].read, true)
  assert.equal(list[1].receipt, false)
  assert.deepEqual(filtered(list, '收藏', false), [list[0]])
  assert.deepEqual(filtered(list, '系统', true), [])
  assert.deepEqual(filtered(list, '互动', true), [list[0]])
})

test('deleted records, withdrawn notices and unsupported activity kinds cannot be revived', () => {
  const hidden = { items: [{ ...notice, deleted: true }], activities: [activity, { ...activity, type: 'other' }] }
  assert.deepEqual(messages(hidden, [{ key: shareKey, deleted: true }], hash), [])
  assert.deepEqual(messages({ items: [], activities: [] }, [{ key: adminKey, favorite: true }], hash), [])
})

test('only an explicit single detail action can send a notice receipt', () => {
  assert.deepEqual(changes(rows, 'mark'), [{ path: 'message-states', body: { keys: [shareKey, adminKey], action: 'read' } }])
  assert.deepEqual(changes([rows[1]], 'read'), [{ path: 'notices/state', body: { ids: ['a'], action: 'read' } }])
  assert.deepEqual(changes([rows[0]], 'favorite'), [{ path: 'message-states', body: { keys: [shareKey], action: 'favorite' } }])
  assert.throws(() => changes(rows, 'read'))
  assert.throws(() => changes(rows, 'unread'))
  assert.deepEqual(changes([], 'targeting-off'), [{ path: 'notices/state', body: { ids: [], action: 'targeting-off' } }])
})

test('delete separates notice ids and hashed activity keys, respecting 500 item limit', () => {
  const many = Array.from({ length: 501 }, (_, i) => ({ ...rows[1], id: String(i) }))
  const requests = changes([...many, rows[0]], 'delete')
  assert.deepEqual(requests.map(r => (r.body.ids ?? r.body.keys).length), [500, 1, 1])
  assert.deepEqual(requests[2].body, { keys: [shareKey], action: 'delete' })
  assert.ok(!JSON.stringify(requests).includes('公告正文'))
})

test('list and detail reloads are read-only, and account change interrupts queued actions', async () => {
  const calls = []
  const send = async (path, method) => {
    calls.push(method + ' ' + path)
    return JSON.stringify(path === 'notices' ? notices : { items: [] })
  }
  const snapshot = await syncInbox([], send, () => true, hash)
  assert.equal(snapshot.rows.length, 2)
  assert.deepEqual(calls, ['GET notices', 'GET message-states'])
  calls.length = 0
  await assert.rejects(syncInbox(changes(rows, 'delete'), send, () => calls.length === 0, hash))
  assert.deepEqual(calls, ['POST notices/state'])
})

test('denied access to message state cannot expose deleted interaction summaries', async () => {
  const send = async path => {
    if (path === 'notices') return JSON.stringify(notices)
    throw new Error('HTTP 401')
  }
  await assert.rejects(syncInbox([], send, () => true, hash), /HTTP 401/)
})
