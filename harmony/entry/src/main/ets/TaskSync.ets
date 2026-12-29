import { util } from '@kit.ArkTS'
import { Session } from './Session'
import { TaskDoc, TaskAttachment, copyTask } from './TaskData'
import { TaskState, TaskBatch, TaskConflict, TaskPage, keepTaskLinks, mergeTaskPage, recheckTasks, sameTask, taskQueue, taskWire } from './TaskMerge'
import { loadTaskFile, saveTaskFile, taskBytes, taskChunk, verifyTaskFile } from './TaskFiles'

interface TaskPreview {
  tasks:number
  attachments:number
  used:number
  limit:number
  enabled:boolean
  files:boolean
}

interface TaskContent {
  ready:boolean
  data?:string
  last?:boolean
}

interface TaskAck {
  rev:number
}

interface TaskRequest {
  device:string
  enabled?:boolean
  files?:boolean
  after?:number
  operation?:string
  base?:number
  doc?:Record<string,Object>
  hash?:string
  part?:number
  last?:boolean
  data?:string
}

export class TaskStatus {
  enabled:boolean = false
  files:boolean = false
  settingsPending:boolean = false
  pending:number = 0
  last:number = 0
  conflicts:TaskConflict[] = []
}

export function taskProblem(reason:string):string {
  switch (reason) {
    case 'HTTP 401': return '登录已失效，请重新登录。'
    case 'HTTP 403': return '未获授权，请重新预览并确认同步。'
    case 'HTTP 404':
    case 'HTTP 503': return '当前服务暂未提供待办同步。'
    case 'HTTP 409': return '待办已有变化，请重新核对。'
    case 'HTTP 413': return '内容过大，请拆分待办。单份原件上限为 32 MiB。'
    case 'HTTP 422': return '合并会形成循环，请先调整先后关系。'
    case 'HTTP 507': return '云端待办附件已满，请清理空间后重试。'
    case 'task checksum': return '原件校验失败，请重新选择或下载。'
    case 'task digest': return '当前设备无法校验原件，已暂停附件传输。'
    case 'task file': return '文件读写未完成，请重试。'
    case 'task missing': return '原件尚未上传，请在保存原件的设备上开启原件同步。'
    case 'task disabled': return '本机没有这份原件，请在「数据与同步」单独开启原件同步。'
    case 'Storage':
    case 'task storage': return '本机记录读写失败，已停止本次同步。请重试后再退出应用。'
    case 'task data': return '待办数据格式异常，本机修改已保留。'
    default: return '同步未完成，本机修改已保留。请检查网络后重试。'
  }
}

function fileList(docs:TaskDoc[]):Map<string,TaskAttachment> {
  const files = new Map<string,TaskAttachment>()
  for (const d of docs) for (const file of d.attachments ?? []) files.set(file.hash,file)
  return files
}

export class TaskSync {
  private s:Session
  private owner:number
  private generation:number = 0
  private stopping:string = ''
  private previewEpoch:number = -1
  private again:boolean = false
  preview:string = ''
  previewFiles:boolean = false
  problem:string = ''
  busy:boolean = false
  changed:()=>void = () => {}

  constructor(s:Session) {
    this.s = s
    this.owner = s.identityRevision
  }

  current(s:Session):boolean {
    return this.s === s && this.owner === s.identityRevision
  }

  private available():boolean {
    return this.current(this.s) && this.s.signedIn && !this.s.demo && this.s.tasksReady()
  }

  private read():TaskState {
    const text = this.s.readRequired('task.sync')
    if (!text) return new TaskState()
    const state = JSON.parse(text) as TaskState
    if (!state.device || typeof state.enabled !== 'boolean' || typeof state.files !== 'boolean' ||
      typeof state.settingsPending !== 'boolean' || !Number.isSafeInteger(state.after) || state.after < 0 ||
      !state.base || !state.uploaded) throw new Error('task storage')
    if (this.stopping) {
      state.enabled = this.stopping === 'files' && state.enabled
      state.files = false
      state.settingsPending = true
    }
    return state
  }

  private save(state:TaskState,batch?:TaskBatch):void {
    const value = JSON.stringify(state)
    const ok = batch && (batch.changes.length || batch.remove.length) ?
      this.s.commitTaskSync(batch.changes,batch.remove,this.s.taskEpoch,value) : this.s.saveLocal('task.sync',value)
    if (!ok) throw new Error('task storage')
  }

  status():TaskStatus {
    const status = new TaskStatus()
    if (!this.available()) return status
    try {
      const state = this.read()
      status.enabled = state.enabled
      status.files = state.enabled && state.files
      status.settingsPending = state.settingsPending
      if (state.enabled) {
        status.last = state.last
        status.pending = taskQueue(state,this.s.taskDocs,status.conflicts).length
      }
    } catch { this.problem = taskProblem('task storage') }
    return status
  }

  private async request(path:string,body:TaskRequest,active:()=>boolean):Promise<string> {
    if (!active()) throw new Error('Session changed')
    let raw:string
    try {
      raw = await this.s.api('tasks/'+path,'POST',JSON.stringify(body),active)
    } catch (e) {
      const reason = (e as Error).message
      if (active() && path === 'attachments' && reason === 'HTTP 403') {
        this.generation++
        const latest = this.read()
        latest.files = false
        this.save(latest)
        this.problem = '原件传输未获授权，请重新预览并确认。'
        this.changed()
      }
      throw new Error(reason)
    }
    if (!active()) throw new Error('Session changed')
    return raw
  }

  async showPreview(files:boolean):Promise<void> {
    if (!this.available() || this.busy) return
    this.preview = ''
    this.previewFiles = files
    await this.run(async (state:TaskState,active:()=>boolean) => {
      if (state.settingsPending || files !== state.enabled || state.files) throw new Error('HTTP 409')
      if (!state.device) {
        state.device = util.generateRandomUUID()
        this.save(state)
      }
      const cloud = JSON.parse(await this.request('sync/preview',{device:state.device},active)) as TaskPreview
      if (!active()) return
      if (![cloud.tasks,cloud.attachments,cloud.used,cloud.limit].every((v:number) => Number.isSafeInteger(v) && v >= 0)) {
        throw new Error('task data')
      }
      this.previewEpoch = this.s.taskEpoch
      const docs = this.s.taskDocs.filter((d:TaskDoc) => d.kind !== 'folder')
      const local = Array.from(fileList(docs).values()).filter((f:TaskAttachment) =>
        this.s.readRequired('task.bytes.'+f.hash+'.ready') === String(f.size))
      const size = local.reduce((n:number,f:TaskAttachment) => n+f.size,0)
      this.preview = '本机 '+docs.length+' 项，原件 '+local.length+' 份（'+taskBytes(size)+'）\n云端 '+cloud.tasks+
        ' 项，附件 '+cloud.attachments+' 份（已用 '+taskBytes(cloud.used)+' / '+taskBytes(cloud.limit)+'）\n'+
        (files ? '确认后上传本机已有和今后的待办原件，其他设备可按需下载。每份上限 32 MiB，回收站计入容量。' :
        '确认后合并现有和今后的待办、描述、文件夹、先后关系、完成与删除记录及附件信息。同名不同编号会保留。原件需另行开启。')+
        '服务器加密存储，处理时可读取。关闭后保留两端副本。'
    })
  }

  dismiss():void {
    this.preview = ''
    this.changed()
  }

  async configure(enabled:boolean,files:boolean):Promise<void> {
    if (!this.available()) return
    try {
      // A grant always follows a preview. Both stop actions must cancel in-flight
      // requests even if the very first read of the local settings fails.
      const stop = !enabled || (!files && !this.preview)
      if (stop) {
        this.generation++
        if (this.stopping !== 'all') this.stopping = enabled ? 'files' : 'all'
        this.preview = ''
      }
      const state = this.read()
      if (!state.device || (this.stopping === 'files' && !state.enabled)) { this.stopping = ''; return }
      if (!stop) {
        if (this.busy || !this.preview || this.previewFiles !== files || state.settingsPending || state.files ||
          this.previewEpoch !== this.s.taskEpoch || files !== state.enabled) throw new Error('HTTP 409')
        if (!state.enabled) recheckTasks(state)
        state.enabled = true
        state.files = files
        state.settingsPending = true
        this.generation++
        this.preview = ''
      }
      this.save(state)
      this.stopping = ''
      this.changed()
      await this.sync()
    } catch (e) {
      this.preview = ''
      this.problem = taskProblem((e as Error).message)
      this.changed()
    }
  }

  async resolve(conflict:TaskConflict,cloud:boolean):Promise<void> {
    if (!this.available() || this.busy) return
    try {
      const state = this.read()
      const id = conflict.local.id
      const entry = state.base['#'+id]
      const here = this.s.taskDocs.find((d:TaskDoc) => d.id === id)
      if (!state.enabled || !entry?.conflict || !sameTask(entry.doc,conflict.remote) ||
        (here ? !sameTask(here,conflict.local) : !conflict.local.purged)) throw new Error('HTTP 409')
      const batch: TaskBatch = {changes:[],remove:[]}
      if (entry.doc.purged) {
        batch.remove.push(id)
        if (!cloud && here) {
          const restored = copyTask(here)
          restored.id = util.generateRandomUUID()
          restored.legacy = ''
          batch.changes.push(restored)
        }
      } else if (cloud) batch.changes.push(keepTaskLinks(entry.doc,here))
      entry.conflict = false
      this.save(state,batch)
      await this.sync()
    } catch (e) {
      this.problem = taskProblem((e as Error).message)
      this.changed()
    }
  }

  private async run(action:(state:TaskState,active:()=>boolean)=>Promise<void>,onlyEnabled:boolean = false):Promise<void> {
    const generation = this.generation
    const active = ():boolean => this.available() && this.generation === generation
    try {
      const state = this.read()
      if (onlyEnabled && !state.enabled && !state.settingsPending) return
      this.busy = true
      this.problem = ''
      this.changed()
      await action(state,active)
    } catch (e) {
      if (active()) this.problem = taskProblem((e as Error).message)
    } finally {
      this.busy = false
      if (this.current(this.s)) this.changed()
      if (this.again) {
        this.again = false
        await this.sync()
      }
    }
  }

  async sync():Promise<void> {
    if (!this.available()) return
    if (this.busy) { this.again = true; return }
    await this.run(async (state:TaskState,active:()=>boolean) => {
      try {
        if (state.settingsPending) {
          if (this.stopping) {
            this.save(state)
            this.stopping = ''
          }
          const result = JSON.parse(await this.request('sync/settings',
            {device:state.device,enabled:state.enabled,files:state.files},active)) as TaskPreview
          if (!active()) return
          if (result.enabled !== state.enabled || result.files !== state.files) throw new Error('HTTP 403')
          state.settingsPending = false
          this.save(state)
        }
        if (!state.enabled) return
        await this.pull(state,active)
        if (!active()) return
        await this.push(state,active)
      } catch (e) {
        if (active() && (e as Error).message === 'HTTP 403') {
          state.enabled = false
          state.files = false
          state.settingsPending = false
          this.generation++
          this.save(state)
          this.problem = taskProblem('HTTP 403')
          return
        }
        throw new Error((e as Error).message)
      }
      if (!active()) return
      if (!this.problem) {
        state.last = Date.now()
        this.save(state)
      }
      if (state.files) await this.upload(state,active)
    },true)
  }

  private async pull(state:TaskState,active:()=>boolean):Promise<void> {
    while (active()) {
      const raw = await this.request('changes',{device:state.device,after:state.after},active)
      if (!active()) return
      const page = JSON.parse(raw) as TaskPage
      if (page.items.length || page.next !== state.after || state.rechecking || page.reset || page.more) {
        this.save(state,mergeTaskPage(state,this.s.taskDocs,page))
      }
      if (!page.more) return
    }
  }

  private async submit(state:TaskState,d:TaskDoc,active:()=>boolean):Promise<void> {
    const key = '#'+d.id
    const base = state.base[key]?.rev ?? 0
    if (!state.pending || state.pending.base !== base || !sameTask(state.pending.doc,d)) {
      state.pending = {operation:util.generateRandomUUID(),base:base,doc:d}
      this.save(state)
    }
    const reply = JSON.parse(await this.request('mutations',
      {device:state.device,operation:state.pending.operation,base:base,doc:taskWire(d)},active)) as TaskAck
    if (!active()) return
    if (!Number.isSafeInteger(reply.rev) || reply.rev <= base) throw new Error('task data')
    state.base[key] = {rev:reply.rev,doc:d}
    state.pending = undefined
    this.save(state)
  }

  private async push(state:TaskState,active:()=>boolean):Promise<void> {
    for (const d of taskQueue(state,this.s.taskDocs,[])) {
      if (!active()) return
      const here = this.s.taskDocs.find((item:TaskDoc) => item.id === d.id)
      if (here ? !sameTask(here,d) : !d.purged) continue
      const previous = state.base['#'+d.id]?.doc
      try {
        if (d.purged && previous && !previous.removed) {
          const bin = copyTask(previous)
          bin.removed = state.pending?.doc.id === d.id && state.pending.doc.removed || Date.now()
          await this.submit(state,bin,active)
          if (!active()) return
        }
        await this.submit(state,d,active)
      } catch (e) {
        const reason = (e as Error).message
        if (!active() || !['HTTP 409','HTTP 413','HTTP 422'].includes(reason)) throw new Error(reason)
        this.problem = taskProblem(reason)
        if (reason === 'HTTP 409') {
          await this.pull(state,active)
          return
        }
      }
    }
  }

  private async upload(state:TaskState,active:()=>boolean):Promise<void> {
    const known: Record<string,number> = {}
    const files = fileList(this.s.taskDocs)
    for (const d of this.s.taskDocs) {
      const entry = state.base['#'+d.id]
      if (!entry?.rev || entry.conflict) continue
      for (const file of d.attachments ?? []) {
        if (entry.doc.attachments?.some((a:TaskAttachment) => a.hash === file.hash)) {
          known[file.hash] = Math.min(known[file.hash] ?? entry.rev,entry.rev)
        }
      }
    }
    const codec = new util.Base64Helper()
    for (const hash of Object.keys(known)) {
      const file = files.get(hash)
      if (!file || state.uploaded[hash] === known[hash]) continue
      const allowed = ():boolean => active() && this.referenced(hash)
      try {
        const bytes = await loadTaskFile(this.s,file,allowed)
        if (!bytes || !allowed()) continue
        for (let offset=0;offset<Math.max(1,file.size);offset+=taskChunk) {
          const data = codec.encodeToStringSync(bytes.slice(offset,offset+taskChunk))
          const result = JSON.parse(await this.request('attachments',{device:state.device,hash:hash,
            part:offset/taskChunk,last:offset+taskChunk >= file.size,data:data},allowed)) as TaskContent
          if (!allowed()) return
          if (result.ready) {
            state.uploaded[hash] = known[hash]
            this.save(state)
            break
          }
          if (offset+taskChunk >= file.size) throw new Error('task checksum')
        }
      } catch (e) {
        const reason = (e as Error).message
        if (!active() || !['HTTP 507','HTTP 413','task checksum'].includes(reason)) throw new Error(reason)
        this.problem = file.name+' · '+taskProblem(reason)
      }
    }
  }

  private referenced(hash:string):boolean {
    return this.s.taskDocs.some((d:TaskDoc) => !!d.attachments?.some((f:TaskAttachment) => f.hash === hash))
  }

  async file(file:TaskAttachment,visible:()=>boolean):Promise<Uint8Array> {
    const generation = this.generation
    const local = ():boolean => this.current(this.s) && visible()
    const original = await loadTaskFile(this.s,file,local)
    if (!local()) throw new Error('Session changed')
    if (original) return original
    const state = this.read()
    const active = ():boolean => this.available() && local() && this.generation === generation &&
      state.enabled && state.files && !state.settingsPending && this.referenced(file.hash)
    if (!active()) throw new Error('task disabled')
    const bytes = new Uint8Array(file.size)
    for (let offset=0;offset<Math.max(1,file.size);offset+=taskChunk) {
      const result = JSON.parse(await this.request('attachments',
        {device:state.device,hash:file.hash,part:offset/taskChunk},active)) as TaskContent
      if (!result.ready || result.data === undefined) throw new Error('task missing')
      const part = new util.Base64Helper().decodeSync(result.data)
      if (part.length !== Math.min(taskChunk,file.size-offset)) throw new Error('task checksum')
      bytes.set(part,offset)
    }
    await verifyTaskFile(file,bytes,active)
    if (!active()) throw new Error('Session changed')
    saveTaskFile(this.s,file,bytes)
    return bytes
  }
}

let controller:TaskSync | undefined
export function taskSync(s:Session):TaskSync {
  if (!controller || !controller.current(s)) controller = new TaskSync(s)
  return controller
}

export async function syncTasks(s:Session):Promise<void> {
  await taskSync(s).sync()
}
