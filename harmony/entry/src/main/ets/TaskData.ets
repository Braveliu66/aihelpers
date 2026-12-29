import { lunarYears } from './LunarYears'

export const taskTabs = ['接下来','今天','明天','未来七天','逾期','等待中','收集箱','标星','全部','已完成','回收站']
export const taskRepeats = ['不重复','每天','工作日','每周','单周','双周','每月','每年','农历每年','调休工作日','自定义']

export interface TaskFinish {
  id: string
  at: number
  title: string
}

export interface TaskAttachment {
  hash: string
  name: string
  size: number
  type?: string
}

export class TaskEvent {
  date: string = ''
  deadline: string = ''
  available: string = ''
  start: string = ''
  end: string = ''
  at: number = 0
  skip: boolean = false
}

export class TaskDoc {
  id: string = ''
  kind: string = 'task'
  icon: string = ''
  color: string = '#005E70'
  title: string = ''
  origin: string = ''
  legacy: string = ''
  source?: string
  time?: string
  goal?: string
  purged?: boolean
  attachments?: TaskAttachment[]
  folder: string = ''
  notes: string = ''
  course: string = ''
  priority: number = 1
  order: number = 0
  alerts?: number[]
  minutes: number = 0
  date: string = ''
  deadline: string = ''
  available: string = ''
  start: string = ''
  end: string = ''
  repeat: string = ''
  interval: number = 1
  exceptions: string = ''
  until: string = ''
  tags: string[] = []
  parents: string[] = []
  history: TaskEvent[] = []
  finished: number = 0
  removed: number = 0
  done: boolean = false
  abandoned: boolean = false
  paused: boolean = false
  star: boolean = false
}

export function copyTask(d: TaskDoc): TaskDoc {
  return JSON.parse(JSON.stringify(d)) as TaskDoc
}

function two(n: number): string { return n.toString().padStart(2,'0') }

export function taskToday(at: number = Date.now()): string {
  const d = new Date(at)
  return d.getFullYear() + '-' + two(d.getMonth()+1) + '-' + two(d.getDate())
}

export function taskMove(day: string, delta: number): string {
  return new Date(Date.parse(day.slice(0,10)+'T00:00:00Z')+delta*86400000).toISOString().slice(0,10)+day.slice(10)
}

function taskClock(at: number): string {
  const d = new Date(at)
  return taskToday(at)+'T'+two(d.getHours())+':'+two(d.getMinutes())+':'+two(d.getSeconds())
}

function taskDateOk(value: string, timed: boolean): boolean {
  if (!value) return true
  return (timed || value.length === 10) && /^[1-9]\d{3}-\d\d-\d\d(T([01]\d|2[0-3]):[0-5]\d(:[0-5]\d(\.\d{1,9})?)?)?$/.test(value) &&
    Number.isFinite(Date.parse(value.slice(0,10))) && taskMove(value,0) === value
}

export function taskError(d: TaskDoc): string {
  if (!d.title.trim()) return '请填写事项标题'
  if (d.kind === 'folder') return ''
  if (!d.date || !taskDateOk(d.date,false) || !taskDateOk(d.until,false) ||
    ![d.deadline,d.available,d.start,d.end].every((v:string) => taskDateOk(v,true))) return '请核对日期和时间'
  if (d.deadline && d.available > d.deadline) return '可做时间不能晚于截止时间'
  if (d.start && d.end && d.end <= d.start) return '结束时间应晚于开始时间'
  if (d.until && d.until < (d.deadline || d.date).slice(0,10)) return '重复截止日不得早于首次日期'
  return ''
}

export function taskRow(d: TaskDoc): string {
  return d.legacy || d.title.replace(/\|/g,'｜')+'|'+(d.deadline || d.date).replace('T',' ')+'|'+d.id
}

export function legacyTask(row: string, id: string, done: boolean, finished: number): TaskDoc {
  const d = new TaskDoc()
  d.id = id
  d.legacy = row
  d.title = row.split('|')[0]
  const value = row.split('|')[1] ?? ''
  const date = value.slice(0,10)
  d.date = date && taskDateOk(date,false) ? date : taskToday()
  if (date && taskDateOk(date,false)) {
    const times = / (\d\d:\d\d)(?:–(\d\d:\d\d))?/.exec(value)
    if (times && times[2]) {
      d.start = date+'T'+times[1]
      d.end = date+'T'+times[2]
    } else if (times) d.deadline = date+'T'+times[1]
  } else d.notes = value
  d.done = done
  d.finished = finished
  return d
}

export function quickTask(raw: string, id: string, folders: TaskDoc[], folder: string, day: string): TaskDoc {
  const d = new TaskDoc()
  d.id = id
  d.folder = folder
  let title = raw.replace(/#([^\s#@]+)/g, (match:string, tag:string) => { d.tags.push(tag); return '' })
  title = title.replace(/@([^\s#@]+)/g, (match:string, name:string) => {
    const f = folders.find((item:TaskDoc) => item.title === name)
    if (!f) return match
    d.folder = f.id
    return ''
  })
  const repeat = /每天|每周|每月|每年/.exec(title)
  if (repeat) { d.repeat = repeat[0]; title = title.replace(repeat[0],'') }
  const when = /今天|明天|后天/.exec(title)
  d.date = when ? taskMove(day,['今天','明天','后天'].indexOf(when[0])) : day
  if (when) title = title.replace(when[0],'')
  const m = /(上午|下午|晚上|早上)?(\d{1,2})(?:点|:|：)(\d{1,2}|半)?分?/.exec(title)
  if (m) {
    let h = Number(m[2])
    if (['下午','晚上'].includes(m[1]) && h < 12) h += 12
    const minute = m[3] === '半' ? 30 : Number(m[3] || 0)
    if (h <= 23 && minute <= 59) {
      d.deadline = d.date+'T'+two(h)+':'+two(minute)
      title = title.replace(m[0],'')
    }
  }
  d.title = title.trim()
  return d
}

export function taskActive(d: TaskDoc): boolean {
  return d.kind !== 'folder' && !d.removed && !d.done && !d.abandoned
}

export function taskWait(d: TaskDoc, all: TaskDoc[], at: number): string {
  if (d.paused) return '已暂停'
  const now = taskClock(at)
  const waiting = !d.parents.length ? [] : all.filter((p: TaskDoc) => d.parents.includes(p.id) && taskActive(p) &&
    !(p.repeat && p.history.length && (p.available || p.date) > now && !p.paused))
  if (waiting.length) return '等待 '+(waiting.length === 1 ? waiting[0].title : waiting.length+' 项')
  const start = d.available || d.date
  return start <= now ? '' : start.replace('T',' ')+' 起可做'
}

export function taskCycle(docs: TaskDoc[]): boolean {
  const edges = new Map<string,string[]>()
  const degrees = new Map<string,number>()
  docs.forEach((d:TaskDoc) => edges.set(d.id,[]))
  const queue: string[] = []
  for (const d of docs) {
    const links = d.parents.concat([d.folder]).filter((id:string) => edges.has(id))
    for (const pre of links) edges.get(pre)?.push(d.id)
    degrees.set(d.id,links.length)
    if (!links.length) queue.push(d.id)
  }
  for (let i=0; i<queue.length; i++) {
    for (const id of edges.get(queue[i]) ?? []) {
      const left = (degrees.get(id) ?? 0)-1
      degrees.set(id,left)
      if (!left) queue.push(id)
    }
  }
  return queue.length !== docs.length
}

export function taskBranch(all: TaskDoc[], root: string): Set<string> {
  const ids = new Set<string>([root])
  let count = 0
  while (ids.size !== count) {
    count = ids.size
    for (const d of all) if (ids.has(d.folder)) ids.add(d.id)
  }
  return ids
}

export function taskFilter(all: TaskDoc[], tab: string, folder: string, query: string, at: number, byFolder: boolean): TaskDoc[] {
  const today = taskToday(at)
  const now = taskClock(at)
  const last = taskMove(today,7)
  const branch = folder ? taskBranch(all,folder) : undefined
  const words = query.trim().toLowerCase().split(/\s+/).filter((v:string) => !!v)
  const rows = all.filter((d:TaskDoc) => {
    if (d.kind === 'folder' || (branch && !branch.has(d.id))) return false
    if (words.length && !words.every((word:string) => [d.title,d.notes,d.course,d.tags.map((t:string) => '#'+t).join(' ')]
      .some((value:string) => value.toLowerCase().includes(word)))) return false
    if (tab === '回收站' || d.removed) return tab === '回收站' && d.removed > 0
    if (tab === '全部') return true
    if (tab === '已完成') return !taskActive(d) || d.history.length > 0
    if (!taskActive(d)) return false
    const date = (d.deadline || d.date).slice(0,10)
    const late = !d.paused && !!d.deadline && d.deadline < (d.deadline.length === 10 ? today : now)
    switch (tab) {
      case '接下来': return !taskWait(d,all,at)
      case '等待中': return !!taskWait(d,all,at)
      case '今天': return late || date === today
      case '明天': return date === taskMove(today,1)
      case '未来七天': return date >= today && date < last
      case '逾期': return late
      case '标星': return d.star
      case '收集箱': return !d.folder
      default: return true
    }
  })
  return rows.sort((a:TaskDoc,b:TaskDoc) => {
    if (byFolder && a.folder !== b.folder) return a.folder < b.folder ? -1 : 1
    if (tab === '接下来') {
      if (a.deadline !== b.deadline) return (a.deadline || '~') < (b.deadline || '~') ? -1 : 1
      if (a.priority !== b.priority) return b.priority-a.priority
    }
    return a.order-b.order
  })
}

function nextLunar(day: string): string {
  let start = Date.UTC(1901,1,19)
  const date = Date.parse(day)
  let target = ''
  let offset = 0
  for (const year of lunarYears) {
    const next = !!target
    for (let i=0; i<year.length; i++) {
      const ch = year.charAt(i)
      const end = start+(ch === ch.toUpperCase() ? 30 : 29)*86400000
      if (!target && date >= start && date < end) {
        target = ch.toLowerCase()
        offset = date-start
      } else if (next && ch.toLowerCase() === target) {
        return new Date(Math.min(start+offset,end-86400000)).toISOString().slice(0,10)
      }
      start = end
    }
  }
  throw new Error('超出农历数据范围')
}

function nextPeriod(d: TaskDoc, day: string): string {
  switch (d.repeat) {
    case '每周': return taskMove(day,7)
    case '单周': case '双周': case '每两周': return taskMove(day,14)
    case '每月': case '每年': {
      const date = new Date(day)
      const month = date.getUTCMonth()+(d.repeat === '每月' ? 1 : 12)
      const y = date.getUTCFullYear()
      return new Date(Date.UTC(y,month,Math.min(date.getUTCDate(),new Date(Date.UTC(y,month+1,0)).getUTCDate()))).toISOString().slice(0,10)
    }
    case '农历每年': return nextLunar(day)
    case '自定义': return taskMove(day,Math.max(1,d.interval))
    case '工作日': case '调休工作日': {
      const exceptions = d.repeat === '调休工作日' ? d.exceptions.split(/[,，\s]+/) : []
      let next = taskMove(day,1)
      while (!exceptions.includes('+'+next) && (exceptions.includes('-'+next) || [0,6].includes(new Date(next).getUTCDay()))) {
        next = taskMove(next,1)
      }
      return next
    }
    default: return taskMove(day,1)
  }
}

export function taskUndo(doc: TaskDoc): TaskDoc {
  const d = copyTask(doc)
  d.done = false
  d.finished = 0
  if (d.abandoned) { d.abandoned = false; return d }
  const last = d.history.pop()
  if (last) {
    d.date = last.date
    d.deadline = last.deadline
    d.available = last.available
    d.start = last.start
    d.end = last.end
  }
  return d
}

export function taskFinish(doc: TaskDoc, skip: boolean, at: number): TaskDoc {
  if (doc.done || doc.abandoned) return taskUndo(doc)
  const d = copyTask(doc)
  d.paused = false
  if (d.repeat) {
    d.history.push({date:d.date,deadline:d.deadline,available:d.available,start:d.start,end:d.end,at:at,skip:skip})
    const from = (d.deadline || d.date).slice(0,10)
    let next = nextPeriod(d,from)
    const today = taskToday(at)
    while (next < today && (!d.until || next <= d.until)) next = nextPeriod(d,next)
    if (!d.until || next <= d.until) {
      const delta = (Date.parse(next)-Date.parse(from))/86400000
      d.date = taskMove(d.date,delta)
      if (d.deadline) d.deadline = taskMove(d.deadline,delta)
      if (d.available) d.available = taskMove(d.available,delta)
      if (d.start) d.start = taskMove(d.start,delta)
      if (d.end) d.end = taskMove(d.end,delta)
      return d
    }
  }
  d.done = true
  d.finished = at
  return d
}

export function taskHistory(all: TaskDoc[]): TaskFinish[] {
  const result: TaskFinish[] = []
  for (const d of all) {
    if (d.removed || d.kind === 'folder') continue
    for (const e of d.history) {
      if (!e.skip) result.push({id:d.id+':'+e.at,title:d.title,at:e.at})
    }
    if (d.done && d.finished && !d.history.some((e:TaskEvent) => e.at === d.finished)) {
      result.push({id:d.id+':'+d.finished,title:d.title,at:d.finished})
    }
  }
  return result
}

export interface TaskNode {
  doc: TaskDoc
  x: number
  y: number
}

export function taskLayout(rows: TaskDoc[]): TaskNode[] {
  const pending = new Set(rows.map((d:TaskDoc) => d.id))
  const nodes: TaskNode[] = []
  let level = 0
  while (pending.size) {
    const roots = rows.filter((d:TaskDoc) => pending.has(d.id) && !d.parents.some((id:string) => pending.has(id)))
    if (!roots.length) break
    roots.forEach((d:TaskDoc,i:number) => {
      nodes.push({doc:d,x:i,y:level})
      pending.delete(d.id)
    })
    level++
  }
  return nodes
}

export function taskShift(d: TaskDoc, steps: number, timeline: boolean): TaskDoc {
  const item = copyTask(d)
  const offset = steps*(timeline ? 1800000 : 86400000)
  const move = (value:string):string => new Date(Date.parse(value+':00Z')+offset).toISOString().slice(0,16)
  item.start = move(d.start.length === 16 ? d.start : d.date+'T09:00')
  item.date = item.start.slice(0,10)
  if (d.end.length === 16) item.end = move(d.end)
  item.legacy = ''
  return item
}

export interface TaskFolder {
  doc: TaskDoc
  depth: number
  completed: number
  total: number
}

export function folderOrder(rows: TaskDoc[]): TaskFolder[] {
  const folders = rows.filter((d:TaskDoc) => d.kind === 'folder' && !d.removed).sort((a:TaskDoc,b:TaskDoc) => a.order-b.order)
  const ids = new Set(folders.map((f:TaskDoc) => f.id))
  const result: TaskFolder[] = []
  const visit = (f:TaskDoc, depth:number): void => {
    const branch = taskBranch(rows,f.id)
    const tasks = rows.filter((d:TaskDoc) => !d.removed && d.kind !== 'folder' && branch.has(d.id))
    result.push({doc:f,depth:depth,total:tasks.length,completed:tasks.filter((d:TaskDoc) => d.done).length})
    folders.filter((item:TaskDoc) => item.folder === f.id).forEach((item:TaskDoc) => visit(item,depth+1))
  }
  folders.filter((d:TaskDoc) => !ids.has(d.folder)).forEach((d:TaskDoc) => visit(d,0))
  return result
}

export function duplicateBranch(rows: TaskDoc[], root: TaskDoc, createId: () => string): TaskDoc[] {
  const branch = taskBranch(rows,root.id)
  const active = rows.filter((d:TaskDoc) => branch.has(d.id) && !d.removed)
  const ids = new Map<string,string>()
  active.forEach((d:TaskDoc) => ids.set(d.id,createId()))
  return active.map((d:TaskDoc) => {
    const next = copyTask(d)
    next.id = ids.get(d.id) ?? ''
    next.legacy = ''
    next.origin = ''
    next.history = []
    next.finished = 0
    next.paused = next.abandoned = next.done = false
    next.parents = d.parents.map((p:string) => ids.get(p) ?? '').filter((v:string) => !!v)
    if (d.id === root.id) next.title += ' 副本'
    else next.folder = ids.get(d.folder) ?? ''
    return next
  })
}

export function dropFolder(rows: TaskDoc[], root: TaskDoc, at: number): TaskDoc[] {
  return rows.filter((d:TaskDoc) => d.id === root.id || d.folder === root.id).map((d:TaskDoc) => {
    const next = copyTask(d)
    if (next.id === root.id) next.removed = at
    else next.folder = root.folder
    return next
  })
}

export function taskTags(raw: string): string[] {
  return Array.from(new Set(raw.split(/[#，,\s]+/).filter((part:string) => !!part)))
}

export function taskChecklist(raw: string, index: number, checked: boolean): string {
  const lines = raw.split('\n')
  if (/^- \[[ xX]\] /.test(lines[index])) lines[index] = (checked ? '- [x] ' : '- [ ] ')+lines[index].slice(6)
  return lines.join('\n')
}
