import { useEffect, useReducer, useState } from 'react'
import { ApiError, request, sessionKey } from './client'
import { isLive, storageKey } from './shared'
import { subscribeTasks } from './teamLive'
import { teamTask, type LocalTeams } from './teamRules'
import {
  active, applyTaskPage, beginTaskScan, cycle, op, replace, same, uploadReferences,
  type Attachment, type Remote, type Task, type TaskReplica,
} from './taskRules'

type Snapshot = TaskReplica & LocalTeams & {
  device: string
  enabled: boolean
  files: boolean
  revoke?: boolean
  last: number
  fired: Record<string, number>
}
export type Preview = {
  tasks: number
  attachments: number
  used: number
  limit: number
  files: boolean
  enabled: boolean
}
type Box = { iv: Uint8Array<ArrayBuffer>; cipher: ArrayBuffer }
const chunkSize = 512 * 1024
const days = 86400000
const enc = new TextEncoder()
function get<T>(req: IDBRequest<T>) {
  return new Promise<T>((yes, no) => {
    req.onsuccess = () => yes(req.result)
    req.onerror = () => no(req.error)
  })
}
function done(tx: IDBTransaction) {
  return new Promise<void>((yes, no) => {
    tx.oncomplete = () => yes()
    tx.onabort = () => no(tx.error ?? Error('本机保存失败'))
  })
}
async function hash(buf: ArrayBuffer) {
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', buf)), (b) =>
    b.toString(16).padStart(2, '0'),
  ).join('')
}
function normalize(t: Task) {
  const clean = { ...t }
  for (const field of ['deadline', 'available', 'start', 'end', 'until'] as const)
    if (!clean[field]) delete clean[field]
  return clean
}
function initial(tasks: Task[]): Snapshot {
  const all = tasks.map(normalize)
  return {
    device: crypto.randomUUID(),
    enabled: false,
    files: false,
    after: 0,
    last: 0,
    all,
    base: {},
    conflicts: {},
    pending: Object.fromEntries(all.map((t) => [t.id, op(t)])),
    uploaded: [],
    fired: {},
  }
}
function stage(s: Snapshot, t: Task) {
  const doc = t.purged ? ({ id: t.id, purged: true } as Task) : t
  replace(s, doc)
  // Local imports stay outside the replica even after editing or enabling sync later.
  if (s.localTeams && Object.values(s.localTeams).includes(t.id)) return
  if (!s.base[t.id] && doc.purged && !s.enabled) delete s.pending[t.id]
  else s.pending[t.id] = op(doc, s.base[t.id]?.rev)
}
function selected(s: Snapshot) {
  return s.all.flatMap((t) => t.attachments || [])
}
export class TaskBoardStore {
  readonly name: string
  private key!: CryptoKey
  private db!: IDBDatabase
  // Dropping a draft releases its encrypted originals without touching saved copies.
  private drafts = new WeakMap<Attachment, Box>()
  private channel?: BroadcastChannel
  private sid = sessionStorage.getItem(sessionKey)
  private legacyTasks = storageKey('tasks')
  private legacyTrash = storageKey('planner-trash')
  private unsubscribe?: () => void
  private state = initial([])
  private generation = 0
  private timer = 0
  private ticking = false
  private synced = false
  ready = false
  closed = false
  online = false
  error = ''
  busy = false
  constructor(
    name: string,
    private render: () => void,
    private notify: (m: string) => void,
  ) {
    this.name = name
  }
  get all() {
    return this.state.all
  }
  get status() {
    return this.state
  }
  private assertOpen() {
    if (this.closed || (isLive && sessionStorage.getItem(sessionKey) !== this.sid)) throw Error('会话已更换')
  }
  private async seal(name: string, buf: ArrayBuffer): Promise<Box> {
    const iv = crypto.getRandomValues(new Uint8Array(12))
    return {
      iv,
      cipher: await crypto.subtle.encrypt(
        { name: 'AES-GCM', iv, additionalData: enc.encode(this.name + name) },
        this.key,
        buf,
      ),
    }
  }
  private unseal(name: string, b: Box) {
    return crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: b.iv, additionalData: enc.encode(this.name + name) },
      this.key,
      b.cipher,
    )
  }
  private read(name: string) {
    return get(this.db.transaction('data').objectStore('data').get(name))
  }
  private async put(name: string, value: unknown) {
    this.assertOpen()
    const tx = this.db.transaction('data', 'readwrite')
    tx.objectStore('data').put(value, name)
    await done(tx)
  }
  private async load(): Promise<Snapshot | undefined> {
    const b: Box = await this.read('board')
    return b && JSON.parse(new TextDecoder().decode(await this.unseal('board', b)))
  }
  private async persist(s: Snapshot, previous: Attachment[] = [], drafts: Attachment[] = []) {
    const keep = new Set(selected(s).map((a) => a.hash))
    if (s.uploaded.length) {
      const confirmed = new Set(uploadReferences(s).values())
      s.uploaded = s.uploaded.filter((key) => confirmed.has(key))
    }
    const box = await this.seal('board', enc.encode(JSON.stringify(s)).buffer)
    this.assertOpen()
    const tx = this.db.transaction('data', 'readwrite'),
      store = tx.objectStore('data')
    try {
      store.put(box, 'board')
      for (const file of drafts) {
        const original = this.drafts.get(file)
        if (original && keep.has(file.hash)) store.put(original, file.hash)
      }
      for (const file of previous) if (!keep.has(file.hash)) store.delete(file.hash)
    } catch (error) {
      tx.abort()
      throw error
    }
    await done(tx)
    this.state = s
    this.render()
    this.channel?.postMessage('updated')
  }
  private lock<T>(fn: () => Promise<T>) {
    return navigator.locks.request(this.name, fn)
  }
  private async update(change: (s: Snapshot) => void, drafts: Attachment[] = []) {
    if (!this.ready) throw Error('本机待办尚未就绪')
    await this.lock(async () => {
      this.assertOpen()
      const s = await this.load()
      if (!s) throw Error('待办数据库不可用')
      const previous = selected(s)
      change(s)
      await this.persist(s, previous, drafts)
    })
  }
  async start(seed: Task[]) {
    const req = indexedDB.open(this.name, 1)
    req.onupgradeneeded = () => req.result.createObjectStore('data')
    this.db = await get(req)
    if (this.closed) {
      this.db.close()
      return
    }
    this.db.onversionchange = () => this.close()
    await this.lock(async () => {
      this.assertOpen()
      const key = await this.read('key')
      if (!key && (await this.read('board'))) throw Error('本机待办密钥不可用，已保留原数据')
      this.key =
        key ||
        (await crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']))
      if (!key) await this.put('key', this.key)
      const existing = await this.load()
      if (existing) this.state = existing
      else {
        const raw = localStorage.getItem(this.legacyTasks)
        const removed = localStorage.getItem(this.legacyTrash)
        const old: Task[] = JSON.parse(raw || 'null') ?? seed
        const trash: Task[] = JSON.parse(removed || '[]')
        const s = initial([
          ...old,
          ...trash
            .filter((t) => !old.some((x) => x.id === t.id))
            .map((t) => ({ ...t, removed: t.removed || Date.now() })),
        ])
        await this.persist(s)
        if (!same((await this.load())?.all, s.all)) throw Error('迁移校验失败，已保留原数据')
        this.assertOpen()
        if (raw && localStorage.getItem(this.legacyTasks) === raw) localStorage.removeItem(this.legacyTasks)
        if (removed && localStorage.getItem(this.legacyTrash) === removed) localStorage.removeItem(this.legacyTrash)
      }
    })
    this.assertOpen()
    this.channel = new BroadcastChannel(this.name)
    this.channel.onmessage = () =>
      void this.lock(async () => {
        if (!this.closed) {
          this.state = (await this.load()) ?? this.state
          this.render()
        }
      })
    this.ready = true
    this.render()
    this.timer = window.setInterval(() => void this.tick(), 5000)
    void this.tick()
  }
  close() {
    this.closed = true
    this.generation++
    clearInterval(this.timer)
    this.unsubscribe?.()
    this.channel?.close()
    this.db?.close()
  }
  async importTeam(room: string, title: string, start: number) {
    let added = false
    await this.update(s => {
      const task = teamTask(s, room, title, start)
      if (task) {
        replace(s, task)
        added = true
      }
    })
    return added
  }
  async save(list: Task[]) {
    const seen = this.state
    await this.update((s) => {
      for (const raw of list) {
        const t = normalize(JSON.parse(JSON.stringify(raw)) as Task)
        if (!t.purged && !t.title.trim()) throw Error('标题不能为空')
        if (t.available && t.deadline && t.available > t.deadline) throw Error('可做时间不能晚于截止时间')
        if (t.start && t.end && t.start >= t.end) throw Error('结束时间需晚于开始时间')
        const prev = seen.all.find((x) => x.id === t.id),
          current = s.all.find((x) => x.id === t.id)
        if (!same(prev, current)) throw Error('其他窗口已修改此项，请重新打开')
        if (t.purged && !current?.removed) throw Error('请先移入回收站')
        if (!same(current, t)) stage(s, t)
      }
      if (cycle(s.all)) throw Error('不能创建循环依赖或嵌套')
    }, list.flatMap((t) => t.attachments ?? []))
    void this.tick()
  }
  private async post<T>(path: string, body: object = {}, epoch = this.generation): Promise<T> {
    this.assertOpen()
    if (!isLive || !this.online || epoch !== this.generation || (path === 'attachments' && !this.state.files))
      throw Error('连接网络后重试')
    const result = await request<T>('/tasks/' + path, {
      method: 'POST',
      body: JSON.stringify({ device: this.state.device, ...body }),
    })
    this.assertOpen()
    if (epoch !== this.generation) throw Error('同步设置已变更')
    return result
  }
  preview() {
    return this.post<Preview>('sync/preview')
  }
  async configure(enabled: boolean, files: boolean) {
    this.generation++
    this.unsubscribe?.()
    this.unsubscribe = undefined
    if (!enabled || (!files && this.state.files))
      await this.update((s) => {
        s.enabled = s.enabled && enabled
        s.files = false
        s.revoke = true
      })
    await this.post('sync/settings', { enabled, files: enabled && files })
    await this.update((s) => {
      if (enabled && !s.enabled) beginTaskScan(s)
      s.enabled = enabled
      s.files = enabled && files
      s.revoke = false
    })
    this.error = ''
    this.render()
    void this.tick()
  }
  async resolve(id: string, local: boolean) {
    await this.update((s) => {
      const remote = s.conflicts[id]
      if (!remote) return
      // A remote edge can close a local cycle even if this particular task has no pending edits.
      const mine = s.pending[id]?.doc ?? s.all.find((t) => t.id === id)
        ?? (local && !remote.doc.purged ? { ...remote.doc, parents: [], folder: undefined } : undefined)
      s.base[id] = remote
      if (local && mine && !remote.doc.purged) stage(s, mine)
      else {
        replace(s, remote.doc)
        delete s.pending[id]
        if (local && mine && !mine.purged && remote.doc.purged)
          stage(s, { ...mine, id: crypto.randomUUID(), removed: undefined })
      }
      if (cycle(s.all)) throw Error('存在循环依赖，请先移除冲突的连线')
      delete s.conflicts[id]
    })
    void this.tick()
  }
  private async sync() {
    const epoch = this.generation
    this.unsubscribe ??= subscribeTasks(() => void this.tick())
    let more = true
    do {
      const after = this.state.after
      const scanning = !!this.state.unseen
      const r = await this.post<{ items: Remote[]; more: boolean; next: number; reset: boolean }>('changes', { after }, epoch)
      if (scanning || r.items.length || r.next !== after)
        await this.update((s) => {
          if (!s.enabled || this.generation !== epoch || s.after !== after || !!s.unseen !== scanning)
            throw Error('同步设置已变更')
          applyTaskPage(s, r)
        })
      more = r.more
    } while (more)
    let error = ''
    for (const [id, p] of Object.entries(this.state.pending)) {
      if (!this.state.enabled || this.state.unseen) return
      if (this.state.conflicts[id]) continue
      try {
        let operation = p
        if (p.doc.purged && !this.state.base[id]?.doc.removed) {
          const prior = this.state.base[id]?.doc
          if (!prior) {
            await this.update((s) => {
              if (s.pending[id]?.operation === p.operation) delete s.pending[id]
            })
            continue
          }
          const removed = { ...prior, removed: Date.now() }
          const { rev } = await this.post<{ rev: number }>('mutations', op(removed, p.base), epoch)
          operation = op(p.doc, rev)
          await this.update((s) => {
            s.base[id] = { doc: removed, rev }
            s.pending[id] = operation
          })
        }
        const { rev } = await this.post<{ rev: number }>('mutations', operation, epoch)
        await this.update((s) => {
          s.base[id] = { doc: p.doc, rev }
          if (s.pending[id]?.operation === operation.operation) delete s.pending[id]
          else if (s.pending[id]) s.pending[id] = op(s.pending[id].doc, rev)
        })
      } catch (e) {
        if (e instanceof ApiError && [400, 409, 413, 422].includes(e.status)) {
          error = e.status === 422 ? '循环依赖，请移除连线' : e.message
          continue
        }
        throw e
      }
    }
    if (this.state.files) {
      for (const [id, key] of uploadReferences(this.state)) {
        if (this.state.uploaded.includes(key)) continue
        const b = await this.read(id)
        if (!b) continue
        try {
          const bytes = new Uint8Array(await this.unseal(id, b))
          for (let i = 0; i < bytes.length || i === 0; i += chunkSize) {
            const part = bytes.subarray(i, i + chunkSize)
            let binary = ''
            for (let j = 0; j < part.length; j += 8192)
              binary += String.fromCharCode(...part.subarray(j, j + 8192))
            const result = await this.post<{ ready: boolean }>(
              'attachments',
              { hash: id, part: i / chunkSize, data: btoa(binary), last: i + chunkSize >= bytes.length },
              epoch,
            )
            if (result.ready) {
              await this.update((s) => s.uploaded.push(key))
              break
            }
          }
        } catch (e) {
          error =
            e instanceof ApiError && e.status === 507 ? '附件空间已满' : '原件上传未完成，已保留本机文件'
        }
      }
    }
    if (!error && (!this.synced || Date.now() - this.state.last > 60000))
      await this.update((s) => {
        s.last = Date.now()
      })
    this.synced = true
    this.error = error
  }
  async tick() {
    if (!this.ready || this.closed || this.ticking) return
    this.ticking = true
    try {
      if (
        this.all.some(
          (t) =>
            t.removed && t.removed < Date.now() - 30 * days && !this.state.base[t.id] && !this.state.enabled,
        )
      )
        await this.update((s) => {
          for (const t of [...s.all])
            if (t.removed && t.removed < Date.now() - 30 * days && !s.base[t.id] && !s.enabled)
              stage(s, { ...t, purged: true })
        })
      await this.reminders()
      if (!this.online || document.hidden) return
      if (this.state.revoke) {
        await this.post('sync/settings', { enabled: this.state.enabled, files: false })
        await this.update((s) => {
          s.revoke = false
        })
        this.error = ''
      }
      if (!this.state.enabled) return
      await navigator.locks.request(this.name + ':sync', { ifAvailable: true }, async (lock) => {
        if (!lock) return
        await this.lock(async () => {
          this.state = (await this.load()) ?? this.state
        })
        if (!this.state.enabled) return
        this.busy = true
        await this.sync()
      })
    } catch (e) {
      if (!this.closed) this.error = e instanceof Error ? e.message : '同步失败'
    } finally {
      this.ticking = false
      this.busy = false
      if (!this.closed) this.render()
    }
  }
  private async reminders() {
    const now = Date.now()
    for (const t of this.all) {
      if (!active(t) || t.paused || !t.deadline) continue
      for (const minutes of t.alerts ?? [30]) {
        const at: number =
          Date.parse(t.deadline.length === 10 ? t.deadline + 'T23:59' : t.deadline) - minutes * 60000
        const key: string = t.id + ':' + at
        if (!(at <= now && now - at < 60000) || this.state.fired[key]) continue
        let fire = false
        await this.update((s) => {
          if (s.fired[key]) return
          s.fired[key] = now
          fire = true
          for (const k in s.fired) if (now - s.fired[k] > days) delete s.fired[k]
        })
        if (fire && !this.closed) {
          this.notify('待办提醒 · ' + t.title)
          if ('Notification' in window && Notification.permission === 'granted')
            new Notification('待办提醒', { body: t.title, tag: key })
        }
      }
    }
  }
  async attach(file: File) {
    if (file.size > 32 * 1024 * 1024) throw Error('单个附件最多 32 MiB')
    const data = await file.arrayBuffer(),
      id = await hash(data)
    const entry = { hash: id, name: file.name, size: file.size, type: file.type }
    this.drafts.set(entry, await this.seal(id, data))
    return entry
  }
  isDraft(file: Attachment) {
    return this.drafts.has(file)
  }
  async localOriginal(file: Attachment) {
    this.assertOpen()
    const box=this.drafts.get(file) ?? await this.read(file.hash)
    if (!box) return
    const bytes=await this.unseal(file.hash,box)
    this.assertOpen()
    if (await hash(bytes)!==file.hash) throw Error('原件校验失败')
    return bytes
  }
  async download(file: Attachment) {
    const id = file.hash,
      box = this.drafts.get(file) ?? await this.read(id)
    const epoch = this.generation
    let buf: ArrayBuffer
    if (box) buf = await this.unseal(id, box)
    else {
      if (!this.state.enabled || !this.state.files) throw Error('请先开启附件原件同步')
      if (!Number.isInteger(file.size) || file.size < 0 || file.size > 32 * 1024 * 1024)
        throw Error('附件大小无效')
      const data = new Uint8Array(file.size)
      for (let part = 0; part < 64; part++) {
        const r = await this.post<{ ready: boolean; data: string; last: boolean }>(
          'attachments',
          { hash: id, part },
          epoch,
        )
        if (!r.ready) throw Error('原件尚未从其他设备上传')
        data.set(
          Uint8Array.from(atob(r.data), (c) => c.charCodeAt(0)),
          part * chunkSize,
        )
        if (r.last) break
      }
      buf = data.buffer
      if ((await hash(buf)) !== id) throw Error('原件校验失败')
      await this.put(id, await this.seal(id, buf))
    }
    this.assertOpen()
    const a = document.createElement('a')
    a.href = URL.createObjectURL(new Blob([buf], { type: 'application/octet-stream' }))
    a.download = file.name
    a.click()
    setTimeout(() => URL.revokeObjectURL(a.href), 30000)
  }
}

export function useTaskBoard(
  account: string,
  online: boolean,
  seed: Task[],
  notify: (message: string) => void,
) {
  const [, render] = useReducer((n) => n + 1, 0)
  const [board] = useState(() => new TaskBoardStore(storageKey('task-board'), render, notify))
  board.online = online
  useEffect(() => {
    board.start(seed).catch((e) => {
      if (!board.closed) {
        board.error = e.message
        notify('待办未加载，请保留浏览器数据重试')
      }
    })
    const check = () => void board.tick()
    document.addEventListener('visibilitychange', check)
    return () => {
      document.removeEventListener('visibilitychange', check)
      board.close()
    }
  }, [account, board])
  useEffect(() => {
    if (online) void board.tick()
  }, [online, board])
  return board
}
