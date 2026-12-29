export const channels: Record<string, string> = {
  '': '全部', 'notice': '通知公告', 'lecture': '学术讲座', 'abroad': '留学咨询', 'disclosure': '信息公开',
  'job': '就业信息', 'fair': '专场招聘', 'internship': '实习信息', 'startup': '创新创业'
}
export function tabs(jobs: boolean, saved: string = ''): string[] {
  if (!jobs) return ['', 'notice', 'lecture', 'abroad', 'disclosure']
  const defaults = ['', 'job', 'fair', 'internship', 'startup']
  const order = saved.split(',')
  return order.length === defaults.length && defaults.every((key: string) => order.includes(key)) ? order : defaults
}

export function moveTab(order: string[], from: number, to: number): string[] {
  const copy = order.slice()
  copy.splice(to, 0, copy.splice(from, 1)[0])
  return copy
}

const labels: Record<string, string> = {
  'eventDate': '举办日期', 'eventTime': '时间', 'location': '地点', 'meeting': '线上参会', 'deadline': '截止时间',
  'registrationTime': '报名时间', 'startDate': '开始日期', 'speaker': '主讲人', 'affiliation': '所属单位',
  'organizer': '主办单位', 'audience': '面向对象', 'project': '项目', 'university': '院校', 'positions': '招聘岗位',
  'jobCategories': '岗位类别', 'degrees': '学历', 'majors': '专业', 'requirements': '要求', 'industry': '行业'
}

function checkedId(id: string): string {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id)) throw new Error('Invalid article id')
  return id
}

export function detailPath(id: string): string {
  return 'campus/articles/' + checkedId(id)
}

export class Conditions {
  publisher: string = ''
  degree: string = ''
  major: string = ''
  from: string = ''
  to: string = ''

  count(): number {
    return [this.publisher, this.degree, this.major, this.from, this.to].filter((v: string) => !!v.trim()).length
  }

  copy(): Conditions {
    const result = new Conditions()
    result.publisher = this.publisher
    result.degree = this.degree
    result.major = this.major
    result.from = this.from
    result.to = this.to
    return result
  }
}

function validDate(date: string): boolean {
  if (!date) return true
  const time = Date.parse(date)
  return /^\d{4}-\d{2}-\d{2}$/.test(date) && Number.isFinite(time) && new Date(time).toISOString().slice(0, 10) === date
}

export function validRange(from: string, to: string): boolean {
  return validDate(from) && validDate(to) && (!from || !to || from <= to)
}

export function articlePath(jobs: boolean, channel: string, query: string, active: boolean, cursor: string,
  filter: Conditions = new Conditions()): string {
  let path = 'campus/articles?site=' + (jobs ? 'employment' : 'today') + '&activeOnly=' + (jobs && active)
  if (channel) path += '&channel=' + encodeURIComponent(channel)
  if (query.trim()) path += '&q=' + encodeURIComponent(query.trim())
  if (filter.publisher.trim()) path += '&publisher=' + encodeURIComponent(filter.publisher.trim())
  if (jobs && filter.degree) path += '&degree=' + encodeURIComponent(filter.degree)
  if (jobs && filter.major.trim()) path += '&major=' + encodeURIComponent(filter.major.trim())
  if (filter.from) path += '&from=' + encodeURIComponent(filter.from)
  if (filter.to) path += '&to=' + encodeURIComponent(filter.to)
  if (cursor) path += '&cursor=' + checkedId(cursor)
  return path
}

export function versionsPath(jobs: boolean, channel: string, query: string, active: boolean, filter: Conditions): string {
  return articlePath(jobs, channel, query, active, '', filter).replace('articles?', 'article-versions?')
}

export function validArticleLink(link: string): boolean {
  return /^https:\/\/(today|job)\.hitwh\.edu\.cn(:443)?([/?#][^\s\\]*)?$/.test(link)
}

export function beijingDay(time: number): number {
  return Math.floor((time + 28800000) / 86400000)
}

export function deadlineLabel(until: string, fair: boolean, now: number): string {
  const end = Date.parse(until)
  if (!Number.isFinite(end)) return ''
  if (now >= end) return fair ? '已结束' : '已截止'
  const days = beijingDay(end - 1) - beijingDay(now)
  if (days > 7) return ''
  return (days === 0 ? '今天' : days === 1 ? '明天' : days + ' 天后') + (fair ? '举办' : '截止')
}

export interface Version {
  id: string
  revision: number
}

export interface VersionList {
  items: Version[]
}

export class Seen {
  term: string = 'rolling'
  versions: Record<string, number> = {}
}

export function seenKey(school: boolean): string {
  return school ? 'feed.school.seen' : 'feed.account.seen'
}

export function isRead(seen: Seen, id: string, revision: number): boolean {
  return (seen.versions[id] ?? 0) >= revision
}

export function mergeSeen(raw: string, entries: Version[]): Seen {
  // 文章 ID 跨学期唯一。七个月窗口每天移动，迁移旧标记时保留同账号历史。
  const seen = raw ? JSON.parse(raw) as Seen : new Seen()
  seen.term = 'rolling'
  for (const item of entries) {
    const id = checkedId(item.id)
    if (!Number.isInteger(item.revision) || item.revision < 1) throw new Error('Invalid revision')
    seen.versions[id] = Math.max(seen.versions[id] ?? 0, item.revision)
  }
  return seen
}

interface RecordData {
  id: string
  revision: number
  title: string
  publisher: string | null
  channel: string
  publishedAt: string
  link?: string
  activeUntil?: string | null
  summary: string | null
  body?: string | null
  facts: Record<string, string | string[]>
}

export interface Fact {
  title: string
  value: string
}

export class Article implements Version {
  channel: string
  link: string
  meetingUrl: string
  until: string
  paragraphs: string[]
  attribution: string
  id: string
  revision: number
  title: string
  publisher: string
  category: string
  date: string
  body: string
  status: string = ''
  facts: Fact[] = []
  preview: string

  constructor(row: RecordData) {
    this.id = checkedId(row.id)
    this.revision = row.revision
    this.title = row.title
    this.publisher = row.publisher ?? ''
    this.category = channels[row.channel]
    this.date = new Date(Date.parse(row.publishedAt) + 8 * 3600000).toISOString().slice(0, 10)
    this.channel = row.channel
    this.link = row.link && validArticleLink(row.link) ? row.link : ''
    this.until = row.activeUntil ?? ''
    this.status = deadlineLabel(this.until, row.channel === 'fair', Date.now())
    if (!this.status.startsWith('已')) this.status = ''
    const site = tabs(false).includes(row.channel) ? '今日工大' : '哈工大就业网'
    this.attribution = [this.publisher, site, this.date].filter((v: string) => !!v).join('  ·  ')
    const values: Record<string, string> = {}
    Object.keys(labels).forEach((key: string) => {
      const raw = row.facts[key]
      if (raw) {
        const value = Array.isArray(raw) ? raw.join(' · ') : raw
        if (value.trim()) {
          values[key] = value
          this.facts.push({ title: labels[key], value: value })
        }
      }
    })
    const meeting = row.facts['meetingUrl']
    this.meetingUrl = typeof meeting === 'string' && /^https:\/\/[^\s\\/?#@]+([/?#][^\s\\]*)?$/.test(meeting) ? meeting : ''
    const body = row.body?.trim() ?? ''
    this.paragraphs = body.split(/\r\n?|\n/).filter((line: string) => !!line.trim())
    const summary = row.summary?.trim() ?? ''
    this.body = body || (row.channel !== 'notice' && summary !== this.title && !Object.values(values).includes(summary) ? summary : '')
    const keys = row.channel === 'job' || row.channel === 'internship' ?
      [values['positions'] ? 'positions' : 'jobCategories', 'degrees', 'location', 'deadline'] :
      row.channel === 'fair' || row.channel === 'lecture' ?
        ['speaker', 'eventDate', 'eventTime', values['location'] ? 'location' : 'meeting'] :
        ['deadline', 'eventTime', 'location', 'audience', 'registrationTime']
    this.preview = keys.filter((key: string) => !!values[key])
      .map((key: string) => (key === 'deadline' ? '截止 ' : '') + values[key]).join('  ·  ')
  }
}

interface PageData {
  sources?: Sources
  items: RecordData[]
  nextCursor: string | null
}

interface ArticlePage {
  sources: SourceInfo
  items: Article[]
  nextCursor: string
}

export function readFeed(raw: string, previous: Article[], existing: Article[] = []): ArticlePage {
  const page = JSON.parse(raw) as PageData
  const merged = new Map<string, Article>()
  previous.forEach((item: Article) => merged.set(item.id, item))
  const prior = new Map<string, Article>()
  existing.forEach((item: Article) => prior.set(item.id, item))
  page.items.forEach((row: RecordData) => {
    if (merged.has(row.id)) return
    const next = new Article(row)
    const old = prior.get(row.id)
    merged.set(row.id, old && JSON.stringify(old) === JSON.stringify(next) ? old : next)
  })
  return { sources: readSources(page.sources), items: Array.from(merged.values()),
    nextCursor: page.nextCursor === null ? '' : checkedId(page.nextCursor) }
}

export function readDetail(raw: string, id: string): Article {
  const article = new Article(JSON.parse(raw) as RecordData)
  if (article.id !== id) throw new Error('Wrong article')
  return article
}

export class SourceInfo {
  checked: Record<string, string> = {}
  states: Record<string, string> = {}
}

interface Source {
  channel: string
  state: string
  checkedAt?: string
}

interface Sources {
  items: Source[]
}

function readSources(data?: Sources): SourceInfo {
  const info = new SourceInfo()
  for (const item of data?.items ?? []) {
    info.states[item.channel] = item.state
    const checked = Date.parse(item.checkedAt ?? '')
    if (Number.isFinite(checked)) {
      info.checked[item.channel] = new Date(checked + 28800000).toISOString().slice(5, 16).replace('T', ' ')
    }
  }
  return info
}

export function warnings(info: SourceInfo, order: string[], channel: string): string {
  const labels: Record<string, string> = {
    'disabled': '未启用', 'pending': '待采集', 'refreshing': '更新中', 'failed': '更新失败，显示上次内容',
    'stale': '超过两天未更新', 'expired': '数据已过期'
  }
  return (channel ? [channel] : order).filter((key: string) => !!key && !!labels[info.states[key]])
    .map((key: string) => channels[key] + ' · ' + labels[info.states[key]] +
      (info.checked[key] ? '（上次更新 ' + info.checked[key] + '）' : '')).join('\n')
}

export function sourceHint(raw: string, jobs: boolean, channel: string): string {
  return warnings(readSources(JSON.parse(raw) as Sources), tabs(jobs), channel)
}

export function feedMessage(error: string): string {
  if (error === 'HTTP 401') return '请登录或重新验证账号'
  if (error === 'HTTP 403') return '仅限本校学生查看，请先关联教务身份'
  if (error === 'HTTP 404') return '这条信息已失效或不再公开'
  if (error === 'HTTP 400') return '请检查日期或筛选条件'
  return '暂时无法加载，请检查网络后重试'
}
