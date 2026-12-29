import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const read = name => readFileSync(new URL('../' + name, import.meta.url), 'utf8')
const source = stripTypeScriptTypes(read('entry/src/main/ets/Preview.ets'))
const { PreviewSource, topics, targets, cards, groups, settings, states, move, matchTool, timetable, periods, lessonAt, matchesSection, recordKey } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
const provider = new PreviewSource()

test('app requests only haptics, internet and system reminders and keeps worker private', () => {
  const spec = JSON.parse(read('entry/src/main/module.json5')).module
  assert.equal(spec.mainElement, 'EntryAbility')
  assert.deepEqual((spec.requestPermissions ?? []).map(p => p.name), ['ohos.permission.VIBRATE', 'ohos.permission.INTERNET','ohos.permission.PUBLISH_AGENT_REMINDER'])
  const worker = spec.extensionAbilities.find(a=>a.type==='workScheduler')
  assert.equal(worker.exported,false)
  assert.equal(worker.name,'MessageWorker')
  assert.doesNotMatch(source, /Transport|NetworkKit|\.api\(/)
})
test('Android actions have destinations in the demo catalog', () => {
  const tabs = read('../Android/app/src/main/java/cn/youpu/campus/CampusTabs.kt')
  const actions = tabs.slice(tabs.indexOf('when (name) {'), tabs.indexOf('ObserveUsage('))
  const expected = [...actions.matchAll(/^\s*((?:"[^"]+"(?:, )?)+) ->/gm)]
    .flatMap(m => [...m[1].matchAll(/"([^"]+)"/g)].map(s => s[1]))
  assert.ok(expected.length >= 30)
  const catalog = new Set(topics.map(t => t.name))
  for (const name of expected) assert.ok(catalog.has(provider.page(name).name), name)
})
test('bundle name respects Huawei reserved segments and differs from Android', () => {
  const id = JSON.parse(read('AppScope/app.json5')).app.bundleName
  assert.ok(id.length >= 7 && id.length <= 128)
  assert.match(id, /^[A-Za-z](?:[A-Za-z0-9_]*[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9_]*[A-Za-z0-9])?){2,}$/)
  const reserved = ['oh','ohos','harmony','harmonyos','openharmony','system']
  for (const segment of id.split('.')) assert.ok(!reserved.includes(segment.toLowerCase()), segment)
  assert.ok(!read('../Android/app/build.gradle.kts').includes('"' + id + '"'))
})
test('all Android tools, home targets and secondary links resolve', () => {
  const tools = read('../Android/app/src/main/java/cn/youpu/campus/CampusTools.kt')
  const labels = [...tools.matchAll(/Tool\("([^"]+)"/g)].map(m => m[1])
  assert.ok(labels.length >= 21)
  for (const name of labels) assert.ok(groups.flat().includes(name), name)
  assert.equal(new Set(topics.map(t => t.name)).size, topics.length)
  assert.equal(targets.length, cards.length)
  assert.equal(states.length, 6)
  const links = [...groups.flat(), ...settings.flat(), ...targets, ...topics.flatMap(t => t.links)]
  for (const name of links) assert.ok(topics.includes(provider.page(name)), name)
})
test('reordering never changes original shortcuts or silently loses out-of-bounds entries', () => {
  const old = ['a','b','c']
  assert.deepEqual(move(old, 0, 2), ['b','c','a'])
  assert.deepEqual(move(old, 2, 0), ['c','a','b'])
  assert.deepEqual(move(old, -1, 0), old)
  assert.deepEqual(move(old, 1, 3), old)
  assert.deepEqual(old, ['a','b','c'])
})
test('Android search aliases, case and whitespace', () => {
  for (const [query, name] of [[' 查分 ', '查成绩'], ['课表', '课程表'], ['ai日报', 'AI 日报'], ['自习室', '空闲教室'], ['二手', '闲置集市']]) {
    assert.ok(matchTool(name, query), query)
  }
  assert.ok(!matchTool('课程表', '查分'))
})
test('weekly overview and daily lessons agree, including empty weekends', () => {
  for (const [day, rows] of timetable.entries()) {
    assert.deepEqual(periods.map(time => lessonAt(day, time)).filter(Boolean), rows)
  }
  assert.equal(lessonAt(6, '08:00'), '')
})
test('event date and library categories select only matching examples', () => {
  assert.ok(matchesSection('活动日历', '12 月 29 日', '摄影展|12 月 29 日 · 16:00', false))
  assert.ok(!matchesSection('活动日历', '12 月 30 日', '摄影展|12 月 29 日 · 16:00', false))
  assert.ok(matchesSection('个人知识库', '文件', '记录.pdf|2 页', false))
  assert.ok(!matchesSection('个人知识库', '收藏', '记录.pdf|2 页', false))
})
test('same text in two modules keeps separate marks, only saved events appear in My Events', () => {
  const row = '复习|今天'
  assert.notEqual(recordKey('待办清单', row), recordKey('活动日历', row))
  assert.equal(recordKey('我的活动', row), recordKey('活动日历', row))
})
