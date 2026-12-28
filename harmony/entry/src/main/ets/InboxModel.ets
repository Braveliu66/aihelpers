interface Content {
  id: string
  title: string
  body: string
  created: number
}

interface Notice extends Content {
  read: boolean
  deleted: boolean
  favorite: boolean
}

interface Activity extends Content {
  type: string
}

interface Notices {
  items: Notice[]
  activities: Activity[]
  targeting: boolean
}

interface Flag {
  key: string
  read: boolean
  deleted: boolean
  favorite: boolean
}

interface Flags {
  items: Flag[]
}

export interface InboxRow extends Content {
  admin: boolean
  label: string
  key: string
  read: boolean
  receipt: boolean
  favorite: boolean
}

export interface InboxSnapshot {
  rows: InboxRow[]
  targeting: boolean
}

export interface Change {
  path: string
  body: ChangeBody
}

interface ChangeBody {
  ids?: string[]
  keys?: string[]
  action: string
}

type Digest = (value: string) => string
type Send = (path: string, method: string, body: string) => Promise<string>

// Keep Android's type/id format. A list mark never implies an administrator receipt.
export function messages(data: Notices, flags: Flag[], digest: Digest): InboxRow[] {
  const states = new Map<string, Flag>()
  for (const flag of flags) states.set(flag.key, flag)
  const rows: InboxRow[] = []
  for (const n of data.items) {
    if (n.deleted) continue
    const key = digest('system/notice:' + n.id)
    rows.push({ id: n.id, title: n.title, body: n.body, created: n.created, key: key,
      admin: true, label: '管理员通知', read: n.read || !!states.get(key)?.read,
      receipt: n.read, favorite: n.favorite })
  }
  const labels: Record<string, string> = { 'share': '好物分享', 'experience': '经验与求助', 'friend': '同频交友' }
  for (const a of data.activities) {
    if (!['share', 'experience', 'friend'].includes(a.type)) continue
    const key = digest(a.type + '/activity:' + a.type + ':' + a.id)
    const state = states.get(key)
    if (state?.deleted) continue
    rows.push({ id: a.id, title: a.title, body: a.body, created: a.created, key: key,
      admin: false, label: labels[a.type], read: !!state?.read, receipt: false, favorite: !!state?.favorite })
  }
  return rows.sort((a: InboxRow, b: InboxRow) => b.created - a.created)
}

export function filtered(rows: InboxRow[], tab: string, unread: boolean): InboxRow[] {
  return rows.filter((m: InboxRow) => (!unread || !m.read) &&
    (tab === '全部' || (tab === '收藏' && m.favorite) || tab === (m.admin ? '系统' : '互动')))
}

export function changes(rows: InboxRow[], action: string): Change[] {
  if (!rows.length && (action === 'targeting-on' || action === 'targeting-off')) {
    return [{ path: 'notices/state', body: { ids: [], action: action } }]
  }
  if (!['read', 'mark', 'favorite', 'unfavorite', 'delete'].includes(action) ||
    (action === 'read' && rows.length !== 1)) throw new Error('Unsupported action')
  const ids: string[] = []
  const keys: string[] = []
  for (const row of rows) {
    if (action === 'mark' && row.read) continue
    if (row.admin && action !== 'mark') ids.push(row.id)
    else keys.push(row.key)
  }
  const requests: Change[] = []
  for (let i = 0; i < ids.length; i += 500) {
    requests.push({ path: 'notices/state', body: { ids: ids.slice(i, i + 500), action: action } })
  }
  for (let i = 0; i < keys.length; i += 500) {
    requests.push({ path: 'message-states', body: { keys: keys.slice(i, i + 500), action: action === 'mark' ? 'read' : action } })
  }
  return requests
}

export async function syncInbox(requests: Change[], send: Send, active: () => boolean, digest: Digest): Promise<InboxSnapshot> {
  for (const request of requests) {
    if (!active()) throw new Error('Session changed')
    await send(request.path, 'POST', JSON.stringify(request.body))
  }
  if (!active()) throw new Error('Session changed')
  const notices = JSON.parse(await send('notices', 'GET', '')) as Notices
  if (!active()) throw new Error('Session changed')
  const flags = JSON.parse(await send('message-states', 'GET', '')) as Flags
  if (!active()) throw new Error('Session changed')
  return { targeting: notices.targeting, rows: messages(notices, flags.items, digest) }
}
