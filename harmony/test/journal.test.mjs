import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'

const source = readFileSync(new URL('../entry/src/main/ets/JournalData.ets', import.meta.url), 'utf8')
const { Entry, JournalBook, readBook, editBook, hasContent, localDay, shiftDay, period, summarize,
  focusRecords, monthCells, tomorrow, recorded, daysInRange, validDay, sameDraft, toggleSnapshot, canRestore } =
  await import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(source)).toString('base64'))

const day = '2028-02-29'
const now = new Date(2028, 1, 29, 23, 59).getTime()
const midnight = new Date(2028, 2, 1).getTime()

test('only real civil dates can be opened, and tomorrow follows the review across New Year', () => {
  assert.equal(validDay(day), true)
  for (const invalid of ['2027-02-29', '2028-02-30', '2028-13-01', '2028-1-1', '']) {
    assert.equal(validDay(invalid), false)
    const item = new Entry(invalid)
    item.mood = 1
    assert.throws(() => editBook(new JournalBook(), item, 'save', now))
  }
  assert.equal(tomorrow('2026-12-31', '2026-12-31'), '2027-01-01')
  assert.equal(tomorrow('2026-12-31', '2027-01-01'), '2027-01-01')
  assert.equal(tomorrow('2026-12-31', '2027-01-02'), '')
})

test('task snapshots use stable ids, preserve the chosen title and support legacy title-only drafts', () => {
  const blank = new Entry(day)
  const one = toggleSnapshot(blank, 'a', '数学')
  const two = toggleSnapshot(one, 'b', '数学')
  assert.deepEqual(two.titles, ['数学', '数学'])
  assert.deepEqual(one.titles, ['数学'])
  assert.equal(two.done, -1)
  assert.equal(two.seconds, -1)
  assert.equal(sameDraft(one, toggleSnapshot(two, 'b', '物理')), true)
  assert.equal(sameDraft(one, toggleSnapshot(blank, 'b', '数学')), false)
  assert.equal(hasContent(toggleSnapshot(one, 'a', '物理')), false)
  const legacy = JSON.parse(JSON.stringify(one))
  delete legacy.titleIds
  assert.deepEqual(toggleSnapshot(legacy, 'b', '语文').titles, ['数学', '语文'])
})

test('reordering selections is not an edit, changing text is', () => {
  const one = toggleSnapshot(toggleSnapshot(new Entry(day), 'a', '物理'), 'b', '数学')
  const two = toggleSnapshot(toggleSnapshot(new Entry(day), 'b', '数学'), 'a', '物理')
  one.feelings = ['平静', '满足']
  two.feelings = ['满足', '平静']
  assert.equal(sameDraft(one, two), true)
  two.next = '跑步'
  assert.equal(sameDraft(one, two), false)
})

test('restore requires a real trash entry and protects only the dirty day', () => {
  const item = new Entry(day)
  item.win = '小事'
  const saved = editBook(new JournalBook(), item, 'save', now)
  const trash = editBook(saved, item, 'trash', now)
  const deleted = trash.entries[0]
  assert.equal(canRestore(trash, deleted, day, now), false)
  assert.equal(canRestore(trash, deleted, '2028-02-28', now), true)
  assert.equal(canRestore(trash, deleted, '', now + 30 * 86400000), false)
  assert.throws(() => editBook(new JournalBook(), deleted, 'restore', now))
  assert.throws(() => editBook(trash, deleted, 'save', now))
  assert.throws(() => editBook(trash, item, 'trash', now))
})

test('deleting with unsaved changes trashes the saved record and keeps snapshot identity across reload', () => {
  const item = toggleSnapshot(new Entry(day), 'a:10', '写作')
  const saved = editBook(new JournalBook(), item, 'save', now)
  item.win = '未保存'
  const trash = readBook(JSON.stringify(editBook(saved, item, 'trash', now)), now)
  const restored = editBook(trash, trash.entries[0], 'restore', now).entries[0]
  assert.equal(restored.win, '')
  assert.deepEqual(restored.titleIds, ['a:10'])
  assert.equal(hasContent(toggleSnapshot(restored, 'a:10', '已改名')), false)
})

test('local date, leap day, calendar, Monday week, current period truncated to today', () => {
  assert.equal(localDay(now), day)
  assert.equal(shiftDay(day, 1), '2028-03-01')
  assert.equal(monthCells(day)[1], '2028-02-01')
  assert.equal(monthCells(day).at(-1), day)
  assert.equal(period('周', day, day).first, '2028-02-28')
  assert.equal(period('月', day, day).last, day)
  assert.equal(daysInRange(period('年', day, day)), 60)
  assert.equal(tomorrow('2028-02-28', day), day)
  assert.equal(tomorrow('2028-02-27', day), '')
  assert.equal(tomorrow('2028-03-01', day), '')
})

test('empty entries and future days are rejected, opt-ins are off, editing replaces one entry', () => {
  const b = readBook('', now)
  assert.equal(b.focus, false)
  assert.equal(b.tasks, false)
  const entry = new Entry(day)
  entry.win = '   '
  assert.equal(hasContent(entry), false)
  assert.throws(() => editBook(b, entry, 'save', now))
  entry.win = '收获'
  const saved = editBook(b, entry, 'save', now)
  assert.equal(b.entries.length, 0)
  const change = new Entry(day)
  change.mood = 4
  change.done = 0
  const edited = editBook(saved, change, 'save', now)
  assert.deepEqual(recorded(edited), [day])
  assert.equal(readBook(JSON.stringify(edited), now).entries[0].done, 0)
  entry.day = '2028-03-01'
  assert.throws(() => editBook(edited, entry, 'save', now))
  assert.throws(() => readBook('{', now))
})

test('trash excludes reviews immediately, restore never overwrites, expiry at 30 days', () => {
  const entry = new Entry(day)
  entry.feelings = ['满足']
  const saved = editBook(new JournalBook(), entry, 'save', now)
  const trash = editBook(saved, entry, 'trash', now)
  assert.deepEqual(recorded(trash), [])
  const removed = trash.entries[0]
  assert.deepEqual(recorded(editBook(trash, removed, 'restore', now)), [day])
  assert.throws(() => editBook(editBook(trash, entry, 'save', now), removed, 'restore', now))
  assert.equal(readBook(JSON.stringify(trash), now + 30 * 86400000).entries.length, 0)
})

test('local statistics skip trash, undated completions, missing moods and future dates', () => {
  const b = new JournalBook()
  for (const date of ['2028-02-26', '2028-02-28', day]) {
    const e = new Entry(date)
    e.win = 'x'
    b.entries.push(e)
  }
  b.entries[1].mood = 3
  const focus = focusRecords(JSON.stringify([
    { end: now, seconds: 200, complete: true },
    { end: midnight - 1, seconds: 60, complete: false },
    { end: midnight + 5000, seconds: 5, complete: true }
  ]))
  const stats = summarize(period('月', day, day), b, focus, [0, now, midnight])
  assert.equal(stats.seconds, 260)
  assert.equal(stats.count, 1)
  assert.equal(stats.done, 1)
  assert.equal(stats.reviews, 3)
  assert.equal(stats.streak, 2)
  assert.equal(stats.moods.length, 1)
  assert.equal(stats.active, 3)
  assert.equal(stats.previousSeconds, 0)
})

test('a round ending at midnight logs time yesterday and one completion today', () => {
  const focus = focusRecords(JSON.stringify([
    { end: midnight - 1, seconds: 1500, complete: false },
    { end: midnight, seconds: 0, complete: true }
  ]))
  const today = localDay(midnight)
  const stats = summarize(period('日', today, today), new JournalBook(), focus, [])
  assert.equal(stats.previousSeconds, 1500)
  assert.equal(stats.seconds, 0)
  assert.equal(stats.count, 1)
  assert.equal(stats.active, 0)
})

test('permission changes preserve only selected snapshots, editing uses copies', () => {
  const b = new JournalBook()
  b.focus = true
  const entry = new Entry(day)
  entry.seconds = 600
  entry.count = 1
  const saved = editBook(b, entry, 'save', now)
  assert.equal(saved.focus, true)
  assert.equal(saved.tasks, false)
  entry.seconds = 0
  saved.focus = false
  const read = readBook(JSON.stringify(saved), now)
  assert.equal(read.entries[0].seconds, 600)
  assert.equal(read.entries[0].done, -1)
  assert.deepEqual(read.entries[0].titles, [])
  assert.equal(read.focus, false)
})

test('gaps reset focus streaks and equal-length previous periods exclude undated rows', () => {
  const focus = [21, 22, 23, 24, 26].map(d => ({ end: new Date(2028, 1, d, 14).getTime(), seconds: 60, complete: true }))
  const priorTask = new Date(2028, 1, 21, 14).getTime()
  const range = { first: '2028-02-23', last: '2028-02-26' }
  const stats = summarize(range, new JournalBook(), focus, [priorTask, 0])
  assert.equal(stats.seconds, 180)
  assert.equal(stats.focusStreak, 2)
  assert.equal(stats.previousSeconds, 120)
  assert.equal(stats.done, 0)
  assert.equal(stats.previousDone, 1)
})
