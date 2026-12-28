interface Content {
  id: string
  title: string
  body: string
  created: number
}

interface Notice extends Content {
  delivered?: boolean
  read: boolean
  deleted: boolean
  favorite: boolean
}

interface Activity extends Content {
  target?: string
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
  type: string
  target?: string
  delivered?: boolean
  local?: boolean
  important?: boolean
  deferred?: boolean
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
      admin: true, type: 'system', delivered: n.delivered, label: '管理员通知', read: n.read || !!states.get(key)?.read,
      receipt: n.read, favorite: n.favorite })
  }
  const labels: Record<string, string> = { 'share': '好物分享', 'experience': '经验与求助', 'friend': '同频交友' }
  for (const a of data.activities) {
    if (!['share', 'experience', 'friend'].includes(a.type)) continue
    const key = digest(a.type + '/activity:' + a.type + ':' + a.id)
    const state = states.get(key)
    if (state?.deleted) continue
    rows.push({ id: a.id, title: a.title, body: a.body, created: a.created, key: key,
      admin: false, type: a.type, target: a.target, label: labels[a.type], read: !!state?.read, receipt: false, favorite: !!state?.favorite })
  }
  return showMessages(rows,0)
}

export function filtered(rows: InboxRow[], tab: string, unread: boolean): InboxRow[] {
  return rows.filter((m: InboxRow) => (!unread || !m.read) &&
    (tab === '全部' || (tab === '收藏' && m.favorite) || tab === messageCategory(m.type)))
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
    if (row.local) continue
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

export const inboxTabs = ['全部','教务','校园','规划','AI','互动','系统','收藏']
export const inboxTypes: Record<string,string> = {
  'ai':'助手与主动建议','daily':'已订阅的 AI 日报','exam':'考试','grade':'成绩','course':'课程','sync':'教务同步',
  'task':'待办与目标','market':'闲置集市','friend':'同频交友','experience':'经验与求助','share':'好物分享',
  'event':'活动日历','system':'管理员通知','account':'账号状态','notice':'通知公告','lecture':'学术讲座',
  'abroad':'留学咨询','disclosure':'信息公开','job':'就业信息','fair':'专场招聘','internship':'实习信息','startup':'创新创业'
}

export function messageCategory(type: string): string {
  if (['notice','lecture','abroad','disclosure','job','internship','fair','startup','event'].includes(type)) return '校园'
  if (['course','exam','grade','sync'].includes(type)) return '教务'
  if (type === 'task') return '规划'
  if (['ai','daily'].includes(type)) return 'AI'
  if (['market','friend','experience','share','teams'].includes(type)) return '互动'
  return '系统'
}

interface Destination { page: string; param: string }

export function noticeTarget(row: InboxRow): Destination {
  const pages: Record<string,string> = {'friend':'同频交友','share':'好物分享','experience':'经验分享','market':'交易消息',
    'task':'待办清单','sync':'教务个人数据','course':'课程表','exam':'考试安排','grade':'查成绩','daily':'AI 日报','event':'活动日历'}
  const target = row.target ?? ''
  const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(target)
  if (uuid && row.type === 'share') return {page:'好物详情',param:target}
  if (uuid && row.type === 'experience') return {page:'经验详情',param:target}
  if (uuid && messageCategory(row.type) === '校园' && row.type !== 'event') return {page:'资讯正文',param:target}
  if (Object.keys(pages).includes(row.type)) return {page:pages[row.type],param:''}
  return {page:'',param:''}
}

export function showMessages(rows: InboxRow[], now: number): InboxRow[] {
  const known = new Set<string>()
  return rows.filter((row:InboxRow) => {
    if (!Number.isSafeInteger(row.created) || Math.abs(row.created) > 8640000000000000 || known.has(row.key)) return false
    known.add(row.key)
    return row.favorite || now-row.created < (row.important ? 365 : 90)*86400000
  }).sort((a:InboxRow,b:InboxRow) => b.created-a.created)
}

// 设备成功保存后才能确认送达，管理员阅读回执只在打开详情时提交。
export async function delivery(rows:InboxRow[], save:()=>boolean, send:Send, current:()=>boolean):Promise<boolean> {
  if (!current() || !save()) return false
  const ids = rows.filter((r:InboxRow) => r.admin && r.delivered === false).map((r:InboxRow) => r.id)
  for (let i=0; i<ids.length; i+=500) {
    if (!current()) return false
    const body:ChangeBody = {ids:ids.slice(i,i+500),action:'delivered'}
    await send('notices/state','POST',JSON.stringify(body))
  }
  return current()
}
