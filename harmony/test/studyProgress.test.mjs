import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'

const source = file => readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
const { studyReport, progressLabels, StudyReport } = await import('data:text/javascript;base64,' +
  Buffer.from(stripTypeScriptTypes(source('StudyProgressData'))).toString('base64'))
const report = data => studyReport(JSON.stringify([{ data }, { data: { counts: [{ 要求门数: 99 }] } }]))

test('learning progress uses four Android tabs in order and only the first school report', () => {
  const result = report({
    counts: [{ 未完成门数: 2, 已完成门数: 0, 要求门数: ' 2 ' }],
    credits: [{ 要求学分: '1.50', 已完成学分: '1.75', 未完成学分: '0.00' }],
    categories: [{ 学分类别: ' 选修 ', 模块名称: '其它', '已完成学分|要求学分': '2.50|4', 是否必修: '否' }],
    modules: [{ 模块名称: '实践', 模块是否通过: '否' }, { 模块名称: '实践', 模块是否通过: '是' }]
  })
  assert.equal(result.message, '')
  assert.deepEqual(progressLabels, ['门数', '学分', '学分类别', '课程模块'])
  assert.deepEqual(result.groups.map(group => group.map(row => row.title)),
    [['学习进度 · 门数'], ['学习进度 · 学分'], ['选修'], ['实践', '实践']])
  assert.deepEqual(result.groups[0][0].fields.map(f => [f.label, f.value]),
    [['要求门数', '2'], ['已完成门数', '0'], ['未完成门数', '2']])
  assert.deepEqual(result.groups[1][0].fields.map(f => f.value), ['1.50', '1.75', '0.00'])
  assert.deepEqual(result.groups[2][0].fields.map(f => [f.label, f.value]),
    [['是否必修', '否'], ['已完成学分 / 要求学分', '2.50|4']])
  assert.deepEqual(result.groups[3].map(r => r.fields[0].value), ['否', '是'])
})

test('blank and private fields are excluded and only labels change the separator', () => {
  const result = report({ modules: [null, [], { 学分类别: ' ', 模块名称: ' 通识 ', 要求门数: null, 已完成门数: ' ',
    '已完成模块数|要求模块数': '2 | 4', '已完成门数|要求门数': '5 / 6', 备注: 'private', 模块是否通过: false }] })
  assert.equal(result.groups[3].length, 1)
  assert.equal(result.groups[3][0].title, '通识')
  assert.deepEqual(result.groups[3][0].fields.map(f => [f.label, f.value]),
    [['已完成门数 / 要求门数', '5 / 6'], ['已完成模块数 / 要求模块数', '2 | 4'], ['模块是否通过', 'false']])
  assert.doesNotMatch(JSON.stringify(result), /private/)
})

test('distinguishes no records, missing report and a valid report with an empty tab', () => {
  assert.equal(studyReport('[]').message, '暂未获取到完整记录')
  for (const raw of ['[{}]', '[null]', '[{"data":[]}]', 'null', 'broken']) {
    assert.equal(studyReport(raw).message, '暂无已核实的学习进度')
  }
  assert.deepEqual(report({ categories: {} }).groups, [[], [], [], []])
  assert.equal(report({}).message, '')
})

test('new snapshots retain selection and stale accounts, demos or cleared copies cannot show the report', () => {
  const view = source('StudyProgress')
  const methods = view.slice(view.indexOf('  aboutToAppear()'), view.indexOf('  @Builder'))
  const Page = Function('studyReport', 'StudyReport', 'return ' + stripTypeScriptTypes('class Page {\n' + methods + '}'))(
    studyReport, StudyReport)
  const pane = new Page()
  pane.s = { signedIn: true, schoolRevision: 4, account: { username: 'a' } }
  pane.raw = JSON.stringify([{ data: { credits: [{ 已完成学分: 2 }] } }])
  pane.aboutToAppear()
  pane.selected = 1
  assert.equal(pane.rows()[0].fields[0].value, '2')
  pane.raw = JSON.stringify([{ data: { credits: [{ 已完成学分: 3 }] } }])
  pane.refresh()
  assert.equal(pane.rows()[0].fields[0].value, '3')
  for (const patch of [{ account: { username: 'b' } }, { demo: true }, { schoolRevision: 5 }, { signedIn: false }]) {
    const session = pane.s
    pane.s = { ...session, ...patch }
    assert.equal(pane.allowed(), false)
    pane.refresh()
    assert.deepEqual(pane.report.groups, [])
    pane.s = session
    pane.refresh()
  }
})
