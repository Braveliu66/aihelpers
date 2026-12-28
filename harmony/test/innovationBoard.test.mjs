import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'

const source = name => readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8')
const code = stripTypeScriptTypes(source('InnovationBoardData'))
const { innovationGroups } = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))
const row = (category, detail) => ({ scope: 'all', data: { category, detail, source: '创新学分' } })
const groups = rows => innovationGroups(JSON.stringify(rows))

test('Android Credits preserves category and within-category order, including duplicate records', () => {
  const entries = [
    ['竞赛', '竞赛名称'], ['课程', '课程名称'], ['项目学习计划', '项目名称'], ['讲座', '讲座名称'],
    ['大创', '项目名称'], ['创业实践', '公司名称'], ['论文', '论文名称'], ['专利', '专利名称']
  ]
  const rows = entries.map(([category, key]) => row(category, { [key]: '  ' + category + '示例  ' }))
  const result = groups([...rows, row('竞赛', { 竞赛名称: '另一项' }), rows[0]])
  assert.deepEqual(result.map(g => g.category), entries.map(([category]) => category))
  assert.deepEqual(result.map(g => g.items[0].title), entries.map(([category]) => category + '示例'))
  assert.deepEqual(result[0].items.map(item => item.title), ['竞赛示例', '另一项', '竞赛示例'])
})

test('name priority, category fallback, zero and original credit precision match Android', () => {
  const { items } = groups([
    row('课程', { 课程名称: ' ', 讲座名称: null, 项目名称: ' 第一 ', 竞赛名称: '第二', 学分: 0 }),
    row('课程', { 学分: ' 1.00 ', 审核状态: '待审核' }),
    row('课程', { 学分: ' ', 年度: null, 结题状态: ' ' })
  ])[0]
  assert.deepEqual(items.map(x => [x.title, x.credits]), [['第一', '0 学分'], ['课程', '1.00 学分'], ['课程', '']])
  assert.deepEqual(items[2].fields, [])
})

test('only the eleven Android fields appear in label order, without identifiers or unrelated content', () => {
  const labels = ['学年学期', '年度', '类别', '类别名称', '项目类型', '成立时间', '发表时间', '出版年份', '发表年份',
    '结题状态', '审核状态']
  const detail = Object.fromEntries(labels.map((label, i) => [label, ' ' + i + ' ']).reverse())
  const result = groups([row('论文', { ...detail, 论文编号: 'private', extra: 'private', 学分: null })])
  assert.deepEqual(result[0].items[0].fields.map(f => [f.label, f.value]), labels.map((k, i) => [k, String(i)]))
  assert.doesNotMatch(JSON.stringify(result), /private/)
})

test('missing data is skipped, missing detail keeps only its category, invalid snapshots fail closed', () => {
  assert.deepEqual(groups([]), [])
  assert.deepEqual(groups([{}, { data: null }, { data: [] }]), [])
  const result = groups([row('项目学习计划'), row('项目学习计划', null), row('专利', {})])
  assert.deepEqual(result[0].items, [])
  assert.equal(result[1].items[0].title, '专利')
  assert.throws(() => innovationGroups('{'))
  assert.throws(() => innovationGroups('{}'))
})

test('refresh replaces records, clears them on failure, and rejects stale readers even when marks are hidden', () => {
  const sourceCode = source('InnovationBoard')
  const methods = sourceCode.slice(sourceCode.indexOf('  aboutToAppear()'), sourceCode.indexOf('  @Builder'))
  const Page = Function('innovationGroups', 'ConfigurationConstant',
    'return ' + stripTypeScriptTypes('class Page {\n' + methods + '}'))(innovationGroups, { ColorMode: { COLOR_MODE_DARK: 1 } })
  const pane = new Page()
  pane.getUIContext = () => ({ getHostContext: () => ({ config: { colorMode: 1 } }) })
  pane.s = { account: { username: 'a' }, signedIn: true, schoolRevision: 0, gradesHidden: true }
  pane.raw = JSON.stringify([row('课程', { 学分: 0 })])
  pane.aboutToAppear()
  assert.equal(pane.groups[0].items[0].credits, '0 学分')
  pane.raw = JSON.stringify([row('讲座', { 学分: 1 })])
  pane.refresh()
  assert.deepEqual(pane.groups.map(group => group.category), ['讲座'])
  pane.raw = '{'
  pane.refresh()
  assert.deepEqual(pane.groups, [])
  assert.equal(pane.failed, true)
  for (const patch of [{ signedIn: false }, { demo: true }, { schoolRevision: 1 }, { account: { username: 'b' } }]) {
    const initial = pane.s
    pane.s = { ...initial, ...patch }
    pane.raw = JSON.stringify([row('讲座', { 学分: 1 })])
    pane.refresh()
    assert.equal(pane.allowed(), false)
    assert.deepEqual(pane.groups, [])
    pane.s = initial
  }
})
