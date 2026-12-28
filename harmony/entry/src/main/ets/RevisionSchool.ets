import { Session } from './Session'
import { cardsFor, classTimes, parseWeeks, schoolDay, SchoolRow, todayIndex } from './Timetable'
import { localDay } from './JournalData'
import { Availability, Busy, datePlus, Exam, readTime } from './RevisionData'

export class SchoolBookings {
  exams: Exam[] = []
  notes: string[] = []
  busy: Busy[] = []
}

// 教务提供北京时间，试排和待办按设备本地日历显示。
function reserve(result: SchoolBookings, p: Availability, start: number, end: number): void {
  const first = localDay(start)
  const last = localDay(end)
  const from = new Date(start)
  const to = new Date(end)
  const limit = datePlus(p.first, p.days)
  if (first >= p.first && first < limit) {
    result.busy.push({ date: first, start: from.getHours() * 60 + from.getMinutes(),
      end: first === last ? to.getHours() * 60 + to.getMinutes() : 1440 })
  }
  const minutes = to.getHours() * 60 + to.getMinutes()
  if (last !== first && minutes && last >= p.first && last < limit) {
    result.busy.push({ date: last, start: 0, end: minutes })
  }
}

function readExams(result: SchoolBookings, raw: string, p: Availability, now: number): void {
  const rows = JSON.parse(raw) as SchoolRow[]
  if (!Array.isArray(rows)) throw new Error('exams')
  let pending = 0
  for (const row of rows) {
    const data = row.data
    if (data['cancelled'] || String(data['考试具体时间']).includes('取消')) continue
    const card = cardsFor('exams', [row], now)[0]
    if (card.group === '已结束') continue
    if (card.group !== '待考试') {
      pending++
      continue
    }
    const start = card.order
    const end = start + (readTime(String(data['end']).trim()) - readTime(String(data['start']).trim())) * 60000
    reserve(result, p, start, end)
    if (card.title && localDay(start) > localDay(now)) result.exams.push(new Exam(card.title, localDay(start), 0))
  }
  result.exams.sort((a: Exam, b: Exam) => a.exam.localeCompare(b.exam))
  if (pending) result.notes.push(pending + ' 场考试时间待定，未计入占用。')
}

function readLessons(result: SchoolBookings, raw: string, times: string, p: Availability): void {
  const weeks = parseWeeks(raw)
  let missing = 0
  let unknown = 0
  const start = Date.parse(p.first + 'T00:00:00')
  const end = Date.parse(datePlus(p.first, p.days) + 'T00:00:00')
  const first = new Date(start + 8 * 3600000).toISOString().slice(0, 10)
  for (let stamp = Date.parse(first + 'T00:00:00+08:00'); stamp < end; stamp += 86400000) {
    const week = weeks[todayIndex(weeks, stamp)]
    if (!week) {
      unknown++
      continue
    }
    for (const lesson of week.lessons) {
      if (lesson.day !== schoolDay(stamp)) continue
      const range = classTimes(times, lesson.period)
      if (!range) {
        missing++
        continue
      }
      const parts = range.split('–')
      reserve(result, p, stamp + readTime(parts[0]) * 60000, stamp + readTime(parts[1]) * 60000)
    }
  }
  if (unknown) result.notes.push(unknown + ' 天课表日期未核实，请自行核对。')
  if (missing) result.notes.push(missing + ' 次课未设置上课时间，未计入占用。请在课程表中补全。')
}

export function schoolBookings(s: Session, exams: boolean, courses: boolean, p: Availability, now: number): SchoolBookings {
  const result = new SchoolBookings()
  if (exams) {
    try {
      readExams(result, s.schoolCopy('school/exams'), p, now)
    } catch {
      result.notes.push('本机考试安排暂不可用，请自行核对。')
    }
  }
  if (courses) {
    try {
      readLessons(result, s.schoolCopy('school/schedule/snapshot'), s.readLocal('class-times'), p)
    } catch {
      result.notes.push('本机课表暂不可用，请自行核对。')
    }
  }
  return result
}
