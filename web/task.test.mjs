import test from 'node:test'
import assert from 'node:assert/strict'
import { waitFor, cycle, finish, undo, combine, quick, uploadReferences, beginTaskScan, applyTaskPage } from './src/taskRules.ts'
const a = { id: 'a', date: '2026-12-27', title: '资料', done: false }
const b = { ...a, id: 'b', parents: ['a'] }
const c = { ...a, id: 'c', parents: ['a', 'b'] }
const now = new Date(2026, 11, 27, 12)
test('parallel prerequisites, undo, abandon and cycle', () => {
  assert.ok(waitFor(c, [a, b, c], now))
  assert.ok(cycle([{ ...a, parents: ['c'] }, b, c]))
  assert.equal(waitFor(c, [{ ...a, abandoned: true }, finish(b, now), c], now), '')
  assert.ok(waitFor(c, [a, finish(b, now), c], now))
})
test('next recurrence locks successors again', () => {
  const d = finish({ ...a, repeat: '每天' }, now)
  assert.equal(d.date, '2026-12-28')
  assert.equal(waitFor(b, [d, b], now), '')
  assert.ok(waitFor(b, [d, b], new Date(2026, 11, 28, 1)))
})
test('merge and deletion conflict', () => {
  assert.equal(combine(a, { ...a, title: 'new' }, { ...a, star: true }).star, true)
  assert.equal(combine(a, { ...a, title: 'new' }, { ...a, removed: 42 }), null)
  assert.equal(combine(a, { ...a, title: 'new' }, { ...a, title: 'other' }), null)
})
test('quick add', () => {
  const item = quick('明天下午3点 交报告 #实验 @课程', [], now)
  assert.equal(item.deadline, '2026-12-28T15:00')
  assert.equal(item.title, '交报告')
})

test('month-end, skipped occurrence, lunar new year and adjusted workdays', () => {
  const month = { ...a, date: '2027-01-31', deadline: '2027-01-31T15:00', repeat: '每月' }
  const moved = finish(month, now, true)
  assert.equal(moved.deadline, '2027-02-28T15:00')
  assert.equal(moved.history[0].skip, true)
  assert.equal(undo(moved).deadline, month.deadline)
  const lunar = { ...a, date: '2026-02-17', repeat: '农历每年' }
  assert.equal(finish(lunar, now).date, '2027-02-06')
  assert.equal(finish({ ...lunar, date: '2025-06-25' }, new Date(2025, 5, 25)).date, '2026-07-14')
  const adjusted = { ...a, date: '2027-01-01', repeat: '调休工作日', exceptions: '+2027-01-02' }
  assert.equal(finish(adjusted, now).date, '2027-01-02')
  assert.equal(finish({ ...adjusted, exceptions: '-2027-01-04' }, now).date, '2027-01-05')
})

test('long chains and a cycle across folders', () => {
  const chain = Array.from({ length: 2000 }, (_, i) => ({
    ...a, id: String(i), folder: i % 2 ? 'left' : 'right', parents: i ? [String(i - 1)] : [],
  }))
  assert.equal(cycle(chain), false)
  chain[0].parents.push('1999')
  assert.equal(cycle(chain), true)
})

test('re-enable reconciles every page before recreating missing documents, including an empty cloud', () => {
  const replica = {
    after: 20, all: [a, b, c], uploaded: ['old-file'], pending: {}, conflicts: {},
    base: Object.fromEntries([a, b, c].map((doc, i) => [doc.id, { rev: i + 18, doc }])),
  }
  beginTaskScan(replica)
  assert.equal(replica.after, 0)
  assert.deepEqual(replica.uploaded, [])
  applyTaskPage(replica, { items: [{ rev: 1, doc: { ...a, title: '较低版本' } }], next: 1, more: true })
  assert.equal(replica.all[0].title, a.title)
  assert.equal(replica.conflicts.a.doc.title, '较低版本')
  assert.deepEqual(replica.pending, {})
  const resumed = structuredClone(replica)
  applyTaskPage(resumed, { items: [{ rev: 20, doc: { id: 'c', purged: true } }], next: 20, more: false })
  assert.equal(resumed.all.some(t => t.id === 'c'), false)
  assert.deepEqual(Object.keys(resumed.pending), ['b'])
  assert.equal(resumed.pending.b.base, 0)
  assert.equal(resumed.base.b, undefined)
  delete resumed.conflicts.a // retain local version before the following empty snapshot
  beginTaskScan(resumed)
  applyTaskPage(resumed, { items: [], next: 0, more: false })
  assert.deepEqual(Object.keys(resumed.pending).sort(), ['a', 'b'])
})

test('re-enable retains the three-way base, offline conflict and local tombstone', () => {
  const local = { ...a, star: true }
  const gone = { id: 'b', purged: true }
  const replica = {
    after: 12, all: [local, c], uploaded: [], conflicts: {},
    pending: { a: { doc: local }, c: { doc: { ...c, title: '本机' } } },
    base: { a: { rev: 10, doc: a }, b: { rev: 11, doc: gone }, c: { rev: 12, doc: c } },
  }
  beginTaskScan(replica)
  applyTaskPage(replica, { items: [
    { rev: 1, doc: { ...a, title: '云端' } },
    { rev: 2, doc: b },
    { rev: 3, doc: { id: 'c', purged: true } },
  ], next: 3, more: false })
  assert.equal(replica.pending.a.doc.title, '云端')
  assert.equal(replica.pending.a.doc.star, true)
  assert.equal(replica.pending.a.base, 1)
  assert.equal(replica.conflicts.c.doc.purged, true)
  assert.equal(replica.pending.c.doc.title, '本机')
  assert.equal(replica.all.some(t => t.id === 'b'), false)
  assert.equal(replica.conflicts.b.doc, b)
})

test('active sync recovers after restoring an older server without toggling settings', () => {
  const state = { after: 10, all: [a, b], pending: {}, conflicts: {}, uploaded: ['file'],
    base: { a: { rev: 9, doc: a }, b: { rev: 10, doc: b } } }
  applyTaskPage(state, { items: [{ rev: 1, doc: a }], next: 1, more: false, reset: true })
  assert.equal(state.base.a.rev, 1)
  assert.equal(state.pending.b.doc, b)
  assert.deepEqual(state.uploaded, [])
})

test('attachment acknowledgements survive only while a confirmed reference remains', () => {
  const attachments = [{ hash: 'same' }]
  const doc = { ...a, attachments }
  const state = { all: [doc, { ...b, attachments }], base: { a: { rev: 2, doc } }, conflicts: {} }
  assert.equal(uploadReferences(state).get('same'), 'same:2')
  state.base.a = { rev: 3, doc: a }
  assert.equal(uploadReferences(state).size, 0)
  state.base.b = { rev: 4, doc: state.all[1] }
  assert.equal(uploadReferences(state).get('same'), 'same:4')
  state.base.b.rev = 6
  assert.equal(uploadReferences(state).get('same'), 'same:6')
  state.conflicts.b = state.base.b
  assert.equal(uploadReferences(state).size, 0)
})
