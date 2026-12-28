export const channels: Record<string, string> = {
  '': '全部', 'notice': '通知公告', 'lecture': '学术讲座', 'abroad': '留学咨询', 'disclosure': '信息公开',
  'job': '就业信息', 'fair': '专场招聘', 'internship': '实习信息', 'startup': '创新创业'
}
export function tabs(jobs: boolean): string[] {
  return jobs ? ['', 'job', 'fair', 'internship', 'startup'] : ['', 'notice', 'lecture', 'abroad', 'disclosure']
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

export function articlePath(jobs: boolean, channel: string, query: string, active: boolean, cursor: string): string {
  let path = 'campus/articles?site=' + (jobs ? 'employment' : 'today') + '&activeOnly=' + (jobs && active)
  if (channel) path += '&channel=' + encodeURIComponent(channel)
  if (query.trim()) path += '&q=' + encodeURIComponent(query.trim())
  if (cursor) path += '&cursor=' + checkedId(cursor)
  return path
}

interface RecordData {
  id: string
  revision: number
  title: string
  publisher: string | null
  channel: string
  publishedAt: string
  activeUntil?: string | null
  summary: string | null
  body?: string | null
  facts: Record<string, string | string[]>
}

export interface Fact {
  title: string
  value: string
}

export class Article {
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
    this.body = row.body?.trim() || row.summary?.trim() || ''
    if (row.activeUntil && Date.parse(row.activeUntil) <= Date.now()) {
      this.status = row.channel === 'fair' ? '已结束' : '已截止'
    }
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
    const keys = row.channel === 'job' || row.channel === 'internship' ?
      [values['positions'] ? 'positions' : 'jobCategories', 'degrees', 'location', 'deadline'] :
      ['speaker', 'eventDate', 'eventTime', 'location', 'deadline', 'audience']
    this.preview = keys.filter((key: string) => !!values[key])
      .map((key: string) => (key === 'deadline' ? '截止 ' : '') + values[key]).join(' · ')
  }
}

interface PageData {
  items: RecordData[]
  nextCursor: string | null
}

interface ArticlePage {
  items: Article[]
  nextCursor: string
}

export function readFeed(raw: string, previous: Article[]): ArticlePage {
  const page = JSON.parse(raw) as PageData
  const merged = new Map<string, Article>()
  previous.forEach((item: Article) => merged.set(item.id, item))
  page.items.forEach((row: RecordData) => merged.set(row.id, new Article(row)))
  return { items: Array.from(merged.values()), nextCursor: page.nextCursor === null ? '' : checkedId(page.nextCursor) }
}

export function readDetail(raw: string, id: string): Article {
  const article = new Article(JSON.parse(raw) as RecordData)
  if (article.id !== id) throw new Error('Wrong article')
  return article
}

interface Source {
  channel: string
  state: string
}
interface Sources {
  items: Source[]
}

export function sourceHint(raw: string, jobs: boolean, channel: string): string {
  const labels: Record<string, string> = {
    'disabled': '未启用', 'pending': '待采集', 'refreshing': '更新中', 'failed': '更新失败', 'expired': '数据已过期'
  }
  const selected = channel ? [channel] : tabs(jobs)
  return (JSON.parse(raw) as Sources).items
    .filter((item: Source) => selected.includes(item.channel) && !!labels[item.state])
    .map((item: Source) => channels[item.channel] + ' · ' + labels[item.state]).join('\n')
}
