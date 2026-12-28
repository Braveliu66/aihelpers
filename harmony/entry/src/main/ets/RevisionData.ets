export class Exam {
  name: string
  exam: string
  minutes: number
  constructor(name: string, exam: string, minutes: number) {
    this.name = name.trim().replace(/\|/g, '｜')
    this.exam = exam
    this.minutes = minutes
  }
}

export class Availability {
  first: string
  start: string = '14:00'
  days: number = 1
  daily: number = 120
  rest: number = 15
  split: boolean = true
  constructor(first: string) {
    this.first = first
  }
}

export class Slot implements Busy {
  name: string
  exam: string
  date: string
  start: number
  end: number
  constructor(name: string, exam: string, date: string, start: number, end: number) {
    this.name = name
    this.exam = exam
    this.date = date
    this.start = start
    this.end = end
  }
}

export class Trial {
  slots: Slot[] = []
  missing: Exam[] = []
  covered: number = 0
}

export function datePlus(date: string, n: number): string {
  return new Date(Date.parse(date + 'T00:00:00Z') + n * 86400000).toISOString().slice(0, 10)
}

function validDate(day: string): boolean {
  return /^\d{4}-\d\d-\d\d$/.test(day) && !Number.isNaN(Date.parse(day)) && datePlus(day, 0) === day
}

export function readTime(text: string): number {
  if (!/^([01]?\d|2[0-3])[:：][0-5]\d$/.test(text)) return -1
  return Number(text.slice(0, -3)) * 60 + Number(text.slice(-2))
}

export function timeText(minutes: number): string {
  return String(Math.floor(minutes / 60)).padStart(2, '0') + ':' + String(minutes % 60).padStart(2, '0')
}

export function validExam(exam: Exam, today: string): boolean {
  return !!exam.name.trim() && validDate(exam.exam) && exam.exam > today &&
    Number.isInteger(exam.minutes) && exam.minutes >= 1 && exam.minutes <= 10080
}

export function validWindow(p: Availability, today: string, minute: number): boolean {
  const start = readTime(p.start)
  if (start < 0 || !validDate(p.first) || p.first < today || ![1, 3, 7, 14].includes(p.days) ||
    !Number.isInteger(p.daily) || p.daily < 1 || start + p.daily > 1440 || ![0, 10, 15].includes(p.rest)) return false
  const last = datePlus(p.first, p.days - 1)
  return last <= datePlus(today, 27) && (last > today || start + p.daily > minute)
}

export function taskText(slot: Slot): string {
  return slot.name + '复习|' + slot.date + ' ' + timeText(slot.start) + '–' + timeText(slot.end) + ' · 考试 ' + slot.exam
}

// Only time blocks explicitly created by the planner have a known start, end and exam.
function existing(rows: string[]): Slot[] {
  const slots: Slot[] = []
  for (const row of rows) {
    const m = /^([^|]+)复习\|(\d{4}-\d\d-\d\d) (\d\d:\d\d)–(\d\d:\d\d) · 考试 (\d{4}-\d\d-\d\d)$/.exec(row)
    if (!m) continue
    const start = readTime(m[3])
    const end = m[4] === '24:00' ? 1440 : readTime(m[4])
    if (start >= 0 && end > start && m[2] < m[5]) slots.push(new Slot(m[1], m[5], m[2], start, end))
  }
  return slots
}

export interface Busy {
  date: string
  start: number
  end: number
}

function available(p: Availability, today: string, minute: number, existing: Busy[]): Busy[] {
  const windows: Busy[] = []
  const from = readTime(p.start)
  for (let i = 0; i < p.days; i++) {
    const date = datePlus(p.first, i)
    const end = from + p.daily
    let start = date === today ? Math.max(from, minute) : from
    const busy = existing.filter((row: Busy) => row.date === date).sort((a: Busy, b: Busy) => a.start - b.start)
    for (const slot of busy) {
      const limit = Math.min(end, slot.start - p.rest)
      if (start < limit) windows.push({ date: date, start: start, end: limit })
      start = Math.max(start, slot.end + p.rest)
    }
    if (start < end) windows.push({ date: date, start: start, end: end })
  }
  return windows
}

function allocate(p: Availability, work: Exam, reserve: Exam[], free: Busy[], result: Trial): void {
  let budget = work.minutes
  if (p.split && reserve.length) {
    const capacity = free.reduce((total: number, w: Busy) => total + Math.max(0, w.end - w.start), 0)
    const share = Math.floor((capacity - reserve.length * p.rest) / (1 + reserve.length))
    const base = reserve.reduce((total: number, e: Exam) => total + Math.min(15, e.minutes) + p.rest, 0)
    if (share > 0) budget = Math.min(budget, Math.max(share, capacity - base))
  }
  for (const w of free) {
    if (budget <= 0 || w.date >= work.exam) break
    const room = w.end - w.start
    if (room <= 0 || (!p.split && room < budget)) continue
    const n = Math.min(budget, room)
    result.slots.push(new Slot(work.name, work.exam, w.date, w.start, w.start + n))
    w.start += n + p.rest
    work.minutes -= n
    budget -= n
  }
}

export function trial(p: Availability, exams: Exam[], rows: string[], today: string, minute: number, school: Busy[] = []): Trial {
  if (!validWindow(p, today, minute)) throw new Error('invalid time window')
  const result = new Trial()
  const prior = existing(rows)
  const free = available(p, today, minute, school.concat(prior))
  const work: Exam[] = []
  for (const exam of exams) {
    if (!validExam(exam, today)) throw new Error('invalid exam')
    const done = prior.filter((s: Slot) => s.exam === exam.exam && s.name === exam.name)
      .reduce((n: number, s: Slot) => n + s.end - s.start, 0)
    result.covered += Math.min(done, exam.minutes)
    if (done < exam.minutes) work.push(new Exam(exam.name, exam.exam, exam.minutes - done))
  }
  work.sort((a: Exam, b: Exam) => a.exam.localeCompare(b.exam))
  for (let i = 0; i < work.length; i++) allocate(p, work[i], work.slice(i + 1), free, result)
  for (const item of work) {
    if (item.minutes) allocate(p, item, [], free, result)
    if (item.minutes) result.missing.push(item)
  }
  result.slots.sort((a: Slot, b: Slot) => a.date.localeCompare(b.date) || a.start - b.start)
  return result
}

export function importSlots(slots: Slot[], rows: string[], add: (row: string) => boolean): number {
  const seen = new Set<string>(rows)
  let count = 0
  for (const slot of slots) {
    const row = taskText(slot)
    if (seen.has(row)) continue
    if (!add(row)) break
    count++
    seen.add(row)
  }
  return count
}
