import { validateRoomBatch } from './RoomBoardData'
import { relationalStore } from '@kit.ArkData'
import { parseWeeks, SchoolRow, Batch, cardsFor, Week, Lesson, todayIndex, schoolDay, Card } from './Timetable'

export const cacheLimit = 500 * 1024 * 1024
const cacheDay = 86400000
const schoolPaths = ['schedule/snapshot', 'scores', 'exams', 'gpa', 'progress', 'profile', 'cet', 'innovation', 'rooms', 'jobs']

export function cacheModule(path: string): string {
  const route = path.split('?')[0]
  if (path.startsWith('school/') && schoolPaths.includes(path.slice(7))) return 'school'
  if (/^campus\/(articles(\/[^/]+)?|sources|job-options)$/.test(route)) return 'campus'
  if (/^shares(\/[^/]+)?$/.test(route)) return 'shares'
  if (/^experiences(\/me)?$/.test(route)) return 'experiences'
  if (route === 'market/items') return 'market'
  if (/^ai-daily\/(latest|subscription|favorites)$/.test(route)) return 'ai-daily'
  return ''
}

export function expiry(path: string, now: number): number {
  const route = path.split('?')[0]
  if (route === 'campus/job-options') {
    const date = new Date(now + 28800000)
    const n = date.getUTCDate()
    date.setUTCMonth(date.getUTCMonth() + 2, 0)
    date.setUTCDate(Math.min(n, date.getUTCDate()))
    return date.getTime() - 28800000
  }
  if (route === 'campus/sources') return now + 5000
  if (route.startsWith('campus/articles/')) return now + 3 * cacheDay
  if (route.startsWith('ai-daily/')) return now + cacheDay
  return now + 7 * cacheDay
}

interface Snapshot {
  weeks: Object[] | null
  version: string
}

export function snapshotTag(body: string): string {
  if (!body) return ''
  const data = JSON.parse(body) as Snapshot
  return /^[a-f0-9]{64}$/.test(data.version) ? data.version : ''
}

export function schoolResult(path: string, raw: string, previous: string): string {
  const section = path.slice(7)
  if (section === 'schedule/snapshot') {
    const data = JSON.parse(raw) as Snapshot
    if (data.weeks === null && previous && snapshotTag(previous) && data.version === snapshotTag(previous)) return previous
    if (!parseWeeks(raw).length && previous && parseWeeks(previous).length) throw new Error('Incomplete schedule')
  } else if (section === 'rooms') {
    const batch = JSON.parse(raw) as Batch | null
    if (!batch && previous) throw new Error('Missing rooms')
    validateRoomBatch(raw)
  } else {
    const rows = JSON.parse(raw) as SchoolRow[]
    if (!Array.isArray(rows)) throw new Error('Invalid section')
    if (section === 'scores' || section === 'gpa') cardsFor(section, rows, Date.now())
  }
  return raw
}

function courseRows(week: Week, firstDay: number): string[] {
  return week.lessons.filter((lesson: Lesson) => lesson.day >= firstDay)
    .map((lesson: Lesson) => JSON.stringify(lesson)).sort()
}

function gradeRows(body: string): string[] {
  return cardsFor('scores', JSON.parse(body) as SchoolRow[], Date.now())
    .filter((c: Card) => c.value !== '待公布').map((c: Card) => JSON.stringify([c.group,c.title,c.value])).sort()
}

export function changeTag(path: string, before: CacheEntry, raw: string): string {
  if (!before.body || before.body === raw) return before.tag
  const now = Date.now()
  if (path === 'school/scores') {
    if (JSON.stringify(gradeRows(before.body)) !== JSON.stringify(gradeRows(raw))) return String(now)
  } else if (path === 'school/schedule/snapshot') {
    const old = parseWeeks(before.body)
    const fresh = parseWeeks(raw)
    const index = todayIndex(fresh, now)
    if (index < 0 || todayIndex(old, now) < 0) return ''
    for (const week of fresh.slice(index, index + 2)) {
      const previous = old.find((w: Week) => w.term === week.term && w.number === week.number &&
        w.dates.length === 7 && w.dates.join() === week.dates.join())
      if (!previous) continue
      const start = week.number === fresh[index].number ? schoolDay(now) : 0
      if (JSON.stringify(courseRows(previous, start)) !== JSON.stringify(courseRows(week, start))) return String(now)
    }
  }
  return before.tag
}

export class CacheRow {
  module: string = ''
  pages: number = 0
  images: number = 0
}

export class CacheEntry {
  body: string = ''
  tag: string = ''
  received: string = ''
  created: number = 0
  photo?: Uint8Array
}

interface PhotoItem {
  id: string
  photo?: boolean
  photos?: string[]
  items?: PhotoItem[]
}

// The database is the encrypted S3 store. A cached page cannot authorize a picture by itself.
export class ContentCache {
  private store?: relationalStore.RdbStore
  private owner: string = ''
  private grants: Map<string, string[]> = new Map()
  private visits: Set<string> = new Set()
  epoch: number = 0
  schoolEpoch: number = 0

  attach(store: relationalStore.RdbStore): void {
    store.executeSync('CREATE TABLE IF NOT EXISTS content_cache (owner TEXT, path TEXT, module TEXT, created INTEGER, ' +
      'expires INTEGER, touched INTEGER, tag TEXT, body TEXT, photo BLOB, bytes INTEGER, PRIMARY KEY(owner,path))')
    this.store = store
  }

  select(owner: string): void {
    this.epoch++
    this.schoolEpoch++
    this.grants.clear()
    this.visits.clear()
    this.owner = owner
  }

  disconnected(): void {
    this.epoch++
    this.visits.clear()
    this.grants.clear()
  }

  preview(path: string): string {
    if (!this.visits.has(path)) return ''
    const saved = this.read(path)
    return saved.tag ? saved.body : ''
  }

  authorize(path: string, body: string): void {
    const module = cacheModule(path)
    this.visits.delete(path)
    this.visits.add(path)
    if (this.visits.size > 128) this.visits.delete(Array.from(this.visits.values())[0])
    if (!['shares','experiences','market'].includes(module)) return
    this.grants.delete(path)
    const data = JSON.parse(body) as PhotoItem
    const photos: string[] = []
    for (const item of data.items ?? [data]) {
      if (module === 'market' && item.photo) photos.push('market/photo/' + item.id)
      else if (module !== 'market' && Array.isArray(item.photos)) {
        for (const id of item.photos) photos.push(module + '/photos/' + id)
      }
    }
    this.grants.set(path, photos)
    if (this.grants.size > 128) this.grants.delete(Array.from(this.grants.keys())[0])
  }

  allows(path: string): boolean {
    return this.owner !== '' && Array.from(this.grants.values()).some((paths: string[]) => paths.includes(path))
  }

  changeTime(path: string): number {
    if (!this.store || !this.owner || cacheModule(path) !== 'school') return 0
    try {
      const result = this.store.querySqlSync('SELECT tag FROM content_cache WHERE owner=? AND path=?', [this.owner,path])
      try {
        const time = result.goToNextRow() ? Number(result.getString(0)) : 0
        const age = Date.now() - time
        return age >= 0 && age < 7 * cacheDay ? time : 0
      } finally { result.close() }
    } catch { return 0 }
  }

  currentDay(path: string): boolean {
    if (!this.store || !this.owner || cacheModule(path) !== 'school') return false
    const now = Date.now()
    const offset = 3 * 3600000
    const start = Math.floor((now + offset) / cacheDay) * cacheDay - offset
    try {
      const result = this.store.querySqlSync('SELECT 1 FROM content_cache WHERE owner=? AND path=? AND created BETWEEN ? AND ?',
        [this.owner, path, start, now])
      try { return result.goToNextRow() } finally { result.close() }
    } catch { return false }
  }

  read(path: string, image: boolean = false): CacheEntry {
    const entry = new CacheEntry()
    if (!this.store || !this.owner || (image && !this.allows(path))) return entry
    const now = Date.now()
    try {
      const result = this.store.querySqlSync('SELECT body,tag,created,photo FROM content_cache WHERE owner=? AND path=? AND created<=? AND expires>?',
        [this.owner,path,now,now])
      try {
        if (!result.goToNextRow()) return entry
        entry.created = result.getLong(2)
        if (image) entry.photo = result.getBlob(3)
        else {
          entry.body = result.getString(0)
          entry.tag = result.getString(1)
        }
      } finally { result.close() }
      this.store.executeSync('UPDATE content_cache SET touched=? WHERE owner=? AND path=?', [now,this.owner,path])
    } catch { return new CacheEntry() }
    return entry
  }

  write(path: string, body: string, tag: string, photo?: Uint8Array): boolean {
    const module = photo ? path.split('/')[0] : cacheModule(path)
    if (!this.store || !this.owner || !module || (photo && !this.allows(path))) return false
    const now = Date.now()
    const until = module === 'school' ? Number.MAX_SAFE_INTEGER : expiry(path, now)
    try {
      this.store.executeSync('INSERT OR REPLACE INTO content_cache(owner,path,module,created,expires,touched,tag,body,photo,bytes) ' +
        'VALUES(?,?,?,?,?,?,?,?,?,length(CAST(? AS BLOB)))', [this.owner,path,module,now,until,now,tag,body,photo ?? null,photo ?? body])
      if (module !== 'school') {
        this.store.executeSync('DELETE FROM content_cache WHERE expires<=?', [now])
        this.store.executeSync("DELETE FROM content_cache WHERE rowid IN (SELECT id FROM (SELECT rowid id, " +
          "sum(bytes) OVER (ORDER BY touched DESC,rowid DESC) used FROM content_cache WHERE module<>'school') WHERE used>?)", [cacheLimit])
      }
      return true
    } catch { return false }
  }

  changed(module: string): void {
    this.epoch++
    this.visits.forEach((path: string) => {
      if (cacheModule(path) === module) {
        this.visits.delete(path)
        this.grants.delete(path)
      }
    })
    try {
      this.store?.executeSync('DELETE FROM content_cache WHERE owner=? AND module=? AND photo IS NULL', [this.owner,module])
    } catch { this.clear(module) }
  }

  clear(module: string = ''): boolean {
    if (module === 'school') this.schoolEpoch++
    else this.disconnected()
    if (!this.store || !this.owner) return false
    try {
      if (module) this.store.executeSync('DELETE FROM content_cache WHERE owner=? AND module=?', [this.owner,module])
      else this.store.executeSync("DELETE FROM content_cache WHERE owner=? AND module<>'school'", [this.owner])
      return true
    } catch { return false }
  }

  stats(): CacheRow[] {
    const rows: CacheRow[] = []
    if (!this.store || !this.owner) return rows
    const result = this.store.querySqlSync('SELECT module,sum(CASE WHEN photo IS NULL THEN bytes ELSE 0 END), ' +
      'sum(CASE WHEN photo IS NULL THEN 0 ELSE bytes END) FROM content_cache WHERE owner=? GROUP BY module ORDER BY sum(bytes) DESC', [this.owner])
    try {
      while (result.goToNextRow()) {
        rows.push({module: result.getString(0), pages: result.getLong(1), images: result.getLong(2)})
      }
    } finally { result.close() }
    return rows
  }
}
