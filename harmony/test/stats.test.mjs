import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'

const read = file => readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
const modules = {}
for (const name of ['JournalData', 'Timetable', 'SchoolTrendsData', 'ExamBoardData', 'StatsData']) {
  const source = read(name).replace(/^import \{ Week, SchoolRow \} .*$/m, '').replace(/^import .* from '\.\/TaskData'$/m, '')
    .replace(/from '\.\/(\w+)'/g, (_, dep) => "from '" + modules[dep] + "'")
  modules[name] = 'data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(source)).toString('base64')
}
const { gradeBand, gradeStats, courseStats, studySeries, taskPlans, moveRange } = await import(modules.StatsData)
const { DateRange, JournalBook, summarize, period } = await import(modules.JournalData)
const term = '2026春季学期'
const prior = '2025秋季学期'

test('non-percentage and missing marks never count as failed courses', () => {
  assert.deepEqual([null, '', '优秀', '101', '-1', '59.5', '60', '70', '80', '90', '100'].map(gradeBand),
    ['其他', '其他', '其他', '其他', '其他', '<60', '60–69', '70–79', '80–89', '90+', '90+'])
})

test('all terms use official cumulative, trends omit missing rank and credits keep raw values', () => {
  const scores = JSON.stringify(['优秀', '86', '59'].map((mark,i) => ({ scope: i ? term : prior,
    data: { kind: '期中成绩查询', course: { 课程名称: '英语', 最终成绩: mark } } })))
  const gpa = JSON.stringify([{ scope: 'cumulative', data: { average_text: '87.00' } },
    { scope: 'semester', data: { from: term, average: 89, rank: [3, 49] } },
    { scope: 'semester', data: { from: prior, average: 83, rank: [0, 49] } }])
  const progress = JSON.stringify([{ data: { credits: [{ 要求学分: 10, 已完成学分: 12 }, { 要求学分: 0 }] } }])
  const all = gradeStats(scores, gpa, progress, '全部学期')
  assert.deepEqual(all.terms, ['全部学期', term, prior])
  assert.equal(all.value, '87.00')
  assert.deepEqual(all.charts[0].points.map(p => p.value), [83, 89])
  assert.deepEqual(all.charts[1].points.map(p => p.detail), ['第3名'])
  assert.deepEqual(all.rings.map(r => r.ratio), [1.2, -1])
  const one = gradeStats(scores, gpa, progress, term)
  assert.equal(one.value, '89')
  assert.deepEqual(one.charts[0].points.map(p => p.value), [1,0,0,1,0,0])
})

test('same class with two teachers counts once, exam dates use Beijing time with pending last', () => {
  const lesson = { name: '英语', day: 1, period: '1-2' }
  const weeks = [{ term, number: 1, lessons: [lesson, lesson, { ...lesson, day: 2 }] }]
  const exams = JSON.stringify([{ scope: prior, data: { 课程名称: '物理' } },
    { scope: term, data: { 课程名称: '数学', pending: true } },
    { scope: term, data: { 课程名称: '英语', 考试具体时间: '2026-01-01', start: '1:00', end: '2:00' } }])
  const stats = courseStats(weeks, exams, term)
  assert.equal(stats.value, '4 节')
  assert.equal(stats.ranking[0].value, 4)
  assert.equal(stats.charts[1].points[0].label, '2026-01-01')
  assert.deepEqual(stats.timeline.map(p => p.label), ['英语', '数学'])
})

test('planned date counts legacy and repeat history once, skips inactive tasks, respects explicit deadlines', () => {
  const day = '2026-12-31'
  const job = { date: day, done: true, finished: 0, history: [] }
  const tasks = [job, { ...job, done: false }, { ...job, done: false, deadline: '2027-01-02' },
    { ...job, paused: true }, { ...job, removed: 1 }, { ...job, finished: 3, history:
      [{ date: day, at: 1 }, { date: day, at: 2, skip: true }, { date: day, at: 3 }] }]
  const plans = taskPlans(tasks, new DateRange(day,day), new Date(2027,0,1).getTime())
  assert.deepEqual([plans.total, plans.finished, plans.overdue], [5,3,1])
})

test('daily and monthly buckets include gaps, custom steps clip at today', () => {
  const range = new DateRange('2024-01-31', '2024-04-02')
  const at = new Date(2024,1,29,12).getTime()
  const stats = summarize(range, new JournalBook(), [], [at,0])
  const series = studySeries(range, stats)
  assert.equal(series.calendar.length, 63)
  assert.deepEqual(series.done.map(p => p.value), [0,1,0,0])
  assert.equal(studySeries(period('月','2024-02-29',range.last),stats).done.length, 29)
  assert.deepEqual(moveRange('自定义', range, true, '2024-04-06'),new DateRange('2024-04-03','2024-04-06'))
  assert.deepEqual(moveRange('自定义', range, false, range.last),new DateRange('2023-11-29','2024-01-30'))
})

test('only enrolled current account can read school cache, hidden grades bypass all reads', async () => {
  const code = read('Stats')
  const methods = code.slice(code.indexOf('  private school()'), code.indexOf('  private learning('))
  const logic = `import { Report, gradeStats, courseStats } from '${modules.StatsData}'
    import { parseWeeks } from '${modules.Timetable}'
    export class Stats { ${methods} }`
  const { Stats } = await import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(logic)).toString('base64'))
  const reads = []
  const view = new Stats()
  view.s = { signedIn: true, school: true, account: { username: 'a' }, schoolRevision: 4,
    gradesHidden: true, schoolCopy: path => { reads.push(path); return '' } }
  view.tab = '成绩'
  view.term = '全部学期'
  view.owner = 'a'
  view.refresh()
  assert.deepEqual(reads, [])
  view.s.gradesHidden = false
  for (const field of ['demo','signedIn','school']) {
    const original = view.s[field]
    view.s[field] = !original
    view.refresh()
    view.s[field] = original
  }
  view.s.account.username = 'b'
  view.refresh()
  assert.deepEqual(reads, [])
  view.s.account.username = 'a'
  view.refresh()
  assert.deepEqual(reads.splice(0), ['school/scores','school/gpa','school/progress'])
  view.s.schoolRevision++
  assert.equal(view.allowed(), false)
  view.tab = '课业'
  view.refresh()
  assert.deepEqual(reads, ['school/schedule/snapshot','school/exams'])
})

test('continuous focus spans split by hour, paused legacy rows only contribute recorded duration', async () => {
  const code = read('Stats')
  const method = code.slice(code.indexOf('  private learning('), code.indexOf('  private step('))
  const source = ['JournalData','FocusLogic','StatsData','StatsUsage'].map(file => read(file)
    .replace(/^import .*$/gm,'').replaceAll('export ','')).join('\n')
  const Stats = Function(stripTypeScriptTypes(source + '\nclass Stats {' + method + '}')+'\nreturn Stats')()
  const view = new Stats()
  view.tab = '专注'
  const start = new Date(2026,11,31,8,55).getTime()
  const end = start + 15 * 60000
  view.s = { readLocal: key => key === 'focusHistory' ? JSON.stringify([
    { start, end, finish: end, seconds: 900, complete: true },
    { end: end + 120000, seconds: 60, complete: false }
  ]) : '' }
  const report = view.learning(new DateRange('2026-12-31','2026-12-31'))
  assert.deepEqual(report.charts[1].points.slice(8,10).map(p=>p.value),[300,660])
  assert.equal(report.charts[2].points.length,365)
  assert.equal(report.items[2],'平均每次|8 分钟')
})
