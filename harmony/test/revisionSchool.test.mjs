import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'

process.env.TZ = 'Asia/Shanghai'
const read = file => readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
const source = file => 'data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(read(file))).toString('base64')
const { trial, Exam, Availability } = await import(source('RevisionData'))
const dates = ['12/28', '12/29', '12/30', '12/31', '01/01', '01/02', '01/03']
const today = '2026-12-31'
const now = Date.parse(today + 'T08:00:00+08:00')
const tomorrow = '2027-01-01'
const settings = new Availability(today)
settings.daily = 180
const exam = { 课程名称: '考试一', 考试具体时间: '2026年12月31日', start: '14:30', end: '15:00' }
const exams = (...items) => JSON.stringify(items.map(data => ({ data })))
const week = { key: '第18周', scope: '2026秋', checkedAt: '2026-12-28T08:00:00Z',
  data: { term: '2026秋', week: '第18周', dates, entries: [
    { day: 4, period: '7-8', name: '英语', sessions: [{}] },
    { day: 5, period: '5-6', name: '数学', sessions: [{}] }] } }
const schedule = JSON.stringify({ weeks: [week] })

test('school busy periods split free windows and never count towards revision already done', () => {
  const periods = [{ date: today, start: 870, end: 900 }, { date: today, start: 960, end: 1020 }]
  const result = trial(settings, [new Exam('英语', tomorrow, 120)], [], today, 0, periods)
  assert.equal(result.covered, 0)
  assert.deepEqual(result.slots.map(s => [s.start,s.end]), [[840,855],[915,945]])
  assert.equal(result.missing[0].minutes, 75)
})

async function schoolModel() {
  const code = read('RevisionSchool').replace(/^import .*Session.*$/m, '').replace('Busy, ', '').replace('SchoolRow, ', '')
    .replace(/'\.\/(\w+)'/g, (_, file) => "'" + source(file) + "'")
  return import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(code)).toString('base64'))
}

test('only opted-in local copies are read, pending, cancelled and finished exams are excluded', async () => {
  const { schoolBookings } = await schoolModel()
  const calls = []
  const s = { schoolCopy(path) {
    calls.push(path)
    return exams(exam, { ...exam, pending: true }, { ...exam, cancelled: true },
      { ...exam, 考试具体时间: '2026年12月30日' }, { ...exam, end: '8:00' },
      { ...exam, 考试具体时间: '2027-01-01' })
  } }
  assert.deepEqual(schoolBookings(s, false, false, settings, now).busy, [])
  assert.deepEqual(calls, [])
  const result = schoolBookings(s, true, false, settings, now)
  assert.deepEqual(calls, ['school/exams'])
  assert.equal(result.exams.length, 1)
  assert.equal(result.exams[0].exam, tomorrow)
  assert.deepEqual(result.busy, [{ date: today, start: 870, end: 900 }])
  assert.ok(result.notes.join('').includes('待定'))
})

test('a dated week uses per-owner class times, missing time is reported and never fabricated', async () => {
  const { schoolBookings } = await schoolModel()
  const s = { schoolCopy: path => { assert.equal(path,'school/schedule/snapshot'); return schedule },
    readLocal: key => { assert.equal(key,'class-times'); return '|||16:00-17:45' } }
  const result = schoolBookings(s, false, true, { ...settings, days: 3 }, now)
  assert.deepEqual(result.busy, [{ date: today, start: 960, end: 1065 }])
  assert.match(result.notes.join(''), /上课时间/)
  s.schoolCopy = () => JSON.stringify({ weeks: [{ ...week, data: { ...week.data, dates: undefined } }] })
  const old = schoolBookings(s, false, true, settings, now)
  assert.deepEqual(old.busy, [])
  assert.match(old.notes.join(''), /未核实/)
})

test('bad or missing copies warn separately and leave the other source usable', async () => {
  const { schoolBookings } = await schoolModel()
  const s = { schoolCopy: path => path === 'school/exams' ? exams(exam) : '{', readLocal: () => '' }
  const result = schoolBookings(s, true, true, settings, now)
  assert.equal(result.busy.length, 1)
  assert.match(result.notes.join(''), /课表/)
  s.schoolCopy = () => ''
  assert.match(schoolBookings(s, true, false, settings, now).notes.join(''), /考试/)
})

test('confirmation reads local records again, a changed exam requires another confirmation', async () => {
  const { schoolBookings, SchoolBookings } = await schoolModel()
  const ui = read('Revision')
  const methods = ui.slice(ui.indexOf('  private readSchool()'),ui.indexOf('  @Styles'))
  const make = Function('schoolBookings', 'SchoolBookings', 'localDay', 'trial', 'importSlots', 'Date',
    'return ' + stripTypeScriptTypes('class Page {\n' + methods + '}'))
  const { importSlots } = await import(source('RevisionData'))
  const Page = make(schoolBookings, SchoolBookings, () => today, trial, importSlots, { now: () => now })
  const pane = new Page()
  const rows = []
  let copy = '[]'
  Object.assign(pane, { current: () => true, ready: () => true, minute: () => 480, owner: 'me',
    useExams: true, window: settings, exams: [new Exam('物理', tomorrow, 90)],
    s: { signedIn: true, rows: () => rows, addTask: row => rows.push(row), schoolCopy: () => copy,
      saveLocal: () => true, notify: () => {} } })
  pane.preview(false)
  assert.equal(pane.result.slots.length, 1)
  copy = exams(exam)
  pane.preview(true)
  assert.equal(rows.length, 0)
  assert.equal(pane.result.slots.length, 2)
  pane.preview(true)
  assert.equal(rows.length, 2)
})
