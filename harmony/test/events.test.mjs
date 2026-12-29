import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/EventData.ets', import.meta.url), 'utf8'))
const { dates, rangeQuery, beijingMinute, choices, filterChoices, fetchEvents, updateMark, markBody, mergeMarks, detailQuery } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))

const id = '00000000-0000-0000-0000-000000000001'
const second = '00000000-0000-0000-0000-000000000002'
const me = { college: '甲', grade: '2026' }
const slot = { id: '1:morning', start: '2027-01-02T10:00', end: '2027-01-02T11:00', place: '大厅' }
const event = { id, source: 'student', state: 'published', kind: '文化艺术', title: '新年音乐会',
  eligible: { colleges: [], grades: [] }, nickname: '发布者', sessions: [slot], benefits: [], version: 1 }
const page = (items, more = false) => ({ items, more, me, version: 'v' })
const now = '2027-01-01T00:00'
const mark = { id, session: slot.id, followed: true, registered: false }

test('Beijing day and Monday-first 42-day month span cross New Year', () => {
  assert.equal(beijingMinute(Date.parse('2026-12-31T16:00Z')), now)
  const grid = dates('2027-01-31')
  assert.equal(grid.length, 42)
  assert.equal(grid[0], '2026-12-28')
  assert.equal(rangeQuery('2027-01-01', true), 'from=2026-12-28&to=2027-02-07')
  assert.equal(rangeQuery('2027-01-01', false), 'from=2027-01-01&to=2027-01-31')
})

test('home excludes full, started, restricted, unknown school and registered sessions and prefers verified entries', () => {
  const school = { ...event, id: second, source: 'school' }
  for (const unavailable of [school, { ...event, state: 'cancelled' },
    { ...event, eligible: { colleges: ['乙'], grades: ['2026'] } },
    ...[{ full: true }, { start: now }, { deadline: now }].map(changes => ({ ...event, sessions: [{ ...slot, ...changes }] }))]) {
    assert.equal(choices(page([unavailable]), [], now)[0].primary, false)
  }
  const verified = { ...event, id: second, verified: true, source: 'org' }
  assert.equal(choices(page([event, verified]), [], now)[0].event.id, second)
  assert.ok(choices(page([event, verified]), [{ ...mark, registered: true }], now).every(c => !c.primary))
})

test('each session filters independently and school duplicate remains discoverable under 官网', () => {
  const linked = { ...event, link: 'https://example.org', sessions: [slot, { ...slot, id: 'pm', start: '2027-01-02T15:00' }] }
  const rows = choices(page([linked, { ...linked, id: second, source: 'school' }]), [], now)
  const result = filterChoices(rows, ['全部类型', '全部认定', '官网', '明天', '下午'], '大厅', false, now.slice(0,10))
  assert.deepEqual(result.map(r => r.slot.id), ['pm'])
  assert.equal(result[0].event.id, id)
})

test('page offset, home early exit, identity and id checks', async () => {
  const calls = []
  const fetch = async path => {
    calls.push(path)
    return JSON.stringify(path.includes('offset') ? page([{ ...event, id: second }]) : page([event], true))
  }
  assert.equal((await fetchEvents(fetch, 'mine=true', [], false)).items.length, 2)
  assert.deepEqual(calls, ['campus/events?mine=true','campus/events?mine=true&offset=1'])
  assert.equal((await fetchEvents(fetch, 'from=2027-01-01&to=2027-01-31', [], true)).items.length, 1)
  await assert.rejects(fetchEvents(async () => JSON.stringify(page([], true)), 'mine=true', [], false))
  await assert.rejects(fetchEvents(async path => JSON.stringify(path.includes('offset') ?
    { ...page([]), me: { grade: '2025' } } : page([event], true)), 'mine=true', [], false))
  assert.throws(() => detailQuery('../x', false))
  assert.equal(detailQuery(id, true), 'id=' + id + '&mine=true')
})

test('marks retain independent per-session flags, union on opt-in only and serialize exact Rust operation', () => {
  const remote = { ...mark, followed: false, registered: true }
  const merged = mergeMarks([mark], [remote])
  assert.deepEqual(merged, [{ ...mark, registered: true }])
  assert.deepEqual(JSON.parse(markBody(merged[0])), { op:'mark', ...mark, registered:true })
  assert.deepEqual(updateMark(merged, { ...mark, followed:false }), [])
  assert.deepEqual(updateMark([mark], { ...remote, session:'B' }).length, 2)
})

const service = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/EventService.ets', import.meta.url), 'utf8')
  .replace(/^import .*$/gm, ''))
const timetable = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/Timetable.ets', import.meta.url), 'utf8'))
const { loadEventCard, refreshEvents, setMark, setSync, saved, submitEvent, eventAction, draftProblem, moveMonth, eventRows,
  canManage, publisher, eventAgenda } = await import('data:text/javascript;base64,' +
  Buffer.from([timetable, source, service].join('\n')).toString('base64'))

function session(api) {
  const storage = new Map()
  return {
    account: {}, signedIn: true, demo: false, changes: {}, api,
    readLocal(key) { return storage.get(key) || '' },
    saveLocal(key, value) { storage.set(key, value); return true },
    rows(key) { return this.changes[key] ?? [] },
    replace(key, rows) { this.changes[key] = rows }
  }
}

test('no requests for guest or demo, no personal sync before opt-in, no old card on access loss', async () => {
  const requests = []
  const future = { ...event, title: '活动|一', sessions: [{ ...slot, start: '2099-01-01T10:00' }] }
  const s = session(async path => { requests.push(path); return JSON.stringify(page([future])) })
  s.demo = true
  await loadEventCard(s)
  s.demo = false
  s.signedIn = false
  await loadEventCard(s)
  s.signedIn = true
  await setMark(s, mark)
  assert.deepEqual(requests, [])
  await loadEventCard(s)
  assert.equal(requests.length, 1)
  assert.match(requests[0], /^campus\/events\?from=/)
  assert.deepEqual(s.rows('活动日历'), ['活动｜一|01-01 10:00'])
  assert.equal(s.homeEvent,id+':'+slot.id)
  s.api = async () => { throw new Error('HTTP 403') }
  await loadEventCard(s)
  assert.deepEqual(s.rows('活动日历'), [])
  assert.equal(s.homeEvent,'')
})

test('opt-in merges independent flags, failed sync never claims success, opt-out stops requests', async () => {
  const writes = []
  const s = session(async (path, method, body) => {
    if (method === 'POST') { writes.push(JSON.parse(body)); return '{}' }
    assert.equal(path, 'campus/events/marks')
    return JSON.stringify({ items: [{ ...mark, registered: true, followed: false }] })
  })
  await setMark(s, mark)
  await setSync(s, true)
  assert.deepEqual(writes, [{ op: 'mark', ...mark, registered: true }])
  const before = s.readLocal('event-marks')
  let calls = 0
  s.api = async () => { calls++; throw new Error('HTTP 503') }
  await assert.rejects(setMark(s, mark), /503/)
  assert.equal(s.readLocal('event-marks'), before)
  await setSync(s, false)
  await setMark(s, mark)
  assert.equal(calls, 1)
})

test('account changes invalidate pending events, writes and mark reads', async () => {
  const s = session(async () => '{}')
  const state = JSON.stringify({ sync: true, items: [] })
  s.saveLocal('event-marks', state)
  s.api = async () => { s.account = {}; return JSON.stringify({items: [mark]}) }
  await assert.rejects(refreshEvents(s, 'mine=true', false, false), /Session changed/)
  await assert.rejects(setMark(s, mark), /Session changed/)
  assert.equal(s.readLocal('event-marks'), state)
  await loadEventCard(s)
  assert.deepEqual(s.rows('活动日历'), [])
})

test('registration marks respect opening, deadline and capacity, retained marks stay removable', () => {
  const row = changes => choices(page([{ ...event, sessions: [{ ...slot, ...changes }] }]), [], now)[0]
  assert.equal(row({ opens:now }).signup, true)
  for (const condition of [{opens:'2027-01-01T10:00'}, {deadline:now}, {full:true}, {start:now}]) {
    assert.equal(row(condition).signup, false)
  }
  const kept = choices(page([{ ...event, state:'cancelled' }]), [{ ...mark, registered:true }], now)[0]
  assert.equal(kept.signup,false)
  assert.equal(kept.mark.registered,true)
  assert.deepEqual(updateMark([kept.mark], { ...kept.mark, registered:false }), [mark])
})

const draft = { ...event, id:'', version:0, visible:meScope(), sessions:[slot], benefits:[{type:'culture'}] }
function meScope() { return {colleges: ['甲'], grades: []} }

test('event draft rejects unsafe links and inconsistent Beijing session times', () => {
  assert.equal(draftProblem(draft), '')
  for (const link of ['javascript:alert(1)', 'https://a:b@abc.cn', 'http://', 'https://abc.cn/a b']) {
    assert.ok(draftProblem({...draft, link}))
  }
  for (const change of [{end:slot.start},{start:'2027-02-29T10:00'}, {deadline:'2027-01-03T10:00'},
    {opens:slot.end,deadline:slot.start}, {limit:-1}, {signup:'file:///x'}]) {
    assert.ok(draftProblem({...draft,sessions:[{...slot,...change}]}))
  }
  assert.ok(draftProblem({...draft,sessions:[slot,slot]}))
})

test('submit only sends editable fields, keeps session id and photo deletion, versioned actions require ownership', async () => {
  const writes = []
  const s = session(async (path, method, body) => {
    assert.equal(path,'campus/events')
    assert.equal(method,'POST')
    writes.push(JSON.parse(body))
    return JSON.stringify({id,version:2,state:'pending'})
  })
  await submitEvent(s,draft,{qr:'jpg'})
  const body = writes[0]
  for(const field of ['owned','id','version','source','verified','state','avatar','poster']) assert.equal(field in body,false)
  assert.equal(body.sessions[0].id,slot.id)
  assert.equal(body.qr,'jpg')
  assert.deepEqual(body.benefits[0].scope,event.eligible)
  await assert.rejects(submitEvent(s,event,{}))
  await assert.rejects(eventAction(s,event,true,''))
  await assert.rejects(eventAction(s,event,false,'  '))
  assert.equal(writes.length,1)
  const owned = {...event,owned:true,visible:meScope(),poster:'keep'}
  await submitEvent(s,owned,{qr:''})
  assert.equal(writes[1].version,1)
  assert.equal(writes[1].id,id)
  assert.equal(writes[1].qr,'')
  assert.equal('poster' in writes[1],false)
  await eventAction(s,owned,true,'')
  await eventAction(s,event,false,'  错误  ')
  assert.deepEqual(writes.slice(2),[{op:'cancel',id,version:1},{op:'report',id,version:1,note:'错误'}])
  s.demo=true
  await assert.rejects(submitEvent(s,draft,{}))
  assert.equal(writes.length,4)
})

test('local attendance survives mark refresh without uploading personal status', async () => {
  const writes=[]
  const s=session(async (path,method,body) => {
    if(method==='POST') writes.push(JSON.parse(body))
    return JSON.stringify(path.endsWith('marks')?{items:[]}:page([event]))
  })
  const attended={...mark,followed:false,attended:true,version:1}
  await setMark(s,attended)
  await setSync(s,true)
  await refreshEvents(s,'mine=true',false,false)
  await setMark(s,{...attended,version:2})
  assert.deepEqual(writes,[])
  assert.equal(saved(s).items[0].attended,true)
  await setMark(s,{...attended,followed:true})
  assert.deepEqual(writes,[{op:'mark',...mark}])
})

test('event publication uses approved identity and only an active organization can edit or cancel', async () => {
  const posts = []
  const s = session(async (path, method, body) => {
    posts.push(JSON.parse(body))
    return JSON.stringify({id,state:'published',version:2})
  })
  const byline = {nickname:'组织名称',orgId:second,orgVerified:true,avatarVersion:id}
  const org = {...draft, id, version:1, owned:true, source:'org', orgId:second, byline, verified:true}
  const manager = {...me, orgs:[{id:second,name:'组织名称'}]}
  assert.equal(draftProblem({...draft,nickname:''}), '')
  await submitEvent(s,draft,{avatar:'private'})
  assert.equal('nickname' in posts[0],false)
  assert.equal('avatar' in posts[0],false)
  assert.equal(publisher(org),'组织名称')
  assert.equal(canManage(org,manager),true)
  assert.equal(canManage(org,me),false)
  await submitEvent(s,org,{avatar:'forbidden'})
  assert.equal(posts[1].orgId,second)
  assert.equal('byline' in posts[1],false)
  assert.equal('avatar' in posts[1],false)
  for (const change of [{orgId:''},{byline:{...byline,orgVerified:false}},{verified:false},{owned:false}]) {
    const denied = {...org,...change}
    assert.equal(canManage(denied,manager),false)
    await assert.rejects(submitEvent(s,denied,{}))
    await assert.rejects(eventAction(s,denied,true,''))
  }
  assert.equal(posts.length,2)
})

test('agenda checks current local school copies only on opt-in and flags unknown periods and cancelled exams', () => {
  const s = session(() => assert.fail('local only'))
  s.account.expiresAt = 4102444800
  s.school = true
  s.taskDocs = []
  s.saveLocal('class-times','10:00-11:45|')
  const schedule = {weeks:[{scope:'示例',key:'第1周',checkedAt:'2026-12-28T12:00Z',data:{
    term:'示例',week:'第1周',dates:['12/28','12/29','12/30','12/31','01/01','01/02','01/03'],
    entries:[{name:'课堂',day:6,period:'1-2',sessions:[{}]},{name:'缺课时',day:7,period:'3-4',sessions:[{}]}]
  }}]}
  const exam = {课程名称:'考试课',考试具体时间:'2027年1月2日',start:'18:00',end:'20:00'}
  const exams = [{data:exam},{data:{...exam,cancelled:true}},{data:{...exam,pending:true}}]
  let reads=0
  s.schoolCopy = path => { reads++; return JSON.stringify(path==='school/exams' ? exams : schedule) }
  const days = ['2027-01-02','2027-01-03']
  assert.deepEqual(eventAgenda(s,{},days).blocks,[])
  assert.equal(reads,0)
  const prefs = {school:true}
  const agenda = eventAgenda(s,prefs,days)
  assert.equal(reads,2)
  assert.deepEqual(agenda.blocks.map(b=>b.start),['2027-01-02T10:00','2027-01-02T18:00'])
  assert.deepEqual(agenda.uncertain,['2027-01-03'])
  assert.match(agenda.warnings.join(' '),/考试/)
  const choose = start => choices(page([{...event,sessions:[{...slot,start,end:''}]}]),[],now,undefined,agenda.blocks,agenda.uncertain)[0]
  assert.match(choose(slot.start).reason,/课表/)
  assert.match(choose('2027-01-02T19:59').reason,/考试/)
  assert.equal(choose('2027-01-02T20:00').primary,true)
  assert.equal(choose('2027-01-03T18:00').primary,false)
  s.school=false
  assert.deepEqual(eventAgenda(s,prefs,days).blocks,[])
  s.school=true
  s.account.expiresAt=1
  assert.deepEqual(eventAgenda(s,prefs,days).blocks,[])
  assert.equal(reads,2)
})

test('calendar retains day or clamps month end and mine keeps sessions grouped only for publications', () => {
  assert.equal(moveMonth('2028-01-31',1),'2028-02-29')
  assert.equal(moveMonth('2027-01-15',-1),'2026-12-15')
  const rows=choices(page([{...event,owned:true,sessions:[slot,{...slot,id:'pm'}]}]),[{...mark,attended:true}],now)
  assert.equal(eventRows(rows,'我的','已参加','',now.slice(0,10)).length,1)
  assert.equal(eventRows(rows,'我的','发布','',now.slice(0,10)).length,1)
  assert.equal(eventRows(rows,'日历','','2027-01-02',now.slice(0,10)).length,2)
})

test('preference scoring matches verified amounts, unit, fit and interest; local schedule excludes conflicts', () => {
  const prefs={interests:['文化艺术'],period:'上午',goals:[{type:'culture',amount:'2',unit:'次'}]}
  const verified={...event,verified:true,benefits:[{type:'culture',amount:'1',unit:'次',scope:meScope()}]}
  const choose=(item,blocks=[])=>choices(page([item]),[],now,prefs,blocks)[0]
  assert.equal(choose(verified).score,53)
  assert.equal(choose({...verified,verified:false}).score,17)
  assert.equal(choose({...verified,benefits:[{...verified.benefits[0],unit:'学分'}]}).score,18)
  assert.equal(choose(verified,[{label:'待办',start:slot.start,end:slot.end}]).reason,'与待办时间冲突')
})
