// Same-tab view previews are read-only. Network reads require a fresh response or authorized match.
export const MAX_BYTES = 500 * 1024 * 1024
export const moduleKey = (path:string) => /^\/campus\/events(?:[/?]|$)/.test(path)
  ? 'campus/events' : path.split('?')[0].split('/')[1]
const day = 86400000
export function expiresAt(path: string, start: number) {
  const route = path.split('?')[0]
  if (route === '/campus/sources') return start + 5000
  if (route === '/campus/job-options') {
    const offset = 8 * 3600000
    const d = new Date(start + offset)
    const last = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth()+2, 0)).getUTCDate()
    return d.setUTCMonth(d.getUTCMonth()+1, Math.min(last,d.getUTCDate())) - offset
  }
  if (route.startsWith('/campus/articles/')) return start + 3 * day
  if (route.startsWith('/ai-daily/') || route === '/school/rooms') return start + day
  return start + 7 * day
}

type Entry = {tag: string; data: unknown; size: number; created: number; until: number; displayed?: boolean}
export class BrowseCache {
  private items = new Map<string, Entry>()
  private limit: number
  bytes = 0
  constructor(limit = MAX_BYTES) {
    this.limit = limit
  }
  private remove(path: string) {
    this.bytes -= this.items.get(path)?.size ?? 0
    this.items.delete(path)
  }
  get(path: string, now = Date.now()) {
    const entry = this.items.get(path)
    if (!entry) return
    if (entry.until <= now || entry.created > now) {
      this.remove(path)
      return
    }
    this.items.delete(path)
    this.items.set(path,entry)
    return entry
  }
  put(path: string, tag: string, data: unknown, size: number, created = Date.now()) {
    this.remove(path)
    if (!Number.isSafeInteger(size) || size <= 0 || size > this.limit) return
    for (const [key, item] of this.items) if (item.until <= created) this.remove(key)
    for (const key of this.items.keys()) {
      if (this.bytes + size <= this.limit && this.items.size < 2048) break
      this.remove(key)
    }
    this.items.set(path,{tag, data, size, created, until: expiresAt(path,created)})
    this.bytes += size
  }
  purge(path: string) {
    const module = moduleKey(path)
    for (const key of this.items.keys()) if (moduleKey(key) === module) this.remove(key)
  }
  clear() {
    this.items.clear()
    this.bytes = 0
  }
}
