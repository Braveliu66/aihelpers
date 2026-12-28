import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
const text = readFileSync(new URL('../entry/src/main/ets/RevisionData.ets', import.meta.url), 'utf8')
const { Exam, Availability, trial, validWindow, validExam, taskText, importSlots, readTime, datePlus } =
  await import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(text)).toString('base64'))

const day = '2028-02-28'
const next = '2028-02-29'
const exam = '2028-03-01'
function settings() {
  const prefs = new Availability(day)
  prefs.days = 3
  prefs.start = '14:00'
  prefs.daily = 90
  prefs.rest = 15
  return prefs
}

test('dates, daily minutes, future four weeks, clock and exam inputs are validated', () => {
  const p = settings()
  assert.equal(datePlus(day, 2), exam)
  assert.ok(validWindow(p, day, 0))
  p.first = datePlus(day, 26)
  assert.ok(!validWindow(p, day, 0))
  p.first = day
  p.daily = 700
  assert.ok(!validWindow(p, day, 0))
  assert.equal(readTime('25:00'), -1)
  assert.equal(readTime('14:60'), -1)
  assert.ok(!validExam(new Exam(' ', exam, 40), day))
  assert.ok(!validExam(new Exam('英语', day, 60), day))
  assert.ok(!validExam(new Exam('英语', '2028-02-30', 60), day))
  assert.ok(!validExam(new Exam('英语', exam, 10081), day))
})

test('only future minutes before exam day, earliest deadline first, no mutation or writes during trial', () => {
  const p = settings()
  const exams = [new Exam('英语', exam, 60), new Exam('数学', next, 60)]
  const original = JSON.stringify(exams)
  const res = trial(p, exams, [], day, 880)
  assert.equal(JSON.stringify(exams), original)
  assert.equal(res.slots[0].name, '数学')
  assert.equal(res.slots[0].start, 880)
  assert.equal(res.slots[0].end, 930)
  assert.equal(res.slots[1].date, next)
  assert.equal(res.missing[0].minutes, 10)
  assert.equal(res.missing[0].name, '数学')
  assert.ok(res.slots.every(slot => slot.date < slot.exam))
})

test('leaves a first share for other subjects, respects rests, no-split is all or nothing', () => {
  const p = settings()
  p.days = 1
  const exams = [new Exam('数学', next, 120), new Exam('英语', next, 60)]
  const res = trial(p, exams, [], day, 0)
  assert.deepEqual(res.slots.map(s => s.end - s.start), [60, 15])
  assert.equal(res.slots[1].start - res.slots[0].end, 15)
  p.split = false
  const whole = trial(p, exams, [], day, 0)
  assert.deepEqual(whole.slots.map(s => s.name), ['英语'])
  assert.equal(whole.missing[0].minutes, 120)
})

test('saved slots offset demand and block time, importing twice or retrying partial failures is safe', () => {
  const p = settings()
  const exams = [new Exam('实践|综合', exam, 150)]
  const res = trial(p, exams, [], day, 0)
  const rows = []
  assert.equal(importSlots(res.slots, rows, row => {
    if (rows.length) return false
    rows.push(row)
    return true
  }), 1)
  assert.equal(rows[0].split('|').length, 2)
  assert.equal(importSlots(res.slots, rows, row => !!rows.push(row)), 1)
  assert.equal(importSlots(res.slots, rows, () => assert.fail('duplicate')), 0)
  assert.deepEqual(rows, res.slots.map(taskText))
  assert.equal(trial(p, exams, rows, day, 1).slots.length, 0)
  const add = trial(p, [new Exam('英语', exam, 30)], rows, day, 0)
  assert.equal(add.slots[0].date, next)
  assert.equal(add.slots[0].start, 915)
  assert.equal(add.missing[0].minutes, 15)
})

test('varying capacities, split policies and intervals conserve minutes and never overlap', () => {
  const exams = [new Exam('英语', exam, 180), new Exam('数学', next, 45),
    new Exam('物理', datePlus(day, 5), 65)]
  for (const rest of [0, 10, 15]) {
    for (const daily of [20, 60, 120, 240]) {
      for (const split of [true, false]) {
        const p = { ...settings(), rest, daily, split }
        const result = trial(p, exams, [], day, 855)
        let previous
        for (const slot of result.slots) {
          assert.ok(slot.date >= day && slot.date < slot.exam)
          assert.ok(slot.start >= (slot.date === day ? 855 : 840))
          assert.ok(slot.end <= 840 + daily)
          if (previous && previous.date === slot.date) assert.ok(previous.end + rest <= slot.start)
          previous = slot
        }
        for (const e of exams) {
          const slots = result.slots.filter(slot => slot.name === e.name)
          if (!split) assert.ok(slots.length <= 1)
          const remaining = result.missing.find(m => m.name === e.name)?.minutes || 0
          assert.equal(slots.reduce((sum, s) => sum + s.end - s.start, 0) + remaining, e.minutes)
        }
      }
    }
  }
})

test('midnight as a window end round-trips, modified notes do not masquerade as trial records', () => {
  const p = { ...settings(), days: 1, start: '23：00', daily: 60 }
  const exams = [new Exam('英语', exam, 60)]
  const slots = trial(p, exams, ['其他|明天 23:00', '英语复习|手动备注'], day, 0).slots
  const rows = slots.map(taskText)
  assert.equal(rows.length, 1)
  assert.match(rows[0], /23:00–24:00/)
  assert.equal(trial(p, exams, rows, day, 0).covered, 60)
})
