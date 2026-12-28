import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/BoardData.ets', import.meta.url), 'utf8'))
const { BoardFilter, priceCents, postPath, detailPost, boardPage } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))

const id = '00000000-0000-0000-0000-000000000001'
const other = '00000000-0000-0000-0000-000000000002'
const created = Date.parse('2026-12-31T16:00Z') / 1000
const base = { id, title:'书', author:'同学', photos:[other], body:'内容', likes:1, favorites:2 }
const food = { ...base, tab:'food', category:'聚餐探店', cents: 150, priceType:'person', createdAt: created,
  tried:true, comments:[{id,author:'甲',body:'问题',createdAt:created}, {id:other,author:'乙',body:'回复',createdAt:created,replyTo:id}] }
const help = { ...base, kind:'help', state:'published', solved:true, created, categories:['校园生活'],
  colleges:[], accepted:id, replies:[{id, author:'同学', body:'回答', created}] }

test('price filter handles zero, exact cents, upper bound and reversed ranges', () => {
  assert.equal(priceCents('0'), 0)
  assert.equal(priceCents('2.01'), 201)
  assert.equal(priceCents('9999999.99'), 999999999)
  for (const invalid of ['-1','1.234','10000000','0x1']) assert.throws(() => priceCents(invalid))
  const f = Object.assign(new BoardFilter(), { low:'2', high:'1' })
  assert.throws(() => f.path(0))
})

test('goods and food filters scope price, sort, exact category and text to the selected tab', () => {
  const f = Object.assign(new BoardFilter(), { tab:'美食', query:' C++ & 好 ', categories:['聚餐探店'], low:'0',
    high:'10.8', price:'人均价', period:'最近三个月', tried:true, order:'价格从低到高' })
  const url = new URL(f.path(20), 'https://example.org')
  assert.equal(url.pathname, '/shares')
  assert.deepEqual(Object.fromEntries(url.searchParams), { tab:'food', offset:'20', q:'C++ & 好', category:'聚餐探店',
    minCents:'0',maxCents:'1080',priceType:'person', months:'3', tried:'true',sort:'asc' })
  f.mine = '我的收藏'
  assert.equal(f.path(0), 'shares?mine=favorites&offset=0')
})

test('experience queries isolate help status, multi-categories and private draft routes', () => {
  const f = Object.assign(new BoardFilter(), { tab:'求助', categories:['升学','实习就业'], scope:'学院帖', status:'待解决' })
  const url = new URL(f.path(0), 'https://example.org')
  assert.deepEqual(Object.fromEntries(url.searchParams), {kind:'help', categories:'升学,实习就业', scope:'college',status:'open',offset:'0'})
  assert.equal(postPath(true, 'draft:'+id), 'experiences?id='+id+'&mine=draft')
  assert.equal(postPath(false, id), 'shares/'+id)
  assert.throws(() => postPath(false, '../wrong'))
  assert.throws(() => postPath(false, 'draft:'+id))
})

test('detail validates requested id, preserves Beijing time and renders comments and accepted answers', () => {
  const post = detailPost(JSON.stringify(food), false, id)
  assert.equal(post.price, '¥1.5 / 人')
  assert.equal(post.date, '2027-01-01 00:00')
  assert.equal(post.comments[1].replyTo, '甲')
  assert.equal(detailPost(JSON.stringify({items:[help]}), true, id).comments[0].accepted, true)
  assert.throws(() => detailPost(JSON.stringify({items:[help]}), true, other))
  assert.throws(() => detailPost(JSON.stringify({items:[{...help,state:'pending'}]}), true, id))
})

test('pagination respects each envelope and counts duplicate rows for the next offset', () => {
  const first = boardPage(JSON.stringify({items:[food],hasMore:true}), false, [], 0)
  assert.equal(first.more,true)
  const next = boardPage(JSON.stringify({items:[food],hasMore:false}), false, first.items, first.offset)
  assert.equal(next.offset,2)
  assert.equal(next.items.length,1)
  assert.equal(boardPage(JSON.stringify({items:[help],more:false}), true, [], 0).more,false)
  assert.throws(() => boardPage(JSON.stringify({items:[],hasMore:true}), true, [], 0))
})

const ui = readFileSync(new URL('../entry/src/main/ets/Boards.ets', import.meta.url), 'utf8')
const loadCode = ui.slice(ui.indexOf('  async load('), ui.indexOf('  selected(group:'))
const loader = stripTypeScriptTypes('export class Loader {\n' + loadCode + '\n}')
const { Loader } = await import('data:text/javascript;base64,' + Buffer.from(source + '\n' + loader).toString('base64'))
function fixture(api) {
  return Object.assign(new Loader(), { s: { account:{}, demo:false, signedIn:true, api }, generation:0, pageOffset:0,
    experience:false, detail:false, form:new BoardFilter(), items:[], more:false })
}

test('stale search and account responses cannot replace the current board', async () => {
  let resolve
  const wait = new Promise(done => { resolve = done })
  const view = fixture(async path => path.includes('q=new') ? JSON.stringify({items:[food],hasMore:true}) : wait)
  const stale = view.load()
  view.form.query = 'new'
  await view.load()
  resolve(JSON.stringify({items:[],hasMore:false}))
  await stale
  assert.equal(view.items.length, 1)
  const switched = view.load()
  view.s.account = {}
  await switched
  assert.equal(view.items.length, 0)
})

test('my lists and public details only use GET, permission loss clears preceding pages', async () => {
  const paths = []
  const view = fixture(async (path, method='GET') => {
    paths.push([method,path])
    if (path.includes('offset=1')) throw new Error('HTTP 403')
    return JSON.stringify(path === 'shares/'+id ? food : {items:[food],hasMore:true})
  })
  view.form.mine = '我的点赞'
  await view.load()
  assert.equal(view.pageOffset, 1)
  await view.load(true)
  assert.equal(view.issue, 'HTTP 403')
  assert.equal(view.items.length, 0)
  view.detail = true
  view.param = id
  await view.load()
  assert.deepEqual(paths, [['GET','shares?mine=likes&offset=0'],['GET','shares?mine=likes&offset=1'],['GET','shares/'+id]])
  assert.equal(view.pageOffset, 0)
  assert.equal(view.items[0].comments.length,2)
})
