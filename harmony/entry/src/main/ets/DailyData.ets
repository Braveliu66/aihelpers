import type { Session } from './Session'

export interface DailyReader {
  subscribed: boolean
  date: string | null
  readDate: string | null
  ready: boolean
}

export interface DailyItem {
  id: string
  title: string
  source: string
  url: string
  original: string
  section?: string
  summary?: string
  withdrawn?: boolean
}

interface Favorites {
  items: DailyItem[]
}

export interface DailyReport extends Favorites {
  date: string
  title: string
  summary: string
  url: string
}

interface Edition {
  state: string
  report: DailyReport | null
}

interface FavoriteResult {
  ok: boolean
}

const tabs = ['头条', '模型发布/更新', '行业动态', '论文研究', '技巧与观点', '快讯']
const pending = 'daily.pending'

export function dailyTabs(saved: string): string[] {
  const order = saved.split(',')
  return order.length === tabs.length && tabs.every((name: string) => order.includes(name)) ? order : tabs.slice()
}

export function dailySections(report: DailyReport, tab: string): DailyItem[] {
  const items: DailyItem[] = []
  if (tab === '头条') {
    const lead = report.items.find((row: DailyItem) => row.title === report.title)
    if (lead) {
      items.push({ id: lead.id, title: lead.title, summary: report.summary.trim() ? report.summary : lead.summary,
        source: lead.source, url: lead.url, original: lead.original })
    } else if (report.summary.trim() || report.title !== 'AI 日报') {
      items.push({ id: '', title: report.title, summary: report.summary, source: 'AIHOT', url: report.url, original: '' })
    }
  }
  const ids = new Set<string>(items.map((item: DailyItem) => item.id))
  for (const item of report.items) {
    if (ids.has(item.id)) continue
    if (item.section === tab || (tab === '头条' && !tabs.includes(item.section ?? ''))) {
      items.push(item)
      ids.add(item.id)
    }
  }
  return items
}

export function validDailyLink(value: string): boolean {
  return /^https:\/\/[a-zA-Z0-9][a-zA-Z0-9.-]*(?::443)?(?:[/?#][^\s\\]*)?$/.test(value)
}

function validId(id: string): boolean {
  return typeof id === 'string' && /^[a-zA-Z0-9]{1,64}$/.test(id)
}

function validDate(value: string): boolean {
  return /^\d{4}-\d{2}-\d{2}$/.test(value) && Number.isFinite(Date.parse(value)) &&
    new Date(value).toISOString().slice(0, 10) === value
}

export function readLatest(raw: string): Edition {
  const edition = JSON.parse(raw) as Edition
  if (edition.state !== 'ready') return { state: edition.state, report: null }
  const report = edition.report
  if (!report || !validDate(report.date) || typeof report.title !== 'string' || typeof report.summary !== 'string' ||
    !Array.isArray(report.items) || report.items.some((item: DailyItem) => !validId(item.id))) {
    throw new Error('Invalid daily report')
  }
  report.items = report.items.filter((item: DailyItem) => !item.withdrawn)
  return edition
}

export function readFavorites(raw: string): DailyItem[] {
  return (JSON.parse(raw) as Favorites).items.map((item: DailyItem): DailyItem => {
    if (!validId(item.id)) throw new Error('Invalid bookmark')
    if (!item.withdrawn) return item
    return { id: item.id, withdrawn: true, title: '原内容已撤回', source: '', url: '', original: '', summary: '' }
  })
}

export async function changeFavorite(s: Session, id: string, add: boolean): Promise<void> {
  if (!validId(id)) throw new Error('Invalid bookmark')
  const raw = await s.api('ai-daily/favorites/' + id, add ? 'PUT' : 'DELETE')
  if ((JSON.parse(raw) as FavoriteResult).ok !== true) throw new Error('Bookmark unchanged')
}

export function pendingRead(s: Session): string {
  const value = s.readLocal(pending)
  return validDate(value) ? value : ''
}

// 只补传本账号明确点击过「看完」的日期。响应到达时保留更晚的本机进度。
export async function dailySync(s: Session, finish: string = '', subscribe?: boolean): Promise<DailyReader> {
  const owner = s.account
  if (!owner || s.demo) throw new Error('HTTP 401')
  let date = pendingRead(s)
  if (finish && validDate(finish) && finish > date) {
    date = finish
    s.saveLocal(pending, date)
  }
  let raw = ''
  if (date) {
    raw = await s.api('ai-daily/read', 'PUT', JSON.stringify({ date: date }))
    if (s.account !== owner) throw new Error('Session changed')
    if (pendingRead(s) === date && ((JSON.parse(raw) as DailyReader).readDate ?? '') >= date) {
      s.saveLocal(pending, '')
    }
  }
  if (subscribe !== undefined) {
    raw = await s.api('ai-daily/subscription', 'PUT', JSON.stringify({ subscribed: subscribe }))
  } else if (!raw) {
    raw = await s.api('ai-daily/subscription')
  }
  if (s.account !== owner) throw new Error('Session changed')
  return JSON.parse(raw) as DailyReader
}

function showDaily(reader: DailyReader, local: string): boolean {
  const date = reader.date ?? ''
  return reader.subscribed === true && reader.ready === true && validDate(date) &&
    date > (reader.readDate ?? '') && date > local
}

// 详情页的看完、退订和刷新优先于较早发出的首页请求。
let cardVersion = 0

export function updateDailyCard(s: Session, reader?: DailyReader, report?: DailyReport): void {
  cardVersion++
  const rows: string[] = []
  if (reader && showDaily(reader, pendingRead(s))) {
    if (report && report.date === reader.date) {
      rows.push(report.title.replace(/\|/g, '｜') + '|' + report.summary.replace(/\|/g, '｜'))
    } else {
      rows.push('查看本期日报|' + reader.date + ' · 未读')
    }
  }
  s.replace('AI 日报', rows)
}

export async function loadDailyCard(s: Session): Promise<void> {
  const owner = s.account
  if (!owner || s.demo) return
  const version = ++cardVersion
  try {
    const reader = await dailySync(s)
    if (s.account !== owner || version !== cardVersion) return
    if (!showDaily(reader, pendingRead(s))) {
      updateDailyCard(s)
      return
    }
    const latest = readLatest(await s.api('ai-daily/latest'))
    if (s.account !== owner || version !== cardVersion) return
    if (latest.report?.date === reader.date) updateDailyCard(s, reader, latest.report ?? undefined)
    else updateDailyCard(s)
  } catch {
    if (s.account === owner && version === cardVersion) updateDailyCard(s)
  }
}
