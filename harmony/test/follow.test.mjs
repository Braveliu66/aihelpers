import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'

const source = name => readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8')
const modules = new Map()
for (const name of ['Timetable', 'GoalData', 'Feed', 'DailyData', 'FollowData']) {
  let script = stripTypeScriptTypes(source(name))
  for (const [key, uri] of modules) script = script.replaceAll("'./" + key + "'", "'" + uri + "'")
  modules.set(name, 'data:text/javascript;base64,' + Buffer.from(script).toString('base64'))
}
const { parseFollow, changeSource, toggleWatch, accepts, readFollow, sources, homeAdvice } =
  await import(modules.get('FollowData'))
const empty = parseFollow('')
const one = { source: 'TASKS', id: '1', title: '复习' }
const exam = { source: 'EXAMS', id: '', title: '高数' }
const active = () => true

test('no default grants, corrupt state fails closed and school grants require current authorization', () => {
  assert.equal(sources.length, 10)
  assert.deepEqual(empty, { enabled: [], watches: [] })
  assert.throws(() => parseFollow('{"enabled":["unknown"],"watches":[]}'))
  assert.throws(() => parseFollow('{"enabled":[],"watches":[{}]}'))
  assert.throws(() => changeSource(empty, 'EXAMS', true, false))
  assert.throws(() => toggleWatch(empty, exam, false))
})

test('single-item matching is independent, category revocation clears only its items', () => {
  const two = toggleWatch(toggleWatch(empty, one, false), exam, true)
  assert.equal(accepts(two, { ...one, title: '改名' }), true)
  assert.equal(accepts(two, { ...one, id: '2' }), false)
  assert.equal(accepts(two, { ...exam, id: 'exam-id' }), true)
  assert.equal(accepts(two, { ...exam, source: 'SCHEDULE' }), false)
  const all = changeSource(two, 'EXAMS', true, true)
  assert.equal(accepts(all, { ...exam, title: '英语' }), true)
  assert.deepEqual(changeSource(all, 'EXAMS', false, false).watches, [one])
  assert.deepEqual(toggleWatch(all, exam, false).enabled, ['EXAMS'])
  assert.deepEqual(parseFollow(JSON.stringify(two)), two)
  assert.deepEqual(empty.watches, [])
})

test('no reads before authorization or after account change, completed tasks ignored', async () => {
  const session = { school: false, rows: () => ['复习|2020-01-01', '已完成|2020-01-01'], taskId: () => '1',
    done: ['已完成|2020-01-01'], readLocal: () => '' }
  assert.deepEqual(await readFollow(session, empty, 'TASKS', active), [])
  assert.deepEqual(await readFollow(session, toggleWatch(empty, one, false), 'TASKS', () => false), [])
  const result = await readFollow(session, toggleWatch(empty, one, false), 'TASKS', active)
  assert.deepEqual(result.map(row => row.title), ['复习'])
  await assert.rejects(readFollow(session, toggleWatch(empty, exam, true), 'EXAMS', active))
})

test('academic reads suppress grade and rank values and cancelled exams', async () => {
  const session = { school: true, api: async path => {
    if (path === 'school/scores') return JSON.stringify([{ scope: '2026秋', key: 'a', data: {
      course: { 课程名称: '高数', 最终成绩: '91.5' } } }])
    if (path === 'school/exams') return JSON.stringify([{ scope: '2026秋', key: 'a', data: {
      课程名称: '高数', cancelled: true } }])
    throw Error(path)
  } }
  const results = await readFollow(session, changeSource(empty, 'GRADES', true, true), 'GRADES', active)
  assert.equal(results[0].title, '高数')
  assert.doesNotMatch(JSON.stringify(results), /91\.5/)
  assert.deepEqual(await readFollow(session, changeSource(empty, 'EXAMS', true, true), 'EXAMS', active), [])
})

test('article watch only checks the selected detail, unavailable channels never show stale content', async () => {
  const id = '00000000-0000-4000-b000-000000000011'
  const watched = toggleWatch(empty, { source: 'NOTICES', id, title: '报名' }, true)
  let status = 'ready'
  const paths = []
  const session = { api: async path => {
    paths.push(path)
    if (path === 'campus/sources') return JSON.stringify({ items: [{ channel: 'notice', state: status }] })
    return JSON.stringify({ id, title: '报名更新', channel: 'notice', facts: {}, publishedAt: '2026-12-21T00:00:00Z' })
  } }
  const result = await readFollow(session, watched, 'NOTICES', active)
  assert.equal(result[0].title, '报名更新')
  assert.deepEqual(paths, ['campus/sources', 'campus/articles/' + id])
  status = 'expired'
  assert.deepEqual(await readFollow(session, watched, 'NOTICES', active), [])
})

test('a one-time picker does not grant a category or retain details, and stale reads are dropped', async () => {
  const s = { school: true, api: async () => JSON.stringify([{ scope: '2026秋', key: 'a', data: {
    course: { 课程名称: '高数', 最终成绩: '91.5' } } }]) }
  const [result] = await readFollow(s, empty, 'GRADES', active, true)
  assert.equal(result.title, '高数')
  const chosen = toggleWatch(empty, result, true)
  assert.deepEqual(chosen, { enabled: [], watches: [{ source: 'GRADES', id: '2026秋:a', title: '高数' }] })
  let valid = true
  const delayed = readFollow(s, chosen, 'GRADES', () => valid)
  valid = false
  assert.deepEqual(await delayed, [])
})

test('only matching week, term and current-day room snapshots are shown', async () => {
  const now = Date.now()
  const weekday = (new Date(now + 8 * 3600000).getUTCDay() + 6) % 7
  const dates = Array.from({ length: 7 }, (_, i) => new Date(now + 8 * 3600000 + (i - weekday) * 86400000)
    .toISOString().slice(5, 10).replace('-', '/'))
  const schedule = { weeks: [{ scope: '本学期', key: '第1周', checkedAt: new Date(now).toISOString(),
    data: { term: '本学期', week: '第1周', entries: [], dates } }] }
  const batch = { term: '本学期', checked_at: new Date(now).toISOString(),
    rooms: [{ week: 1, room: '101', building: '主楼', availableMondayToSunday: dates.map(() => ['1,2']) }] }
  const s = { school: true, api: async path => JSON.stringify(path === 'school/rooms' ? batch : schedule) }
  const rooms = () => readFollow(s, changeSource(empty, 'ROOMS', true, true), 'ROOMS', active)
  assert.equal((await rooms())[0].title, '101')
  batch.term = '上学期'
  assert.deepEqual(await rooms(), [])
  batch.term = '本学期'
  batch.checked_at = new Date(now - 86400000).toISOString()
  assert.deepEqual(await rooms(), [])
})
test('home advice only uses opted-in local sources, respects exams, dismissal, expiry and withdrawal',()=>{
  const now=Date.parse('2027-01-04T05:00:00+08:00')
  const prefs={enabled:[],watches:[]}
  const exam={key:'e1',scope:'term',data:{课程名称:'数学',考试具体时间:'2027年01月04日 10:00',start:'10:00',end:'12:00',考试地点:'A'}}
  let reads=0, ignored=[]
  const s={account:{expiresAt:now/1000+86400},signedIn:true,school:true,taskDocs:[],
    readLocal:k=>JSON.stringify(k==='assistant.follow.v1'?prefs:ignored),
    schoolCopy:()=>{reads++;return JSON.stringify([exam])}}
  const key=v=>v
  assert.equal(homeAdvice(s,now,key),undefined)
  assert.equal(reads,0)
  prefs.watches.push({source:'EXAMS',id:'term:e1',title:'数学'})
  const note=homeAdvice(s,now,key)
  assert.equal(note.page,'考试安排')
  assert.match(note.reason,/今天考试/)
  ignored=[note.key]
  assert.equal(homeAdvice(s,now,key),undefined)
  exam.data.考试地点='B'
  assert.match(homeAdvice(s,now,key).detail,/B/)
  assert.equal(homeAdvice(s,now+8*3600000,key),undefined)
  s.school=false
  assert.equal(homeAdvice(s,now,key),undefined)
  prefs.enabled=['TASKS']
  s.taskDocs=[{id:'t',title:'实验',date:'2027-01-03'}]
  assert.equal(homeAdvice(s,now,key).page,'待办清单')
  s.taskDocs[0].done=true
  assert.equal(homeAdvice(s,now,key),undefined)
  s.account.expiresAt=now/1000
  s.school=true
  assert.equal(homeAdvice(s,now,key),undefined)
})
