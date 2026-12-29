import type { Account } from './Account'
import type { Byline } from './Publisher'
import type { Session } from './Session'

export interface MarketPerson {
  byline?: Byline
  id: string
  name: string
  label: string
  school: string
  student: boolean
  temporary?: boolean
  showGender?: boolean
  gender: string
}

export interface MarketItem {
  id: string
  title: string
  description: string
  scope: string
  price: number
  category: string
  condition: string
  place: string
  createdAt: number
  seller: MarketPerson
  photo: boolean
  reserved: boolean
  reservedForMe: boolean
  favorite: boolean
}

export interface MarketThread {
  id: string
  item: string
  peer: MarketPerson
  selling: boolean
  state: string
  ended: string
  title: string
  price: number
  photo: boolean
  reserved: boolean
  reservedHere: boolean
  lastAt: number
  lastId: string
  unread: number
  folded: boolean
  mode: string
  blocked: boolean
}

export interface MarketRelation {
  peer: MarketPerson
  mode: string
}

export interface MarketBox {
  me: MarketPerson
  threads: MarketThread[]
  restricted: MarketThread[]
  relations: MarketRelation[]
  schoolsReady: boolean
}

export interface MarketMessage {
  id: string
  thread: string
  at: number
  text: string
  mine?: boolean
  photo?: string
}

interface Pending {
  messages: MarketMessage[]
  partial: boolean
  more?: boolean
}

interface Goods {
  items: MarketItem[]
}

interface Result {
  ok: boolean
}

export const scopes: Record<string, string> = {
  'campus': '本校集市', 'city': '威海同城', 'mine': '我的发布', 'favorites': '我的收藏'
}

export function marketScope(me: MarketPerson, scope: string): string {
  if (scope === 'city' || scope === 'favorites') return scope
  if (!me.student) return 'city'
  return scope === 'mine' ? 'mine' : 'campus'
}

export function identity(person: MarketPerson): string {
  return person.label + (person.gender && !person.temporary ? ' · ' + person.gender : '')
}

export function marketTime(at: number): string {
  return at ? new Date(at + 28800000).toISOString().slice(0, 16).replace('T', ' ') : ''
}

export function marketMeeting(when: string, place: string, now: number): string {
  const at = Date.parse(when.replace(' ', 'T') + ':00+08:00')
  if (!Number.isFinite(at) || at <= now || marketTime(at) !== when || !place.trim() ||
    place.length > 80 || /[\x00-\x1f]/.test(place)) return ''
  return when + ' · ' + place.trim()
}

export function marketInvitation(row: MarketThread, latest: MarketMessage | undefined, now: number): string {
  if (row.ended || row.state !== 'accepted' || !visibleThread(row) || !latest || latest.mine ||
    latest.thread !== row.id || latest.id !== row.lastId || !latest.text.startsWith('面交邀请 · ')) return ''
  const detail = latest.text.slice('面交邀请 · '.length)
  return marketMeeting(detail.slice(0, 16), detail.slice(19), now) === detail ? detail : ''
}

export function cents(value: string): number {
  const text = value.trim()
  if (!/^[0-9]{1,7}(\.[0-9]{1,2})?$/.test(text)) return -1
  const parts = text.split('.')
  return Number(parts[0]) * 100 + Number((parts[1] ?? '').padEnd(2, '0'))
}

export function marketPrice(value: number): string {
  return (value / 100).toString()
}

export class MarketFilter {
  term: string = ''
  category: string = ''
  condition: string = ''
  school: string = ''
  min: string = ''
  max: string = ''
  sort: number = 0
  period: number = 0

  copy(): MarketFilter {
    const draft = new MarketFilter()
    draft.term = this.term
    draft.category = this.category
    draft.condition = this.condition
    draft.school = this.school
    draft.min = this.min
    draft.max = this.max
    draft.sort = this.sort
    draft.period = this.period
    return draft
  }

  count(): number {
    return [!!this.condition, !!this.school, !!this.period, !!(this.min.trim() || this.max.trim()), !!this.sort]
      .filter((selected: boolean) => selected).length
  }

  valid(): boolean {
    const low = this.min.trim() ? cents(this.min) : 0
    const high = this.max.trim() ? cents(this.max) : 999999999
    return low >= 0 && low <= high
  }

  apply(items: MarketItem[], now: number): MarketItem[] {
    if (!this.valid()) return []
    const low = this.min.trim() ? cents(this.min) : 0
    const high = this.max.trim() ? cents(this.max) : 999999999
    const term = this.term.trim().toLowerCase()
    const since = now - [0, 1, 7, 30][this.period] * 86400000
    return items.filter((row: MarketItem) =>
      (!this.category || row.category === this.category) && (!this.condition || row.condition === this.condition) &&
      (!this.school || row.seller.school === this.school) && (!this.period || row.createdAt >= since) &&
      row.price >= low && row.price <= high && [row.title, row.description, row.place].some((v: string) =>
        v.toLowerCase().includes(term))).sort((a: MarketItem, b: MarketItem) =>
      this.sort === 1 ? a.price - b.price : this.sort === 2 ? b.price - a.price : b.createdAt - a.createdAt)
  }
}

function id(value: string): string {
  if (typeof value !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value)) {
    throw new Error('Invalid market identifier')
  }
  return value
}

export function visibleThread(row: MarketThread): boolean {
  return row.mode === 'normal' && row.blocked === false && (row.state === 'accepted' || row.state === 'pending')
}

export function marketHeading(row: MarketThread): string {
  if (row.ended === 'sold') return '已售出 · ' + row.peer.name
  if (row.ended === 'withdraw') return '已下架 · ' + row.peer.name
  return row.title || '商品暂不可见 · ' + row.peer.name
}

export function matchesTab(row: MarketThread, tab: number): boolean {
  return visibleThread(row) && (tab === 1 ? !row.selling : tab === 2 ? row.selling : tab === 3 ? row.unread > 0 : true)
}

export function marketGroups(rows: MarketThread[], tab: number): MarketThread[][] {
  const groups = new Map<string, MarketThread[]>()
  rows.filter((row: MarketThread) => row.state === 'accepted' && matchesTab(row, tab))
    .sort((a: MarketThread, b: MarketThread) => b.lastAt - a.lastAt || b.lastId.localeCompare(a.lastId))
    .forEach((row: MarketThread) => {
      const group = groups.get(row.item)
      if (group) group.push(row)
      else groups.set(row.item, [row])
    })
  return Array.from(groups.values())
}

// 服务端第一次 GET 会初始化默认集市档案，首次进入需要本人主动确认。
export async function readMarket(s: Session, enter: boolean): Promise<MarketBox | undefined> {
  const owner = s.account
  if (!owner || s.demo || (!enter && s.readLocal('market.opened') !== '1')) return undefined
  const box = JSON.parse(await s.api('market/inbox')) as MarketBox
  if (s.account !== owner) throw new Error('Session changed')
  id(box.me.id)
  box.restricted = box.threads.filter((r: MarketThread) => (r.state === 'accepted' || r.state === 'pending') &&
    (r.mode === 'mute' || r.mode === 'block' || r.blocked))
  box.threads = box.threads.filter(visibleThread)
  for (const row of box.threads.concat(box.restricted)) {
    id(row.id)
    id(row.item)
    id(row.peer.id)
  }
  if (enter) s.saveLocal('market.opened', '1')
  return box
}

export async function readGoods(s: Session, scope: string): Promise<MarketItem[]> {
  if (!Object.keys(scopes).includes(scope)) throw new Error('Invalid scope')
  return parseGoods(await s.api('market/items?scope=' + scope))
}

export function parseGoods(raw: string): MarketItem[] {
  const rows = (JSON.parse(raw) as Goods).items
  for (const row of rows) {
    id(row.id)
    id(row.seller.id)
    if (!Number.isSafeInteger(row.price) || row.price < 0 || row.price > 999999999 ||
      !Number.isSafeInteger(row.createdAt) || Math.abs(row.createdAt) > 8640000000000000 - 28800000) {
      throw new Error('Invalid item')
    }
  }
  return rows
}

export async function marketFavorite(s: Session, item: string, favorite: boolean): Promise<void> {
  const body = JSON.stringify({ op: 'favorite', item: id(item), favorite: favorite })
  await postMarket(s, body)
}

interface TradeResult extends Result {
  thread: string
  id?: string
  at?: number
}

async function postMarket(s: Session, body: string): Promise<TradeResult> {
  const owner = s.account
  if (!owner || s.demo) throw new Error('Unavailable')
  const result = JSON.parse(await s.api('market/action', 'POST', body)) as TradeResult
  if (owner !== s.account) throw new Error('Session changed')
  if (result.ok !== true) throw new Error('Action failed')
  return result
}

// 仅按用户选中的会话查阅临时中转件。不会标为已读、确认接收或删除。
export async function pendingPage(s: Session, row: MarketThread, after: string,
  active: () => boolean = () => true, me: string = ''): Promise<Pending> {
  const owner = s.account
  if (!owner || s.demo || !visibleThread(row)) throw new Error('Unavailable thread')
  const path = 'market/pending?images=true&thread=' + id(row.id) + (after ? '&after=' + id(after) : '')
  // 中转件仍会包含静默消息，展开前复核其他设备修改过的联系限制。
  const box = JSON.parse(await s.api('market/inbox')) as MarketBox
  if (!active() || owner !== s.account || (me && box.me.id !== me) || !box.threads.some((current: MarketThread) =>
    current.id === row.id && current.item === row.item && current.peer.id === row.peer.id && visibleThread(current))) {
    throw new Error('Unavailable thread')
  }
  const page = JSON.parse(await s.api(path)) as Pending
  if (!active() || owner !== s.account) throw new Error('Session changed')
  const unique = new Map<string, MarketMessage>()
  for (const message of page.messages) {
    if (message.thread !== row.id || (after && message.id <= after)) throw new Error('Wrong thread or cursor')
    if (!Number.isSafeInteger(message.at) || message.at < 0 || message.at > 8640000000000000 - 28800000 ||
      typeof message.text !== 'string' || !message.text || message.mine) throw new Error('Invalid message')
    unique.set(id(message.id), message)
  }
  page.messages = Array.from(unique.values())
  return page
}

export function contactThread(rows: MarketThread[], item: MarketItem): MarketThread | undefined {
  return rows.find((row: MarketThread) => visibleThread(row) && !row.selling && row.item === item.id &&
    row.peer.id === item.seller.id)
}

interface TradeDraft {
  op: string
  clientId: string
  thread?: string
  item?: string
  text?: string
  photo?: string
}

function historyKey(me: string, thread: string): string {
  return 'trade.history.' + id(me) + '.' + id(thread)
}

export function tradeHistory(s: Session, me: string, thread: string): MarketMessage[] {
  const rows = JSON.parse(s.readLocal(historyKey(me, thread)) || '[]') as MarketMessage[]
  for (const row of rows) {
    if (row.thread !== thread) throw new Error('Wrong thread')
    if (row.photo) row.photo = s.readLocal('trade.photo.' + id(me) + '.' + id(row.id))
  }
  return rows
}

export function combineMessages(saved: MarketMessage[], incoming: MarketMessage[]): MarketMessage[] {
  const unique = new Map<string, MarketMessage>()
  for (const row of saved.concat(incoming)) unique.set(id(row.id), row)
  return Array.from(unique.values()).sort((a: MarketMessage, b: MarketMessage) => a.at - b.at || a.id.localeCompare(b.id))
}

// 复用按账号分区的加密数据库。先持久化原请求，只有本人点击重试才会重发。
export class TradeActions {
  private owner: Account | undefined
  private s: Session
  private me: string
  private busy: boolean = false
  private active: () => boolean

  constructor(s: Session, me: string, active: () => boolean = () => true) {
    this.s = s
    this.owner = s.account
    this.me = id(me)
    this.active = active
  }

  private check(): void {
    if (!this.owner || this.s.demo || this.owner !== this.s.account || !this.active()) throw new Error('Session changed')
  }

  private key(target: string): string {
    this.check()
    return 'trade.pending.' + this.me + '.' + id(target)
  }

  private pending(target: string): TradeDraft | undefined {
    const raw = this.s.readLocal(this.key(target))
    return raw ? JSON.parse(raw) as TradeDraft : undefined
  }

  draft(target: string): string {
    return this.pending(target)?.text ?? ''
  }

  image(target: string): string {
    return this.pending(target)?.photo ?? ''
  }

  discard(target: string): boolean {
    return !this.busy && this.s.saveLocal(this.key(target), '')
  }

  private async verify(row: MarketThread): Promise<MarketBox> {
    this.check()
    const box = JSON.parse(await this.s.api('market/inbox')) as MarketBox
    this.check()
    if (box.me.id !== this.me || !visibleThread(row) || !box.threads.some((current: MarketThread) =>
      current.id === row.id && current.item === row.item && current.peer.id === row.peer.id &&
      current.selling === row.selling && current.state === row.state && visibleThread(current))) {
      throw new Error('Unavailable thread')
    }
    return box
  }

  async item(row: MarketThread): Promise<MarketItem> {
    const box = await this.verify(row)
    this.check()
    if (row.ended || box.threads.find((r: MarketThread) => r.id === row.id)?.ended) throw new Error('Ended')
    const scopes = row.selling ? ['mine'] : box.me.student ? ['campus', 'city'] : ['city']
    for (const scope of scopes) {
      const goods = await readGoods(this.s, scope)
      this.check()
      const item = goods.find((r: MarketItem) => r.id === row.item)
      if (item && item.seller.id === (row.selling ? this.me : row.peer.id)) return item
    }
    throw new Error('Unavailable item')
  }

  async moderate(op: string, peer: MarketPerson, mode: string, reason: string, item?: MarketItem,
    row?: MarketThread): Promise<void> {
    this.check()
    if (this.busy || id(peer.id) === this.me || (row && row.peer.id !== peer.id)) throw new Error('Invalid peer')
    this.busy = true
    try {
      const box = row ? await this.verify(row) : JSON.parse(await this.s.api('market/inbox')) as MarketBox
      this.check()
      const rule = box.relations.find((r: MarketRelation) => r.peer.id === peer.id)
      if (box.me.id !== this.me || (rule?.mode ?? 'normal') !== mode || (!rule && !row && !item)) {
        throw new Error('Changed contact')
      }
      if (item) {
        const items = await readGoods(this.s, item.scope)
        this.check()
        if (item.seller.id !== peer.id || !items.some((r: MarketItem) =>
          r.id === item.id && r.seller.id === peer.id)) throw new Error('Unavailable item')
      }
      if (op === 'report' || op === 'reportItem') {
        if (!reason.trim() || reason.length > 300 || reason.includes('\0') ||
          (op === 'reportItem' && !item)) throw new Error('Invalid report')
        await postMarket(this.s, JSON.stringify({ op: 'report', peer: op === 'report' ? peer.id : undefined,
          item: op === 'reportItem' ? item?.id : undefined, reason: reason.trim() }))
      } else if ((op === 'mute' && mode === 'normal') || (op === 'block' && mode !== 'block') ||
        (op === 'normal' && rule)) {
        await postMarket(this.s, JSON.stringify({ op: 'relation', peer: peer.id, mode: op }))
      } else throw new Error('Invalid action')
    } finally {
      this.busy = false
    }
  }

  async receive(row: MarketThread, page: MarketMessage[]): Promise<void> {
    if (this.busy || !page.length || page.length > 100) throw new Error('Invalid page')
    this.busy = true
    try {
      await this.verify(row)
      this.check()
      const key = historyKey(this.me, row.id)
      const saved = JSON.parse(this.s.readLocal(key) || '[]') as MarketMessage[]
      const incoming: MarketMessage[] = []
      for (const m of page) {
        if (m.thread !== row.id || m.mine || !m.text || !Number.isSafeInteger(m.at)) throw new Error('Invalid receipt')
        const copy: MarketMessage = { id: id(m.id), thread: row.id, at: m.at, text: m.text }
        if (m.photo) {
          const photoKey = 'trade.photo.' + this.me + '.' + copy.id
          if (!this.s.saveLocal(photoKey, m.photo) || this.s.readLocal(photoKey) !== m.photo) throw new Error('storage')
          copy.photo = '1'
        }
        incoming.push(copy)
      }
      const body = JSON.stringify(combineMessages(saved, incoming))
      if (!this.s.saveLocal(key, body) || this.s.readLocal(key) !== body) throw new Error('storage')
      await postMarket(this.s, JSON.stringify({ op: 'ack', ids: incoming.map((m: MarketMessage) => m.id) }))
    } finally {
      this.busy = false
    }
  }

  async act(op: string, row: MarketThread): Promise<void> {
    if (this.busy) throw new Error('Busy')
    this.busy = true
    try {
      const box = await this.verify(row)
      this.check()
      const thread = id(row.id)
      let body = ''
      if ((op === 'accept' || op === 'ignore') && row.selling && row.state === 'pending') {
        body = JSON.stringify({ op: op, thread: thread })
      } else if (op === 'read' && row.unread > 0 && box.threads.some((r: MarketThread) =>
        r.id === thread && r.lastId === row.lastId)) {
        body = JSON.stringify({ op: op, thread: thread, lastId: id(row.lastId) })
      } else if (op === 'finish' && row.state === 'accepted') {
        const group = marketGroups(box.threads, 0).find((rows: MarketThread[]) => rows[0].item === row.item)
        if (group) body = JSON.stringify({ op: op, item: id(row.item), lastId: id(group[0].lastId) })
      }
      if (!body) throw new Error('Invalid action')
      await postMarket(this.s, body)
    } finally {
      this.busy = false
    }
  }

  async send(value: string, client: string, row?: MarketThread, item?: MarketItem, photo: string = ''): Promise<TradeResult> {
    this.check()
    const text = value.trim()
    if (this.busy || (photo ? !!text || !row || photo.length > 699052 : !text || text.length > 1000 ||
      text.includes('\0'))) throw new Error('Invalid message')
    this.busy = true
    try {
      const target = id(row?.id ?? item?.id ?? '')
      if (row) {
        if (item || row.state !== 'accepted') throw new Error('Unavailable thread')
        const box = await this.verify(row)
        if (text.startsWith('面交邀请 · ') || text.startsWith('确认面交 · ') ||
          text === '这个安排不方便，暂不接受面交邀请。') {
          const current = box.threads.find((r: MarketThread) => r.id === row.id)
          if (!current || current.ended || row.ended || current.lastId !== row.lastId) throw new Error('Changed meeting')
        }
      } else if (!item || item.seller.id === this.me || item.reserved) {
        throw new Error('Unavailable item')
      } else {
        const seller = id(item.seller.id)
        const box = JSON.parse(await this.s.api('market/inbox')) as MarketBox
        this.check()
        if (box.me.id !== this.me || box.relations.some((r: MarketRelation) => r.peer.id === seller) ||
          box.threads.some((r: MarketThread) => r.peer.id === seller && (r.mode !== 'normal' || r.blocked))) {
          throw new Error('Unavailable seller')
        }
        const goods = await readGoods(this.s, item.scope)
        this.check()
        if (!goods.some((r: MarketItem) => r.id === target && r.seller.id === seller && !r.reserved)) {
          throw new Error('Unavailable listing')
        }
      }
      const key = this.key(target)
      const previous = this.pending(target)
      const request: TradeDraft = { op: row ? 'send' : 'ask', clientId: id(previous?.clientId ?? client),
        thread: row?.id, item: item?.id, text: text || undefined, photo: photo || undefined }
      if (previous && JSON.stringify(previous) !== JSON.stringify(request)) throw new Error('Pending message')
      const body = JSON.stringify(request)
      if (!this.s.saveLocal(key, body) || this.s.readLocal(key) !== body) throw new Error('storage')
      let result: TradeResult
      try {
        result = await postMarket(this.s, body)
      } catch (e) {
        if (this.owner === this.s.account && ['HTTP 400', 'HTTP 403', 'HTTP 404', 'HTTP 409', 'HTTP 422']
          .includes((e as Error).message)) this.s.saveLocal(key, '')
        throw new Error((e as Error).message)
      }
      const thread = id(result.thread)
      if (row && thread !== target) throw new Error('Wrong thread')
      if (!row && result.id === undefined) {
        if (!this.s.saveLocal(key, '')) throw new Error('storage')
        return result
      }
      if (!result.id || !result.at || !Number.isSafeInteger(result.at) || result.at > 8640000000000000 - 28800000) throw new Error('Missing receipt')
      const message: MarketMessage = { id: id(result.id), at: result.at, thread: thread, mine: true,
        text: photo ? '[图片]' : text }
      if (photo) {
        if (!this.s.saveLocal('trade.photo.' + this.me + '.' + message.id, photo)) throw new Error('storage')
        message.photo = '1'
      }
      const history = historyKey(this.me, thread)
      const saved = JSON.parse(this.s.readLocal(history) || '[]') as MarketMessage[]
      if (!this.s.saveLocal(history, JSON.stringify(combineMessages(saved, [message])), key, '')) throw new Error('storage')
      return result
    } finally {
      this.busy = false
    }
  }
}
