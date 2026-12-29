import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/Timetable.ets', import.meta.url), 'utf8'))
const { parseWeeks, todayIndex, schoolDay, cardsFor, roomCards } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))

const now = Date.parse('2026-12-31T16:00:00Z')
const dates = ['12/28', '12/29', '12/30', '12/31', '01/01', '01/02', '01/03']
const lesson = { day: 5, period: '3-4', name: '课程', sessions: [{ teacher: '老师', place: '教室' }, { place: '实验室' }] }
const week = { scope: '2026秋', key: '第18周', checkedAt: '2026-12-20T12:00:00+08:00',
  data: { term: '2026秋', week: '第18周', dates, entries: [lesson] } }
const weeks = (...rows) => parseWeeks(JSON.stringify({ weeks: rows }))

test('school day uses Beijing time and preserves every session over New Year', () => {
  const records = weeks(week)
  assert.equal(todayIndex(records, now), 0)
  assert.equal(schoolDay(now), 4)
  assert.equal(schoolDay(now - 1), 3)
  assert.deepEqual(records[0].lessons.map(row => row.place), ['教室', '实验室'])
})
test('only a dated, matching week can confirm an empty day', () => {
  assert.equal(todayIndex(weeks(), now), -1)
  assert.equal(todayIndex(weeks({ ...week, data: { ...week.data, dates: undefined } }), now), -1)
  assert.equal(todayIndex(weeks(week), Date.parse('2027-12-31T16:00Z')), -1)
  assert.equal(todayIndex(weeks({ ...week, data: { ...week.data, entries: [] } }), now), 0)
  assert.throws(() => weeks({ ...week, data: { ...week.data, entries: [{ ...lesson, sessions: [] }] } }))
  assert.throws(() => weeks(week, week))
})
test('exam times are grouped in Beijing and invalid times stay undecided', () => {
  const exam = { 课程名称: '期末', 考试具体时间: '2027年1月1日', start: '8:00', end: '9:30' }
  const rows = [exam, { ...exam, pending: true }, { ...exam, end: '7:30' }].map(data => ({ data }))
  assert.deepEqual(cardsFor('exams', rows, now).map(c => c.group), ['待考试', '时间待定', '时间待定'])
  assert.equal(cardsFor('exams', rows.slice(0, 1), now + 36000000)[0].group, '已结束')
})
test('scores preserve zero, prefer final mark and distinguish missing marks', () => {
  const rows = [{ 成绩: 85, 最终成绩: 0 }, {}].map(course => ({ scope: '2026秋', data: { course } }))
  assert.deepEqual(cardsFor('scores', rows, now).map(c => c.value), ['0', '待公布'])
})
test('unknown and ambiguous room slots cannot be advertised as available', () => {
  const room = { week: 1, building: 'A', room: 'A101', availableMondayToSunday: [['1,2'], ['1,2','?'], [], [], [], [], []] }
  assert.equal(roomCards([room], 1, 0)[0].value, '1-2节')
  assert.equal(roomCards([room], 1, 1).length, 0)
  assert.equal(roomCards([{ ...room, ambiguous: true }], 1, 0).length, 0)
})

// Exercise the same session guard used by the home screen, with no HTTP client.
const academic = readFileSync(new URL('../entry/src/main/ets/Academic.ets', import.meta.url), 'utf8')
const home = stripTypeScriptTypes(academic.slice(academic.indexOf('function setToday('), academic.indexOf('@Extend(Text)')))
const { loadToday } = await import('data:text/javascript;base64,' + Buffer.from(source + '\n' + home).toString('base64'))

test('a delayed home snapshot cannot overwrite a new account', async () => {
  const session = { schoolCopy:()=>'', readLocal:()=>'', signedIn: true, account: { schoolLogin: false }, lessons: ['new account'], scheduleReady: true,
    api: async path => {
      assert.equal(path, 'school/schedule/snapshot')
      session.account = { schoolLogin: true }
      return '{"weeks":[]}'
    } }
  await loadToday(session)
  assert.deepEqual(session.lessons, ['new account'])
  assert.equal(session.scheduleReady, true)
})

test('a startup snapshot cannot overwrite a completed collection in the same authorized session',async()=>{
  const session={schoolCopy:()=>'',readLocal:()=>'',schoolRevision:1,schoolUpdate:0,signedIn:true,
    account:{schoolLogin:false},lessons:['new lesson'],scheduleReady:true,
    api:async()=>{session.schoolUpdate++;return '{"weeks":[]}'}}
  await loadToday(session)
  assert.deepEqual(session.lessons,['new lesson'])
  assert.equal(session.schoolRevision,1)
})

test('a linked ordinary account may read the snapshot, a denial clears stale lessons', async () => {
  const session = { schoolCopy:()=>'', readLocal:()=>'', signedIn: true, account: { schoolLogin: false }, api: async () => '{"weeks":[]}' }
  await loadToday(session)
  assert.equal(session.school, true)
  assert.equal(session.scheduleReady, false)
  session.lessons = ['old lesson']
  session.scheduleReady = true
  let calls = 0
  session.api = async () => { calls++; throw new Error('HTTP 403') }
  await loadToday(session)
  assert.equal(calls, 1)
  assert.equal(session.school, false)
  assert.equal(session.scheduleReady, false)
  assert.deepEqual(session.lessons, [])
})
test('offline startup immediately uses the matching week and local period times',async()=>{
  const base=Date.now()+8*3600000-schoolDay(Date.now())*86400000
  const dates=Array.from({length:7},(_,i)=>new Date(base+i*86400000).toISOString().slice(5,10).replace('-','/'))
  const saved=JSON.stringify({weeks:[{...week,checkedAt:new Date().toISOString(),data:{...week.data,dates,
    entries:[{...lesson,day:schoolDay(Date.now())+1}]}}]})
  const session={signedIn:true,account:{schoolLogin:true},readLocal:()=>'|10:00-11:45',schoolCopy:()=>saved,
    api:async()=>{throw Error('Network unavailable')}}
  await loadToday(session)
  assert.ok(session.scheduleReady)
  assert.equal(session.offlineSchedule,true)
  assert.equal(session.lessons[0],'课程|10:00–11:45 · 教室')
})
