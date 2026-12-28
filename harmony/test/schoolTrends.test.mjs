import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
const code = readFileSync(new URL('../entry/src/main/ets/SchoolTrendsData.ets', import.meta.url), 'utf8')
const data = await import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(code)).toString('base64'))
const { records, chart, scores, gradeSummary, chartTicks, termAt } = data
function item(from, average_text, rank, day = 11, scope = 'semester') {
  return { scope, checkedAt: '2026-12-' + day + 'T18:00:00Z', data: { from, average_text, rank, secret: 'private' } }
}
const parse = (rows, group) => records(JSON.stringify(rows), group)
const terms = [item('2026秋季', '85', [1,0]), item('2026春季','91.700',[4,100]),item('2025秋季','90.50',[6,100])]

test('semester chart never connects missing semesters or ranks with a changed cohort', () => {
  const avg = chart(parse(terms, 'semester'), false)
  assert.deepEqual(avg.map(p => p.label), ['90.50','91.700','85'])
  assert.equal(avg[1].connect, true)
  assert.equal(avg[2].connect, false)
  const rank = chart(parse([...terms,item('2026夏季','',[3,101])], 'semester'), true)
  assert.equal(rank.length, 3)
  assert.ok(rank[1].y < rank[0].y)
  assert.equal(rank[2].connect, false)
  assert.deepEqual(chart(parse([item('2026春季', '', [0,1])], 'semester'), false), [])
})

test('history uses cumulative snapshots only, retains the first identical observation and Beijing time', () => {
  const row = item('2025秋季','84.00',[2,20],16,'cumulative')
  row.history = [item('2025秋季','86.0',[2,20],14),item('2025秋季','84',[2,20],11),
    item('2025秋季','84.0',[2,20],12),{ checkedAt:'bad',data: row.data }]
  const history = parse([row, ...terms], 'history')
  assert.deepEqual(history.map(r => r.mark), ['84.00','86.0','84'])
  assert.equal(history[2].title, '2026-12-12 02:00:00')
  assert.equal(JSON.stringify(history).includes('private'), false)
  assert.deepEqual(parse(terms,'cumulative'), [])
  assert.equal(parse([{ ...row, history: undefined }], 'history').length, 1)
})

test('grade and course details whitelist fields, preserve zero, and support search, semester and exam filters', () => {
  const raw = JSON.stringify([{ scope: '2026春', data: { kind:'期末成绩查询',course: {
    课程名称:'ABC实践', 最终成绩:0, 成绩:70, 是否考试课:'是', 成绩备注:'复核', 私密字段:'private' } } },
    {scope:'2025秋',data:{course:{课程名称:'其他'}}}])
  const rows = records(raw,'scores')
  assert.equal(scores(rows, '2026春',' abc ',true)[0].mark,'0')
  assert.equal(scores(rows, '2025秋','',true).length,0)
  assert.equal(scores(rows, '','',false)[1].mark,'待公布')
  assert.match(rows[0].details,/复核/)
  assert.doesNotMatch(JSON.stringify(rows),/private/)
  assert.equal(parse([{scope:'courses',data:{term:'2026春',name:'实验',points:0}}],'courses')[0].details.includes('0'), true)
})

test('summary matches the selected term only and compares consecutive verified semesters', () => {
  const rows = parse([...terms, item('2026夏季','91.70',[5,101])], 'semester')
  const cumulative = parse([item('2025秋季','90.90',[5,101],11,'cumulative')], 'cumulative')
  assert.equal(gradeSummary(rows, cumulative, '').mark, '90.90')
  assert.equal(gradeSummary(rows, [], '').mark, '')
  assert.equal(gradeSummary(rows, cumulative, '2024秋').mark, '')
  const spring = gradeSummary(rows, cumulative, '2026春季学期')
  assert.equal(spring.mark, '91.700')
  assert.equal(spring.rank, '4 / 100')
  assert.equal(spring.markChange, '↑ 1.2')
  assert.equal(spring.rankChange, '↑ 2 名')
  assert.equal(rows[1].markChange, '持平')
  assert.equal(rows[1].rankChange, '')
  assert.equal(rows[0].markChange, '↓ 6.7')
  assert.equal(rows[0].rankChange, '')
  assert.equal(parse(terms, 'semester')[0].markChange, '')
  const duplicate = parse([...terms, terms[1]], 'semester')
  assert.equal(gradeSummary(duplicate, [], '2026春').rank, '')
})

test('four ticks, inverted ranks and clamped touch use the same verified points', () => {
  const rows = parse(terms, 'semester')
  const marks = chart(rows,false)
  const ranks = chart(rows,true)
  assert.deepEqual(chartTicks(marks,false), [94,91,88,85])
  assert.deepEqual(chartTicks(ranks,true), [4,5,6,7])
  assert.equal(ranks[1].y, 32)
  assert.equal(marks[2].y, 130)
  assert.equal(termAt(marks, -2, 80), '2025秋季')
  assert.equal(termAt(marks, 80, 80), '2026春季')
  assert.equal(termAt(marks, 300, 80), '2026秋季')
  assert.equal(termAt([], 0, 80), '')
  assert.deepEqual(chartTicks(chart(rows.slice(0,1),false),false), [88,87,86,85])
})

test('chart follows a horizontal drag only when all points fit the viewport', () => {
  const source = readFileSync(new URL('../entry/src/main/ets/SchoolTrendsChart.ets', import.meta.url),'utf8')
  const methods = source.slice(source.indexOf('  columnWidth()'), source.indexOf('  build()'))
  const Trend = Function('TouchType','termAt','return ' + stripTypeScriptTypes('class Trend {\n' + methods + '}'))(
    { Down: 0, Move: 1 }, termAt)
  const graph = new Trend()
  graph.points = chart(parse(terms,'semester'),false)
  const selections = []
  graph.choose = term => selections.push(term)
  const touch = (type,x,y) => graph.touch({ type, touches: [{ x,y }] })
  graph.viewport = 240
  touch(0, 10, 10)
  touch(1, 19, 56)
  touch(1, 94, 11)
  graph.viewport = 150
  touch(0, 10, 10)
  touch(1, 130, 10)
  assert.deepEqual(selections,['2026春季'])
})

function page(view) {
  const source = readFileSync(new URL('../entry/src/main/ets/' + view + '.ets', import.meta.url),'utf8')
  const methods = source.slice(source.indexOf('  aboutToAppear()'), source.indexOf('  @Builder'))
  const Page = Function(...Object.keys(data),'return ' + stripTypeScriptTypes('class Page {\n' + methods + '}'))(...Object.values(data))
  const pane = new Page()
  pane.s = { signedIn:true, account:{username:'a'}, schoolRevision:1 }
  pane.raw = JSON.stringify(view === 'SchoolTrends' ? terms : ['2025秋', '2026春'].map(scope =>
    ({ scope, data:{course:{课程名称:'样本',成绩:'88'}} })))
  pane.gpa = JSON.stringify(terms)
  pane.group = 'semester'
  pane.hidden = false
  pane.aboutToAppear()
  return pane
}

test('scores start at the newest semester, follow chart selection and tolerate missing GPA', () => {
  const pane = page('ScoreDetails')
  assert.equal(pane.term,'2026春')
  assert.equal(pane.summary.markChange,'↑ 1.2')
  pane.expanded = 1
  pane.chooseTerm('2025秋季')
  assert.equal(pane.term,'2025秋')
  assert.equal(pane.expanded,-1)
  pane.chooseTerm('2026秋季')
  assert.equal(pane.term,'2025秋')
  pane.chooseTerm('')
  assert.equal(pane.term,'')
  assert.equal(pane.summary.rank,'')
  pane.gpa = '{'
  pane.refreshGpa()
  assert.equal(pane.summary.mark,'')
  assert.equal(pane.rows.length,2)
})

test('both views discard parsed records on hide, reject a new reader and skip parsing while hidden', () => {
  for (const view of ['SchoolTrends','ScoreDetails']) {
    const pane = page(view)
    assert.ok(pane.rows.length)
    pane.expanded = 0
    pane.hidden = true
    pane.raw = '{'
    pane.refresh()
    assert.equal(pane.failed, false)
    assert.deepEqual(pane.rows, [])
    assert.deepEqual(pane.points, [])
    assert.deepEqual(pane.ranks, [])
    if (view === 'ScoreDetails') {
      assert.equal(pane.expanded, -1)
      assert.equal(pane.summary.mark,'')
      assert.deepEqual(pane.semesters,[])
      assert.deepEqual(pane.cumulative,[])
      assert.deepEqual(pane.terms,[])
    }
    pane.hidden = false
    pane.s.schoolRevision++
    assert.equal(pane.allowed(),false)
    pane.s.schoolRevision--
    pane.s.account = { username:'b' }
    assert.equal(pane.allowed(),false)
    pane.refresh()
    assert.equal(pane.failed,false)
    assert.deepEqual(pane.rows, [])
  }
})
