export const periods: string[] = ['1-2', '3-4', '5-6', '7-8', '9-10', '11-12']
const hour = 3600000
const day = 24 * hour

export function schoolDay(now: number): number {
  return (new Date(now + 8 * hour).getUTCDay() + 6) % 7
}

export function checkedTime(raw: string): string {
  const ms = Date.parse(raw)
  return Number.isFinite(ms) ? new Date(ms + 8 * hour).toISOString().slice(0, 16).replace('T', ' ') : ''
}

interface Meeting {
  teacher?: string
  place?: string
}

interface Entry {
  name: string
  day: number
  period: string
  sessions: Meeting[]
}

interface Schedule {
  term: string
  week: string
  dates?: string[]
  entries: Entry[]
}

interface WeekRow {
  scope: string
  key: string
  data: Schedule
  checkedAt: string
}

interface Snapshot {
  weeks: WeekRow[] | null
}

export interface Lesson {
  name: string
  day: number
  period: string
  teacher: string
  place: string
}

export interface Week {
  term: string
  number: number
  dates: string[]
  checked: string
  lessons: Lesson[]
}

export function parseWeeks(raw: string): Week[] {
  const rows = (JSON.parse(raw) as Snapshot).weeks
  const weeks: Week[] = []
  if (!Array.isArray(rows)) throw new Error('weeks')
  for (const row of rows) {
    if (row.key === 'total') continue
    const data = row.data
    const n = Number(/^第(\d+)周$/.exec(row.key)?.[1] ?? 0)
    const checked = checkedTime(row.checkedAt)
    if (!checked || !row.scope || data.term !== row.scope || data.week !== row.key || n < 1 || n > 53 ||
      weeks.some((w: Week) => w.number === n || w.term !== row.scope) || !Array.isArray(data.entries)) {
      throw new Error('week')
    }
    if (data.dates !== undefined && (!Array.isArray(data.dates) || data.dates.length !== 7 ||
      !data.dates.every((value: string) => validDate(value)))) throw new Error('dates')
    const lessons: Lesson[] = []
    for (const entry of data.entries) {
      if (!entry.name.trim() || !periods.includes(entry.period) || !Number.isInteger(entry.day) ||
        entry.day < 1 || entry.day > 7 || !Array.isArray(entry.sessions) || !entry.sessions.length) {
        throw new Error('lesson')
      }
      for (const detail of entry.sessions) {
        lessons.push({ name: entry.name, day: entry.day - 1, period: entry.period,
          teacher: detail.teacher ?? '', place: detail.place ?? '' })
      }
    }
    lessons.sort((a: Lesson, b: Lesson) => periods.indexOf(a.period) - periods.indexOf(b.period))
    weeks.push({ term: row.scope, number: n, dates: data.dates ?? [], checked: checked, lessons: lessons })
  }
  return weeks.sort((a: Week, b: Week) => a.number - b.number)
}

// 校方只有月日，核对整周以免把去年同一天的空表当成今天无课。
export function todayIndex(weeks: Week[], now: number): number {
  const monday = now + 8 * hour - schoolDay(now) * day
  let found = -1
  for (let i = 0; i < weeks.length; i++) {
    const w = weeks[i]
    const checked = Date.parse(w.checked.slice(0, 10) + 'T00:00:00+08:00')
    if (Math.abs(now - checked) >= 366 * day || w.dates.length !== 7) continue
    if (w.dates.every((v: string, j: number) =>
      v === new Date(monday + j * day).toISOString().slice(5, 10).replace('-', '/'))) {
      if (found !== -1) return -1
      found = i
    }
  }
  return found
}

function validDate(value: string): boolean {
  if (typeof value !== 'string' || !/^\d{2}\/\d{2}$/.test(value)) return false
  const parts = value.split('/')
  const days = [31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31]
  return Number(parts[1]) > 0 && Number(parts[1]) <= days[Number(parts[0]) - 1]
}

export function weekLabel(dates: string[]): string {
  if (dates.length !== 7) return '日期待核实'
  const start = dates[0].split('/')
  const end = dates[6].split('/')
  return Number(start[0]) + '月' + Number(start[1]) + '日–' +
    (start[0] === end[0] ? '' : Number(end[0]) + '月') + Number(end[1]) + '日'
}

export function schedulePage(weeks: Week[], now: number, term: string, number: number): number {
  const previous = weeks.findIndex((week: Week) => week.term === term && week.number === number)
  return previous >= 0 ? previous : Math.max(0, todayIndex(weeks, now))
}

export function lessonsAt(week: Week, weekday: number, slot: number): Lesson[] {
  return week.lessons.filter((l: Lesson) => l.day === weekday && l.period === periods[slot])
}

// Android AcademicUi.kt 按课程名的 Java String.hashCode 取色，按 UTF-16 码元保持一致。
const lightTones: string[][] = [
  ['#D9F4F5', '#005E70'], ['#DFEEFE', '#315B89'], ['#EDE7FC', '#60518F'],
  ['#FFEED6', '#83531D'], ['#FBE4EB', '#924663'], ['#E8F2D9', '#4B6925']
]
const darkTones: string[][] = [
  ['#164650', '#85CED1'], ['#223952', '#B4D7FD'], ['#35304E', '#D3C6FC'],
  ['#453622', '#F7D29E'], ['#4C2D3B', '#FFBFD9'], ['#303D24', '#D3ECAA']
]

export function courseTone(name: string, dark: boolean): string[] {
  let hash = 0
  for (let i = 0; i < name.length; i++) hash = (31 * hash + name.charCodeAt(i)) | 0
  return (dark ? darkTones : lightTones)[(hash % 6 + 6) % 6]
}

export function classRange(value: string): string {
  const parts = value.trim().split('-').map((v: string) => v.trim())
  if (parts.length !== 2 || parts.some((v: string) => !/^([01]?\d|2[0-3]):[0-5]\d$/.test(v))) return ''
  const start = parts[0].padStart(5, '0')
  const end = parts[1].padStart(5, '0')
  return start < end ? start + '-' + end : ''
}

export function classTimes(raw: string, period: string): string {
  return classRange(raw.split('|')[periods.indexOf(period)] ?? '').replace('-', '–')
}

export function nextCourseSlot(week: Week, times: string[], now: number): number {
  const today = week.lessons.filter((l: Lesson) => l.day === schoolDay(now))
  if (today.some((l: Lesson) => !times[periods.indexOf(l.period)])) return -1
  const minute = new Date(now + 8 * hour).toISOString().slice(11, 16)
  return periods.findIndex((p: string, i: number) =>
    today.some((l: Lesson) => l.period === p) && minute < times[i].slice(-5))
}

export interface Room {
  week: number
  building: string
  room: string
  ambiguous: boolean
  availableMondayToSunday: string[][]
}

export interface Batch {
  rooms: Room[]
  term: string
  checked_at: string
}

export interface SchoolRow {
  scope: string
  checkedAt: string
  data: Record<string, Object>
}

export class Card {
  title: string
  note: string
  value: string
  group: string
  exam: boolean = false
  order: number = 0

  constructor(title: string, note: string, value: string = '', group: string = '') {
    this.title = title
    this.note = note
    this.value = value
    this.group = group
  }
}

export function roomCards(rooms: Room[], week: number, dayNumber: number): Card[] {
  const out: Card[] = []
  for (const room of rooms) {
    if (room.week !== week || room.ambiguous) continue
    const times = room.availableMondayToSunday[dayNumber]
    if (!Array.isArray(times) || !times.length || !times.every((v: string) => periods.includes(v.replace(',', '-')))) continue
    out.push(new Card(room.room, room.building, times.map((v: string) => v.replace(',', '-') + '节').join('、')))
  }
  return out
}

function field(data: Record<string, Object>, key: string): string {
  const value = data[key]
  return value === null || value === undefined ? '' : String(value).trim()
}

function details(data: Record<string, Object>, fields: string[]): string {
  return fields.filter((k: string) => !!field(data, k))
    .map((k: string) => k.replace('|', ' / ') + '  ' + field(data, k)).join('\n')
}

export function examTime(raw: string, time: string): number {
  const d = /(\d{4})[年/-](\d{1,2})[月/-](\d{1,2})/.exec(raw)
  if (!d || !/^([01]?\d|2[0-3]):[0-5]\d$/.test(time)) return NaN
  const date = d[1] + '-' + d[2].padStart(2, '0') + '-' + d[3].padStart(2, '0')
  const stamp = Date.parse(date + 'T' + time.padStart(5, '0') + ':00+08:00')
  return Number.isFinite(stamp) && new Date(stamp + 8 * hour).toISOString().startsWith(date) ? stamp : NaN
}

export function cardsFor(section: string, rows: SchoolRow[], now: number): Card[] {
  const out: Card[] = []
  for (const row of rows) {
    const d = row.data
    if (section === 'exams') {
      const raw = field(d, '考试具体时间')
      const start = examTime(raw, field(d, 'start'))
      const end = examTime(raw, field(d, 'end'))
      const group = d['pending'] || !(end > start) ? '时间待定' : end <= now ? '已结束' : '待考试'
      const place = (field(d, '考试地点') || '考场待定') + '  ·  座位 ' + (field(d, '座位号') || '待定')
      const card = new Card(field(d, '课程名称'), (raw || '时间待定') + '\n' + place,
        field(d, 'type') || field(d, '考试时间段'), group)
      card.order = group === '时间待定' ? 0 : group === '已结束' ? -start : start
      out.push(card)
    } else if (section === 'scores') {
      const c = d['course'] as Record<string, Object>
      const credit = field(c, '学分')
      const label = [row.scope, field(d, 'kind').replace('成绩查询', ''), credit ? credit + ' 学分' : '']
      const value = field(c, '最终成绩') || field(c, '成绩') || field(c, '总成绩') || '待公布'
      const card = new Card(field(c, '课程名称'), label.filter((v: string) => !!v).join(' · '), value, row.scope)
      card.exam = field(c, '是否考试课') === '是'
      card.order = -(Number(row.scope.slice(0, 4)) * 3 + '春夏秋'.indexOf(row.scope.charAt(4)))
      out.push(card)
    } else if (section === 'gpa' && row.scope !== 'courses') {
      const rank = d['rank'] as number[]
      const place = rank && rank[0] >= 1 && rank[0] <= rank[1] ? rank.join(' / ') : '未提供'
      const from = field(d, 'from')
      const to = field(d, 'to')
      const group = row.scope === 'cumulative' ? '累计' : row.scope === 'semester' ? '学期' : '学年'
      out.push(new Card(group, from + (to && from !== to ? ' – ' + to : ''),
        field(d, 'average_text') || field(d, 'average') || '未提供', place))
    } else if (section === 'profile') {
      for (const label of ['姓名', '学号', '性别', '学院', '专业', '班级', '年级', '学校', '校区']) {
        if (field(d, label)) out.push(new Card(label, '', field(d, label)))
      }
    } else if (section === 'progress') {
      for (const key of ['counts', 'credits', 'categories', 'modules']) {
        const list = d[key] as Record<string, Object>[]
        for (const item of list ?? []) {
          const name = field(item, '学分类别') || field(item, '模块名称') || (key === 'counts' ? '课程门数' : '学分')
          out.push(new Card(name, details(item, ['是否必修', '要求门数', '已完成门数', '未完成门数', '要求学分',
            '已完成学分', '未完成学分', '已完成门数|要求门数', '已完成学分|要求学分', '已完成模块数|要求模块数', '模块是否通过'])))
        }
      }
    } else if (section === 'innovation') {
      const detail = d['detail'] as Record<string, Object>
      const names = ['课程名称', '讲座名称', '项目名称', '竞赛名称', '公司名称', '论文名称', '专利名称']
      const name = names.map((k: string) => field(detail, k)).find((v: string) => !!v)
      const credits = field(detail, '学分')
      out.push(new Card(name || field(d, 'category'), details(detail, ['学年学期', '年度', '类别', '项目类型', '审核状态']),
        credits ? credits + ' 学分' : ''))
    } else if (section === 'cet') {
      out.push(new Card(field(d, 'level'), field(d, 'date'), field(d, 'score') || '未公布'))
    }
  }
  const groups = ['待考试', '时间待定', '已结束']
  return out.sort((a: Card, b: Card) => {
    const group = section === 'exams' ? groups.indexOf(a.group) - groups.indexOf(b.group) : 0
    return group || a.order - b.order
  })
}
