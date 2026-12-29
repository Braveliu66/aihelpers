import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/Feed.ets', import.meta.url), 'utf8'))
const feed = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
const id = '00000000-0000-0000-0000-000000000001'
const second = '00000000-0000-0000-0000-000000000002'
const article = { id, revision: 1, channel: 'lecture', title: '讲座', publishedAt: '2026-12-24T08:00:00Z',
  link: 'https://today.hitwh.edu.cn/news', facts: { meeting: '线上', speaker: '教师', meetingUrl: 'https://meeting.example/1' } }
const page = items => JSON.stringify({ items, nextCursor: null })

test('recruitment conditions apply to every page and the matching version list', () => {
  const conditions = new feed.Conditions()
  Object.assign(conditions, { publisher: ' A & B ', degree: '本科', major: ' 计算机 ', from: '2026-02-28', to: '2026-03-01' })
  assert.equal(conditions.count(), 5)
  const path = feed.articlePath(true, 'fair', '开发', false, '', conditions)
  const params = new URLSearchParams(path.split('?')[1])
  assert.equal(params.get('publisher'), 'A & B')
  assert.equal(params.get('major'), '计算机')
  assert.equal(params.get('degree'), '本科')
  assert.equal(params.get('from'), '2026-02-28')
  assert.equal(params.get('to'), '2026-03-01')
  assert.equal(feed.articlePath(true, 'fair', '开发', false, second, conditions), path + '&cursor=' + second)
  assert.equal(feed.versionsPath(true, 'fair', '开发', false, conditions), path.replace('articles?', 'article-versions?'))
  assert.doesNotMatch(feed.articlePath(false, '', '', false, '', conditions), /degree=|major=/)
  assert.equal(feed.articlePath(true, 'fair', '开发', false, '', new feed.Conditions()), feed.articlePath(true, 'fair', '开发', false, ''))
})

test('filter validates real calendar dates before comparing inclusive bounds', () => {
  assert.ok(feed.validRange('', ''))
  assert.ok(feed.validRange('2028-02-29', '2028-02-29'))
  for (const start of ['2026-02-29', '2026-15-01', '2026-01-00', '2026-1-02', 'invalid']) {
    assert.equal(feed.validRange(start, ''), false)
  }
  assert.equal(feed.validRange('2026-10-10', '2026-10-09'), false)
})

test('job order including all moves without mutation and rejects broken saved preferences', () => {
  const tabs = feed.tabs(true)
  assert.deepEqual(tabs, ['', 'job', 'fair', 'internship', 'startup'])
  const sorted = feed.moveTab(tabs, 0, 4)
  assert.equal(tabs[0], '')
  assert.equal(sorted[4], '')
  assert.deepEqual(feed.tabs(true, sorted.join(',')), sorted)
  for (const bad of ['', ',job,job,internship,startup', ',job,fair', ',job,fair,notice,startup']) {
    assert.deepEqual(feed.tabs(true, bad), tabs)
  }
})

test('exclusive Beijing midnight deadlines, fair dates and seven-day window', () => {
  const now = Date.parse(article.publishedAt)
  assert.equal(feed.deadlineLabel('2026-12-24T16:00:00Z', false, now), '今天截止')
  assert.equal(feed.deadlineLabel('2026-12-24T16:00:00+08:00', true, now), '已结束')
  assert.equal(feed.deadlineLabel('2026-12-24T16:00:01Z', true, now), '明天举办')
  assert.equal(feed.deadlineLabel('2026-12-31T16:00:00Z', false, now), '7 天后截止')
  assert.equal(feed.deadlineLabel('2027-01-01T16:00:00Z', false, now), '')
  assert.equal(feed.deadlineLabel('', false, now), '')
})

test('verified article candidates restrict external targets, suppress duplicates and preserve paragraphs', () => {
  assert.ok(feed.validArticleLink('https://job.hitwh.edu.cn:443/a'))
  for (const bad of ['http://job.hitwh.edu.cn', 'https://today.hitwh.edu.cn.example.com/', 'https://today.hitwh.edu.cn:8443/',
    'https://user@today.hitwh.edu.cn/', 'https://job.hitwh.edu.cn@other.com', 'https://job.hitwh.edu.cn/ bad']) {
    assert.equal(feed.validArticleLink(bad), false)
  }
  const detail = extra => feed.readDetail(JSON.stringify({ ...article, ...extra }), id)
  const a = detail({ body: '一\r\n \n二' })
  assert.equal(a.preview, '教师  ·  线上')
  assert.equal(a.meetingUrl, article.facts.meetingUrl)
  assert.deepEqual(a.paragraphs, ['一', '二'])
  assert.equal(detail({ summary: '教师' }).body, '')
  assert.equal(detail({ summary: '讲座' }).body, '')
  assert.equal(detail({ channel: 'notice', summary: '内容' }).body, '')
  assert.equal(detail({ facts: { meetingUrl: 'javascript:bad' } }).meetingUrl, '')
  assert.equal(detail({ channel: 'abroad', facts: { deadline: '明天', registrationTime: '今天' } }).preview, '截止 明天  ·  今天')
})

test('refresh reuses identical cards, drops withdrawn ones and replaces changes even at same revision', () => {
  const original = feed.readFeed(page([article, { ...article, id: second }]), []).items
  const rows = feed.readFeed(page([article]), [], original).items
  assert.equal(rows.length, 1)
  assert.equal(rows[0], original[0])
  assert.equal(feed.readFeed(page([{ ...article, title: '改' }]), [], rows).items[0].title, '改')
  assert.equal(feed.readFeed(page([{ ...article, title: '改' }]), rows).items[0], rows[0])
})

test('read markers migrate old term keys and remain account scoped through rolling windows', () => {
  const first = feed.mergeSeen('', [{ ...article, revision: 2 }])
  assert.equal(feed.isRead(first, id, 2), true)
  assert.equal(feed.isRead(first, id, 3), false)
  assert.equal(feed.isRead(first, second, 1), false)
  assert.doesNotMatch(JSON.stringify(first), /讲座|https/)
  assert.equal(feed.mergeSeen(JSON.stringify(first), [article]).versions[id], 2)
  const old = JSON.stringify({ ...first, term:'2026-09-01' })
  const migrated = feed.mergeSeen(old, [])
  assert.equal(migrated.term, 'rolling')
  assert.deepEqual(migrated.versions, {[id]:2})
  assert.notEqual(feed.seenKey(true), feed.seenKey(false))
  assert.throws(() => feed.mergeSeen('', '2026-09-01', [{ ...article, id: '../bad' }]))
})

const view = readFileSync(new URL('../entry/src/main/ets/Campus.ets', import.meta.url), 'utf8')
const actions = view.slice(view.indexOf('export struct Campus'), view.indexOf('  @Builder'))
  .replace('export struct', 'export class').replace(/@ObjectLink |@State /g, '')
const controller = stripTypeScriptTypes(source + '\nclass Scroller { scrollToIndex() {} }\n' + actions + '\n}')
const { Campus } = await import('data:text/javascript;base64,' + Buffer.from(controller).toString('base64'))
function screen(pageName, api, preview = () => '') {
  const ui = new Campus()
  const store = new Map()
  ui.page = pageName
  ui.s = { account: { schoolLogin: false }, signedIn: true, api, cache: { preview },
    readLocal: key => store.get(key) || '', saveLocal: (key, value) => { store.set(key, value); return true }, notify() {} }
  return ui
}

test('only a fresh matching article marks read, and failure removes cached details', async () => {
  const ui = screen('资讯正文', async () => { throw new Error('HTTP 404') }, () => JSON.stringify(article))
  ui.param = id
  const pending = ui.load()
  assert.equal(ui.items[0].title, article.title)
  assert.equal(ui.loading, true)
  assert.deepEqual(ui.seen.versions, {})
  await pending
  assert.equal(ui.issue, 'HTTP 404')
  assert.deepEqual(ui.items, [])
  assert.deepEqual(ui.seen.versions, {})
  ui.s.api = async () => JSON.stringify(article)
  await ui.load()
  assert.equal(ui.seen.versions[id], 1)
})

test('paging errors roll back preview, preserve cursor for retry and clear rows when access is lost', async () => {
  const ui = screen('校园资讯', async () => JSON.stringify({ items: [article], nextCursor: second }),
    () => page([{ ...article, id: second }]))
  await ui.load()
  ui.s.api = async () => { throw new Error('Network unavailable') }
  const pending = ui.load(true)
  assert.equal(ui.items.length, 2)
  await pending
  assert.equal(ui.items.length, 1)
  assert.equal(ui.cursor, second)
  ui.s.api = async () => { throw new Error('HTTP 403') }
  await ui.load(true)
  assert.deepEqual(ui.items, [])
  assert.equal(ui.cursor, '')
})

test('out of order requests cannot restore an old channel or mark versions on another account', async () => {
  let finish
  const ui = screen('校园资讯', () => new Promise(resolve => { finish = resolve }))
  const old = ui.load()
  ui.channel = 'lecture'
  ui.s.api = async () => page([article])
  await ui.load()
  finish(page([]))
  await old
  assert.equal(ui.items.length, 1)
  ui.s.api = () => new Promise(resolve => { finish = resolve })
  const marking = ui.markAll()
  ui.s.account = { schoolLogin: true }
  finish(page([article]))
  await marking
  assert.deepEqual(ui.seen.versions, {})
})

test('source warnings remain visible beside results, and only current employment is shown', async () => {
  const calls = []
  const sources = { starts:'2026-09-01', items:[{ channel:'job', state:'failed',checkedAt:'2026-12-23T16:30:00Z' }] }
  const ui = screen('校招信息', async path => {
    calls.push(path)
    return JSON.stringify({ nextCursor:null, sources, items:[
      { ...article, channel:'job', activeUntil:article.publishedAt }, { ...article, id:second, channel:'job' }] })
  })
  ui.order = feed.tabs(true)
  ui.now = Date.parse(article.publishedAt)
  await ui.load()
  assert.equal(calls.length,1)
  assert.match(calls[0],/^campus\/articles\?/)
  assert.equal(ui.warning(), '就业信息 · 更新失败，显示上次内容（上次更新 12-24 00:30）')
  assert.deepEqual(ui.visible().map(a => a.id), [second])
  ui.active = false
  assert.equal(ui.visible().length, 2)
})

test('search debounce cancels stale queries and bulk read uses all matching versions without a cursor', async () => {
  const calls = []
  const ui = screen('校招信息', async path => {
    calls.push(path)
    return path.includes('article-versions?') ? page([article, { ...article, id: second }]) :
      JSON.stringify({ items: [article], nextCursor: second })
  })
  ui.filter.degree = '本科'
  ui.query = '过时'
  const stale = ui.load()
  ui.query = '新词'
  await Promise.all([stale, ui.load()])
  await ui.markAll()
  assert.equal(calls.length, 2)
  assert.equal(calls[1], calls[0].replace('articles?', 'article-versions?'))
  assert.equal(new URLSearchParams(calls[1].split('?')[1]).get('q'), '新词')
  assert.deepEqual(ui.seen.versions, { [id]: 1, [second]: 1 })
})

test('rolling feed retains article revisions across days and keeps the latest source status on further pages', async () => {
  const calls = []
  const sources = { starts:'2026-05-25', items:[{ channel:'lecture', state:'stale', checkedAt:'2026-12-21T16:30:00Z' }] }
  const ui = screen('校园资讯', async path => {
    calls.push(path)
    if (path.includes('cursor=')) return page([{ ...article, id:second }])
    return JSON.stringify({ items:[article], nextCursor:second, sources })
  })
  ui.s.saveLocal(feed.seenKey(false), JSON.stringify({ term:'2026-05-24', versions:{ [id]:1 } }))
  ui.aboutToAppear()
  await Promise.resolve()
  assert.equal(calls.length,1)
  assert.equal(ui.seen.versions[id],1)
  assert.match(ui.warning(),/超过两天未更新（上次更新 12-22 00:30）/)
  await ui.load(true)
  assert.equal(ui.items.length,2)
  assert.match(ui.warning(),/超过两天未更新/)
  assert.equal(calls.length,2)
  ui.s.api = async () => { throw new Error('HTTP 403') }
  await ui.load()
  assert.deepEqual(ui.items,[])
  assert.equal(ui.warning(),'')
})

test('a permitted first page preview survives network failure but not a denial or a filter change', async () => {
  const ui = screen('校园资讯',async () => { throw new Error('Network unavailable') }, () => page([article]))
  await ui.load()
  assert.equal(ui.items.length,1)
  assert.ok(ui.issue)
  ui.s.cache.preview = () => ''
  ui.changeFilter()
  await Promise.resolve()
  assert.equal(ui.items.length,0)
  for (const code of [401,403,404]) {
    ui.s.cache.preview = () => page([article])
    ui.s.api = async () => { throw new Error('HTTP '+code) }
    await ui.load()
    assert.equal(ui.items.length,0)
  }
})

test('revocation on mark-all immediately clears the visible list and cannot reveal a late page', async () => {
  let finish
  const ui = screen('校园资讯', async () => page([article]))
  await ui.load()
  ui.s.api = path => path.includes('article-versions?') ? Promise.reject(Error('HTTP 403')) :
    new Promise(resolve => { finish=resolve })
  const marking = ui.markAll()
  const refresh = ui.load()
  await marking
  finish(page([article]))
  await refresh
  assert.equal(ui.issue,'HTTP 403')
  assert.equal(ui.loading,false)
  assert.deepEqual(ui.items,[])
  assert.deepEqual(ui.seen.versions,{})
})
