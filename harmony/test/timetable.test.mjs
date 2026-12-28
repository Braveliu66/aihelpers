import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const read = file => readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
const source = stripTypeScriptTypes(read('Timetable'))
const { parseWeeks, weekLabel, courseTone, classRange, nextCourseSlot, lessonsAt, schedulePage } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))

const dates = ['12/28', '12/29', '12/30', '12/31', '01/01', '01/02', '01/03']
const now = Date.parse('2027-01-01T00:00Z')
const lessons = [
  { name: '高等数学', day: 4, period: '1-2', place: 'A' },
  { name: '高等数学', day: 4, period: '1-2', place: 'B' },
  { name: '大学物理', day: 4, period: '7-8' },
  { name: '大学体育', day: 5, period: '5-6' }
]
const week = { term: '2026秋', number: 18, dates, lessons, checked: '2026-12-20 16:00' }

test('course names match Android String.hashCode, floorMod and light/dark palettes', () => {
  assert.deepEqual(courseTone('高等数学', false), ['#FFEED6', '#83531D'])
  assert.deepEqual(courseTone('操作系统实验', true), ['#453622', '#F7D29E'])
  assert.deepEqual(courseTone('大学体育', false), ['#D9F4F5', '#005E70'])
})

test('week dates and selection survive missing weeks and a semester change', () => {
  assert.equal(weekLabel(dates), '12月28日–1月3日')
  assert.equal(weekLabel([]), '日期待核实')
  const first = { ...week, number: 16, dates: [] }
  assert.equal(schedulePage([first, week], now, '2026秋', 16), 0)
  assert.equal(schedulePage([first, week], now, '2025秋', 16), 1)
  assert.equal(schedulePage([first, week], now, '', 0), 1)
  assert.equal(schedulePage([first, week], now, '2026秋', 17), 1)
  assert.equal(schedulePage([first], now, '', 0), 0)
})

test('invalid school dates cannot label a day, legacy weeks without dates still open', () => {
  const data = { term: week.term, week: '第18周', entries: [] }
  const parse = dates => parseWeeks(JSON.stringify({ weeks: [{ key: data.week, scope: data.term,
    checkedAt: '2026-12-20T08:00:00Z', data: { ...data, dates } }] }))
  assert.throws(() => parse(dates.slice(1)))
  assert.throws(() => parse(['02/31', ...dates.slice(1)]))
  assert.deepEqual(parse(undefined)[0].dates, [])
})

test('all meetings open in the same slot, time is highlighted only when every lesson today is timed', () => {
  assert.deepEqual(lessonsAt(week, 4, 0).map(l => l.place), ['A', 'B'])
  assert.equal(classRange(' 8:00 - 09:35 '), '08:00-09:35')
  for (const invalid of ['25:00-26:00', '09:35-09:35', '09:36-09:35', '9:60-10:00', '08:00-']) {
    assert.equal(classRange(invalid), '')
  }
  const times = ['08:00-09:35', '', '', '16:00-17:45', '', '']
  assert.equal(nextCourseSlot(week, times, now), 0)
  assert.equal(nextCourseSlot(week, times, Date.parse('2027-01-01T01:35Z')), 3)
  assert.equal(nextCourseSlot(week, times, Date.parse('2027-01-01T09:45Z')), -1)
  assert.equal(nextCourseSlot(week, times.slice(0, 3), now), -1)
})

const view = read('TimetableView')
const preview = read('Preview')
const methods = stripTypeScriptTypes(preview.slice(preview.indexOf('export const timetable:'), preview.indexOf('export function lessonAt'))
    .replace('const periods:', 'const previewPeriods:') +
  view.slice(view.indexOf('const days:'), view.indexOf('@Extend(Text)')) +
  'export class View {\n' + view.slice(view.indexOf('  updateToday():'), view.indexOf('  tint(')) + '}')
const { View, sampleWeeks, classTimes, todayIndex } =
  await import('data:text/javascript;base64,' + Buffer.from(source + '\n' + methods).toString('base64'))

test('offline example contains previous, current and empty weeks and uses the existing demo courses', () => {
  const example = sampleWeeks()
  assert.equal(todayIndex(example, Date.now()), 1)
  assert.equal(lessonsAt(example[1], 0, 0)[0].teacher, '林老师')
  assert.equal(lessonsAt(example[1], 1, 3)[0].name, '大学英语')
  assert.equal(example[2].lessons.length, 0)
})

test('saving times only updates this owner and home card, demo is in memory', () => {
  const pane = new View()
  const saved = []
  let updates = 0
  pane.s = { account: { username: 'first' }, saveLocal: (key, value) => saved.push([key, value]) }
  pane.owner = 'first'
  pane.weeks = [week]
  pane.draft = ['8:00-09:45', '', '', '', '', '']
  pane.onTimesChanged = () => updates++
  pane.saveTimes()
  assert.equal(updates, 1)
  assert.equal(saved[0][0], 'class-times')
  assert.equal(classTimes(saved[0][1], '1-2'), '08:00–09:45')
  assert.equal(classTimes(saved[0][1], '3-4'), '')
  pane.s.account.username = 'second'
  pane.draft[0] = '09:20-10:00'
  pane.saveTimes()
  assert.equal(pane.times[0], '08:00-09:45')
  pane.s.demo = true
  pane.saveTimes()
  assert.equal(pane.times[0], '09:20-10:00')
  assert.equal(saved.length, 1)
  assert.equal(updates, 1)
})

test('week navigation is bounded and closes details, refreshed data follows the selected week number', () => {
  const pane = new View()
  pane.weeks = sampleWeeks()
  pane.times = []
  pane.reload()
  assert.equal(pane.page, 1)
  pane.panel = '课程详情'
  pane.go(2)
  assert.equal(pane.panel, '')
  pane.go(3)
  assert.equal(pane.page, 2)
  pane.weeks = pane.weeks.slice(1)
  pane.reload()
  assert.equal(pane.page, 1)
  pane.weeks = pane.weeks.map(w => ({ ...w, term: '另一学期' }))
  pane.reload()
  assert.equal(pane.page, 0)
})

test('a failed local write keeps both the applied times and edit sheet', () => {
  const pane = new View()
  pane.owner = 'first'
  pane.s = { account: { username: pane.owner }, saveLocal: () => false }
  pane.times = ['08:00-09:35']
  pane.draft = ['08:00-09:45']
  pane.panel = '设置上课时间'
  pane.saveTimes()
  assert.equal(pane.times[0], '08:00-09:35')
  assert.equal(pane.panel, '设置上课时间')
})
