import { DateRange, daysInRange, duration, localDay, period, shiftDay, Summary, Activity } from './JournalData'
import { Week, SchoolRow } from './Timetable'
import { records, GradeEntry } from './SchoolTrendsData'
import { examEntries, ExamEntry } from './ExamBoardData'
import { TaskDoc } from './TaskData'

export class StatPoint {
  label: string
  value: number
  detail: string
  notes: string[]
  secondary: number = 0
  constructor(label: string, value: number, detail: string, notes: string[] = []) {
    this.label = label
    this.value = value
    this.detail = detail
    this.notes = notes
  }
}

export class StatChart {
  title: string
  points: StatPoint[]
  kind: string
  legend: string
  constructor(title: string, points: StatPoint[], kind: string = 'bar', legend: string = '') {
    this.title = title
    this.points = points
    this.kind = kind
    this.legend = legend
  }
}

export class StatRing {
  title: string
  detail: string
  ratio: number
  constructor(title: string, detail: string, ratio: number) {
    this.title = title
    this.detail = detail
    this.ratio = ratio
  }
}

export class Report {
  title: string = ''
  value: string = ''
  hint: string = ''
  items: string[] = []
  terms: string[] = []
  charts: StatChart[] = []
  rings: StatRing[] = []
  ranking: StatPoint[] = []
  timeline: StatPoint[] = []
}

function termOrder(term: string): number {
  return (Number(term.slice(0, 4)) || 0) * 3 + '春夏秋'.indexOf(term.charAt(4))
}

function terms(names: string[]): string[] {
  const list = Array.from(new Set(names.filter((n: string) => !!n)))
  return ['全部学期'].concat(list.sort((a: string, b: string) => termOrder(b) - termOrder(a)))
}

const bands: string[] = ['<60', '60–69', '70–79', '80–89', '90+', '其他']

export function gradeBand(text: string | null): string {
  if (!text || !/^[+-]?(?:\d+\.?\d*|\.\d+)$/.test(text.trim())) return '其他'
  const n = Number(text)
  return n < 0 || n > 100 ? '其他' : n < 60 ? '<60' : bands[Math.min(4, Math.floor(n / 10) - 5)]
}

function creditRing(data: Record<string, Object>): StatRing {
  const earned = String(data['已完成学分'] ?? '').trim()
  const required = String(data['要求学分'] ?? '').trim()
  const valid = !!earned && Number.isFinite(Number(earned)) && Number(earned) >= 0 &&
    Number.isFinite(Number(required)) && Number(required) > 0
  return new StatRing(String(data['学分类别'] || '累计学分'), '已修 ' + (earned || '—') + ' / 要求 ' +
    (required || '—') + ' 学分', valid ? Number(earned) / Number(required) : -1)
}

export function gradeStats(scores: string, gpa: string, progress: string, term: string): Report {
  const out = new Report()
  const rows = records(scores, 'scores')
  const summaries = records(gpa, 'semester')
  out.terms = terms(rows.concat(summaries).map((row: GradeEntry) => row.term))
  const all = term === '全部学期'
  const selected = rows.filter((row: GradeEntry) => all || term === row.term)
  const head = all ? records(gpa, 'cumulative')[0] : summaries.find((row: GradeEntry) => row.term === term)
  out.title = all ? '累计学分绩' : term + ' · 学分绩'
  out.value = head?.mark || '未提供'
  out.hint = '校方原值 · 仅统计已同步学期'
  out.items = ['专业排名|' + (head?.rank || '未提供'), '成绩记录|' + selected.length + ' 条']
  if (all) {
    const averages: StatPoint[] = []
    const ranks: StatPoint[] = []
    for (const row of summaries.reverse()) {
      if (!row.term) continue
      if (row.mark && Number.isFinite(Number(row.mark))) averages.push(new StatPoint(row.term, Number(row.mark), row.mark))
      if (row.rank) {
        const place = Number(row.rank.split(' / ')[0])
        ranks.push(new StatPoint(row.term, place, '第' + place + '名'))
      }
    }
    if (averages.length) out.charts.push(new StatChart('学期学分绩', averages, 'line', '仅列校方已公布的学期'))
    if (ranks.length) out.charts.push(new StatChart('专业排名', ranks, 'rank', '越高越靠前 · 未公布学期不补零'))
  }
  if (selected.length) {
    const points = bands.map((band: string) => {
      const list = selected.filter((row: GradeEntry) => gradeBand(row.mark) === band)
      return new StatPoint(band, list.length, list.length + ' 条',
        list.map((row: GradeEntry) => row.title + ' · ' + row.note + ' · ' + row.mark))
    })
    out.charts.push(new StatChart('成绩分布', points, 'bar', '按成绩记录统计，期中、期末和补考分别计入。非百分制或待公布归入其他。'))
  }
  const plan = JSON.parse(progress || '[]') as SchoolRow[]
  const credits = plan[0]?.data?.['credits'] as Record<string, Object>[]
  if (Array.isArray(credits)) out.rings = credits.map(creditRing)
  return out
}

export function courseStats(weeks: Week[], exams: string, term: string): Report {
  const out = new Report()
  const rows = JSON.parse(exams || '[]') as SchoolRow[]
  out.terms = terms(weeks.map((w: Week) => w.term).concat(rows.map((row: SchoolRow) => row.scope)))
  const all = term === '全部学期'
  const selected = examEntries(JSON.stringify(rows.filter((row: SchoolRow) => all || row.scope === term)))
  const dated = selected.filter((row: ExamEntry) => !row.pending)
  const pending = selected.filter((row: ExamEntry) => row.pending)
  const weekly: StatPoint[] = []
  const counts = new Map<string, number>()
  let total = 0
  for (const week of weeks) {
    if (!all && term !== week.term) continue
    const seen = new Set<string>()
    const byName = new Map<string, number>()
    for (const lesson of week.lessons) {
      const key = lesson.day + ':' + lesson.period + ':' + lesson.name
      if (seen.has(key)) continue
      seen.add(key)
      total += 2
      byName.set(lesson.name, (byName.get(lesson.name) || 0) + 2)
      counts.set(lesson.name, (counts.get(lesson.name) || 0) + 2)
    }
    const notes: string[] = []
    byName.forEach((n: number, name: string) => { notes.push(name + ' · ' + n + ' 节') })
    weekly.push(new StatPoint(week.term + ' 第' + week.number + '周', seen.size * 2, seen.size * 2 + ' 节', notes))
  }
  out.title = '计划课程'
  out.value = weekly.length ? total + ' 节' : '暂无课表'
  out.hint = '仅含已同步课表，每个大节计两节，不代表出勤'
  out.items = ['课程|' + counts.size + ' 门', '考试记录|' + selected.length + ' 场', '待定|' + pending.length + ' 场']
  if (weekly.length) out.charts.push(new StatChart('每周课业负荷', weekly))
  counts.forEach((n: number, name: string) => { out.ranking.push(new StatPoint(name, n, n + ' 节')) })
  out.ranking.sort((a: StatPoint, b: StatPoint) => b.value - a.value)
  const days = new Map<string, string[]>()
  for (const exam of dated.concat(pending)) {
    const stamp = exam.pending ? '时间待定' : new Date(exam.start + 28800000).toISOString().slice(0, 16).replace('T', ' ')
    const day = stamp.slice(0, 10)
    if (!exam.pending) days.set(day, (days.get(day) || []).concat([exam.title]))
    out.timeline.push(new StatPoint(exam.title, 0, stamp + ' · ' + exam.place.split('   ·   ')[0]))
  }
  const density: StatPoint[] = []
  days.forEach((names: string[], day: string) => { density.push(new StatPoint(day, names.length, names.length + ' 场', names)) })
  if (density.length) out.charts.push(new StatChart('考试密度', density, 'bar', '仅列已确认的考试日'))
  return out
}

export function moveRange(mode: string, range: DateRange, next: boolean, today: string): DateRange {
  const day = shiftDay(next ? range.last : range.first, next ? 1 : -1)
  if (mode !== '自定义') return period(mode, day, today)
  const n = daysInRange(range)
  const end = shiftDay(day, n - 1)
  return next ? new DateRange(day, end > today ? today : end) : new DateRange(shiftDay(day, 1 - n), day)
}

class Plan {
  total: number = 0
  finished: number = 0
  overdue: number = 0
  points: StatPoint[] = []
}

function bucket(day: string, monthly: boolean): string {
  return monthly ? day.slice(0, 4) + '年 ' + Number(day.slice(5, 7)) + '月' : day
}

export function taskPlans(tasks: TaskDoc[], range: DateRange, now: number): Plan {
  const plan = new Plan()
  const monthly = daysInRange(range) > 62
  const groups = new Map<string, StatPoint>()
  for (let day = range.first; day <= range.last; day = shiftDay(day, 1)) {
    const key = bucket(day, monthly)
    if (!groups.has(key)) groups.set(key, new StatPoint(key, 0, ''))
  }
  const include = (day: string, done: boolean, deadline: string): void => {
    if (day < range.first || day > range.last) return
    const point = groups.get(bucket(day, monthly))
    if (!point) return
    plan.total++
    if (done) {
      plan.finished++
      point.value++
    } else {
      point.secondary++
      if (deadline ? Date.parse(deadline.length === 10 ? deadline + 'T23:59:00' : deadline) < now : day < localDay(now)) plan.overdue++
    }
  }
  for (const task of tasks) {
    if (task.removed || task.kind === 'folder') continue
    const last = task.history[task.history.length - 1]
    if (!task.paused && !task.abandoned && !(last?.skip && last.at === task.finished)) include(task.date, task.done, task.deadline)
    for (const event of task.history) {
      if (!event.skip && event.at !== task.finished) include(event.date, true, event.deadline)
    }
  }
  groups.forEach((point: StatPoint) => {
    point.detail = '已完成 ' + point.value + ' · 未完成 ' + point.secondary
    plan.points.push(point)
  })
  return plan
}

class Series {
  calendar: StatPoint[] = []
  focus: StatPoint[] = []
  done: StatPoint[] = []
}

export function studySeries(range: DateRange, stats: Summary): Series {
  const result = new Series()
  const rows = new Map<string, Activity>()
  for (const row of stats.days) rows.set(row.day, row)
  const monthly = daysInRange(range) > 62
  for (let day = range.first; day <= range.last; day = shiftDay(day, 1)) {
    const row = rows.get(day) || new Activity(day)
    const count = Number(row.seconds > 0) + Number(row.done > 0) + Number(row.review)
    result.calendar.push(new StatPoint(day, count, '专注 ' + duration(row.seconds) + ' · 完成 ' + row.done + ' 项',
      [row.review ? '已复盘' : '未复盘']))
    const key = bucket(day, monthly)
    if (result.done[result.done.length - 1]?.label !== key) {
      result.done.push(new StatPoint(key, 0, ''))
      result.focus.push(new StatPoint(key, 0, ''))
    }
    const done = result.done[result.done.length - 1]
    const focus = result.focus[result.focus.length - 1]
    done.value += row.done
    done.detail = '完成 ' + done.value + ' 项'
    focus.value += row.seconds
    focus.detail = duration(focus.value)
  }
  return result
}
