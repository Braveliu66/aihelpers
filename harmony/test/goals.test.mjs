import { randomUUID } from 'node:crypto'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'

const text = readFileSync(new URL('../entry/src/main/ets/GoalData.ets', import.meta.url), 'utf8')
const { Goal, validGoal, routeStages, updateGoal, progress, homeRows, parseGoals, beijingDay, taskRow } =
  await import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(text)).toString('base64'))
const date = '2028-02-28'

test('manual goals reject empty names, invalid ranges, minutes and missing parents', () => {
  const goal = new Goal('1')
  assert.equal(validGoal(goal), false)
  goal.title = '六级考试'
  goal.start = date
  goal.end = '2028-02-27'
  assert.equal(validGoal(goal), false)
  goal.end = '2028-02-30'
  assert.equal(validGoal(goal), false)
  goal.end = '2028-02-29'
  assert.equal(validGoal(goal), true)
  goal.minutes = -1
  assert.equal(validGoal(goal), false)
  goal.minutes = 10
  goal.parent = '2'
  assert.throws(() => updateGoal([], goal))
})

test('stage suggestions use inclusive Beijing dates, no accidental writes or child-of-stage', () => {
  assert.equal(beijingDay(Date.parse('2028-02-27T16:00:00Z')), date)
  const goal = new Goal('1')
  goal.title = '六级'
  goal.end = '2028-02-29'
  goal.standard = '通过'
  const stages = routeStages([goal], goal, date, randomUUID)
  assert.equal(stages.length, 2)
  assert.equal(stages[0].start, date)
  assert.equal(stages[0].end, date)
  assert.equal(stages[1].start, goal.end)
  assert.equal(stages[1].standard, '通过')
  assert.match(stages[1].title, /模拟考试/)
  const all = [goal, ...stages]
  assert.deepEqual(routeStages(all, goal, date, randomUUID), [])
  const invalid = new Goal('9')
  invalid.parent = stages[0].id
  invalid.title = '不允许'
  assert.throws(() => updateGoal(all, invalid))
})

test('status, stage progress and top-level home rows survive persistence, without mutating old goals', () => {
  const g = new Goal('1')
  g.title = '实习|校招'
  const goals = updateGoal([], g)
  const stages = routeStages(goals, g, date, randomUUID)
  const all = goals.concat(stages)
  const updated = { ...stages[0], status: '已完成', minutes: 40, result: '整理简历' }
  const saved = parseGoals(JSON.stringify(updateGoal(all, updated)))
  assert.equal(all[1].status, '进行中')
  assert.equal(saved.find(x => x.id === updated.id).minutes, 40)
  assert.equal(progress(saved, g), '已完成阶段 · 1 / 3')
  assert.deepEqual(homeRows(saved), ['实习｜校招|已完成阶段 · 1 / 3'])
  assert.throws(() => parseGoals('bad data'))
})

test('new tasks preserve the chosen date and prevent delimiter injection and past dates', () => {
  assert.equal(taskRow(' 写作|练习 ', date, date), '写作｜练习|' + date)
  assert.equal(taskRow(' ', date, date), '')
  assert.equal(taskRow('练习', '2028-02-27', date), '')
})

test('regenerating after removal assigns new IDs even for the same stage names and dates', () => {
  const parent = new Goal(randomUUID())
  parent.title = '考研'
  const before = routeStages([parent], parent, date, randomUUID)
  const after = routeStages([parent], parent, date, randomUUID)
  assert.deepEqual(before.map(s => s.title), after.map(s => s.title))
  assert.equal(new Set([...before, ...after].map(s => s.id)).size, 6)
  assert.ok(after.every(stage => stage.parent === parent.id))
})
test('home shows only active root goals ordered by nearest end date and counts all child steps',()=>{
  const goals=[{...new Goal('a'),title:'未定'},{...new Goal('b'),title:'近期',end:'2027-01-10'},
    {...new Goal('c'),title:'已完成',status:'已完成'},{...new Goal('d'),parent:'b',status:'已完成'}]
  assert.deepEqual(homeRows(goals),['近期|已完成阶段 · 1 / 1','未定|进行中'])
})
