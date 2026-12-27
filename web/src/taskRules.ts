import lunarYears from '../../contracts/calendar/lunar-years.json' with { type: 'json' }

export type Attachment = { hash: string; name: string; size: number; type: string }
type Occurrence = {
  at: number
  date: string
  deadline?: string
  available?: string
  start?: string
  end?: string
  skip?: boolean
}
export type Task = {
  id: string
  title: string
  date: string
  done: boolean
  source?: string
  time?: string
  deadline?: string
  kind?: 'folder'
  folder?: string
  icon?: string
  color?: string
  order?: number
  notes?: string
  tags?: string[]
  star?: boolean
  priority?: number
  minutes?: number
  course?: string
  goal?: string
  parents?: string[]
  paused?: boolean
  abandoned?: boolean
  finished?: number
  removed?: number
  purged?: boolean
  available?: string
  start?: string
  end?: string
  alerts?: number[]
  attachments?: Attachment[]
  repeat?: string
  interval?: number
  until?: string
  history?: Occurrence[]
  exceptions?: string
}
export const pad = (n: number) => String(n).padStart(2, '0')
export function dateKey(d: Date) {
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}
export function shift(day: string, n: number) {
  const d = new Date(day + 'T12:00')
  d.setDate(d.getDate() + n)
  return dateKey(d)
}
export function active(t: Task) {
  return !t.kind && !t.purged && !t.removed && !t.done && !t.abandoned
}
function ready(t: Task, now: Date) {
  return t.available
    ? t.available.length === 10
      ? t.available <= dateKey(now)
      : new Date(t.available) <= now
    : t.date <= dateKey(now)
}
export function waitFor(t: Task, all: Task[], now = new Date()) {
  if (t.paused) return '已暂停'
  const unresolved = (t.parents || [])
    .map((id) => all.find((p) => p.id === id))
    .filter((p) => p && active(p) && !(p.repeat && p.history?.length && !p.paused && !ready(p, now)))
  if (unresolved.length)
    return unresolved.length === 1 ? '等待 ' + unresolved[0]?.title : '等待 ' + unresolved.length + ' 项'
  return ready(t, now) ? '' : (t.available?.replace('T', ' ') || t.date) + ' 起可做'
}
export function nextTasks(all: Task[], now = new Date()) {
  return all
    .filter((t) => active(t) && !waitFor(t, all, now))
    .sort(
      (a, b) =>
        (a.deadline || '9999').localeCompare(b.deadline || '9999') ||
        (b.priority ?? 1) - (a.priority ?? 1) ||
        (a.order ?? 0) - (b.order ?? 0),
    )
}
export function cycle(all: Task[]) {
  const ids = new Set(all.map((t) => t.id))
  const children = new Map<string, string[]>()
  const remaining = new Map<string, number>()
  const ready: string[] = []
  for (const t of all) {
    let count = 0
    for (const p of [...(t.parents || []), t.folder]) {
      if (!p || !ids.has(p)) continue
      let list = children.get(p)
      if (!list) children.set(p, (list = []))
      list.push(t.id)
      count++
    }
    remaining.set(t.id, count)
    if (!count) ready.push(t.id)
  }
  for (const id of ready) {
    for (const child of children.get(id) || []) {
      const count = remaining.get(child)! - 1
      remaining.set(child, count)
      if (!count) ready.push(child)
    }
  }
  return ready.length !== all.length
}
const lunar = new Intl.DateTimeFormat('zh-CN-u-ca-chinese', { month: 'long', day: 'numeric' })
function advance(t: Task, day: string) {
  const d = new Date(day + 'T12:00')
  switch (t.repeat) {
    case '每月':
    case '每年': {
      const target = d.getDate()
      d.setDate(1)
      d.setMonth(d.getMonth() + (t.repeat === '每月' ? 1 : 12))
      d.setDate(Math.min(target, new Date(d.getFullYear(), d.getMonth() + 1, 0).getDate()))
      return dateKey(d)
    }
    case '农历每年': {
      // Same month codes as Android. Leap months repeat a letter, uppercase means 30 days.
      const dayIndex = (Date.parse(day) - Date.parse('1901-02-19')) / 86400000
      let start = 0
      let target = ''
      let offset = 0
      for (const year of lunarYears) {
        const nextYear = !!target
        for (const month of year) {
          const length = month === month.toUpperCase() ? 30 : 29
          if (!target && dayIndex >= start && dayIndex < start + length) {
            target = month.toLowerCase()
            offset = dayIndex - start
          } else if (nextYear && month.toLowerCase() === target) {
            return shift('1901-02-19', start + Math.min(offset, length - 1))
          }
          start += length
        }
      }
      const key = lunar.format(d)
      for (let i = 0; i < 1500; i++) {
        d.setDate(d.getDate() + 1)
        if (lunar.format(d) === key) return dateKey(d)
      }
      throw Error('此农历日期请改用自定义间隔')
    }
    case '工作日':
    case '调休工作日': {
      const changes = t.exceptions?.split(/[,，\s]+/) || []
      do {
        d.setDate(d.getDate() + 1)
      } while (
        t.repeat === '调休工作日' && changes.includes('+' + dateKey(d))
          ? false
          : (t.repeat === '调休工作日' && changes.includes('-' + dateKey(d))) || [0, 6].includes(d.getDay())
      )
      return dateKey(d)
    }
    case '每周':
      return shift(day, 7)
    case '单周':
    case '双周':
    case '每两周':
      return shift(day, 14)
    case '自定义':
      return shift(day, Math.max(1, t.interval || 1))
    default:
      return shift(day, 1)
  }
}
export function finish(t: Task, now = new Date(), skip = false): Task {
  if (t.done || t.abandoned) return { ...t, done: false, abandoned: false, finished: undefined }
  const event = {
    at: +now,
    date: t.date,
    deadline: t.deadline,
    available: t.available,
    start: t.start,
    end: t.end,
    skip,
  }
  if (!t.repeat) return { ...t, done: true, paused: false, finished: +now }
  const history = [...(t.history || []), event]
  const from = t.deadline?.slice(0, 10) || t.date
  let date = advance(t, from)
  while (date < dateKey(now) && (!t.until || date <= t.until)) date = advance(t, date)
  if (t.until && date > t.until) return { ...t, history, done: true, finished: +now, paused: false }
  const days = (Date.parse(date) - Date.parse(from)) / 86400000
  const move = (v?: string) => (v ? shift(v.slice(0, 10), days) + v.slice(10) : undefined)
  return {
    ...t,
    history,
    paused: false,
    date: shift(t.date, days),
    deadline: move(t.deadline),
    available: move(t.available),
    start: move(t.start),
    end: move(t.end),
  }
}
export function undo(t: Task): Task {
  const last = t.history?.at(-1)
  if (!last || t.abandoned) return { ...t, done: false, abandoned: false, finished: undefined }
  return {
    ...t,
    done: false,
    finished: undefined,
    date: last.date,
    deadline: last.deadline,
    available: last.available,
    start: last.start,
    end: last.end,
    history: t.history?.slice(0, -1),
  }
}
export function quick(raw: string, folders: Task[], now = new Date(), folder?: string): Task {
  const tags: string[] = []
  let date = dateKey(now),
    deadline: string | undefined,
    repeat: string | undefined
  const title = raw
    .replace(/#([^\s#@]+)/g, (_, tag) => {
      tags.push(tag)
      return ''
    })
    .replace(/@([^\s#@]+)/g, (s, name) => {
      const f = folders.find((f) => f.title === name)
      if (f) folder = f.id
      return ''
    })
    .replace(/每天|每周|每月|每年/, (m) => {
      repeat = m
      return ''
    })
    .replace(/今天|明天|后天/, (m) => {
      date = shift(date, ['今天', '明天', '后天'].indexOf(m))
      return ''
    })
    .replace(/(上午|下午|晚上|早上)?(\d{1,2})(?:点|:|：)(\d{1,2}|半)?分?/, (s, period, h, m) => {
      const hour = Number(h) + (['下午', '晚上'].includes(period) && +h < 12 ? 12 : 0)
      const min = m === '半' ? 30 : +m || 0
      if (hour > 23 || min > 59) return s
      deadline = date + 'T' + pad(hour) + ':' + pad(min)
      return ''
    })
    .trim()
  return { id: crypto.randomUUID(), date, title, done: false, deadline, repeat, folder, tags }
}
export function same(a: unknown, b: unknown): boolean {
  if (a === b) return true
  if (!a || !b || typeof a !== 'object' || typeof b !== 'object' || Array.isArray(a) !== Array.isArray(b))
    return false
  return [...new Set([...Object.keys(a), ...Object.keys(b)])].every((k) =>
    same(Reflect.get(a, k), Reflect.get(b, k)),
  )
}
export function combine(base: Task | undefined, local: Task, remote: Task): Task | null {
  if (same(local, remote) || same(local, base)) return remote
  if (same(remote, base)) return local
  if (!base || local.removed !== remote.removed || local.purged || remote.purged) return null
  const merged = { ...remote }
  for (const k of new Set([...Object.keys(base), ...Object.keys(local)]) as Set<keyof Task>) {
    if (same(local[k], base[k])) continue
    if (!same(remote[k], base[k]) && !same(remote[k], local[k])) return null
    Object.assign(merged, { [k]: local[k] })
  }
  return merged
}

export type Remote = { rev: number; doc: Task }
type Pending = { operation: string; base: number; doc: Task }
export type TaskReplica = {
  after: number
  all: Task[]
  base: Record<string, Remote>
  conflicts: Record<string, Remote>
  pending: Record<string, Pending>
  uploaded: string[]
  unseen?: Record<string, true>
}
// The server can collect an original when its last reference disappears.
// Keep an acknowledgement only while the same confirmed reference survives.
export function uploadReferences(s: TaskReplica) {
  const versions = new Map<string, number>()
  for (const t of s.all) {
    if (!t.attachments?.length || s.conflicts[t.id] || s.unseen?.[t.id]) continue
    const remote = s.base[t.id]
    if (!remote?.rev) continue
    const known = new Set(remote.doc.attachments?.map((f) => f.hash))
    for (const { hash } of t.attachments)
      if (known.has(hash)) versions.set(hash, Math.min(versions.get(hash) ?? remote.rev, remote.rev))
  }
  return new Map([...versions].map(([hash, rev]) => [hash, hash + ':' + rev]))
}
export function op(doc: Task, rev = 0): Pending {
  return { operation: crypto.randomUUID(), base: rev, doc }
}
export function replace(s: TaskReplica, t: Task) {
  const i = s.all.findIndex((x) => x.id === t.id)
  if (t.purged) {
    if (i >= 0) s.all.splice(i, 1)
  } else if (i < 0) s.all.unshift(t)
  else s.all[i] = t
}
function apply(s: TaskReplica, r: Remote) {
  const { id } = r.doc
  const before = s.base[id]
  if (s.unseen?.[id]) {
    delete s.unseen[id]
    if (!s.pending[id] && before?.rev > r.rev && !same(before.doc, r.doc) && !before.doc.purged) {
      s.conflicts[id] = r
      return
    }
  } else if ((s.conflicts[id] ?? before)?.rev >= r.rev) return
  // A reset server may have restored an older live copy of a permanently deleted item.
  if (before?.doc.purged && !r.doc.purged && !s.pending[id]) s.pending[id] = op(before.doc, r.rev)
  const local = s.pending[id]?.doc
  if ((s.conflicts[id] || before?.doc.purged) && !same(local ?? before?.doc, r.doc)) {
    s.conflicts[id] = r
    return
  }
  const merged = local ? combine(s.base[id]?.doc, local, r.doc) : r.doc
  if (!merged) {
    s.conflicts[id] = r
    return
  }
  if (merged.parents?.length || merged.folder) {
    if (cycle([...s.all.filter((x) => x.id !== id), merged])) {
      s.conflicts[id] = r
      return
    }
  }
  delete s.conflicts[id]
  s.base[id] = r
  replace(s, merged)
  if (same(merged, r.doc)) delete s.pending[id]
  else s.pending[id] = op(merged, r.rev)
}

// Scan progress is stored with the cursor. Do not infer absence until the last
// page: the next page may still contain a tombstone or a conflicting edit.
export function beginTaskScan(s: TaskReplica) {
  s.after = 0
  const ids = [...Object.keys(s.base), ...Object.keys(s.conflicts)]
  s.unseen = Object.fromEntries(ids.map((id) => [id, true as const]))
  s.uploaded = []
}

export function applyTaskPage(s: TaskReplica, page: { items: Remote[]; next: number; more: boolean; reset?: boolean }) {
  if (page.reset) beginTaskScan(s)
  for (const item of page.items) apply(s, item)
  s.after = page.next
  if (!s.unseen || page.more) return
  const local = new Map(s.all.map((doc) => [doc.id, doc]))
  for (const id of Object.keys(s.unseen)) {
    if (s.conflicts[id] || s.base[id]?.doc.purged) continue
    const doc = s.pending[id]?.doc ?? local.get(id)
    if (!doc || doc.purged) {
      if (doc?.purged) s.base[id] = { rev: 0, doc }
      delete s.pending[id]
      continue
    }
    delete s.base[id]
    s.pending[id] = op(doc)
  }
  delete s.unseen
}
