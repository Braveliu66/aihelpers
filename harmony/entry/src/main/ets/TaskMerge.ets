import { TaskDoc, TaskAttachment, TaskEvent, copyTask, taskCycle, taskError } from './TaskData'

interface Revision {
  doc: TaskDoc
  rev: number
  prior?: number
  conflict?: boolean
}

export interface TaskPage {
  items: Revision[]
  next: number
  more: boolean
  reset: boolean
}

export interface TaskMutation {
  operation: string
  base: number
  doc: TaskDoc
}

export class TaskState {
  device: string = ''
  enabled: boolean = false
  files: boolean = false
  settingsPending: boolean = false
  after: number = 0
  last: number = 0
  rechecking: boolean = false
  base: Record<string, Revision> = {}
  pending?: TaskMutation
  uploaded: Record<string, number> = {}
}

export interface TaskConflict {
  local: TaskDoc
  remote: TaskDoc
}

export interface TaskBatch {
  changes: TaskDoc[]
  remove: string[]
}

const fields = ['id','title','date','done','kind','folder','icon','color','order','source','time','goal','notes','course',
  'priority','minutes','deadline','available','start','end','repeat','interval','exceptions','until','tags','parents',
  'finished','removed','abandoned','paused','star','alerts','attachments','history']

// Only shared fields go on the wire. Local origin and legacy labels may contain private links.
export function taskWire(d: TaskDoc): Record<string,Object> {
  if (d.purged) return { 'id':d.id, 'purged':true }
  const input = JSON.parse(JSON.stringify(d)) as Record<string,Object>
  const doc: Record<string,Object> = {}
  for (const key of fields) {
    const v = input[key]
    if (v === undefined || v === '' || (key === 'kind' && v !== 'folder')) continue
    if (key !== 'alerts' && Array.isArray(v) && !v.length) continue
    if (key !== 'done' && v === false || key !== 'priority' && v === 0) continue
    doc[key] = v
  }
  if (d.attachments?.length) {
    doc['attachments'] = d.attachments.map((f:TaskAttachment):TaskAttachment =>
      ({hash:f.hash,name:f.name,size:f.size,type:f.type}))
  }
  if (d.history?.length) {
    doc['history'] = d.history.map((e:TaskEvent):Record<string,Object> => {
      const row: Record<string,Object> = { 'date':e.date, 'at':e.at, 'skip':!!e.skip }
      if (e.deadline) row['deadline'] = e.deadline
      if (e.available) row['available'] = e.available
      if (e.start) row['start'] = e.start
      if (e.end) row['end'] = e.end
      return row
    })
  }
  return doc
}

function tombstone(id: string): TaskDoc {
  const item = new TaskDoc()
  item.id = id
  item.purged = true
  return item
}

function fromWire(raw: TaskDoc): TaskDoc {
  if (!raw.id || typeof raw.id !== 'string') throw new Error('task data')
  if (raw.purged === true) return tombstone(raw.id)
  if (raw.kind !== 'folder' && (!raw.date || typeof raw.done !== 'boolean')) throw new Error('task data')
  const data = JSON.parse(JSON.stringify(raw)) as Record<string,Object>
  const out = JSON.parse(JSON.stringify(new TaskDoc())) as Record<string,Object>
  for (const key of fields) {
    if (data[key] !== undefined) {
      if (out[key] !== undefined && typeof out[key] !== typeof data[key]) throw new Error('task data')
      out[key] = data[key]
    }
  }
  const d = JSON.parse(JSON.stringify(out)) as TaskDoc
  if (!Array.isArray(d.tags) || !Array.isArray(d.parents) || !Array.isArray(d.history) ||
    (d.alerts !== undefined && !Array.isArray(d.alerts)) || (d.attachments !== undefined && !Array.isArray(d.attachments)) ||
    d.attachments?.some((f:TaskAttachment) => !/^[a-f0-9]{64}$/.test(f.hash) || typeof f.name !== 'string' ||
      !Number.isInteger(f.size) || f.size < 0 || f.size > 32*1024*1024) || taskError(d)) throw new Error('task data')
  d.history = d.history.map((e:TaskEvent):TaskEvent => ({date:e.date,at:e.at,skip:!!e.skip,deadline:e.deadline ?? '',
    available:e.available ?? '',start:e.start ?? '',end:e.end ?? ''}))
  return d
}

export function sameTask(a: TaskDoc, b: TaskDoc): boolean {
  return JSON.stringify(taskWire(a)) === JSON.stringify(taskWire(b))
}

function combine(before: TaskDoc, local: TaskDoc, cloud: TaskDoc): TaskDoc | undefined {
  if (sameTask(before,cloud)) return local
  if (local.removed !== cloud.removed || local.purged || cloud.purged) return undefined
  const base = taskWire(before)
  const mine = taskWire(local)
  const remote = taskWire(cloud)
  const merged: Record<string,Object> = {}
  for (const key of fields) {
    const previous = JSON.stringify(base[key])
    const here = JSON.stringify(mine[key])
    const there = JSON.stringify(remote[key])
    if (previous !== here && previous !== there && here !== there) return undefined
    const value = previous === here ? remote[key] : mine[key]
    if (value !== undefined) merged[key] = value
  }
  try { return fromWire(JSON.parse(JSON.stringify(merged)) as TaskDoc) } catch { return undefined }
}

export function keepTaskLinks(d: TaskDoc, old?: TaskDoc): TaskDoc {
  const next = copyTask(d)
  if (old && !old.purged) {
    next.origin = old.origin
    if (next.title === old.title && next.date === old.date && next.deadline === old.deadline && next.repeat === old.repeat) {
      next.legacy = old.legacy
    }
  }
  return next
}

export function recheckTasks(state: TaskState): void {
  state.after = 0
  state.rechecking = true
  state.uploaded = {}
  for (const key of Object.keys(state.base)) {
    const item = state.base[key]
    if (item.rev > 0) item.prior = item.rev
    item.rev = 0
  }
}

export function mergeTaskPage(state: TaskState, docs: TaskDoc[], page: TaskPage): TaskBatch {
  if (page.reset) recheckTasks(state)
  if (!Number.isSafeInteger(page.next) || page.next < state.after || !Array.isArray(page.items) ||
    typeof page.more !== 'boolean' || typeof page.reset !== 'boolean' ||
    (page.more && page.next <= state.after)) throw new Error('task data')
  const current = new Map<string,TaskDoc>()
  for (const d of docs) current.set(d.id,d)
  const changes: TaskDoc[] = []
  const remove: string[] = []
  let rev = state.after
  for (const item of page.items) {
    if (!Number.isSafeInteger(item.rev) || item.rev <= rev || item.rev > page.next) throw new Error('task data')
    rev = item.rev
    const cloud = fromWire(item.doc)
    const id = cloud.id
    const before = state.base['#'+id]
    if (before && before.rev >= rev) continue
    const sent = state.pending?.doc
    const replay = sent && sent.id === id && sameTask(sent,cloud)
    const here = current.get(id) ?? (before || sent?.id === id ? tombstone(id) : undefined)
    const entry: Revision = {doc:cloud,rev:rev}
    state.base['#'+id] = entry
    if (sent?.id === id) state.pending = undefined
    if (replay || (here && sameTask(here,cloud))) continue
    let merged: TaskDoc | undefined
    if (!here) merged = cloud
    else if (before && !before.conflict && !before.doc.purged) {
      if (!sameTask(here,before.doc)) merged = combine(before.doc,here,cloud)
      else if ((before.prior ?? 0) <= rev) merged = cloud
    }
    if (!merged) entry.conflict = true
    else if (merged.purged) {
      if (current.has(id)) remove.push(id)
    } else if (!here || !sameTask(here,merged)) changes.push(keepTaskLinks(merged,here))
  }
  if (rev !== page.next) throw new Error('task data')
  state.after = page.next
  if (!page.more && state.rechecking) {
    const confirmed: Record<string,Revision> = {}
    for (const key of Object.keys(state.base)) {
      if (state.base[key].rev > 0) confirmed[key] = state.base[key]
    }
    state.base = confirmed
    state.rechecking = false
  }
  for (const id of remove) current.delete(id)
  const candidate = new Map(current)
  for (const d of changes) candidate.set(d.id,d)
  if (!taskCycle(Array.from(candidate.values()))) return {changes:changes,remove:remove}
  const accepted: TaskDoc[] = []
  for (const d of changes) {
    const prior = current.get(d.id)
    current.set(d.id,d)
    if (taskCycle(Array.from(current.values()))) {
      state.base['#'+d.id].conflict = true
      if (prior) { current.set(d.id,prior); continue }
      d.parents = []
      d.folder = ''
    }
    accepted.push(d)
  }
  return {changes:accepted,remove:remove}
}

export function taskQueue(state: TaskState, docs: TaskDoc[], conflicts: TaskConflict[]): TaskDoc[] {
  const queue: TaskDoc[] = []
  const ids = new Set<string>()
  const compare = (d:TaskDoc):void => {
    const previous = state.base['#'+d.id]
    if (previous?.conflict) conflicts.push({local:copyTask(d),remote:previous.doc})
    else if (!previous || !sameTask(d,previous.doc)) queue.push(d)
  }
  for (const d of docs) {
    ids.add(d.id)
    compare(d)
  }
  for (const key of Object.keys(state.base)) {
    const before = state.base[key].doc
    if (!ids.has(before.id) && !before.purged) compare(tombstone(before.id))
  }
  const links = (d:TaskDoc):number => d.parents.length + (d.folder ? 1 : 0)
  return queue.sort((a:TaskDoc,b:TaskDoc) => links(a)-links(b))
}
