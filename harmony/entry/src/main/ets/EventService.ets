import { Session } from './Session'
import { classTimes, examTime, parseWeeks, schoolDay, SchoolRow, todayIndex } from './Timetable'
import { canManage } from './EventData'
import { Activity, Benefit, Block, EventPrefs, draftProblem, detailQuery, EventPage, Mark, Choice, choices, fetchEvents, rangeQuery, beijingMinute, mergeMarks, updateMark, markBody } from './EventData'

interface Saved {
  sync: boolean
  items: Mark[]
}

const key = 'event-marks'
const root = 'campus/events'

export function saved(s: Session): Saved {
  const raw = s.rows(key)[0] || s.readLocal(key)
  return raw ? JSON.parse(raw) as Saved : { sync: false, items: [] }
}

function store(s: Session, state: Saved): void {
  const raw = JSON.stringify(state)
  if (!s.saveLocal(key, raw)) throw new Error('Local save')
  s.replace(key, [raw])
}

function guarded(s: Session): (path: string, body?: string) => Promise<string> {
  const owner = s.account
  return async (path: string, body: string = ''): Promise<string> => {
    if (!owner || owner !== s.account || s.demo || !s.signedIn) throw new Error('HTTP 401')
    const raw = await s.api(path, body ? 'POST' : 'GET', body)
    if (owner !== s.account) throw new Error('Session changed')
    return raw
  }
}

export async function refreshEvents(s: Session, query: string, home: boolean, history: boolean): Promise<EventPage> {
  const owner = s.account
  const request = guarded(s)
  const state = saved(s)
  if (owner && !s.demo && s.signedIn) {
    if (!s.rows(key).length) s.replace(key, [JSON.stringify(state)])
    if (!s.rows('event-preferences').length) s.replace('event-preferences', [JSON.stringify(eventPreferences(s))])
  }
  if (state.sync) {
    const remote = JSON.parse(await request(root + '/marks')) as Saved
    if (!Array.isArray(remote.items)) throw new Error('Invalid marks')
    if (s.account !== owner) throw new Error('Session changed')
    if (JSON.stringify(saved(s)) === JSON.stringify(state) && JSON.stringify(remote.items) !== JSON.stringify(state.items)) {
      const merged = mergeMarks(state.items, remote.items, false)
      if (JSON.stringify(merged) !== JSON.stringify(state.items)) {
        state.items = merged
        store(s, state)
      }
    }
  }
  return fetchEvents(request, query, saved(s).items, home, history)
}

export async function setSync(s: Session, enable: boolean): Promise<void> {
  const owner = s.account
  if (!owner || s.demo) return
  const state = saved(s)
  const request = guarded(s)
  if (enable) {
    const remote = JSON.parse(await request(root + '/marks')) as Saved
    state.items = mergeMarks(state.items, remote.items)
    for (const m of state.items) {
      if ((m.followed || m.registered) && !remote.items.some((r: Mark) => r.id === m.id && r.session === m.session &&
        r.followed === m.followed && r.registered === m.registered)) {
        await request(root, markBody(m))
      }
    }
  }
  if (owner !== s.account) return
  store(s, { sync: enable, items: state.items })
}

export async function setMark(s: Session, mark: Mark): Promise<void> {
  const owner = s.account
  if (!owner || s.demo) return
  const state = saved(s)
  const old = state.items.find((item: Mark) => mark.id === item.id && mark.session === item.session)
  if (state.sync && (!!old?.followed !== mark.followed || !!old?.registered !== mark.registered)) {
    await guarded(s)(root, markBody(mark))
  }
  if (owner !== s.account) return
  store(s, { sync: state.sync, items: updateMark(state.items, mark) })
}

export async function loadEventCard(s: Session): Promise<void> {
  const owner = s.account
  if (s.demo || !owner || !s.signedIn) return
  s.homeEvent = ''
  s.replace('活动日历', [])
  const pending = s.changes['活动日历']
  try {
    const now = beijingMinute(Date.now())
    const page = await refreshEvents(s, rangeQuery(now.slice(0, 10), false), true, false)
    if (owner !== s.account || pending !== s.changes['活动日历']) return
    const prefs = eventPreferences(s)
    const agenda = eventAgenda(s, prefs, eventDays(page))
    const item = choices(page, saved(s).items, now, prefs, agenda.blocks, agenda.uncertain).find((c: Choice) => c.primary && !c.folded)
    if (item) {
      const title = item.event.title.replace(/\|/g, '｜')
      const stamp = item.slot.start.slice(5, 16).replace('T', ' ')
      s.homeEvent = item.event.id+':'+item.slot.id
      s.replace('活动日历', [title + '|' + stamp])
    }
  } catch {
    // No unverified recommendation when the current identity or page cannot be confirmed.
  }
}

export function eventPreferences(s: Session): EventPrefs {
  const raw = s.rows('event-preferences')[0] || s.readLocal('event-preferences')
  return raw ? JSON.parse(raw) as EventPrefs : new EventPrefs()
}

export class EventAgenda {
  blocks: Block[] = []
  uncertain: string[] = []
  warnings: string[] = []
}

export function eventDays(page: EventPage): string[] {
  const days = new Set<string>()
  for (const event of page.items) {
    for (const slot of event.sessions) days.add(slot.start.slice(0,10))
  }
  return Array.from(days)
}

function schoolAgenda(s: Session, days: string[], data: EventAgenda): void {
  if (!s.account || !s.signedIn || s.demo || !s.school || !(s.account.expiresAt * 1000 > Date.now())) {
    data.warnings.push('教务身份待核对，未检查课表和考试')
    return
  }
  try {
    const weeks = parseWeeks(s.schoolCopy('school/schedule/snapshot'))
    const times = s.readLocal('class-times')
    let unknown = false
    for (const day of days) {
      const stamp = Date.parse(day + 'T00:00:00+08:00')
      const week = weeks[todayIndex(weeks, stamp)]
      if (!week) { unknown = true; continue }
      for (const lesson of week.lessons) {
        if (lesson.day !== schoolDay(stamp)) continue
        const range = classTimes(times, lesson.period)
        if (!range) {
          if (!data.uncertain.includes(day)) data.uncertain.push(day)
          continue
        }
        data.blocks.push({label:'课表 · ' + lesson.name, start:day + 'T' + range.slice(0,5), end:day + 'T' + range.slice(-5)})
      }
    }
    if (unknown) data.warnings.push('部分日期没有核实课表')
    if (data.uncertain.length) data.warnings.push('部分课程未设节次时间，请在课程表中补全')
  } catch {
    data.warnings.push('本机课表待核对')
  }
  try {
    const exams = JSON.parse(s.schoolCopy('school/exams')) as SchoolRow[]
    let pending = false
    for (const row of exams) {
      const exam = row.data
      const raw = String(exam['考试具体时间'] ?? '')
      if (exam['cancelled'] || raw.includes('取消')) continue
      const start = examTime(raw, String(exam['start'] ?? '').trim())
      const end = examTime(raw, String(exam['end'] ?? '').trim())
      if (exam['pending'] || !(end > start)) { pending = true; continue }
      data.blocks.push({label:'考试 · ' + String(exam['课程名称'] ?? ''), start:beijingMinute(start), end:beijingMinute(end)})
    }
    if (pending) data.warnings.push('部分考试时间待定')
  } catch {
    data.warnings.push('本机考试记录待核对')
  }
}

export function eventAgenda(s: Session, prefs: EventPrefs, days: string[]): EventAgenda {
  const agenda = new EventAgenda()
  const blocks = agenda.blocks
  if (prefs.school) schoolAgenda(s, days, agenda)
  if (prefs.tasks) {
    for (const task of s.taskDocs) {
      if (task.kind !== 'task' || task.done || task.abandoned || task.paused || task.removed) continue
      const start = Date.parse(task.start)
      const end = Date.parse(task.end)
      const due = Date.parse(task.deadline)
      if (task.start.includes('T') && Number.isFinite(start)) blocks.push({ label: '待办', start: beijingMinute(start),
        end: task.end.includes('T') && end > start ? beijingMinute(end) : '' })
      if (task.deadline.includes('T') && Number.isFinite(due)) blocks.push({ label: '待办截止', start: beijingMinute(due) })
    }
  }
  blocks.sort((a: Block, b: Block) => a.start.localeCompare(b.start))
  return agenda
}

interface Submitted {
  id: string
  version: number
  state: string
}

export async function submitEvent(s: Session, draft: Activity, images: Record<string, string>): Promise<string> {
  const problem = draftProblem(draft)
  if (problem) throw new Error(problem)
  if (draft.id) detailQuery(draft.id, true)
  const body = JSON.stringify({
    op: 'submit', id: draft.id || undefined, version: draft.id ? draft.version : undefined,
    orgId: draft.orgId ?? '', title: draft.title.trim(), kind: draft.kind,
    host: draft.host?.trim() ?? '', summary: draft.summary?.trim() ?? '', link: draft.link?.trim() ?? '',
    poster: images['poster'], qr: images['qr'],
    visible: draft.visible, eligible: draft.eligible, sessions: draft.sessions,
    benefits: draft.benefits.map((b: Benefit): Benefit => ({ type: b.type, amount: b.amount ?? '',
      unit: b.unit ?? '', label: b.label ?? '', condition: b.condition ?? '', scope: b.scope ?? draft.eligible }))
  })
  const reply = JSON.parse(await guarded(s)(root, body)) as Submitted
  if (!reply.id || !['pending', 'published'].includes(reply.state)) throw new Error('Invalid reply')
  return reply.state
}

export async function eventAction(s: Session, event: Activity, cancel: boolean, note: string): Promise<void> {
  detailQuery(event.id, cancel)
  if (cancel ? !canManage(event) : (event.owned || !note.trim() || note.length > 500)) {
    throw new Error('Invalid action')
  }
  await guarded(s)(root, JSON.stringify({ op: cancel ? 'cancel' : 'report', id: event.id,
    version: event.version, note: cancel ? undefined : note.trim() }))
}
