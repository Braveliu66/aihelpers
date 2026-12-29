import type { Byline } from './Publisher'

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
  owned?: boolean
  liked?: boolean
  likes?: number
  id: string
  author: string
  body: string
  createdAt?: number
  created?: number
  parent?: string
  replyTo?: string
}

interface Payload {
  byline?: Byline
  orgId?: string
  tab: string
  conversion?: Object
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
  id: string
  owned: boolean
  liked: boolean
  likes: number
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
  row: Payload
  exp: boolean
  editable: boolean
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
    this.row = p
    this.exp = exp
    this.editable = p.owned && !(p.byline?.orgId && !p.byline.orgVerified) &&
      (!exp || (!p.conversion && (p.state === 'published' || p.state === 'returned')))
    this.id = checkedId(p.id)
    this.title = p.title
    this.author = p.byline?.nickname || p.author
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
      return { id: checkedId(r.id), owned: !!r.owned, liked: !!r.liked, likes: r.likes ?? 0,
        author: r.author, body: r.body, date: stamp(exp ? r.created : r.createdAt),
        replyTo: parent ? authors.get(parent) ?? '原评论' : '', accepted: exp && p.accepted === r.id }
    })
  }
  action(op: string, text: string = '', target: string = ''): BoardCall {
    const reply = this.comments.find((r: Comment) => r.id === target)
    const path = 'shares/' + this.id
    const data: Interaction = { op: op, id: this.id }
    if (target && !reply || this.draft && op !== 'withdraw') throw new Error('当前内容不可操作')
    if (reply) data.reply = reply.id
    if (op === 'withdraw' && this.row.owned && !reply) {
      if (!this.exp) return new BoardCall(path, 'DELETE')
    } else if (op === 'remove' && this.exp && reply?.owned) {
      data.reply = reply.id
    } else if (op === 'solve' && this.help && this.row.owned && !reply?.replyTo) {
      data.enabled = reply ? !reply.accepted : !this.row.solved
      if (!data.enabled) data.reply = undefined
    } else if ((op === 'favorite' && !reply) ||
      (op === 'like' && (this.help ? reply && !reply.replyTo : !reply))) {
      data.enabled = op === 'favorite' ? !this.row.favorited : reply ? !reply.liked : !this.row.liked
      if (!this.exp) {
        const toggle: Toggle = { enabled: data.enabled }
        return new BoardCall(path + '/' + op, 'PUT', JSON.stringify(toggle))
      }
    } else if (op === 'reply' || (op === 'report' && (reply ? this.exp && !reply.owned : !this.row.owned))) {
      const body = text.trim()
      if (!body || body.length > (this.exp && op === 'reply' ? 5000 : 500)) throw new Error('请检查输入内容')
      data.body = body
      if (!this.exp) {
        const comment: ShareComment = { body: body, replyTo: reply?.id }
        return new BoardCall(path + (op === 'reply' ? '/comments' : '/reports'), 'POST', JSON.stringify(comment))
      }
    } else throw new Error('当前内容不可操作')
    return new BoardCall('experiences', 'POST', JSON.stringify(data))
  }
}

interface Interaction {
  id: string
  op: string
  enabled?: boolean
  body?: string
  reply?: string
}

interface Toggle {
  enabled: boolean
}

interface ShareComment {
  body: string
  replyTo?: string
}

export class BoardCall {
  path: string
  method: string
  body: string

  constructor(path: string, method: string, body: string = '') {
    this.path = path
    this.method = method
    this.body = body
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

interface Submission {
  orgId?: string
  title: string
  body: string
  photos: string[]
}

interface Story extends Submission {
  op: string
  id?: string
  kind: string
  categories: string[]
  colleges: string[]
}

interface Share extends Submission {
  tab: string
  category: string
  priceType: string
  cents: number
  place: string
  tried: boolean
  link: string
}

export class BoardDraft {
  orgId: string = ''
  tab: string
  id: string = ''
  title: string = ''
  body: string = ''
  categories: string[] = []
  colleges: string[] = []
  photos: string[] = []
  price: string = ''
  person: boolean = false
  place: string = ''
  tried: boolean = false
  link: string = ''

  constructor(tab: string, post?: BoardPost) {
    this.tab = tab
    if (!post) return
    if (!post.editable) throw new Error('当前帖子不可编辑')
    const p = post.row
    this.id = post.id
    this.orgId = p.byline?.orgId || p.orgId || ''
    this.title = post.title
    this.body = post.body
    this.photos = p.photos.slice()
    if (post.exp) {
      this.tab = post.help ? '求助' : '看经验'
      this.categories = p.categories.slice()
      this.colleges = p.colleges.slice()
    } else {
      this.tab = p.tab === 'food' ? '美食' : '好物'
      this.categories = [p.category]
      this.price = (p.cents / 100).toString()
      this.person = p.priceType === 'person'
      this.place = p.place
      this.tried = p.tried
      this.link = p.link
    }
  }

  publish(): BoardCall {
    const filter = new BoardFilter(this.tab)
    const exp = filter.experience()
    const title = this.title.trim()
    const body = this.body.trim()
    if (!title || title.length > (exp ? 120 : 80)) throw new Error('请检查标题')
    if (!this.categories.length || !this.categories.every((c: string) => filter.options().includes(c))) {
      throw new Error('请选择分类')
    }
    if (this.photos.length > 9 || (!exp && !this.photos.length)) throw new Error('请添加 1～9 张图片')
    if (exp) {
      if (!body || body.length > 20000) throw new Error('请检查正文')
      const story: Story = { op: 'submit', id: this.id || undefined, orgId:this.orgId || undefined, kind: this.tab === '求助' ? 'help' : 'story',
        title: title, body: body, categories: this.categories, colleges: this.colleges, photos: this.photos }
      return new BoardCall('experiences', 'POST', JSON.stringify(story))
    }
    const link = this.link.trim()
    const place = this.place.trim()
    const meal = this.tab === '美食'
    if (!link && (!meal || !place)) throw new Error(meal ? '请填写位置或链接' : '请填写商品链接')
    if (link && (link.length > 2048 || !/^https?:\/\/[^/@\\?#\s]+([/?#][^\s\\]*)?$/i.test(link))) {
      throw new Error('请输入不含账号密码的网页链接')
    }
    if (this.tried && !body) throw new Error('亲测分享请填写实际体验')
    if (body.length > 2000 || place.length > 160) throw new Error('推荐理由或位置过长')
    const share: Share = { tab: meal ? 'food' : 'goods', orgId:this.orgId || undefined, category: this.categories[0], title: title,
      priceType: meal && this.person ? 'person' : 'item', cents: priceCents(this.price), tried: this.tried,
      place: place, body: body, link: link, photos: this.photos }
    return new BoardCall(this.id ? 'shares/' + this.id : 'shares', this.id ? 'PUT' : 'POST', JSON.stringify(share))
  }
}
