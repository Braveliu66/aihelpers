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
  return Object.assign(new Loader(), { s: { account:{}, demo:false, signedIn:true, cache:{preview:()=>""}, api }, generation:0, pageOffset:0,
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

const { BoardDraft } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
const payload = call => JSON.parse(call.body)

test('organization credits on both boards survive editing and revoked credits stay read-only',()=>{
  for(const exp of [true,false]){
    const read = orgVerified => {
      const item={...(exp ? help : food),owned:true,link:'',place:'食堂',
        byline:{nickname:'读书社',orgId:other,orgVerified}}
      return detailPost(JSON.stringify(exp ? {items:[item]} : item),exp,id)
    }
    const post=read(true)
    assert.equal(post.author,'读书社')
    const draft=new BoardDraft('',post)
    assert.equal(payload(draft.publish()).orgId,other)
    assert.equal(read(false).editable,false)
    assert.equal(read(false).author,'读书社')
  }
})

test('posting validates the share and preserves original photos on a full edit', () => {
  const draft = Object.assign(new BoardDraft('好物'), { title:' 灯 ', price:'2.06', categories:['宿舍神器'], link:'https://example.org' })
  assert.throws(() => draft.publish())
  draft.photos = ['jpeg']
  assert.equal(payload(draft.publish()).cents, 206)
  assert.equal(draft.publish().method, 'POST')
  draft.link = 'https://user:pw@example.org'
  assert.throws(() => draft.publish())
  const edit = new BoardDraft('好物', detailPost(JSON.stringify({...food,owned:true,place:'食堂',link:''}),false,id))
  assert.equal(edit.publish().method,'PUT')
  assert.equal(edit.publish().path,'shares/'+id)
  assert.deepEqual(payload(edit.publish()).photos,[other])
  assert.equal(payload(edit.publish()).priceType,'person')
  assert.throws(() => new BoardDraft('美食',detailPost(JSON.stringify(food),false,id)))
})

test('experience submit preserves scope, restricts pending drafts and supports owner withdrawal', () => {
  const row = { ...help, owned:true, colleges:[other], state:'returned' }
  const mine = state => detailPost(JSON.stringify({ items:[{...row,state}] }),true,'draft:'+id)
  const draft = new BoardDraft('求助',mine('returned'))
  assert.deepEqual(payload(draft.publish()), { op:'submit', id, kind:'help', title:'书', body:'内容',
    categories:['校园生活'], colleges:[other], photos:[other] })
  assert.throws(() => new BoardDraft('求助',mine('pending')))
  assert.throws(() => mine('pending').action('reply','test'))
  assert.deepEqual(payload(mine('pending').action('withdraw')), { op:'withdraw',id })
})

test('discussion targets stay within a visible post and respect author rights and API formats', () => {
  const share = detailPost(JSON.stringify(food),false,id)
  assert.deepEqual(payload(share.action('reply',' Hi ',other)), { body:'Hi', replyTo:other })
  assert.equal(share.action('like').method,'PUT')
  assert.throws(() => share.action('withdraw'))
  assert.throws(() => share.action('reply','x'.repeat(501)))
  const ask = detailPost(JSON.stringify({items:[{...help,owned:true,accepted:null}]}),true,id)
  assert.deepEqual(payload(ask.action('solve','',id)),{ op:'solve', id, enabled:true, reply:id })
  assert.throws(() => ask.action('like'))
  assert.throws(() => ask.action('remove','',id))
  assert.throws(() => ask.action('reply','ok',other))
  assert.deepEqual(payload(ask.action('reply',' 追问 ',id)),{ op:'reply',id,body:'追问',reply:id })
})

test('a confirmed write is single-flight and cannot cross account boundaries', async () => {
  let resolve
  const wait = new Promise(done => { resolve = done })
  const calls = []
  const view = fixture((...args) => { calls.push(args); return wait })
  view.owner = view.s.account
  view.items = [detailPost(JSON.stringify(food),false,id)]
  view.note = '内容'
  view.target = ''
  view.mode = 'reply'
  const first = view.commit()
  await view.commit()
  assert.equal(calls.length,1)
  view.s.account = {}
  resolve('{}')
  await first
  await view.commit()
  assert.deepEqual(calls,[['shares/'+id+'/comments','POST','{"body":"内容"}']])
})

test('network failure releases reaction controls and retains an unsent reply', async () => {
  const view = fixture(async () => { throw new Error('Network unavailable') })
  view.s.notify = () => {}
  view.owner = view.s.account
  view.items = [detailPost(JSON.stringify(food),false,id)]
  view.target = ''
  view.note = ''
  view.mode = 'favorite'
  await view.commit()
  assert.equal(view.mode,'')
  assert.equal(view.writing,false)
  view.mode = 'reply'
  view.note = '写了一半'
  await view.commit()
  assert.equal(view.mode,'reply')
  assert.equal(view.note,'写了一半')
})

test('publishing switches to the correct personal list and does not replay writes on refresh', async () => {
  const calls = []
  const view = fixture(async (path, method='GET') => {
    calls.push([path,method])
    return method === 'POST' ? JSON.stringify({id}) : JSON.stringify({items:[help],more:false})
  })
  view.s.notify = () => {}
  view.owner = view.s.account
  view.experience = true
  view.form = new BoardFilter('求助')
  view.begin('new')
  view.draft.title = '求助'
  view.draft.body = '帮忙看看'
  view.draft.categories = ['升学']
  await view.commit()
  await view.commit()
  assert.equal(view.items[0].id,id)
  assert.deepEqual(calls,[['experiences/me','GET'],['experiences','POST'],['experiences?mine=posts&offset=0','GET']])
})
test('already seen result is visible before network check, denied copy disappears',async()=>{
  let reject
  const view=fixture(()=>new Promise((_,fail)=>reject=fail))
  view.s.cache.preview=()=>JSON.stringify({items:[food],hasMore:false})
  const pending=view.load()
  assert.equal(view.items[0].id,food.id)
  reject(Error('HTTP 403'))
  await pending
  assert.equal(view.items.length,0)
})
