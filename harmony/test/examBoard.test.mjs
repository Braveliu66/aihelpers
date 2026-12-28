import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const read = file => readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
const source = code => 'data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(code)).toString('base64')
const { examEntries, examList, countdown, sampleExams } = await import(source(
  read('ExamBoardData').replace('./Timetable', source(read('Timetable')))))

const exam = { 课程名称: '数学', 考试具体时间: '2026年01月01日(第1周 星期四)09:00-10:00',
  start: '9:00', end: '10:00', type: '期末', 考试时间段: '其他', 考试地点: ' A101 ', 座位号: 0 }
const parse = (...items) => examEntries(JSON.stringify(items.map(data => ({ data }))))
const start = Date.parse('2026-01-01T01:00Z')
const hour = 3600000

test('exam cards use school time, keep seat zero and expose only display fields', () => {
  const [row] = parse({ ...exam, 学号: 'private' })
  assert.equal(row.start, start)
  assert.equal(row.title, '数学')
  assert.equal(row.type, '期末')
  assert.equal(row.time, '1月1日 周四 09:00 – 10:00')
  assert.equal(row.place, 'A101   ·   座位 0')
  assert.ok(!JSON.stringify(row).includes('private'))
  const [empty] = parse({})
  assert.equal(empty.time, '时间待定')
  assert.equal(empty.type, '类型未提供')
  assert.equal(empty.place, '考场待定   ·   座位 待定')
})

test('countdown and counts change on the same snapshot through start and end', () => {
  const rows = parse(exam)
  for (const [seconds, expected] of [[172799, '还有 1 天'], [86399, '还有 23 小时'], [3600, '还有 1 小时'],
    [3599, '还有 60 分钟'], [61, '还有 2 分钟'], [60, '还有 1 分钟'], [0, '进行中'], [-3599, '进行中']]) {
    const now = start - seconds * 1000
    assert.equal(countdown(rows[0], now), expected)
    assert.deepEqual(examList(rows, 0, now).labels, ['待考试 1', '时间待定 0', '已结束 0'])
  }
  assert.equal(countdown(rows[0], start + hour), '')
  assert.deepEqual(examList(rows, 2, start + hour).rows, rows)
  assert.equal(examList(rows, 0, start + hour).empty, '本组暂无考试')
})

test('invalid, pending or cancelled school text stays visible without a countdown', () => {
  const rows = parse({ 考试具体时间: '考试取消', 考试时间段: '缓考' }, { ...exam, pending: true },
    { ...exam, 考试具体时间: '2026年2月30日' }, { ...exam, start: '24:00' }, { ...exam, end: '09:00' },
    { ...exam, start: '9:0' }, { ...exam, end: '8:00' }, { ...exam, start: null })
  const view = examList(rows, 1, start + hour)
  assert.equal(view.rows.length, 8)
  assert.equal(view.rows[0].time, '考试取消')
  assert.equal(view.rows[0].type, '缓考')
  assert.ok(view.rows.every(row => countdown(row, start) === ''))
  assert.equal(view.rows.at(-1).time, exam.考试具体时间)
})

test('sorts by start ascending except finished in reverse and preserves duplicates across midnight', () => {
  const rows = parse({ ...exam, 课程名称: '后天', 考试具体时间: '2026/1/3' }, exam, exam,
    { ...exam, 课程名称: '明天', 考试具体时间: '2026-1-2', start: '0:01' })
  const names = (group, now) => examList(rows, group, now).rows.map(row => row.title)
  assert.deepEqual(names(0, start), ['数学', '数学', '明天', '后天'])
  assert.equal(rows[2].time, '1月2日 周五 00:01 – 10:00')
  assert.deepEqual(names(2, start + 49 * hour), ['后天', '明天', '数学', '数学'])
})

test('ignores non-records without treating malformed responses as verified', () => {
  assert.equal(examList(examEntries('[null,{},{"data":[]}]'), 0, start).empty, '暂无已核实的考试记录')
  assert.throws(() => examEntries('{'))
  assert.throws(() => examEntries('{}'))
})

test('offline sample can exercise all three tabs near a Beijing year boundary', () => {
  for (const now of [Date.parse('2026-12-31T16:00Z'), Date.parse('2027-01-08T10:00Z')]) {
    const rows = examEntries(sampleExams(now))
    const view = examList(rows, 0, now)
    assert.deepEqual(view.labels, ['待考试 2', '时间待定 1', '已结束 1'])
    assert.deepEqual(view.rows.map(row => row.title), ['大学物理', '高等数学'])
  }
})
test('home strips cancelled exams even if a start time is known without changing the full list',()=>{
  const raw=JSON.stringify([exam,{...exam,cancelled:true},{...exam,考试具体时间:'已取消'}].map(data=>({data})))
  assert.equal(examEntries(raw,true).length,1)
  assert.equal(examEntries(raw).length,3)
})
