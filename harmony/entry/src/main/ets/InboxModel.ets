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
  pendingMarket?: string[]
  friendCursor?: number
}

export interface InboxSources {
  market: boolean
  experience: boolean
  friendship: boolean
  pendingMarket: string[]
  friendCursor: number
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

interface TeamAlert { id: number; label: string; room: string }
interface TeamAlerts { items: TeamAlert[] }

const roomId = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const teamEvents = ['队伍安排已更新，请核对待办','招募审核通过','招募已退回','队伍已下架','收到入队申请','申请已撤回',
  '入队申请已通过','队伍已满员','已转候补','新队友已加入','入队申请未通过','已退出队伍','已被移出队伍','成员离队，请查看候补',
  '有空位，等待审批','请确认接任队长','队长已变更','招募已结束','队伍已解散，请处理关联待办','已停止招募','队长更新了公告',
  '群聊有新消息','有人回复了留言']

// 只接收事件类型和队伍编号，不从提醒中展示招募、申请或聊天正文。
function teamRows(events: TeamAlert[], flags: Flag[], digest: Digest, previous: InboxRow[]): InboxRow[] {
  const rows: InboxRow[] = []
  const now = Date.now()
  const states = new Map<string,Flag>()
  const known = new Map<string,number>()
  for (const f of flags) states.set(f.key,f)
  for (const m of previous) if (m.type === 'teams') known.set(m.key,m.created)
  for (const event of events) {
    if (!Number.isSafeInteger(event.id) || event.id <= 0 || typeof event.room !== 'string' || !roomId.test(event.room)) continue
    const id = 'teams:' + event.id
    const key = digest('teams/' + id)
    const state = states.get(key)
    if (state?.deleted) continue
    rows.push({id:id, type:'teams', key:key, label:'临时组队', target:event.room, created:known.get(key) ?? now,
      title:teamEvents.includes(event.label) ? event.label : '组队有新动态', body:'进入临时组队查看最新状态。',
      admin:false, read:!!state?.read, receipt:false, favorite:!!state?.favorite})
  }
  return rows
}

interface ExperienceAlert { id:string; post:string; kind:string; seen:boolean }
interface ExperienceAlerts { messages:ExperienceAlert[] }
interface SaleAlert {
  id:string; state:string; mode:string; blocked:boolean; selling:boolean; ended:string; reservedHere:boolean
  unread:number; lastId:string; lastAt:number
}
interface SaleAlerts { threads:SaleAlert[] }
interface FriendAlert { id:number; type:string }
interface FriendAlerts { events:FriendAlert[]; cursor:number; more:boolean }
const friendLabels:Record<string,string> = {
  'match':'本周匹配揭晓','mutual':'双向认识成功','message':'聊天消息','invitation':'活动邀约与确认','expiry':'匹配确认即将到期',
  'relationship':'好友与搭子关系有更新'
}

// 集市、经验的首次查询会初始化资料。只补查本人已进入的模块，不取正文或发送业务回执。
async function interactions(state:InboxSnapshot,source:InboxSources,send:Send,active:()=>boolean,digest:Digest,
  flags:Flag[],previous:InboxRow[]):Promise<void> {
  const known = new Map<string,InboxRow>()
  previous.forEach((m:InboxRow) => known.set(m.id,m))
  const marks = new Map<string,Flag>()
  flags.forEach((f:Flag) => marks.set(f.key,f))
  const now = Date.now()
  const add = (type:string,id:string,title:string,target:string='',seen:boolean=false,created:number=now):void => {
    const key = digest(type+'/'+id)
    const flag = marks.get(key)
    if (flag?.deleted) return
    const label = inboxTypes[type]
    state.rows.push({type:type,id:id,key:key,label:label,title:title,body:'请进入'+label+'查看详情。',target:target,
      created:known.get(id)?.created ?? created,admin:false,read:seen || !!flag?.read,receipt:false,favorite:!!flag?.favorite})
  }
  const get = async (path:string):Promise<Object | undefined> => {
    if (!active()) throw new Error('Session changed')
    try { return JSON.parse(await send(path,'GET','')) as Object }
    catch (e) {
      if ((e as Error).message === 'HTTP 401') throw new Error('HTTP 401')
      return undefined
    }
  }
  if (source.experience) {
    const data = await get('experiences/me') as ExperienceAlerts
    if (data && Array.isArray(data.messages)) for (const m of data.messages) {
      if (!m || !roomId.test(m.id) || !roomId.test(m.post) || typeof m.seen !== 'boolean') continue
      const title = m.kind === 'answer' ? '收到新回答' : m.kind === 'accepted' ? '回答已被采纳' : '收到评论或回复'
      add('experience','exp:'+m.id,title,m.post,m.seen)
    }
  }
  if (source.market) {
    const data = await get('market/inbox') as SaleAlerts
    const pending:string[] = []
    if (data && Array.isArray(data.threads)) for (const t of data.threads) {
      if (!t || !roomId.test(t.id) || t.mode !== 'normal' || t.blocked !== false || !['pending','accepted'].includes(t.state)) continue
      if (t.state === 'pending') pending.push(t.id)
      const prefix = 'market:'+t.id+':'
      if (Number.isSafeInteger(t.unread) && t.unread > 0 && roomId.test(t.lastId) && Number.isSafeInteger(t.lastAt)) {
        add('market',prefix+t.lastId,'闲置集市有新消息',t.id,false,t.lastAt)
      }
      const approved = t.state === 'accepted' && (source.pendingMarket.includes(t.id) || known.has(prefix+'联系申请已通过'))
      const title = t.ended === 'sold' ? '商品已售出' : t.ended === 'withdraw' ? '商品已下架' :
        t.reservedHere ? '商品已为你预留' : t.state === 'pending' && t.selling ? '收到联系申请' : approved ? '联系申请已通过' : ''
      if (title) add('market',prefix+title,title,t.id)
    }
    state.pendingMarket = pending
  }
  if (Number.isSafeInteger(source.friendCursor) && source.friendCursor >= 0) state.friendCursor = source.friendCursor
  if (source.friendship && state.friendCursor !== undefined) {
    let after = source.friendCursor
    const first = state.rows.length
    while (true) {
      const data = await get('friendship/sync?after='+after) as FriendAlerts
      if (!data || !Array.isArray(data.events) || !Number.isSafeInteger(data.cursor) || data.cursor < after ||
        (data.more && data.cursor === after)) {
        state.rows.length = first
        return
      }
      if (after === source.friendCursor) {
        for (const m of previous) if (m.type === 'friend' && /^friend:\d+$/.test(m.id)) add('friend',m.id,m.title)
      }
      for (const e of data.events) {
        if (e && Number.isSafeInteger(e.id) && e.id > after && e.id <= data.cursor && Object.keys(friendLabels).includes(e.type)) {
          add('friend','friend:'+e.id,friendLabels[e.type])
        }
      }
      after = data.cursor
      if (!data.more) break
    }
    state.friendCursor = after
  }
}

export async function syncInbox(requests: Change[], send: Send, active: () => boolean, digest: Digest,
  previous: InboxRow[] = [],source?:InboxSources): Promise<InboxSnapshot> {
  for (const request of requests) {
    if (!active()) throw new Error('Session changed')
    await send(request.path, 'POST', JSON.stringify(request.body))
  }
  if (!active()) throw new Error('Session changed')
  const notices = JSON.parse(await send('notices', 'GET', '')) as Notices
  if (!active()) throw new Error('Session changed')
  const flags = JSON.parse(await send('message-states', 'GET', '')) as Flags
  if (!active()) throw new Error('Session changed')
  const rows = messages(notices, flags.items, digest)
  let alerts: TeamAlert[] = []
  try {
    alerts = (JSON.parse(await send('teams?view=alerts','GET','')) as TeamAlerts).items
  } catch (e) {
    // 组队开关关闭、资格失效或此单项暂不可达时，不复用旧提醒，也不影响其他消息。
    if ((e as Error).message === 'HTTP 401') throw new Error('HTTP 401')
  }
  if (!active()) throw new Error('Session changed')
  const teams = Array.isArray(alerts) ? teamRows(alerts,flags.items,digest,previous) : []
  const state:InboxSnapshot = {targeting:notices.targeting,rows:rows.concat(teams)}
  if (source) await interactions(state,source,send,active,digest,flags.items,previous)
  if (!active()) throw new Error('Session changed')
  state.rows = showMessages(state.rows,0)
  return state
}

export const inboxTabs = ['全部','教务','校园','规划','AI','互动','系统','收藏']
export const inboxTypes: Record<string,string> = {
  'ai':'助手与主动建议','daily':'已订阅的 AI 日报','exam':'考试','grade':'成绩','course':'课程','sync':'教务同步',
  'task':'待办与目标','teams':'临时组队','market':'闲置集市','friend':'同频交友','experience':'经验与求助','share':'好物分享',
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
  const uuid = roomId.test(target)
  if (uuid && row.type === 'teams') return {page:'临时组队',param:target}
  if (uuid && row.type === 'market') return {page:'交易消息',param:target}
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
