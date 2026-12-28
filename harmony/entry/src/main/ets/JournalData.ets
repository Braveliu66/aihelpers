const dayMs = 86400000

export const moodLabels = ['很差', '低落', '一般', '不错', '很好']
export const feelings = ['平静', '专注', '满足', '兴奋', '焦虑', '疲惫', '烦躁', '低落']

export function localDay(ms: number = Date.now()): string {
  const date = new Date(ms)
  return date.getFullYear() + '-' + String(date.getMonth() + 1).padStart(2, '0') + '-' + String(date.getDate()).padStart(2, '0')
}

// Civil dates are local. Arithmetic uses UTC so DST transitions do not change day counts.
export function shiftDay(day: string, offset: number): string {
  return new Date(Date.parse(day + 'T00:00:00Z') + offset * dayMs).toISOString().slice(0, 10)
}

export function weekIndex(day: string): number {
  return (new Date(day + 'T00:00:00Z').getUTCDay() + 6) % 7
}

export function validDay(day: string): boolean {
  return /^\d{4}-\d\d-\d\d$/.test(day) && Number.isFinite(Date.parse(day + 'T00:00:00Z')) && shiftDay(day, 0) === day
}

export function tomorrow(day: string, today: string): string {
  const target = shiftDay(day, 1)
  return day <= today && target >= today ? target : ''
}

export class DateRange {
  first: string
  last: string
  constructor(first: string, last: string) {
    this.first = first
    this.last = last
  }
}

export function period(mode: string, day: string, today: string): DateRange {
  let first = day
  let last = day
  if (mode === '周') {
    first = shiftDay(day, -weekIndex(day))
    last = shiftDay(first, 6)
  } else if (mode === '月') {
    first = day.slice(0, 8) + '01'
    last = shiftDay(shiftDay(first, 32).slice(0, 8) + '01', -1)
  } else if (mode === '年') {
    first = day.slice(0, 4) + '-01-01'
    last = day.slice(0, 4) + '-12-31'
  }
  return new DateRange(first, last > today ? today : last)
}

export function daysInRange(range: DateRange): number {
  return (Date.parse(range.last + 'T00:00:00Z') - Date.parse(range.first + 'T00:00:00Z')) / dayMs + 1
}

export function monthCells(day: string): string[] {
  const month = period('月', day, '9999-12-31')
  const cells: string[] = []
  for (let i = -weekIndex(month.first); i < daysInRange(month); i++) {
    cells.push(i < 0 ? '' : shiftDay(month.first, i))
  }
  return cells
}

export class Entry {
  day: string
  win: string = ''
  obstacle: string = ''
  next: string = ''
  mood: number = 0
  feelings: string[] = []
  seconds: number = -1
  count: number = 0
  done: number = -1
  titles: string[] = []
  titleIds?: string[]
  removed: number = 0

  constructor(day: string) {
    this.day = day
  }
}

// Earlier books stored just the selected labels. Keep them removable without inventing a task link.
export function snapshotId(e: Entry, index: number): string {
  return e.titleIds?.[index] ?? 'legacy:' + e.titles[index]
}

export function toggleSnapshot(e: Entry, id: string, title: string): Entry {
  const next = JSON.parse(JSON.stringify(e)) as Entry
  const ids = e.titles.map((name: string, i: number) => snapshotId(e, i))
  const index = ids.indexOf(id)
  if (index < 0) {
    ids.push(id)
    next.titles.push(title)
  } else {
    ids.splice(index, 1)
    next.titles.splice(index, 1)
  }
  next.titleIds = ids
  return next
}

export function sameDraft(a: Entry, b: Entry): boolean {
  return a.day === b.day && a.win === b.win && a.obstacle === b.obstacle && a.next === b.next &&
    a.mood === b.mood && a.seconds === b.seconds && a.count === b.count && a.done === b.done &&
    a.feelings.length === b.feelings.length && a.feelings.every((f: string) => b.feelings.includes(f)) &&
    a.titles.length === b.titles.length && a.titles.every((name: string, i: number) =>
      b.titles.some((other: string, j: number) => other === name && snapshotId(a, i) === snapshotId(b, j)))
}

export function hasContent(e: Entry): boolean {
  return !!(e.win.trim() || e.obstacle.trim() || e.next.trim() || e.mood || e.feelings.length ||
    e.seconds >= 0 || e.done >= 0 || e.titles.length)
}

export class JournalBook {
  focus: boolean = false
  tasks: boolean = false
  entries: Entry[] = []
}

export function readBook(raw: string, now: number = Date.now()): JournalBook {
  if (!raw) return new JournalBook()
  const book = JSON.parse(raw) as JournalBook
  if (typeof book.tasks !== 'boolean' || typeof book.focus !== 'boolean' || !Array.isArray(book.entries)) {
    throw new Error('invalid journal')
  }
  book.entries = book.entries.filter((e: Entry) => !e.removed || e.removed > now - 30 * dayMs)
  return book
}

export function recorded(book: JournalBook): string[] {
  return book.entries.filter((e: Entry) => !e.removed).map((e: Entry) => e.day)
}

export function canRestore(book: JournalBook, entry: Entry, dirtyDay: string, now: number = Date.now()): boolean {
  return entry.day !== dirtyDay && entry.removed > 0 && entry.removed > now - 30 * dayMs &&
    !recorded(book).includes(entry.day) && book.entries.some((e: Entry) => e.day === entry.day && e.removed === entry.removed)
}

export function editBook(book: JournalBook, entry: Entry, action: string, now: number = Date.now()): JournalBook {
  const next = new JournalBook()
  next.focus = book.focus
  next.tasks = book.tasks
  if (!validDay(entry.day) || entry.day > localDay(now)) throw new Error('invalid date')
  const current = book.entries.find((e: Entry) => e.day === entry.day && e.removed === entry.removed)
  if (action === 'restore' && !canRestore(book, entry, '', now)) throw new Error('cannot restore')
  if (action !== 'restore' && entry.removed) throw new Error('deleted entry')
  const source = action === 'save' ? entry : current
  if (!source || !hasContent(source)) throw new Error('invalid entry')
  next.entries = book.entries.filter((e: Entry) => e !== current && (!e.removed || e.removed > now - 30 * dayMs))
  const copy = JSON.parse(JSON.stringify(source)) as Entry
  copy.removed = action === 'trash' ? now : 0
  next.entries.unshift(copy)
  return next
}

export interface FocusRecord {
  end: number
  seconds: number
  complete: boolean
}

export function focusRecords(raw: string): FocusRecord[] {
  if (!raw) return []
  const items = JSON.parse(raw) as FocusRecord[]
  return items.filter((item: FocusRecord) => item.end > 0 && (item.seconds > 0 || (item.seconds === 0 && item.complete)))
}

export function duration(seconds: number): string {
  const mins = Math.floor(seconds / 60)
  if (mins >= 60) return Math.floor(mins / 60) + ' 小时 ' + mins % 60 + ' 分'
  return mins > 0 || !seconds ? mins + ' 分钟' : Math.max(1, Math.floor(seconds)) + ' 秒'
}

export class Activity {
  day: string
  seconds: number = 0
  count: number = 0
  done: number = 0
  mood: number = 0
  review: boolean = false
  constructor(day: string) {
    this.day = day
  }
}

export class Summary {
  seconds: number = 0
  previousSeconds: number = 0
  count: number = 0
  done: number = 0
  previousDone: number = 0
  reviews: number = 0
  previousReviews: number = 0
  active: number = 0
  streak: number = 0
  focusStreak: number = 0
  moods: Activity[] = []
  days: Activity[] = []
}

export function summarize(range: DateRange, book: JournalBook, focus: FocusRecord[], finished: number[]): Summary {
  const before = shiftDay(range.first, -daysInRange(range))
  const result = new Summary()
  const records = new Map<string, Activity>()
  const activity = (day: string): Activity => {
    let row = records.get(day)
    if (!row) {
      row = new Activity(day)
      records.set(day, row)
    }
    return row
  }
  for (const e of book.entries) {
    if (!e.removed && e.day >= before && e.day <= range.last) {
      const row = activity(e.day)
      row.review = true
      row.mood = e.mood
    }
  }
  for (const item of focus) {
    // FocusLogic splits at midnight and may emit a zero-duration completion on the next day.
    const day = localDay(item.end)
    if (day >= before && day <= range.last) {
      const row = activity(day)
      row.seconds += item.seconds
      if (item.complete) row.count++
    }
  }
  for (const ms of finished) {
    if (ms <= 0) continue
    const day = localDay(ms)
    if (day >= before && day <= range.last) activity(day).done++
  }
  let focusRun = 0
  let reviewRun = 0
  let previous = ''
  for (const day of Array.from(records.keys()).sort()) {
    const row = activity(day)
    if (day < range.first) {
      result.previousSeconds += row.seconds
      result.previousDone += row.done
      if (row.review) result.previousReviews++
      continue
    }
    if (previous !== shiftDay(day, -1)) {
      focusRun = 0
      reviewRun = 0
    }
    previous = day
    focusRun = row.seconds ? focusRun + 1 : 0
    reviewRun = row.review ? reviewRun + 1 : 0
    result.streak = Math.max(result.streak, reviewRun)
    result.focusStreak = Math.max(result.focusStreak, focusRun)
    if (row.review || row.seconds || row.done) result.active++
    result.days.push(row)
    result.seconds += row.seconds
    result.count += row.count
    result.done += row.done
    if (row.review) result.reviews++
    if (row.mood > 0) result.moods.push(row)
  }
  return result
}
