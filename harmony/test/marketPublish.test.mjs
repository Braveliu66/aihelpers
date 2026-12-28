import { test } from 'node:test'
import { runInNewContext } from 'node:vm'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const script = name => stripTypeScriptTypes(readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8'))
const url = text => 'data:text/javascript;base64,' + Buffer.from(text).toString('base64')
const { SellerSession, ListingDraft, sellerThreads, canDisclose } = await import(
  url(script('MarketPublishData').replace("'./MarketData'", "'" + url(script('MarketData')) + "'")))

const id = n => '00000000-0000-0000-0000-' + String(n).padStart(12, '0')
const me = { id: id(1), student: true, name: '甲', school: '甲校', gender: '女', showGender: false }
const item = { id: id(3), title: '课本', seller: me, reserved: false, price: 1500, createdAt: 10 }
const buyer = { id: id(4), item: item.id, mode: 'normal', state: 'accepted', selling: true, ended: '', blocked: false,
  peer: { id: id(2), name: '乙' } }
const draft = () => Object.assign(new ListingDraft(), { title: '  课本  ', price: '15.05', place: ' 校门 ' })
function session() {
  return {
    account: {}, demo: false, opened: '1', calls: [], posts: [], items: [item], threads: [buyer], me,
    reply: { ok: true, id: id(3) },
    readLocal(k) { assert.equal(k, 'market.opened'); return this.opened },
    async api(path, method = 'GET', body) {
      this.calls.push(path)
      if (this.switchAt === path) this.account = {}
      if (path === 'market/inbox') return JSON.stringify({ me: this.me, threads: this.threads })
      if (path === 'market/items?scope=mine') return JSON.stringify({ items: this.items })
      assert.equal(path, 'market/action')
      assert.equal(method, 'POST')
      this.posts.push(JSON.parse(body))
      if (this.error) throw new Error(this.error)
      return JSON.stringify(this.reply)
    }
  }
}

test('opening the seller panel is read-only and requires an existing confirmed market session', async () => {
  for (const patch of [{ demo: true }, { account: undefined }, { opened: '' }]) {
    const s = Object.assign(session(), patch)
    await assert.rejects(new SellerSession(s).load(true))
    assert.deepEqual(s.calls, [])
  }
  const s = session()
  const desk = new SellerSession(s)
  await desk.load(true)
  assert.deepEqual(desk.items, [item])
  assert.deepEqual(s.calls, ['market/inbox', 'market/items?scope=mine'])
  assert.deepEqual(s.posts, [])
})

test('publish exact trimmed fields and cents with campus visibility by default, image only when chosen', async () => {
  for (const city of [false, true]) {
    const s = session()
    const desk = new SellerSession(s)
    await desk.load()
    const d = draft()
    d.city = city
    if (city) d.photo = '/9j/AA=='
    await desk.publish(d)
    const expected = { op: 'publish', title: '课本', place: '校门', price: 1505, category: '教材',
      condition: '全新', description: '', scope: city ? 'city' : 'campus' }
    if (city) expected.photo = d.photo
    assert.deepEqual(s.posts, [expected])
  }
})

test('validation, including optional JPEG size, prevents invalid posts', async () => {
  const s = session()
  const desk = new SellerSession(s)
  await desk.load()
  for (const patch of [{ title: '  ' }, { title: 'x'.repeat(61) }, { category: '???' }, { condition: '' },
    { price: '1.123' }, { price: '10000000' }, { price: '-1' }, { place: 'x'.repeat(81) }, { place: '\0' },
    { description: 'y'.repeat(1001) }, { photo: 'not jpeg' }, { photo: '/9j/' + 'a'.repeat(699052) }]) {
    await assert.rejects(desk.publish(Object.assign(draft(), patch)))
  }
  assert.equal(s.posts.length, 0)
})

test('only visible accepted buyers of this listing may be reserved', async () => {
  const hidden = [{ mode: 'mute' }, { blocked: true }, { state: 'pending' }, { selling: false },
    { ended: 'sold' }, { item: id(9) }]
  assert.deepEqual(sellerThreads([buyer, ...hidden.map(p => ({ ...buyer, ...p }))], item.id), [buyer])
  const s = session()
  const desk = new SellerSession(s)
  await desk.load(true)
  for (const patch of hidden) {
    s.threads = [{ ...buyer, ...patch }]
    await assert.rejects(desk.manage('reserve', item, buyer))
  }
  s.threads = [buyer]
  await desk.manage('reserve', item, buyer)
  assert.deepEqual(s.posts, [{ op: 'reserve', item: item.id, thread: buyer.id }])
})

test('only current own listings can be released, withdrawn or sold, and removal always requires confirmation', async () => {
  const s = session()
  const desk = new SellerSession(s)
  await desk.load(true)
  for (const op of ['sold', 'withdraw', 'edit', 'release']) await assert.rejects(desk.manage(op, item))
  s.items = [{ ...item, seller: { id: id(77) } }]
  await assert.rejects(desk.manage('withdraw', item, undefined, true))
  s.items = []
  await assert.rejects(desk.manage('sold', item, undefined, true))
  assert.deepEqual(s.posts, [])
  for (const op of ['release', 'sold', 'withdraw']) {
    const s = session()
    s.items = [{ ...item, reserved: true }]
    const desk = new SellerSession(s)
    await desk.load(true)
    await desk.manage(op, s.items[0], undefined, true)
    assert.deepEqual(s.posts, [{ op, item: item.id }])
  }
})

test('no publish after revocation, profile replacement, account switch or a closed panel', async () => {
  for (const patch of [{ student: false }, { id: id(99) }]) {
    const s = session()
    const desk = new SellerSession(s)
    await desk.load()
    s.me = { ...me, ...patch }
    await assert.rejects(desk.publish(draft()))
    assert.deepEqual(s.posts, [])
  }
  for (const path of ['market/inbox', 'market/items?scope=mine', 'market/action']) {
    const s = session()
    const desk = new SellerSession(s)
    await desk.load(true)
    s.switchAt = path
    await assert.rejects(desk.manage('sold', item, undefined, true))
    assert.equal(s.posts.length, path === 'market/action' ? 1 : 0)
  }
  const s = session()
  const desk = new SellerSession(s)
  await desk.load()
  desk.close()
  await assert.rejects(desk.publish(draft()))
  assert.equal(s.posts.length, 0)
})

test('network uncertainty and invalid acknowledgements never replay a publish or imply success', async () => {
  for (const patch of [{ error: 'network' }, { reply: { ok: true } }, { reply: { ok: false, id: id(7) } }]) {
    const s = Object.assign(session(), patch)
    const desk = new SellerSession(s)
    await desk.load()
    const first = assert.rejects(desk.publish(draft()))
    await assert.rejects(desk.publish(draft()))
    await first
    await assert.rejects(desk.publish(draft()))
    assert.equal(s.posts.length, 1)
  }
})

test('the profile editor accepts names and only permits verified, non-temporary gender disclosure', async () => {
  for (const patch of [{}, { temporary: true }, { student: false }, { gender: '' }]) {
    const s = session()
    s.me = { ...me, ...patch }
    const desk = new SellerSession(s)
    await desk.load()
    for (const name of ['   ', 'xx\nzz', 'x'.repeat(21)]) await assert.rejects(desk.profile(name, true))
    await desk.profile(' 小明 ', true)
    assert.deepEqual(s.posts, [{ op: 'profile', name: '小明', showGender: !Object.keys(patch).length }])
  }
})

const ui = readFileSync(new URL('../entry/src/main/ets/MarketPublish.ets', import.meta.url), 'utf8')
const actions = stripTypeScriptTypes('class Panel {\n' + ui.slice(ui.indexOf('  aboutToAppear()'), ui.indexOf('  @Builder')) + '\n}')
function panel(s, pickJpeg = async () => '') {
  const Panel = runInNewContext(actions + '\nPanel', { SellerSession, ListingDraft, pickJpeg, canDisclose })
  const view = Object.assign(new Panel(), { s, changed: 0, onChanged() { this.changed++ } })
  view.aboutToAppear()
  view.dismiss()
  s.notify = () => {}
  return view
}

test('clearing nickname leaves the editor open and cancellation keeps the selected photo', async () => {
  const s = session()
  const view = panel(s)
  await view.open('编辑资料')
  view.name = ''
  await view.save('profile')
  assert.equal(view.ready, true)
  assert.equal(s.posts.length, 0)
  view.dismiss()
  await view.open('发布闲置')
  view.draft.photo = '/9j/AA=='
  await view.choosePhoto()
  assert.equal(view.draft.photo, '/9j/AA==')
  view.dismiss()
  assert.equal(view.draft.photo, '')
})

test('a late picker result is ignored after leaving, and successful double-tap refreshes once', async () => {
  const s = session()
  const view = panel(s, async () => '/9j/AA==')
  await view.open('发布闲置')
  const pending = view.choosePhoto()
  view.dismiss()
  await pending
  assert.equal(view.draft.photo, '')
  await view.open('发布闲置')
  view.draft = draft()
  await Promise.all([view.save('publish'), view.save('publish')])
  assert.equal(view.changed, 1)
  assert.equal(s.posts.length, 1)
  assert.equal(view.sheet, false)
})
