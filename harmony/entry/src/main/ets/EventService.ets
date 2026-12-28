import { Session } from './Session'
import { EventPage, Mark, Choice, choices, fetchEvents, rangeQuery, beijingMinute, mergeMarks, updateMark, markBody } from './EventData'

interface Saved {
  sync: boolean
  items: Mark[]
}

const key = 'event-marks'
const root = 'campus/events'

export function saved(s: Session): Saved {
  const raw = s.rows(key)[0] || s.readLocal(key)
  return raw ? JSON.parse(raw) as Saved : { sync: false, items: [] }
}

function store(s: Session, state: Saved): void {
  const raw = JSON.stringify(state)
  if (!s.saveLocal(key, raw)) throw new Error('Local save')
  s.replace(key, [raw])
}

function guarded(s: Session): (path: string, body?: string) => Promise<string> {
  const owner = s.account
  return async (path: string, body: string = ''): Promise<string> => {
    if (!owner || owner !== s.account || s.demo || !s.signedIn) throw new Error('HTTP 401')
    const raw = await s.api(path, body ? 'POST' : 'GET', body)
    if (owner !== s.account) throw new Error('Session changed')
    return raw
  }
}

export async function refreshEvents(s: Session, query: string, home: boolean, history: boolean): Promise<EventPage> {
  const owner = s.account
  const request = guarded(s)
  const state = saved(s)
  if (owner && !s.demo && !s.rows(key).length) s.replace(key, [JSON.stringify(state)])
  if (state.sync) {
    const remote = JSON.parse(await request(root + '/marks')) as Saved
    if (!Array.isArray(remote.items)) throw new Error('Invalid marks')
    if (s.account !== owner) throw new Error('Session changed')
    if (JSON.stringify(saved(s)) === JSON.stringify(state) && JSON.stringify(remote.items) !== JSON.stringify(state.items)) {
      state.items = remote.items
      store(s, state)
    }
  }
  return fetchEvents(request, query, saved(s).items, home, history)
}

export async function setSync(s: Session, enable: boolean): Promise<void> {
  const owner = s.account
  if (!owner || s.demo) return
  const state = saved(s)
  const request = guarded(s)
  if (enable) {
    const remote = JSON.parse(await request(root + '/marks')) as Saved
    state.items = mergeMarks(state.items, remote.items)
    for (const m of state.items) {
      if (!remote.items.some((r: Mark) => r.id === m.id && r.session === m.session &&
        r.followed === m.followed && r.registered === m.registered)) {
        await request(root, markBody(m))
      }
    }
  }
  if (owner !== s.account) return
  store(s, { sync: enable, items: state.items })
}

export async function setMark(s: Session, mark: Mark): Promise<void> {
  const owner = s.account
  if (!owner || s.demo) return
  const state = saved(s)
  if (state.sync) await guarded(s)(root, markBody(mark))
  if (owner !== s.account) return
  store(s, { sync: state.sync, items: updateMark(state.items, mark) })
}

export async function loadEventCard(s: Session): Promise<void> {
  const owner = s.account
  if (s.demo || !owner || !s.signedIn) return
  s.replace('活动日历', [])
  const pending = s.changes['活动日历']
  try {
    const now = beijingMinute(Date.now())
    const page = await refreshEvents(s, rangeQuery(now.slice(0, 10), false), true, false)
    if (owner !== s.account || pending !== s.changes['活动日历']) return
    const item = choices(page, saved(s).items, now).find((c: Choice) => c.primary && !c.folded)
    if (item) {
      const title = item.event.title.replace(/\|/g, '｜')
      const stamp = item.slot.start.slice(5, 16).replace('T', ' ')
      s.replace('活动日历', [title + '|' + stamp])
    }
  } catch {
    // No unverified recommendation when the current identity or page cannot be confirmed.
  }
}
