export interface FocusEntry {
  end: number
  seconds: number
  complete: boolean
}

export class Clock {
  minutes: number[] = [25, 5, 15]
  every: number = 4
  goal: number = 8
  mode: number = 0
  phase: number = 0
  rounds: number = 0
  status: string = 'idle'
  anchor: number = 0
  duration: number = 1500000
  left: number = 1500000
  portions: FocusEntry[] = []
}

export interface LocalStore {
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
      c.portions.push({ end: at, seconds: (until - start) / 1000, complete: false })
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
      entries.push(...c.portions)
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
    entries.push(...c.portions)
    begin(c, 0, now, action === 'stop' ? 'idle' : 'run')
  } else if (action === 'skip' && c.phase !== 0) afterBreak(c, now)
  return entries
}

export function readHistory(s: LocalStore): FocusEntry[] {
  return JSON.parse(s.readLocal('focusHistory') || '[]') as FocusEntry[]
}

export function syncClock(s: LocalStore, now: number, action: string = 'check'): Clock {
  const raw = s.readLocal('focusTimer')
  const clock = raw ? JSON.parse(raw) as Clock : new Clock()
  if (action === 'check' && (clock.status !== 'run' || remaining(clock, now) > 0)) return clock
  const entries = run(clock, action, now)
  const data = JSON.stringify(clock)
  const ok = entries.length ? s.saveLocal('focusTimer', data, 'focusHistory',
    JSON.stringify(readHistory(s).concat(entries))) : s.saveLocal('focusTimer', data)
  return ok ? clock : (raw ? JSON.parse(raw) as Clock : new Clock())
}
