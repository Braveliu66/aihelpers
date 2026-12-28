export const kinds = ['全部类型', '学术讲座', '文化艺术', '创新创业', '竞赛', '志愿服务', '体育运动', '社团活动', '实践交流', '其他']
export const benefits: Record<string, string> = {
  'culture': '文化素质', 'innovation': '创新', 'volunteer': '志愿服务', 'other': '其他'
}
export const sources: Record<string, string> = { 'student': '同学', 'school': '官网', 'org': '认证组织' }
export const options: string[][] = [kinds, ['全部认定', '文化素质', '创新', '志愿服务', '其他'],
  ['全部来源', '认证组织', '同学', '官网'], ['不限日期', '今天', '明天', '近 7 天'], ['不限时段', '上午', '下午', '晚上', '周末']]

export interface Scope {
  colleges: string[]
  grades: string[]
}

interface Identity {
  college: string
  grade: string
}

export interface Benefit {
  type: string
  amount?: string
  unit?: string
  label?: string
  condition?: string
  scope: Scope
}

export interface Slot {
  id: string
  start: string
  end?: string
  place: string
  limit?: number
  opens?: string
  deadline?: string
  full?: boolean
  instructions?: string
  signup?: string
}

export interface Activity {
  id: string
  version: number
  title: string
  state: string
  source: string
  verified: boolean
  creditVerified: boolean
  host?: string
  nickname: string
  kind: string
  summary?: string
  note?: string
  poster?: string
  qr?: string
  link?: string
  visible: Scope
  eligible: Scope
  sessions: Slot[]
  benefits: Benefit[]
}

export interface EventPage {
  items: Activity[]
  me: Identity
  more: boolean
}

export interface Mark {
  id: string
  session: string
  followed: boolean
  registered: boolean
}

export interface Choice {
  event: Activity
  slot: Slot
  mark: Mark
  fit: string
  reason: string
  primary: boolean
  signup: boolean
  score: number
  folded: boolean
  alsoSchool: boolean
}

export function beijingMinute(ms: number): string {
  return new Date(ms + 28800000).toISOString().slice(0, 16)
}

export function shift(date: string, days: number): string {
  return new Date(Date.parse(date + 'T00:00:00Z') + days * 86400000).toISOString().slice(0, 10)
}

export function dates(day: string): string[] {
  const first = day.slice(0, 8) + '01'
  const monday = (new Date(first + 'T00:00:00Z').getUTCDay() + 6) % 7
  const result: string[] = []
  for (let i = 0; i < 42; i++) result.push(shift(first, i - monday))
  return result
}

export function rangeQuery(day: string, calendar: boolean): string {
  const grid = calendar ? dates(day) : [day, shift(day, 30)]
  return 'from=' + grid[0] + '&to=' + grid[grid.length - 1]
}

export function detailQuery(id: string, mine: boolean): string {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id)) throw new Error('Bad id')
  return 'id=' + id + (mine ? '&mine=true' : '')
}

export async function fetchEvents(fetch: (path: string) => Promise<string>, query: string, marks: Mark[],
  home: boolean, history: boolean = false): Promise<EventPage> {
  const path = 'campus/events?' + query
  const first = JSON.parse(await fetch(path)) as EventPage
  const found = new Map<string, Activity>()
  let page = first
  let offset = 0
  while (true) {
    if (!Array.isArray(page.items) || !page.me || typeof page.more !== 'boolean' ||
      JSON.stringify(page.me) !== JSON.stringify(first.me)) throw new Error('Page changed')
    page.items.forEach((item: Activity) => found.set(item.id, item))
    if (!page.more) break
    if (page.items.length === 0) throw new Error('Invalid page')
    if (home && marks.every((m: Mark) => !m.registered || found.has(m.id))) break
    offset += page.items.length
    page = JSON.parse(await fetch(path + '&offset=' + offset)) as EventPage
  }
  if (history) {
    const ids = new Set<string>(marks.map((m: Mark) => m.id))
    for (const id of ids) {
      if (found.has(id)) continue
      try {
        const extra = JSON.parse(await fetch('campus/events?' + detailQuery(id, false))) as EventPage
        if (JSON.stringify(extra.me) !== JSON.stringify(first.me)) throw new Error('Page changed')
        extra.items.forEach((item: Activity) => { if (item.id === id) found.set(id, item) })
      } catch (error) {
        if ((error as Error).message !== 'HTTP 404') throw new Error((error as Error).message)
      }
    }
  }
  return { items: Array.from(found.values()), me: first.me, more: false }
}

export function updateMark(marks: Mark[], next: Mark): Mark[] {
  const rest = marks.filter((m: Mark) => m.id !== next.id || m.session !== next.session)
  if (next.followed || next.registered) rest.push(next)
  return rest
}

export function mergeMarks(local: Mark[], remote: Mark[]): Mark[] {
  let result = remote.slice()
  local.forEach((m: Mark) => {
    const old = remote.find((r: Mark) => r.id === m.id && r.session === m.session)
    result = updateMark(result, { id: m.id, session: m.session, followed: m.followed || !!old?.followed,
      registered: m.registered || !!old?.registered })
  })
  return result
}

export function markBody(m: Mark): string {
  return JSON.stringify({ op: 'mark', id: m.id, session: m.session, followed: m.followed, registered: m.registered })
}

export function fit(scope: Scope, me: Identity): string {
  if ((scope.colleges.length && me.college && !scope.colleges.includes(me.college)) ||
    (scope.grades.length && me.grade && !scope.grades.includes(me.grade))) return '不在范围内'
  if ((scope.colleges.length && !me.college) || (scope.grades.length && !me.grade)) return '待核对'
  return '符合范围'
}

export function scopeLabel(scope: Scope): string {
  return [scope.colleges.join(' / '), scope.grades.join(' / ')].filter((v: string) => !!v).join(' · ') || '不限学院和年级'
}

const states: Record<string, string> = { 'pending': '待审核', 'rejected': '已退回', 'cancelled': '已取消' }

function closed(event: Activity, slot: Slot, status: string, now: string): string {
  if (event.state !== 'published') return states[event.state] || '未发布'
  if (slot.full) return '已满'
  if (slot.start <= now) return slot.end && slot.end > now ? '进行中' : '已开始'
  if (slot.deadline && slot.deadline <= now) return '报名已截止'
  return status === '不在范围内' ? '不在参加范围' : ''
}

function overlaps(a: Slot, b: Slot): boolean {
  return (a.end ? b.start < a.end : b.start <= a.start) && (b.end ? a.start < b.end : a.start <= b.start)
}

export function choices(page: EventPage, marks: Mark[], now: string): Choice[] {
  const registered = new Map<string, Slot>()
  const school = new Set<string>()
  const others = new Set<string>()
  const keyed = new Map<string, Mark>()
  marks.forEach((m: Mark) => keyed.set(m.id + ':' + m.session, m))
  page.items.filter((e: Activity) => e.state === 'published').forEach((e: Activity) => {
    e.sessions.forEach((slot: Slot) => {
      if (keyed.get(e.id + ':' + slot.id)?.registered) registered.set(e.id + ':' + slot.id, slot)
      if (e.link) (e.source === 'school' ? school : others).add(JSON.stringify([e.link, e.title, slot.start]))
    })
  })
  const rows: Choice[] = []
  page.items.forEach((event: Activity) => {
    const scope = event.eligible
    const status = event.source === 'school' && !scope.colleges.length && !scope.grades.length ? '待核对' : fit(scope, page.me)
    event.sessions.forEach((slot: Slot) => {
      const mark: Mark = keyed.get(event.id + ':' + slot.id) ??
        { id: event.id, session: slot.id, followed: false, registered: false }
      const block = closed(event, slot, status, now)
      const waiting = !!slot.opens && slot.opens > now
      let conflict = false
      registered.forEach((other: Slot, key: string) => {
        if (key !== event.id + ':' + slot.id && overlaps(slot, other)) conflict = true
      })
      const problem = block || (mark.registered ? '已标记报名' : status === '待核对' ? '参加资格待核对' :
        conflict ? '与已报名活动时间冲突' : '')
      const key = JSON.stringify([event.link, event.title, slot.start])
      const duplicate = event.state === 'published' && school.has(key) && others.has(key)
      const score = problem ? -1 : (event.creditVerified ? 3 : event.verified ? 2 : 1) + (waiting ? 0 : 1)
      rows.push({ event: event, slot: slot, mark: mark, fit: status, primary: !problem, score: score,
        signup: !block && !waiting, reason: problem || (waiting ? '报名即将开放' : event.kind),
        folded: duplicate && event.source === 'school', alsoSchool: duplicate && event.source !== 'school' })
    })
  })
  return rows.sort((a: Choice, b: Choice) => b.score - a.score || a.slot.start.localeCompare(b.slot.start))
}

export function filterChoices(rows: Choice[], filters: string[], search: string, only: boolean,
  today: string, mine: boolean = false): Choice[] {
  const query = search.trim().toLowerCase()
  return rows.filter((row: Choice) => {
    const e = row.event
    const day = row.slot.start.slice(0, 10)
    const hour = Number(row.slot.start.slice(11, 13))
    if (!mine && row.folded || only && !row.primary) return false
    if (filters[0] !== '全部类型' && filters[0] !== e.kind) return false
    if (filters[1] !== '全部认定' && !e.benefits.some((b: Benefit) => benefits[b.type] === filters[1])) return false
    if (filters[2] !== '全部来源' && sources[e.source] !== filters[2] && !(filters[2] === '官网' && row.alsoSchool)) return false
    if (filters[3] === '今天' && day !== today || filters[3] === '明天' && day !== shift(today, 1) ||
      filters[3] === '近 7 天' && (day < today || day > shift(today, 6))) return false
    if (filters[4] === '周末') {
      if ((new Date(day + 'T00:00:00Z').getUTCDay() + 6) % 7 < 5) return false
    } else if (filters[4] !== '不限时段' && filters[4] !== (hour < 12 ? '上午' : hour < 18 ? '下午' : '晚上')) return false
    return !query || [e.title, e.kind, e.host, e.nickname, e.summary, row.slot.place]
      .some((v: string | undefined) => !!v && v.toLowerCase().includes(query))
  })
}
