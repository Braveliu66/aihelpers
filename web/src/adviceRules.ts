import type { Slot, Week } from './academicData'
import { active, type Task } from './taskRules'

export type Hours = Record<string, { start?: string; end?: string }>
type Span = { start: number; end: number }
type Plan = Span & { id: string; type: '待办' | '日程'; deadline?: number }

// School times are in Beijing time. Tasks and calendar entries follow the browser's local calendar.
export function lessonTimes(weeks: Week[], date: string, hours: Hours): (Span | null)[] {
  const week = weeks.find(w => w.dates.includes(date))
  if (!week) return [null]
  return week.lessons.filter(x => x.date === date).map(x => {
    const slot = hours[x.period!]
    const start = Date.parse(date+'T'+slot?.start+':00+08:00')
    const end = Date.parse(date+'T'+slot?.end+':00+08:00')
    return end > start ? {start,end} : null
  })
}

export function planTimes(tasks: Task[], personal: Slot[]): Plan[] {
  const plans: Plan[] = []
  for (const t of tasks) {
    if (!active(t) || t.paused || !t.start?.includes('T') || !t.end?.includes('T')) continue
    const start = Date.parse(t.start), end = Date.parse(t.end)
    const deadline = t.deadline?.includes('T') ? Date.parse(t.deadline) : undefined
    if (end > start) plans.push({start,end,id:t.id,type:'待办',deadline})
  }
  for (const s of personal) {
    if (s.kind !== 2 || !s.time) continue
    const start = Date.parse(s.date+'T'+s.time)
    // A calendar entry without a custom end occupies one hour, as in Planner.
    const end = s.end ? Date.parse(s.date+'T'+s.end) : start + 3600000
    if (end > start) plans.push({start,end,id:s.id,type:'日程'})
  }
  return plans
}

export function busyReason(plans: Plan[], lessons: (Span | null)[], now: number) {
  const ongoing = (s: Span) => s.start <= now && now < s.end
  if (lessons.some(s => s && ongoing(s))) return '上课中'
  if (lessons.includes(null)) return '上课时间待核实'
  const plan = plans.find(ongoing)
  return plan ? plan.type+'进行中' : ''
}

export function overlap(school: (Span | null)[], plans: Plan[], now: number) {
  for (const item of school) {
    if (!item || item.start <= now) continue
    const plan = plans.find(p => p.start < item.end && p.end > item.start)
    // The existing warning key covers the occupied interval. Deadline edits are a separate risk.
    if (plan) return {item,plan:{start:plan.start,end:plan.end,id:plan.id,type:plan.type}}
  }
}
