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

export interface Organization {
  id: string
  name: string
}

interface EventByline {
  nickname: string
  avatarVersion?: string
  orgId?: string
  orgVerified: boolean
}

export interface Identity {
  orgs?: Organization[]
  colleges?: string[]
  grades?: string[]
  college: string
  grade: string
}

export interface Benefit {
  type: string
  amount?: string
  unit?: string
  label?: string
  condition?: string
  scope?: Scope
}

export interface Slot extends Period {
  id: string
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
  owned?: boolean
  avatar?: string
  orgId?: string
  orgIntro?: string
  byline?: EventByline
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

export function publisher(event: Activity): string {
  return event.byline?.nickname || event.nickname || (event.source === 'school' ? '校方公开信息' : '校园同学')
}

export function revoked(event: Activity): boolean {
  return event.source === 'org' && (!event.verified || event.byline?.orgVerified === false)
}

export function canManage(event: Activity, me?: Identity): boolean {
  if (!event.owned || event.state === 'cancelled' || !Number.isInteger(event.version) || event.version < 1) return false
  if (event.source === 'student') return !event.orgId && !event.byline?.orgId
  if (event.source !== 'org' || !event.orgId || revoked(event)) return false
  if (event.byline && event.byline.orgId !== event.orgId) return false
  return !me || !!me.orgs?.some((org: Organization) => org.id === event.orgId)
}

export interface Mark {
  id: string
  session: string
  followed: boolean
  registered: boolean
  attended?: boolean
  version?: number
}

export interface Choice {
  event: Activity
  slot: Slot
  mark: Mark
  fit: string
  reason: string
  conflict: string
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
  if (next.followed || next.registered || next.attended) rest.push(next)
  return rest
}

export function mergeMarks(local: Mark[], remote: Mark[], first: boolean = true): Mark[] {
  let result = remote.slice()
  local.forEach((m: Mark) => {
    const old = remote.find((r: Mark) => r.id === m.id && r.session === m.session)
    const merged: Mark = { id: m.id, session: m.session, followed: first && m.followed || !!old?.followed,
      registered: first && m.registered || !!old?.registered }
    if (m.attended) merged.attended = true
    if (m.version) merged.version = m.version
    result = updateMark(result, merged)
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

export interface Period {
  start: string
  end?: string
}

export interface Block extends Period {
  label: string
}

export interface EventGoal {
  type: string
  amount: string
  unit: string
}

export class EventPrefs {
  goals: EventGoal[] = []
  period: string = '不限时段'
  interests: string[] = []
  tasks: boolean = false
  school: boolean = false
}

function overlaps(a: Period, b: Period): boolean {
  return (a.end ? b.start < a.end : b.start <= a.start) && (b.end ? a.start < b.end : a.start <= b.start)
}

function inPeriod(slot: Slot, period: string): boolean {
  const hour = Number(slot.start.slice(11, 13))
  if (period === '周末') return (new Date(slot.start.slice(0, 10) + 'T00:00:00Z').getUTCDay() + 6) % 7 >= 5
  return period === '不限时段' || period === (hour < 12 ? '上午' : hour < 18 ? '下午' : '晚上')
}

export function choices(page: EventPage, marks: Mark[], now: string, prefs: EventPrefs = new EventPrefs(),
  blocks: Block[] = [], uncertain: string[] = []): Choice[] {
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
    let goalScore = 0
    let goalReason = ''
    if (status === '符合范围' && (event.creditVerified || event.verified)) {
      event.benefits.forEach((b: Benefit) => {
        const goal = prefs.goals.find((v: EventGoal) => b.type === v.type && b.unit === v.unit)
        const amount = Number(b.amount)
        if (!goal || fit(b.scope ?? scope, page.me) !== '符合范围' || !Number.isFinite(amount) || amount <= 0) return
        const score = (event.creditVerified ? 60 : 30) + Math.floor(10 * Math.min(1, amount / Number(goal.amount)))
        if (score > goalScore) {
          goalScore = score
          goalReason = '匹配' + benefits[b.type] + '目标 · ' + (event.creditVerified ? '认定有条件' : '组织声明待核实')
        }
      })
    }
    event.sessions.forEach((slot: Slot) => {
      const mark: Mark = keyed.get(event.id + ':' + slot.id) ??
        { id: event.id, session: slot.id, followed: false, registered: false }
      const block = closed(event, slot, status, now)
      const waiting = !!slot.opens && slot.opens > now
      let conflict = blocks.find((item: Block) => overlaps(slot, item))?.label ?? ''
      registered.forEach((other: Slot, key: string) => {
        if (!conflict && key !== event.id + ':' + slot.id && overlaps(slot, other)) conflict = '已报名活动'
      })
      const problem = block || (mark.registered ? '已标记报名' : mark.attended ? '已参加' : status === '待核对' ? '参加资格待核对' :
        conflict ? '与' + conflict + '时间冲突' : uncertain.includes(slot.start.slice(0,10)) ? '课时待核对' : '')
      const key = JSON.stringify([event.link, event.title, slot.start])
      const duplicate = event.state === 'published' && school.has(key) && others.has(key)
      const interested = prefs.interests.includes(event.kind)
      const preferred = prefs.period !== '不限时段' && inPeriod(slot, prefs.period)
      const reason = problem || goalReason || (interested && preferred ? '符合兴趣和时段' :
        interested ? '符合你的兴趣' : preferred ? '符合偏好时段' : waiting ? '报名即将开放' : event.kind)
      const score = problem ? -1 : (event.creditVerified ? 3 : event.verified ? 2 : 1) + (waiting ? 0 : 1) +
        goalScore + (interested ? 10 : 0) + (preferred ? 5 : 0)
      rows.push({ event: event, slot: slot, mark: mark, fit: status, primary: !problem, score: score,
        signup: !block && !waiting, reason: reason, conflict: conflict,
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
    if (!mine && row.folded || only && !row.primary) return false
    if (filters[0] !== '全部类型' && filters[0] !== e.kind) return false
    if (filters[1] !== '全部认定' && !e.benefits.some((b: Benefit) => benefits[b.type] === filters[1])) return false
    if (filters[2] !== '全部来源' && sources[e.source] !== filters[2] && !(filters[2] === '官网' && row.alsoSchool)) return false
    if (filters[3] === '今天' && day !== today || filters[3] === '明天' && day !== shift(today, 1) ||
      filters[3] === '近 7 天' && (day < today || day > shift(today, 6))) return false
    if (!inPeriod(row.slot, filters[4])) return false
    return !query || [e.title, e.kind, e.host, publisher(e), e.summary, row.slot.place]
      .some((v: string | undefined) => !!v && v.toLowerCase().includes(query))
  })
}

export function moveMonth(day: string, n: number): string {
  const month = new Date(day.slice(0, 8) + '01T00:00:00Z')
  month.setUTCMonth(month.getUTCMonth() + n + 1, 0)
  month.setUTCDate(Math.min(month.getUTCDate(), Number(day.slice(8))))
  return month.toISOString().slice(0, 10)
}

export function eventRows(rows: Choice[], tab: string, section: string, date: string, today: string): Choice[] {
  const end = shift(today, 30)
  const found = new Set<string>()
  const list = rows.filter((c: Choice) => {
    const day = c.slot.start.slice(0, 10)
    if (tab === '日历') return day === date
    if (tab === '我的') {
      if (section === '关注') return c.mark.followed
      if (section === '报名') return c.mark.registered
      if (section === '已参加') return !!c.mark.attended
      if (!c.event.owned) return false
    } else if (c.event.state !== 'published' || day < today || day > end) return false
    if (found.has(c.event.id)) return false
    found.add(c.event.id)
    return true
  })
  if (tab === '日历' || tab === '我的' && section !== '发布') list.sort((a: Choice, b: Choice) => a.slot.start.localeCompare(b.slot.start))
  return list
}

export function linkHost(link: string): string {
  return /^https?:\/\/([a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*)(?::\d{1,5})?(?:[/?#][^\s\\]*)?$/.exec(link)?.[1] ?? ''
}

function minute(value: string): boolean {
  const time = Date.parse(value + ':00Z')
  return /^\d{4}-\d\d-\d\dT\d\d:\d\d$/.test(value) && Number.isFinite(time) && new Date(time).toISOString().slice(0, 16) === value
}

export function draftProblem(draft: Activity): string {
  if (draft.id && !canManage(draft)) return '请从我的发布管理最新版本，并核对当前发布身份'
  if (!draft.title.trim() || draft.title.length > 100) return '请填写不超过 100 字的标题'
  if ((draft.summary ?? '').length > 3000 || (draft.host ?? '').length > 100) return '概述最多 3000 字，主办方最多 100 字'
  if (draft.link && !linkHost(draft.link)) return '请检查活动来源链接'
  const slots = draft.sessions
  if (!slots.length || slots.length > 20 || new Set(slots.map((s: Slot) => s.id)).size !== slots.length) return '请保留 1 到 20 个不同场次'
  if (draft.benefits.length > 10) return '认定信息最多 10 条'
  for (let i = 0; i < slots.length; i++) {
    const s = slots[i]
    const prefix = '第 ' + (i + 1) + ' 场 · '
    if (!s.id.trim() || s.id.length > 64) return prefix + '请检查场次标识'
    if (!minute(s.start) || s.end && !minute(s.end) || s.opens && !minute(s.opens) || s.deadline && !minute(s.deadline)) return prefix + '请检查日期和时间'
    if (s.end && s.end <= s.start) return prefix + '结束时间须晚于开始时间'
    if (s.limit && (s.limit < 0 || !Number.isInteger(s.limit))) return prefix + '请检查限额'
    if (s.deadline && s.deadline > (s.end || s.start)) return prefix + '请检查报名截止时间'
    if (s.opens && s.opens > (s.deadline || s.end || s.start)) return prefix + '请检查开放报名时间'
    if (s.signup && !linkHost(s.signup)) return prefix + '请检查报名链接'
  }
  return ''
}
