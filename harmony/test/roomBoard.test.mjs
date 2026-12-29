import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const read = file => readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
const source = code => 'data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(code)).toString('base64')
const { sampleRooms, RoomCalendar, RoomList, roomGrid, toggleRange, validateRoomBatch, roomDescription, roomSnapshotNeedsSync } =
  await import(source(read('RoomBoardData').replace('Batch, Room, Week, ', '').replace("'./Timetable'", "'" + source(read('Timetable')) + "'")))

const room = (room, slots = [], week = 18) => ({ week, room, building: '宁学楼', availableMondayToSunday: [slots, []] })
const batch = { first_week: 17, last_week: 19, term: '2026秋', checked_at: '2026-12-31T15:59Z',
  rooms: [room('M楼-102', [], 17), room('M楼-108'), room('M楼-201', [], 19)] }
const now = Date.parse('2026-12-31T16:00Z')
const dates = ['12/28', '12/29', '12/30', '12/31', '01/01', '01/02', '01/03']
const schedule = JSON.stringify({ weeks: [{ scope: batch.term, key: '第18周', checkedAt: batch.checked_at,
  data: { term: batch.term, week: '第18周', dates, entries: [] } }] })
const calendar = (data, copy = schedule) => new RoomCalendar(JSON.stringify(data), copy, now)

test('Shanghai week uses matching school dates only, skips elapsed weeks and labels stale data', () => {
  const c = calendar(batch)
  assert.deepEqual(c.weeks.map(w => w.number), [18, 19])
  assert.equal(c.today, '01/01')
  assert.equal(c.weeks[0].title, '12月28日–1月3日 · 第18周')
  assert.equal(c.weeks[1].title, '第19周 · 日期待核实')
  assert.equal(c.checked, '教务系统 · 12-31 23:59 更新 · 今日尚未更新')
  assert.equal(calendar({...batch, checked_at: '2026-12-31T16:00Z'}).checked, '教务系统 · 01-01 00:00 更新')
  assert.equal(calendar(batch, '{').weeks[0].title, '第17周 · 日期待核实')
  assert.equal(calendar({...batch,term:'其他'}).error, '空教室快照属于其他学期，请等待本学期更新。')
  assert.equal(calendar({...batch,last_week:17}).error, '尚未取得本周空教室数据。')
  assert.match(calendar(null).error, /暂无|尚未获取/)
})

test('incomplete or invalid snapshots cannot overwrite a complete offline copy', () => {
  validateRoomBatch('null')
  validateRoomBatch(JSON.stringify(batch))
  for (const data of [{...batch,rooms:batch.rooms.slice(1)}, {...batch,last_week:54},
    {...batch, rooms:[...batch.rooms, room('X', [], 20)]}, {...batch, rooms:null}, {}]) {
    assert.throws(() => validateRoomBatch(JSON.stringify(data)))
  }
})

test('mixed buildings retain original names, explicit floor wins and other sorts last', () => {
  const list = new RoomList(['M楼-108', 'M楼－ 102', 'M楼201', 'M楼-1301', 'E楼-406',
    '7公寓-东211', '12公寓-二楼讲竹堂', '工程训练中心'].map(name => room(name)), 18)
  assert.deepEqual(list.blocks, ['E楼','M楼','宁学楼'])
  assert.deepEqual(list.floors('M楼'), [1,2,0])
  assert.equal(list.rows[5].floor, 2)
  assert.equal(list.rows[6].floor, 2)
  const find = search => roomGrid(list.rows, 'M楼', 1, search, [], 0).map(r => r.shortName)
  assert.deepEqual(find('  '), ['M102','M108'])
  assert.deepEqual(find(' e40 '), ['E406'])
  assert.equal(find('宁学楼').length, 8)
  assert.deepEqual(find('M楼－'), ['M102'])
})

test('duplicate names remain visible, invalid days are unknown and only contiguous free blocks match', () => {
  const rows = new RoomList([{...room('M楼-102',['3,4','1,2','3,4']), ambiguous:true},
    room('M楼-102',['1,2','5,6']), room('M楼-103',['1,2','?']),room('M楼-104'),room('M楼-105', [], 19)],18).rows
  assert.equal(rows.length,4)
  assert.equal(roomDescription(rows[0],0), '空闲 1–2节、3–4节')
  assert.equal(roomDescription(rows[0],1), '全天占用')
  assert.equal(roomDescription(rows[0],2), '待核实')
  assert.equal(roomDescription(rows[2],0), '待核实')
  const find = slots => roomGrid(rows,'M楼',1,'',slots,0)
  assert.equal(find([]).length,4)
  assert.equal(find([1]).length,2)
  assert.deepEqual(find([1,2]).map(row => row.ambiguous),[true])
  assert.equal(find([1,2,3]).length,0)
})

test('tapping a column extends or trims Android continuous selection', () => {
  assert.deepEqual(toggleRange([],2),[2])
  assert.deepEqual(toggleRange([2],4),[2,3,4])
  assert.deepEqual(toggleRange([2,3,4],1),[1,2,3,4])
  assert.deepEqual(toggleRange([2,3,4],3),[4])
  assert.deepEqual(toggleRange([2,3,4],4),[2,3])
  assert.deepEqual(toggleRange([2],2),[])
})

test('fictional demo starts at M楼一楼 with six building choices, five rooms and four levels', () => {
  const raw = sampleRooms(now)
  validateRoomBatch(raw)
  const c = new RoomCalendar(raw, '', now)
  const list = new RoomList(c.rooms, c.weeks[0].number)
  assert.deepEqual(list.blocks, ['B楼','E楼','G楼','H楼','M楼','N楼'])
  assert.deepEqual(list.floors('M楼'),[1,2,3,4])
  assert.equal(roomGrid(list.rows, 'M楼',1,'',[],0).length,5)
  assert.equal(c.weeks.length,2)
  assert.equal(c.checked,'离线示例')
})
test('Android savedWeek fallback uses the stored week then the first school week when dates are absent',()=>{
  const row = n => ({scope:batch.term,key:'第'+n+'周',checkedAt:batch.checked_at,
    data:{term:batch.term,week:'第'+n+'周',entries:[]}})
  const weeks=[row(18), row(19)]
  assert.deepEqual(calendar(batch,JSON.stringify({weeks,week:19})).weeks.map(w=>w.number),[19])
  assert.deepEqual(calendar(batch,JSON.stringify({weeks,week:21})).weeks.map(w=>w.number),[18,19])
  assert.equal(calendar(batch,JSON.stringify({weeks:[JSON.parse(schedule).weeks[0],row(19)],week:19})).weeks[0].number,18)
})

test('only a missing, empty, or wrong-term campus batch needs collection; an empty filter does not', () => {
  const needs = (data, copy=schedule) => roomSnapshotNeedsSync(JSON.stringify(data),copy)
  assert.equal(needs(null),true)
  assert.equal(needs({ ...batch, rooms:[] }),true)
  assert.equal(needs({ ...batch, term:'2026春' }),true)
  assert.equal(needs(batch),false)
  assert.equal(needs(batch,''),false)
  assert.equal(needs(batch,'{'),false)
  assert.equal(needs(batch,JSON.stringify({ weeks:[] })),false)
})

test('empty shared batch is a known miss and cannot overwrite a complete device snapshot', async () => {
  const files = ['Timetable','RoomBoardData','ContentCache'].map(name => read(name).replace(/^import .*$/gm,''))
  const { schoolResult } = await import(source(files.join('\n')))
  const previous = JSON.stringify(batch)
  assert.equal(schoolResult('school/rooms','null',previous),'null')
  assert.equal(schoolResult('school/rooms',JSON.stringify({ ...batch,rooms:[] }),previous),'null')
  assert.throws(() => schoolResult('school/rooms',JSON.stringify({ ...batch,rooms:batch.rooms.slice(1) }),previous))
})
