import { util, url } from '@kit.ArkTS'
import { common } from '@kit.AbilityKit'
import { Session } from './Session'
import { indexKey, prefix, Reader, libraryIds, libraryText, readItem, LibraryItem, LibraryFile, modifyItem, normalise } from './LibraryData'
import { LibraryProblem, original, receiveFile } from './LibraryFiles'

const settingsKey = 'library.sync.v1'
const pendingStops = new Map<string,string>()

function ownerKey(s: Session): string {
  return s.account ? s.account.gateway + '/' + s.account.username : ''
}

export function pendingLibraryStop(s: Session): string {
  return pendingStops.get(ownerKey(s)) ?? ''
}

export class LibraryStatus {
  enabled: boolean = false
  originals: boolean = false
  epoch: number = 0
  cursor: number = 0
  usedBytes: number = 0
  limitBytes: number = 0
  lastSync: number = 0
  pending: number = 0
  conflicts: number = 0
}

interface LibraryFields {
  kind: string
  title: string
  tags: string
  note: string
  url: string
  deleted: boolean
  favorite: boolean
  fileName: string
  size: number
  sha256: string
}

interface LibraryChange extends LibraryFields {
  base: number
}

interface LibraryReply extends LibraryFields {
  id: string
  revision: number
  hasFile: boolean
}

interface LibraryPage {
  items: LibraryReply[]
  next: number
  more: boolean
  usedBytes: number
  limitBytes: number
}

interface LibraryCode {
  code: string
}

export function siteName(address: string): string {
  const site = url.URL.parseURL(address)
  return site.username || site.password || Number(site.port) > 65535 ? '' : site.hostname
}

function settings(read: Reader): LibraryStatus {
  const raw = read(settingsKey)
  if (!raw) return new LibraryStatus()
  const state = JSON.parse(raw) as LibraryStatus
  if (typeof state.enabled !== 'boolean' || typeof state.originals !== 'boolean' || (state.originals && !state.enabled) ||
    [state.cursor,state.epoch,state.usedBytes,state.limitBytes,state.lastSync].some((n: number) => !Number.isSafeInteger(n) || n < 0)) {
    throw new LibraryProblem('无法读取同步设置，已暂停同步')
  }
  return state
}

// Pre-sync installations have no version field. Never publish items discarded before the first PUT.
function pending(item: LibraryItem): boolean {
  return item.sync ? item.sync.dirty && !item.sync.conflict : !item.deleted
}

function needsUpload(item: LibraryItem): boolean {
  return !!item.file && item.file.local !== false && !item.deleted && !item.sync?.conflict && !item.sync?.hasFile
}

export function libraryStatus(read: Reader, items?: LibraryItem[]): LibraryStatus {
  const state = settings(read)
  state.pending = 0
  state.conflicts = 0
  const count = (item: LibraryItem): void => {
    if (pending(item) || (state.originals && needsUpload(item))) state.pending++
    if (!item.deleted && item.sync?.conflict) state.conflicts++
  }
  if (items) items.forEach(count)
  else libraryIds(read).forEach((id: string) => count(readItem(read,id)))
  return state
}

function persist(s: Session, changes: Map<string,string>): void {
  if (!s.saveLocalBatch(changes)) throw new LibraryProblem('本机保存失败，请检查存储空间后重试')
}

export function configureLibrary(s: Session, enabled: boolean, originals: boolean, stopOriginals: boolean = false): void {
  if (s.demo || !s.account) throw new LibraryProblem('请先登录')
  const owner = ownerKey(s)
  if (!enabled || stopOriginals) pendingStops.set(owner, enabled ? 'originals' : 'all')
  const state = settings((key: string) => s.readRequired(key))
  if (enabled && !originals && state.originals) pendingStops.set(owner,'originals')
  state.enabled = enabled
  state.originals = enabled && originals
  state.epoch++
  persist(s, new Map<string,string>().set(settingsKey, JSON.stringify(state)))
  pendingStops.delete(owner)
}

// The transport checks this on token refresh too. Revocation remains available with sync off.
function guard(s: Session, active: () => boolean, revoke: boolean = false): () => boolean {
  const owner = s.account
  if (!owner || s.demo || !active()) throw new LibraryProblem('请先登录')
  const read = (key: string): string => s.readRequired(key)
  const state = settings(read)
  if (!revoke && (!state.enabled || pendingLibraryStop(s))) throw new LibraryProblem('请先核对同步设置')
  return (): boolean => active() && !s.demo && s.account === owner &&
    (revoke || (!pendingLibraryStop(s) && settings(read).epoch === state.epoch))
}

function requireActive(active: () => boolean): void {
  if (!active()) throw new LibraryProblem('账号或同步设置已变化，已停止本轮操作')
}

export async function pairLibrary(s: Session, active: () => boolean): Promise<string> {
  const valid = guard(s,active)
  const value = JSON.parse(await s.api('library/pair','POST','',valid)) as LibraryCode
  requireActive(valid)
  if (typeof value.code !== 'string' || !/^[0-9A-F]{12}$/.test(value.code)) throw new Error('Invalid code')
  return value.code
}

export async function revokeLibrary(s: Session, active: () => boolean): Promise<void> {
  const valid = guard(s,active,true)
  await s.api('library/revoke','POST','',valid)
  requireActive(valid)
}

function edit(item: LibraryItem, base: number): LibraryChange {
  return { base:base, kind:item.kind, title:item.title, tags:item.tags, note:item.note, url:item.url,
    deleted:item.deleted, favorite:item.favorite, fileName:item.file?.name ?? '',
    size:item.file?.size ?? 0, sha256:item.file?.hash ?? '' }
}

export function sameContent(a: LibraryItem, b: LibraryItem): boolean {
  return JSON.stringify(edit(a,0)) === JSON.stringify(edit(b,0))
}

function decoded(row: LibraryReply, mine?: LibraryItem): LibraryItem {
  if (!Number.isSafeInteger(row.revision) || row.revision < 1 || typeof row.hasFile !== 'boolean' ||
    !['file','note','link'].includes(row.kind) || typeof row.deleted !== 'boolean' || typeof row.favorite !== 'boolean' ||
    [row.title,row.note,row.tags,row.url,row.fileName,row.sha256].some((v: string) => typeof v !== 'string') ||
    !row.title.trim() || (row.kind !== 'link' && row.url !== '') ||
    (row.kind !== 'file' && (row.fileName || row.size !== 0 || row.sha256 || row.hasFile)) ||
    (mine && (mine.kind !== row.kind || (mine.file && (mine.file.hash !== row.sha256 ||
      mine.file.name !== row.fileName || mine.file.size !== row.size))))) throw new Error('Invalid metadata')
  const item: LibraryItem = { id:row.id, kind:row.kind, title:row.title, tags:row.tags, note:row.note, url:row.url,
    deleted:row.deleted, favorite:row.favorite, sync:{revision:row.revision,dirty:false,conflict:false,hasFile:row.hasFile} }
  if (row.kind === 'file') {
    const file: LibraryFile = { name:row.fileName, size:row.size, hash:row.sha256, text:'', pages:0, local:false }
    item.file = mine?.file ?? file
  }
  normalise(item,siteName)
  return item
}

export function conflictCopy(item: LibraryItem): LibraryItem {
  const copy = modifyItem(item,'restore')
  copy.id = util.generateRandomUUID()
  copy.title = libraryText((item.deleted ? '待确认删除 · ' : '冲突副本 · ') + item.title,200)
  copy.sync = { revision:0, dirty:false, conflict:true, hasFile:false }
  return copy
}

function reuseOriginal(item: LibraryItem, source?: LibraryFile): boolean {
  const file = item.file
  if (!file || file.local !== false || !source || source.local === false ||
    file.hash !== source.hash || file.size !== source.size) return false
  item.file = { name:file.name, size:file.size, hash:file.hash, pages:source.pages, text:source.text }
  return true
}

function merge(s: Session, rows: LibraryReply[], page?: LibraryPage, sent?: LibraryItem): void {
  const read = (key: string): string => s.readRequired(key)
  const changes = new Map<string,string>()
  const ids = page ? libraryIds(read) : []
  const added: string[] = []
  const sources = new Map<string,LibraryFile>()
  const wanted = new Set(rows.filter((row: LibraryReply) => row.kind === 'file').map((row: LibraryReply) => row.sha256))
  if (page && wanted.size) {
    for (const id of ids) {
      const file = readItem(read,id).file
      if (file && file.local !== false && wanted.has(file.hash)) sources.set(file.hash,file)
      if (sources.size === wanted.size) break
    }
  }
  for (const row of rows) {
    if (typeof row.id !== 'string' || !/^[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/.test(row.id) ||
      changes.has(prefix + row.id) || (sent && row.id !== sent.id)) throw new Error('Invalid reply')
    const mine = sent || ids.includes(row.id) ? readItem(read,row.id) : undefined
    let next = decoded(row,mine)
    if (next.file) reuseOriginal(next,sources.get(next.file.hash))
    if (mine) {
      const revision = mine.sync?.revision ?? 0
      if (row.revision < revision) continue
      const same = sameContent(mine,next)
      // An idempotent PUT can acknowledge an edit without allocating a new revision.
      if (row.revision === revision && (!sent || !same)) continue
      if (!same && pending(mine)) {
        if ((sent && sameContent(sent,next)) || (mine.deleted && revision === 0 && sameContent(modifyItem(mine,'restore'),next))) {
          // Preserve edits made while sending, including a deletion after the first response was lost.
          mine.sync = { revision:row.revision, dirty:true, conflict:false, hasFile:row.hasFile }
          next = mine
        } else {
          const copy = conflictCopy(mine)
          added.push(copy.id)
          changes.set(prefix + copy.id, JSON.stringify(copy))
        }
      }
    } else added.push(row.id)
    changes.set(prefix + row.id, JSON.stringify(next))
  }
  if (added.length) changes.set(indexKey, JSON.stringify(added.reverse().concat(page ? ids : libraryIds(read))))
  if (page) {
    const state = settings(read)
    state.cursor = page.next
    state.usedBytes = page.usedBytes
    state.limitBytes = page.limitBytes
    changes.set(settingsKey,JSON.stringify(state))
  }
  if (changes.size) persist(s,changes)
}

async function pull(s: Session, active: () => boolean): Promise<void> {
  while (true) {
    requireActive(active)
    let after = settings((key: string) => s.readRequired(key)).cursor
    const page = JSON.parse(await s.api('library/changes?after=' + after,'GET','',active)) as LibraryPage
    requireActive(active)
    if (!Array.isArray(page.items) || page.items.length > 100 || typeof page.more !== 'boolean' ||
      (!page.items.length && page.more) || !Number.isSafeInteger(page.usedBytes) || page.usedBytes < 0 ||
      !Number.isSafeInteger(page.limitBytes) || page.limitBytes < page.usedBytes) throw new Error('Invalid page')
    for (const row of page.items) {
      if (row.revision <= after) throw new Error('Invalid order')
      after = row.revision
    }
    if (after !== page.next) throw new Error('Invalid cursor')
    merge(s,page.items,page)
    if (!page.more) return
  }
}

export async function syncLibrary(s: Session, active: () => boolean): Promise<void> {
  const valid = guard(s,active)
  const read = (key: string): string => s.readRequired(key)
  await pull(s,valid)
  requireActive(valid)
  const state = settings(read)
  let remaining = state.limitBytes - state.usedBytes
  let problem = ''
  let sent = false
  const uploaded = new Set<string>()
  for (const files of [false,true]) {
    if (files && !state.originals) break
    // Keep only IDs while scanning. Documents can contain large local previews.
    for (const id of libraryIds(read).reverse()) {
      const item = readItem(read,id)
      if (item.file && item.sync?.hasFile) uploaded.add(item.file.hash)
      if (files ? !needsUpload(item) : !pending(item)) continue
      requireActive(valid)
      let raw: string
      try {
        if (files) {
          if (!item.file || !item.sync || pending(item)) continue
          const cost = uploaded.has(item.file.hash) ? 0 : item.file.size
          if (cost > remaining) throw new Error('HTTP 507')
          const bytes = await original(s,item.file,valid)
          requireActive(valid)
          if (read(prefix + item.id) !== JSON.stringify(item)) continue
          raw = await s.libraryUpload(item.id,item.sync.revision,bytes.buffer as ArrayBuffer,valid)
          remaining -= cost
        } else {
          if (!item.sync) {
            item.sync = { revision:0, dirty:true, conflict:false, hasFile:false }
            persist(s,new Map<string,string>().set(prefix + item.id,JSON.stringify(item)))
          }
          raw = await s.api('library/items/' + item.id,'PUT',JSON.stringify(edit(item,item.sync.revision)),valid)
        }
      } catch (e) {
        requireActive(valid)
        const reason = (e as Error).message
        if (!['HTTP 400','HTTP 409','HTTP 413','HTTP 422','HTTP 507'].includes(reason)) {
          if (e instanceof LibraryProblem) throw new LibraryProblem(reason)
          throw new Error(reason)
        }
        problem = reason
        continue
      }
      requireActive(valid)
      const reply = JSON.parse(raw) as LibraryReply
      if (files && !reply.hasFile) throw new Error('Missing attachment')
      merge(s,[reply],undefined,item)
      if (reply.hasFile) uploaded.add(reply.sha256)
      sent = true
    }
  }
  if (sent || problem) await pull(s,valid)
  requireActive(valid)
  if (problem) throw new Error(problem)
  const latest = settings(read)
  latest.lastSync = Date.now()
  persist(s,new Map<string,string>().set(settingsKey,JSON.stringify(latest)))
}

export function attachLibraryFile(s: Session, id: string, file: LibraryFile): void {
  const read = (key: string): string => s.readRequired(key)
  const item = readItem(read,id)
  if (item.deleted || item.file?.hash !== file.hash || item.file.size !== file.size) throw new LibraryProblem('资料已变化，请刷新')
  item.file = { name:item.file.name, size:file.size, hash:file.hash, pages:file.pages, text:file.text }
  const changes = new Map<string,string>().set(prefix + id,JSON.stringify(item))
  for (const other of libraryIds(read)) {
    if (other === id) continue
    const entry = readItem(read,other)
    if (reuseOriginal(entry,file)) changes.set(prefix + other,JSON.stringify(entry))
  }
  persist(s,changes)
}

export async function downloadLibrary(context: common.UIAbilityContext, s: Session, id: string, active: () => boolean): Promise<void> {
  const valid = guard(s,active)
  const item = readItem((key: string) => s.readRequired(key),id)
  if (!item.file || !item.sync?.hasFile || item.deleted || item.file.local !== false) throw new LibraryProblem('原件不可下载')
  const data = await s.libraryDownload(id,valid)
  requireActive(valid)
  const file = await receiveFile(context,s,item.file,data,valid)
  requireActive(valid)
  attachLibraryFile(s,id,file)
}
