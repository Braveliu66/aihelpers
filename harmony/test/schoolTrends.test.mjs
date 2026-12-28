import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
const code = readFileSync(new URL('../entry/src/main/ets/SchoolTrendsData.ets', import.meta.url), 'utf8')
const { records, chart, scores, mayRead } = await import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(code)).toString('base64'))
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

test('both views discard parsed records on hide, reject a new reader and skip parsing while hidden', () => {
  for (const view of ['SchoolTrends','ScoreDetails']) {
    const source = readFileSync(new URL('../entry/src/main/ets/' + view + '.ets', import.meta.url),'utf8')
    const methods = source.slice(source.indexOf('  aboutToAppear()'), source.indexOf('  @Builder'))
    const Page = Function('mayRead','records','chart','return ' + stripTypeScriptTypes('class Page {\n' + methods + '}'))(
      mayRead, records, chart)
    const pane = new Page()
    pane.s = { signedIn:true, account:{username:'a'} }
    pane.raw = JSON.stringify(view === 'SchoolTrends' ? terms : [{scope:'2026春',data:{course:{课程名称:'样本',成绩:'88'}}}])
    pane.group = 'semester'
    pane.hidden = false
    pane.aboutToAppear()
    assert.ok(pane.rows.length)
    pane.expanded = 0
    pane.hidden = true
    pane.raw = '{'
    pane.refresh()
    assert.equal(pane.failed, false)
    assert.deepEqual(pane.rows, [])
    if (view === 'SchoolTrends') assert.deepEqual(pane.points, [])
    else assert.equal(pane.expanded, -1)
    pane.hidden = false
    pane.s.account = { username:'b' }
    assert.equal(pane.allowed(),false)
    pane.refresh()
    assert.equal(pane.failed,false)
    assert.deepEqual(pane.rows, [])
  }
})
