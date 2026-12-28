const goods = ['宿舍神器', '数码电子', '学习用品', '服饰穿搭', '生活日用', '运动户外', '其他']
const food = ['校内食堂', '校园周边', '外卖推荐', '奶茶甜品', '零食饮料', '聚餐探店', '其他']
const topics = ['选课学习', '考试考证', '竞赛科研', '升学', '实习就业', '校园办事', '校园生活', '其他']
const orders: Record<string, string> = {
  '最新分享': 'latest', '最多点赞': 'likes', '最多收藏': 'favorites', '价格从低到高': 'asc', '价格从高到低': 'desc'
}
const sections: Record<string, string> = {
  '我的分享': 'posts', '我的发帖与审核': 'posts', '我的收藏': 'favorites', '我的点赞': 'likes', '我的回答': 'answers'
}
const months: Record<string, string> = { '最近一个月': '1', '最近三个月': '3', '最近一年': '12' }

export function priceCents(text: string): number {
  const price = text.trim()
  if (!/^[0-9]{1,7}(\.[0-9]{1,2})?$/.test(price)) throw new Error('Price')
  const parts = price.split('.')
  return Number(parts[0]) * 100 + Number((parts[1] ?? '').padEnd(2, '0'))
}

export class BoardFilter {
  tab: string = '好物'
  mine: string = ''
  query: string = ''
  categories: string[] = []
  low: string = ''
  high: string = ''
  price: string = '不限价格类型'
  period: string = '全部时间'
  tried: boolean = false
  order: string = '最新分享'
  scope: string = '全部范围'
  status: string = '全部状态'

  constructor(tab: string = '好物') {
    this.tab = tab
  }

  experience(): boolean {
    return this.tab === '看经验' || this.tab === '求助'
  }

  options(): string[] {
    return this.experience() ? topics : this.tab === '美食' ? food : goods
  }

  path(offset: number): string {
    const exp = this.experience()
    const root = exp ? 'experiences?' : 'shares?'
    if (this.mine) return root + 'mine=' + sections[this.mine] + '&offset=' + offset
    const query = [exp ? 'kind=' + (this.tab === '求助' ? 'help' : 'story') :
      'tab=' + (this.tab === '美食' ? 'food' : 'goods'), 'offset=' + offset]
    if (this.query.trim()) query.push('q=' + encodeURIComponent(this.query.trim()))
    if (this.categories.length) {
      query.push((exp ? 'categories=' : 'category=') + encodeURIComponent(this.categories.join(',')))
    }
    if (exp) {
      if (this.scope !== '全部范围') query.push('scope=' + (this.scope === '学院帖' ? 'college' : 'school'))
      if (this.tab === '求助') {
        if (this.status !== '全部状态') query.push('status=' + (this.status === '待解决' ? 'open' : 'solved'))
      } else if (this.order !== '最新分享') query.push('sort=' + orders[this.order])
    } else {
      const low = this.low.trim() ? priceCents(this.low) : 0
      const high = this.high.trim() ? priceCents(this.high) : 999999999
      if (low > high) throw new Error('Price')
      if (this.low.trim()) query.push('minCents=' + low)
      if (this.high.trim()) query.push('maxCents=' + high)
      if (this.tab === '美食' && this.price !== '不限价格类型') query.push('priceType=' + (this.price === '人均价' ? 'person' : 'item'))
      if (months[this.period]) query.push('months=' + months[this.period])
      if (this.tried) query.push('tried=true')
      query.push('sort=' + orders[this.order])
    }
    return root + query.join('&')
  }
}

function checkedId(id: string): string {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id)) throw new Error('Invalid id')
  return id
}

export function postPath(exp: boolean, param: string): string {
  if (!exp) return 'shares/' + checkedId(param)
  const draft = param.startsWith('draft:')
  return 'experiences?id=' + checkedId(draft ? param.slice(6) : param) + (draft ? '&mine=draft' : '')
}

interface Reply {
  id: string
  author: string
  body: string
  createdAt?: number
  created?: number
  parent?: string
  replyTo?: string
}

interface Payload {
  id: string
  title: string
  body: string
  author: string
  photos: string[]
  likes?: number
  favorites?: number
  liked?: boolean
  favorited?: boolean
  owned: boolean
  category: string
  priceType: string
  cents: number
  place: string
  link: string
  tried: boolean
  createdAt: number
  comments: Reply[]
  commentCount: number
  kind: string
  state: string
  reason: string
  solved: boolean
  hasPublished: boolean
  created: number
  categories: string[]
  colleges: string[]
  replies: Reply[]
  count: number
  accepted: string
}

interface Page {
  items: Payload[]
  more: boolean
  hasMore: boolean
}

export interface Comment {
  author: string
  date: string
  body: string
  replyTo: string
  accepted: boolean
}

function stamp(seconds?: number): string {
  if (seconds === undefined) throw new Error('Missing timestamp')
  return new Date(seconds * 1000 + 28800000).toISOString().slice(0, 16).replace('T', ' ')
}

const states: Record<string, string> = { 'pending': '待审核', 'approved': '审核通过', 'returned': '已退回' }

export class BoardPost {
  id: string
  title: string
  author: string
  body: string
  label: string
  date: string
  photos: string[]
  price: string = ''
  place: string = ''
  link: string = ''
  stats: string
  reason: string = ''
  publicVersion: boolean = false
  help: boolean = false
  draft: boolean = false
  comments: Comment[] = []

  constructor(p: Payload, exp: boolean) {
    this.id = checkedId(p.id)
    this.title = p.title
    this.author = p.author
    this.body = p.body
    this.date = stamp(exp ? p.created : p.createdAt)
    this.photos = (p.photos ?? []).map((id: string) => (exp ? 'experiences' : 'shares') + '/photos/' + checkedId(id))
    if (exp) {
      this.help = p.kind === 'help'
      this.draft = p.state !== 'published'
      if (this.draft && (!p.owned || !states[p.state])) throw new Error('HTTP 404')
      const status = this.draft ? states[p.state] : this.help ? (p.solved ? '已解决' : '待解决') : '经验'
      this.label = status + ' · ' + p.categories.join(' / ') + ' · ' + (p.colleges.length ? '学院帖' : '全校')
      this.reason = this.draft ? p.reason : ''
      this.publicVersion = this.draft && p.hasPublished
    } else {
      this.label = p.category + (p.tried ? ' · 亲测' : '')
      this.price = '¥' + (p.cents / 100).toString() + (p.priceType === 'person' ? ' / 人' : '')
      this.place = p.place
      this.link = p.link
    }
    this.stats = '讨论 ' + ((exp ? p.count : p.commentCount) ?? 0) + (p.favorited ? '   已收藏 ' : '   收藏 ') +
      (p.favorites ?? 0) + (this.help ? '' : (p.liked ? '   已赞 ' : '   赞 ') + (p.likes ?? 0))
    const replies = (exp ? p.replies : p.comments) ?? []
    const authors = new Map<string, string>()
    replies.forEach((r: Reply) => authors.set(r.id, r.author))
    this.comments = replies.map((r: Reply): Comment => {
      const parent = exp ? r.parent : r.replyTo
      return { author: r.author, body: r.body, date: stamp(exp ? r.created : r.createdAt),
        replyTo: parent ? authors.get(parent) ?? '原评论' : '', accepted: exp && p.accepted === r.id }
    })
  }
}

interface Result {
  items: BoardPost[]
  offset: number
  more: boolean
}

export function boardPage(raw: string, exp: boolean, previous: BoardPost[], offset: number): Result {
  const page = JSON.parse(raw) as Page
  const more = exp ? page.more : page.hasMore
  if (typeof more !== 'boolean' || !Array.isArray(page.items) || (more && !page.items.length)) throw new Error('Invalid page')
  const items = new Map<string, BoardPost>()
  previous.forEach((p: BoardPost) => items.set(p.id, p))
  page.items.forEach((p: Payload) => items.set(p.id, new BoardPost(p, exp)))
  return { items: Array.from(items.values()), offset: offset + page.items.length, more: more }
}

export function detailPost(raw: string, exp: boolean, param: string): BoardPost {
  const row = exp ? (JSON.parse(raw) as Page).items[0] : JSON.parse(raw) as Payload
  if (!row || row.id !== param.replace(/^draft:/, '') || (exp && row.state !== 'published' && !param.startsWith('draft:'))) {
    throw new Error('HTTP 404')
  }
  return new BoardPost(row, exp)
}
