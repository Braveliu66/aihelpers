import type { Session } from './Session'

export interface MarketPerson {
  id: string
  name: string
  label: string
  school: string
  student: boolean
  temporary?: boolean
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
  relations: MarketRelation[]
  schoolsReady: boolean
}

export interface MarketMessage {
  id: string
  thread: string
  at: number
  text: string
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
  box.threads = box.threads.filter(visibleThread)
  for (const row of box.threads) {
    id(row.id)
    id(row.item)
  }
  if (enter) s.saveLocal('market.opened', '1')
  return box
}

export async function readGoods(s: Session, scope: string): Promise<MarketItem[]> {
  if (!Object.keys(scopes).includes(scope)) throw new Error('Invalid scope')
  const rows = (JSON.parse(await s.api('market/items?scope=' + scope)) as Goods).items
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
  const result = JSON.parse(await s.api('market/action', 'POST', body)) as Result
  if (result.ok !== true) throw new Error('Favorite unchanged')
}

// 仅按用户选中的会话查阅临时中转件。不会标为已读、确认接收或删除。
export async function pendingPage(s: Session, row: MarketThread, after: string,
  active: () => boolean = () => true): Promise<Pending> {
  const owner = s.account
  if (!owner || s.demo || !visibleThread(row)) throw new Error('Unavailable thread')
  const path = 'market/pending?images=true&thread=' + id(row.id) + (after ? '&after=' + id(after) : '')
  // 中转件仍会包含静默消息，展开前复核其他设备修改过的联系限制。
  const box = JSON.parse(await s.api('market/inbox')) as MarketBox
  if (!active() || owner !== s.account || !box.threads.some((current: MarketThread) =>
    current.id === row.id && current.item === row.item && current.peer.id === row.peer.id && visibleThread(current))) {
    throw new Error('Unavailable thread')
  }
  const page = JSON.parse(await s.api(path)) as Pending
  if (!active() || owner !== s.account) throw new Error('Session changed')
  const unique = new Map<string, MarketMessage>()
  for (const message of page.messages) {
    if (message.thread !== row.id || (after && message.id <= after)) throw new Error('Wrong thread or cursor')
    unique.set(id(message.id), message)
  }
  page.messages = Array.from(unique.values())
  return page
}
