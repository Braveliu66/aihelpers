export const textLimit = 256 * 1024

export interface LibraryFile {
  name: string
  size: number
  hash: string
  text: string
  pages: number
  local?: boolean
}

export function checkSource(name: string, size: number): void {
  if (!name.trim() || name === '.' || name === '..' || Array.from(name).length > 255 ||
    /[\\/\u0000]/.test(name)) throw new Error('文件名无效，请改名后重试，最多 255 字')
  if (!Number.isInteger(size) || size <= 0) throw new Error('不能导入空文件')
  if (size > 32 * 1024 * 1024) throw new Error('单个文件不能超过 32 MiB')
}

function checkFile(item: LibraryItem): void {
  const file = item.file
  if (item.kind !== 'file' && !file) return
  if (item.kind !== 'file' || !file || !/^[a-f0-9]{64}$/.test(file.hash) ||
    typeof file.text !== 'string' || file.text.length > textLimit || !Number.isInteger(file.pages) ||
    file.pages < 0 || (file.local === false && (file.text || file.pages))) throw new Error('文件信息无效')
  checkSource(file.name, file.size)
}

export interface LibraryItem {
  id: string
  kind: string
  title: string
  tags: string
  note: string
  url: string
  favorite: boolean
  deleted: boolean
  file?: LibraryFile
  sync?: LibraryVersion
}

export interface LibraryVersion {
  revision: number
  dirty: boolean
  conflict: boolean
  hasFile: boolean
}

export const indexKey = 'library.index.v1'
export const prefix = 'library.item.'
export type Reader = (key: string) => string
type Writer = (key: string, value: string, secondKey: string, secondValue: string) => boolean

// The service counts Unicode code points. Never cut a surrogate pair in a generated title.
export function libraryText(value: string, max: number): string {
  return value.length <= max ? value : Array.from(value).slice(0,max).join('')
}

export function normalise(source: LibraryItem, host: (address: string) => string): LibraryItem {
  const address = source.kind === 'link' ? source.url.trim() : ''
  let fallback = libraryText(source.note.trimStart().split(/\r\n?|\n/)[0],60)
  if (source.kind === 'link') {
    const invalid = '请使用完整的 HTTP 或 HTTPS 链接，网址不能包含账号或密码'
    const authority = /^https?:\/\/([^/?#]+)/i.exec(address)?.[1]
    if (!authority || authority.includes('@') || /[\s\\]/.test(address) || Array.from(address).length > 2048) throw new Error(invalid)
    try {
      fallback = host(address)
    } catch {
      throw new Error(invalid)
    }
    if (!fallback) throw new Error(invalid)
  }
  checkFile(source)
  if (source.file) fallback = libraryText(source.file.name,200)
  const title = source.title.trim() || fallback
  if (!title) throw new Error('请填写标题或笔记正文')
  if (Array.from(title).length > 200 || Array.from(source.tags).length > 300 || Array.from(source.note).length > 32000) {
    throw new Error('标题、标签和正文最多分别为 200、300 和 32000 字')
  }
  if ([title, address, source.tags, source.note].some((v: string) => v.includes('\u0000'))) throw new Error('请移除无效字符')
  const result: LibraryItem = { id: source.id, kind: source.kind, title: title, tags: source.tags.trim(), note: source.note,
    url: address, favorite: source.favorite, deleted: source.deleted }
  if (source.file) result.file = source.file
  return result
}

export function modifyItem(item: LibraryItem, action: string): LibraryItem {
  const result: LibraryItem = { id: item.id, kind: item.kind, title: item.title, tags: item.tags, note: item.note, url: item.url,
    favorite: action === 'favorite' ? !item.favorite : item.favorite,
    deleted: action === 'trash' || (item.deleted && action !== 'restore') }
  if (item.file) result.file = item.file
  return result
}

export function searchLibrary(items: LibraryItem[], query: string, tab: string): LibraryItem[] {
  const terms = query.trim().toLowerCase().split(/\s+/)
  return items.filter((item: LibraryItem) => {
    if (item.deleted !== (tab === '回收站') || (tab === '收藏' && !item.favorite) || (tab === '待确认' && !item.sync?.conflict) ||
      (tab === '文件' && !item.file) || (tab === '笔记' && item.kind !== 'note') || (tab === '链接' && item.kind !== 'link')) return false
    if (!terms[0]) return true
    const text = [item.title, item.tags, item.url, item.note, item.file?.name || '', item.file?.text || ''].join('\n').toLowerCase()
    return terms.every((word: string) => text.includes(word))
  })
}

export function snippet(item: LibraryItem, query: string): string {
  let text = item.note || item.url || item.file?.name || ''
  if (item.file && query.trim()) {
    const body = item.file.text.toLowerCase()
    if (query.trim().toLowerCase().split(/\s+/).some((word: string) => body.includes(word))) text = item.file.text
  }
  const lower = text.toLowerCase()
  const term = query.toLowerCase().trim().split(/\s+/).find((word: string) => lower.includes(word))
  const at = term ? lower.indexOf(term) : 0
  return text.slice(Math.max(0, at - 32), at + 84).replace(/[\r\n]+/g, ' ').trim()
}

export function libraryIds(read: Reader): string[] {
  const ids = JSON.parse(read(indexKey) || '[]') as string[]
  if (!Array.isArray(ids) || ids.length !== new Set(ids).size) throw new Error('Invalid index')
  return ids
}

export function readItem(read: Reader, id: string): LibraryItem {
  if (!/^[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/i.test(id)) throw new Error('Invalid ID')
  const item = JSON.parse(read(prefix + id)) as LibraryItem
  if (item.id !== id || !['note', 'link', 'file'].includes(item.kind) || typeof item.deleted !== 'boolean' ||
    typeof item.favorite !== 'boolean' || [item.title, item.tags, item.note, item.url].some((v: string) =>
      typeof v !== 'string')) throw new Error('Invalid item')
  const v = item.sync
  if (v !== undefined && (!v || !Number.isSafeInteger(v.revision) || v.revision < 0 ||
    typeof v.hasFile !== 'boolean' || typeof v.dirty !== 'boolean' || typeof v.conflict !== 'boolean')) {
    throw new Error('Invalid version')
  }
  checkFile(item)
  return item
}

export function loadLibrary(read: Reader): LibraryItem[] {
  return libraryIds(read).map((id: string) => readItem(read, id))
}

// One local database statement updates the newest-first index and the changed record.
export function saveItem(items: LibraryItem[], item: LibraryItem, read: Reader, write: Writer, acceptCopy: boolean = false): LibraryItem[] {
  checkFile(item)
  const previous = items.find((v: LibraryItem) => v.id === item.id)
  const version = previous?.sync
  if (!item.deleted && !item.sync?.conflict && !version?.conflict &&
    (!previous || previous.url !== item.url || previous.file?.hash !== item.file?.hash) &&
    items.some((other: LibraryItem) => !other.deleted && other.id !== item.id &&
    ((item.file && other.file?.hash === item.file.hash) || (item.kind === 'link' && item.url === other.url)))) {
    throw new Error('资料已在知识库里，可直接搜索打开')
  }
  const key = prefix + item.id
  if ((read(indexKey) || '[]') !== JSON.stringify(items.map((v: LibraryItem) => v.id)) ||
    read(key) !== (previous ? JSON.stringify(previous) : '')) throw new Error('资料已经更新，请重新打开后编辑')
  if (version) {
    const conflict = version.conflict && !acceptCopy
    item.sync = { revision: version.revision, dirty: !conflict, conflict: conflict, hasFile: version.hasFile }
  }
  const next = [item].concat(items.filter((v: LibraryItem) => v.id !== item.id))
  if (!write(indexKey, JSON.stringify(next.map((v: LibraryItem) => v.id)), key, JSON.stringify(item))) {
    throw new Error('本机保存失败，请重试')
  }
  return next
}
