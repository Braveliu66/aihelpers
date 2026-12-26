// 与 Android 的 Timetable / AcademicRecords 保持一致。此模块只解释已有快照。
export type RecordData = Record<string, unknown>
export type SchoolRecord = { key: string; scope: string; checkedAt: string; data: RecordData }
export type Snapshot = { version: string; weeks: SchoolRecord[] | null }
export type Slot = {
  id: string
  title: string
  date: string
  time: string
  end?: string
  room?: string
  kind: number
  period?: string
  teacher?: string
}
type Lesson = Slot & { weekday: number }
export type Week = { term: string; number: number; dates: string[]; lessons: Lesson[]; checked: string }
export type Exam = Slot & { raw: string; seat: string; type: string; startAt: number; endAt: number }
export type Room = {
  building: string
  room: string
  week: number
  ambiguous?: boolean
  availableMondayToSunday: string[][]
}
export type Rooms = { term: string; rooms: Room[]; checked_at: string }
export const labels = {
  profile: '个人信息',
  schedule: '课程表',
  exams: '考试安排',
  gpa: '学分绩与排名',
  scores: '成绩',
  progress: '学习进度',
  cet: '四六级',
  innovation: '创新学分',
}
export const weekDays = '一二三四五六日'.split('')
export const periods = ['1-2', '3-4', '5-6', '7-8', '9-10', '11-12']
export function obj(v: unknown): RecordData {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as RecordData) : {}
}
export function rows(v: unknown): RecordData[] {
  return Array.isArray(v) ? v.map(obj) : []
}
export function text(v: unknown) {
  return typeof v === 'string' || typeof v === 'number' ? String(v).trim() : ''
}
const china = { timeZone: 'Asia/Shanghai' }
export function today() {
  return new Date().toLocaleDateString('sv-SE', china)
}
export function stamp(raw: string) {
  const date = new Date(raw)
  return Number.isFinite(date.getTime())
    ? date.toLocaleString('zh-CN', { ...china, hour12: false })
    : '待核实'
}
export function latest(data: SchoolRecord[]) {
  return data.reduce(
    (last, s) => (Date.parse(s.checkedAt) > (Date.parse(last) || 0) ? s.checkedAt : last),
    ''
  )
}
export function termScore(term: string) {
  return (parseInt(term, 10) || 0) * 3 + '春夏秋'.indexOf(term[4])
}
// 服务只发 MM/DD。只在学期年及相邻年中能唯一匹配完整连续周时定位到日历。
function verifiedDates(term: string, dates: unknown) {
  if (!Array.isArray(dates) || dates.length !== 7 || dates.some((d) => !/^\d{2}\/\d{2}$/.test(d))) return []
  const year = Number(term.match(/^(\d{4})/)?.[1])
  if (!year) return []
  const possible = [year - 1, year, year + 1]
    .map((y) => {
      const start = Date.UTC(y, Number(dates[0].slice(0, 2)) - 1, Number(dates[0].slice(-2)))
      if (new Date(start).getUTCDay() !== 1) return []
      return dates.map((_, i) => new Date(start + i * 86400000).toISOString().slice(0, 10))
    })
    .filter((ds) => ds.length === 7 && ds.every((d, i) => d.slice(5).replace('-', '/') === dates[i]))
  return possible.length === 1 ? possible[0] : []
}
export function parseWeeks(snap: Snapshot | undefined): Week[] {
  const result: Week[] = []
  const current = snap?.weeks?.find((row) => row.key !== 'total')?.scope
  for (const row of snap?.weeks || []) {
    const n = Number(row.key.match(/^第(\d+)周$/)?.[1])
    const data = row.data
    if (
      row.scope !== current ||
      !n ||
      n > 53 ||
      data?.term !== row.scope ||
      data.week !== row.key ||
      !Array.isArray(data.entries)
    )
      continue
    const dates = verifiedDates(row.scope, data.dates)
    const lessons: Lesson[] = []
    let valid = true
    for (const [i, e] of rows(data.entries).entries()) {
      const weekday = Number(e.day) - 1,
        period = text(e.period),
        title = text(e.name),
        sessions = rows(e.sessions)
      if (
        !Number.isInteger(weekday) ||
        weekday < 0 ||
        weekday > 6 ||
        !periods.includes(period) ||
        !title ||
        !sessions.length
      ) {
        valid = false
        break
      }
      for (const [j, s] of sessions.entries())
        lessons.push({
          kind: 0,
          title,
          weekday,
          period,
          id: 'week-' + n + '-' + i + '-' + j,
          date: dates[weekday] || '',
          time: '',
          teacher: text(s.teacher),
          room: text(s.place),
        })
    }
    if (valid) result.push({ term: row.scope, number: n, lessons, dates, checked: row.checkedAt })
  }
  return result.sort((a, b) => a.number - b.number)
}
export function weekTitle(week?: Week) {
  if (!week) return '日期待核实'
  const ds = week.dates.map((d) => d.slice(5).replace('-', '/'))
  return '第' + week.number + '周 · ' + (ds.length === 7 ? ds[0] + ' – ' + ds[6] : '日期待核实')
}
function clock(input: unknown) {
  const raw = text(input)
  return /^(?:[01]?\d|2[0-3]):[0-5]\d$/.test(raw) ? raw.padStart(5, '0') : ''
}
export function parseExams(data: SchoolRecord[]): Exam[] {
  return data
    .map((row, i) => {
      const d = row.data
      const raw = text(d.考试具体时间),
        m = raw.match(/(\d{4})[年/-](\d{1,2})[月/-](\d{1,2})/)
      const date = m ? [m[1], m[2].padStart(2, '0'), m[3].padStart(2, '0')].join('-') : ''
      const time = clock(d.start),
        end = clock(d.end)
      const startAt = Date.parse(date + 'T' + time + ':00+08:00'),
        endAt = Date.parse(date + 'T' + end + ':00+08:00')
      const valid =
        !d.pending && endAt > startAt && new Date(startAt).toLocaleDateString('sv-SE', china) === date
      return {
        id: 'test-' + i,
        kind: 1,
        title: text(d.课程名称) || '未提供课程名称',
        raw,
        seat: text(d.座位号),
        type: text(d.type) || text(d.考试时间段),
        date: valid ? date : '',
        time: valid ? time : '',
        end: valid ? end : '',
        startAt: valid ? startAt : 0,
        endAt: valid ? endAt : 0,
        room: text(d.考试地点),
      }
    })
    .sort((a, b) => a.startAt - b.startAt)
}
export function countdown(s: Exam, now: number) {
  const seconds = (s.startAt - now) / 1000
  return !s.startAt
    ? '时间待定'
    : s.endAt <= now
      ? '已结束'
      : seconds <= 0
        ? '进行中'
        : seconds < 3600
          ? Math.ceil(seconds / 60) + ' 分钟'
          : seconds < 86400
            ? Math.floor(seconds / 3600) + ' 小时'
            : Math.floor(seconds / 86400) + ' 天'
}
export function roomSlots(room: Room, n: number) {
  const available = room.availableMondayToSunday?.[n]
  if (!Array.isArray(available)) return null
  const positions = available.map((s) => periods.indexOf(text(s).replace(',', '-')))
  return positions.includes(-1) ? null : positions
}
