import type { Account } from './Account'
import type { Session } from './Session'
import type { MarketPerson, MarketThread, MarketItem } from './MarketData'
import { cents, readGoods, readMarket, visibleThread } from './MarketData'

export const categories = ['教材', '数码', '出行', '生活', '服饰', '运动', '娱乐', '其他']
export const conditions = ['全新', '几乎全新', '轻微使用', '明显使用', '需维修']

interface Receipt {
  ok: boolean
  id?: string
}

export function canDisclose(me: MarketPerson): boolean {
  return me.student === true && !me.temporary && !!me.gender
}

export class ListingDraft {
  title: string = ''
  price: string = ''
  category: string = categories[0]
  condition: string = conditions[0]
  description: string = ''
  place: string = ''
  photo: string = ''
  city: boolean = false

  issue(): string {
    if (!this.title.trim() || this.title.length > 60) return '请输入商品标题，最多 60 字。'
    if (!categories.includes(this.category) || !conditions.includes(this.condition)) return '请选择分类和成色。'
    if (cents(this.price) < 0) return '请输入价格，最多七位整数和两位小数。'
    if (!this.place.trim() || this.place.length > 80) return '请输入面交区域，最多 80 字。'
    if (this.description.length > 1000) return '商品描述最多 1000 字。'
    if ((this.title + this.description + this.place).includes('\0')) return '请移除无效字符。'
    if (this.photo) {
      const padding = this.photo.endsWith('==') ? 2 : this.photo.endsWith('=') ? 1 : 0
      if (!this.photo.startsWith('/9j/') || this.photo.length % 4 !== 0 ||
        this.photo.length / 4 * 3 - padding > 512 * 1024) return '请重新选择商品照片。'
    }
    return ''
  }

  body(): string {
    if (this.issue()) throw new Error('Invalid listing')
    return JSON.stringify({ op: 'publish', title: this.title.trim(), price: cents(this.price), category: this.category,
      condition: this.condition, description: this.description.trim(), place: this.place.trim(),
      scope: this.city ? 'city' : 'campus', photo: this.photo || undefined })
  }
}

export function sellerThreads(rows: MarketThread[], item: string): MarketThread[] {
  return rows.filter((row: MarketThread) => row.item === item && row.selling === true && row.ended === '' &&
    row.state === 'accepted' && visibleThread(row))
}

export class SellerSession {
  private s: Session
  private owner: Account | undefined
  private busy: boolean = false
  submitted: boolean = false
  me: MarketPerson | undefined = undefined
  items: MarketItem[] = []
  threads: MarketThread[] = []

  constructor(s: Session) {
    this.s = s
    this.owner = s.account
  }

  close(): void {
    this.owner = undefined
    this.me = undefined
    this.items = []
    this.threads = []
  }

  active(): boolean {
    return !!this.owner && this.owner === this.s.account && !this.s.demo
  }

  private check(): void {
    if (!this.active()) throw new Error('Session changed')
  }

  async load(mine: boolean = false): Promise<void> {
    this.check()
    const box = await readMarket(this.s, false)
    this.check()
    if (!box || (this.me && this.me.id !== box.me.id) || (mine && !box.me.student)) throw new Error('HTTP 403')
    const items = mine ? await readGoods(this.s, 'mine') : []
    this.check()
    if (items.some((item: MarketItem) => item.seller.id !== box.me.id)) throw new Error('Wrong seller')
    this.me = box.me
    this.items = items
    this.threads = box.threads
  }

  private async write(body: () => string, mine: boolean, publish: boolean = false): Promise<void> {
    if (!this.me || this.busy || this.submitted) throw new Error('Unavailable')
    this.busy = true
    try {
      await this.load(mine)
      this.check()
      const payload = body()
      // 发布接口没有幂等键。请求发出后须先核对自己的商品，不能自动补发。
      this.submitted = true
      const result = JSON.parse(await this.s.api('market/action', 'POST', payload)) as Receipt
      this.check()
      if (result.ok !== true || (publish && (!result.id ||
        !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(result.id)))) {
        throw new Error('Missing receipt')
      }
    } finally {
      this.busy = false
    }
  }

  async publish(draft: ListingDraft): Promise<void> {
    const body = draft.body()
    const before = this.me
    await this.write(() => {
      if (!this.me?.student || !before || this.me.name !== before.name || this.me.school !== before.school ||
        this.me.showGender !== before.showGender || this.me.gender !== before.gender) throw new Error('HTTP 403')
      return body
    }, false, true)
  }

  async profile(name: string, show: boolean): Promise<void> {
    const trimmed = name.trim()
    if (!trimmed || trimmed.length > 20 || /[\x00-\x1f\x7f-\x9f]/.test(trimmed)) throw new Error('Invalid name')
    const before = this.me
    await this.write(() => {
      if (!this.me || !before || this.me.name !== before.name || this.me.showGender !== before.showGender ||
        this.me.gender !== before.gender) throw new Error('HTTP 409')
      return JSON.stringify({ op: 'profile', name: trimmed, showGender: canDisclose(this.me) && show })
    }, false)
  }

  async manage(op: string, item: MarketItem, thread?: MarketThread, confirmed: boolean = false): Promise<void> {
    if (!this.me || item.seller.id !== this.me.id) throw new Error('Wrong seller')
    await this.write(() => {
      const current = this.items.find((row: MarketItem) => row.id === item.id)
      if (!current || current.reserved !== item.reserved) throw new Error('HTTP 409')
      if (op === 'reserve' && !current.reserved && thread && sellerThreads(this.threads, item.id)
        .some((row: MarketThread) => row.id === thread.id && row.peer.id === thread.peer.id)) {
        return JSON.stringify({ op: op, item: current.id, thread: thread.id })
      }
      if ((op === 'release' && current.reserved) || (confirmed && (op === 'sold' || op === 'withdraw'))) {
        return JSON.stringify({ op: op, item: current.id })
      }
      throw new Error('HTTP 409')
    }, true)
  }
}
