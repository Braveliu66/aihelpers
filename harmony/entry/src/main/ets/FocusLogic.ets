export interface FocusEntry {
  end: number
  seconds: number
  complete: boolean
  start?: number
  finish?: number
  allocation?: Allocation[]
}

export class Clock {
  minutes: number[] = [25, 5, 15]
  every: number = 4
  goal: number = 8
  mode: number = 0
  awake: boolean = false
  alert: number = 0
  phase: number = 0
  rounds: number = 0
  status: string = 'idle'
  anchor: number = 0
  elapsedAnchor?: number
  focusSession?: string
  duration: number = 1500000
  left: number = 1500000
  portions: FocusEntry[] = []
}

export interface LocalStore {
  focusSession?: string
  uptime?: () => number
  readLocal(key: string): string
  saveLocal(key: string, value: string, secondKey?: string, secondValue?: string): boolean
}

export function remaining(c: Clock, now: number): number {
  if (c.status === 'run') return Math.max(0, c.left - Math.max(0, now - c.anchor))
  return c.status === 'pause' ? c.left : c.minutes[c.phase] * 60000
}

function begin(c: Clock, phase: number, at: number, status: string): void {
  c.phase = phase
  c.status = status
  c.anchor = at
  c.duration = c.minutes[phase] * 60000
  c.left = c.duration
  c.portions = []
}

function afterBreak(c: Clock, at: number): void {
  begin(c, 0, at, c.mode === 1 ? 'wait' : (c.mode === 2 && c.phase !== 2 ? 'run' : 'idle'))
}

// Pauses are excluded. Keep the end date of a completed round separate from the time spent on each local day.
function capture(c: Clock, end: number, complete: boolean): void {
  if (c.phase !== 0 || c.status !== 'run') return
  let start = c.anchor
  while (start < end) {
    const day = new Date(start)
    const midnight = new Date(day.getFullYear(), day.getMonth(), day.getDate() + 1).getTime()
    const until = Math.min(end, midnight)
    const last = c.portions[c.portions.length - 1]
    const at = until === midnight ? until - 1 : until
    if (last && new Date(last.end).toDateString() === day.toDateString()) {
      last.seconds += (until - start) / 1000
      last.end = at
    } else {
      c.portions.push({ start: start, end: at, seconds: (until - start) / 1000, complete: false })
    }
    start = until
  }
  if (!complete) return
  const last = c.portions[c.portions.length - 1]
  if (last && last.end === end) last.complete = true
  else c.portions.push({ end: end, seconds: 0, complete: true })
}

export function run(c: Clock, action: string, now: number): FocusEntry[] {
  const entries: FocusEntry[] = []
  let advanced = false
  while (c.status === 'run' && remaining(c, now) === 0) {
    advanced = true
    const end = c.anchor + c.left
    if (c.phase === 0) {
      capture(c, end, true)
      finish(c, end, entries)
      c.rounds++
      if (c.rounds >= c.every) c.rounds = 0
      begin(c, c.rounds === 0 ? 2 : 1, end, c.mode === 1 ? 'wait' : 'run')
    } else afterBreak(c, end)
  }
  if (advanced && action !== 'stop') return entries
  if (action === 'primary') {
    if (c.status === 'run') {
      capture(c, now, false)
      c.left = remaining(c, now)
      c.status = 'pause'
    } else if (c.status === 'pause') {
      c.anchor = now
      c.status = 'run'
    } else begin(c, c.phase, now, 'run')
  } else if (action === 'stop' || action === 'restart') {
    capture(c, now, false)
    finish(c, now, entries)
    begin(c, 0, now, action === 'stop' ? 'idle' : 'run')
  } else if (action === 'skip' && c.phase !== 0) afterBreak(c, now)
  return entries
}

export function readHistory(s: LocalStore): FocusEntry[] {
  const rows = JSON.parse(s.readLocal('focusHistory') || '[]') as FocusEntry[]
  if (!Array.isArray(rows) || !rows.every((row:FocusEntry) => Number.isFinite(row.end) &&
    Number.isFinite(row.seconds) && row.seconds >= 0 && (!row.allocation || Array.isArray(row.allocation)))) {
    throw new Error('Invalid focus history')
  }
  return rows
}

export function clockChanged(s: LocalStore, c: Clock, now: number): boolean {
  if (c.status !== 'run' || !s.focusSession || c.focusSession !== s.focusSession ||
    !s.uptime || c.elapsedAnchor === undefined) return false
  return Math.abs(now-c.anchor-(s.uptime()-c.elapsedAnchor)) > 2000
}

export function syncClock(s: LocalStore, now: number, action: string = 'check'): Clock {
  const raw = s.readLocal('focusTimer')
  const clock = raw ? JSON.parse(raw) as Clock : new Clock()
  if (!Array.isArray(clock.minutes) || clock.minutes.length !== 3 ||
    !clock.minutes.every((m:number) => Number.isInteger(m) && m > 0) || ![0,1,2].includes(clock.phase) ||
    !Array.isArray(clock.portions) || !Number.isFinite(clock.anchor) || !Number.isFinite(clock.left) ||
    !['idle','pause','run','wait'].includes(clock.status)) throw new Error('Invalid focus clock')
  const changed = clockChanged(s,clock,now)
  const resume = clock.status === 'run' && !!s.focusSession && clock.focusSession !== s.focusSession
  if (!changed && !resume && action === 'check' && (clock.status !== 'run' || remaining(clock, now) > 0)) return clock
  const elapsed = s.uptime?.()
  if (changed && elapsed !== undefined && clock.elapsedAnchor !== undefined) {
    const used = Math.max(0,elapsed-clock.elapsedAnchor)
    if (used < clock.left) {
      capture(clock,clock.anchor+used,false)
      clock.left -= used
      clock.anchor = now
    } else clock.anchor = now-used
  }
  const entries = run(clock, action, now)
  if (clock.status === 'run' && elapsed !== undefined) {
    clock.elapsedAnchor = elapsed-Math.max(0,now-clock.anchor)
    clock.focusSession = s.focusSession
  }
  const data = JSON.stringify(clock)
  const ok = entries.length ? s.saveLocal('focusTimer', data, 'focusHistory',
    JSON.stringify(readHistory(s).concat(entries))) : s.saveLocal('focusTimer', data)
  return ok ? clock : (raw ? JSON.parse(raw) as Clock : new Clock())
}

export interface Allocation {
  id: string
  minutes: number
}

export interface FocusRound {
  start: number
  end: number
  seconds: number
  complete: boolean
  first: number
  last: number
  allocation: Allocation[]
}

function startTime(e: FocusEntry): number {
  return e.start ?? e.end - Math.round(e.seconds * 1000)
}

// Keep daily parts readable by Journal. Only newly finished rounds have a shared pair of timestamps.
function finish(c: Clock, end: number, entries: FocusEntry[]): void {
  if (!c.portions.length) return
  const start = startTime(c.portions[0])
  for (const e of c.portions) {
    e.start = start
    e.finish = end
    entries.push(e)
  }
}

export function focusRounds(history: FocusEntry[]): FocusRound[] {
  const rounds: FocusRound[] = []
  history.forEach((e: FocusEntry, index: number) => {
    const prev = rounds[rounds.length - 1]
    if (prev && e.finish === prev.end && e.start === prev.start) {
      prev.last = index
      prev.seconds = Math.round((prev.seconds + e.seconds) * 1000) / 1000
      prev.complete = e.complete
    } else {
      rounds.push({ start: startTime(e), end: e.finish ?? e.end, seconds: e.seconds,
        complete: e.complete, first: index, last: index, allocation: e.allocation ?? [] })
    }
  })
  return rounds
}

export function withoutRound(history: FocusEntry[], r: FocusRound): FocusEntry[] {
  return history.slice(0, r.first).concat(history.slice(r.last + 1))
}

export function unassigned(seconds: number, minutes: number[]): number {
  if (minutes.some((n: number) => !Number.isInteger(n) || n <= 0)) return -1
  const left = Math.round(seconds * 1000) - minutes.reduce((sum: number, n: number) => sum + n, 0) * 60000
  return left < 0 ? -1 : left / 1000
}

export function validProgress(done: string, total: string): boolean {
  if (!done && !total) return true
  return /^\d+$/.test(done) && /^\d+$/.test(total) && Number(total) <= 2147483647 &&
    Number(total) > 0 && Number(done) <= Number(total)
}

export function applySettings(c: Clock, draft: Clock): void {
  c.minutes = draft.minutes.slice()
  c.mode = draft.mode
  c.every = draft.every
  c.goal = draft.goal
  c.awake = draft.awake
  c.alert = draft.alert
  if (c.rounds >= c.every) c.rounds = 0
}

export function clockText(ms: number): string {
  const sec = Math.ceil(ms / 1000)
  return (sec >= 3600 ? Math.floor(sec / 3600) + ':' : '') +
    String(Math.floor(sec / 60) % 60).padStart(2, '0') + ':' + String(sec % 60).padStart(2, '0')
}
