import type { Session } from './Session'
import { TaskDoc } from './TaskData'
import { fresh, FriendDraft, roundDate, modes, genders, stamp } from './FriendsData'

interface Peer {
  avatarVersion?: string
  id: string
  publicId: string
  nickname: string
  gender: string
  authenticated: boolean
  showCollege?: boolean
  showGrade?: boolean
  showInterests?: boolean
  college?: string
  grade?: string
  interests?: string[]
  intro?: string
  weeklyAnswer?: string
  notes?: Record<string, string>
  portrait?: PublicTraits
}

interface PublicTraits {
  friendship?: Record<string, string[]>
  partner?: Record<string, string[]>
  interests?: string[]
}

export interface CommonActivity {
  id: string
  name: string
  time: string
}

interface ResultCard {
  matchId: string
  state: string
  resultMode: string
  decision: string
  decisionUntil: number
  reasons?: string[]
  scores?: Record<string, number>
  commonCount?: number
  relaxed?: boolean
  commonActivities?: CommonActivity[]
  peer: Peer
  weeklyQuestion: string
  sourceCategories?: string[]
  mySourceCategories?: string[]
}

interface CardList {
  items: ResultCard[]
}

export class FriendResultCard {
  id: string = ''
  peer: string = ''
  avatarVersion: string = ''
  name: string = ''
  matched: boolean = false
  selected: boolean = false
  deadline: number = 0
  until: string = ''
  scores: string = ''
  lines: string[] = []
  basis: string[] = []
}

interface Conversation {
  resultMode: string
  id: string
  peer: Peer
  unread: number
  friendship: string
  partner: string
  reasons?: string[]
  weeklyQuestion: string
  weeklyAnswer?: string
  commonActivities?: CommonActivity[]
  invitations?: Invitation[]
}

interface Invitation {
  id: string
  revision: number
  activity: string
  thread: string
  place: string
  at: number
  end: number
  state: string
  mine: boolean
}

interface Conversations {
  items: Conversation[]
}

export interface FriendInvite {
  activity: string
  at: number
  end: number
  place: string
  title: string
  editable: boolean
  importable: boolean
  id: string
  revision: number
  label: string
  respond: boolean
}

export interface FriendThread {
  openers: string[]
  activities: CommonActivity[]
  now: number
  invites: FriendInvite[]
  id: string
  peer: string
  avatarVersion: string
  name: string
  unread: number
  friendship: string
  partner: string
  lines: string[]
}

export interface FriendBlock {
  publicId: string
  nickname: string
}

interface Blocks {
  items: FriendBlock[]
}

function beijingDay(ms: number): string {
  return new Date(ms + 8 * 3600000).toISOString().slice(0,10)
}

export class FriendPlan {
  id: string
  activity: string
  revision: number = 0
  day: string
  begin: string = '15:00'
  finish: string = '16:30'
  place: string = ''

  constructor(id: string, activity: string, invite?: FriendInvite, now: number = Date.now()) {
    this.id = id
    this.activity = activity
    this.day = beijingDay(invite ? invite.at : now + 86400000)
    if (invite) {
      this.revision = invite.revision
      this.begin = stamp(invite.at).slice(-5)
      this.finish = stamp(invite.end).slice(-5)
      this.place = invite.place
    }
  }
}

function planTime(day: string, clock: string): number {
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(clock)) throw new Error('HTTP 400')
  return Date.parse(roundDate(day) + 'T' + clock + ':00+08:00')
}

export function validFriendPlan(draft: FriendPlan, now: number): boolean {
  try {
    const at = planTime(draft.day, draft.begin)
    const end = planTime(draft.day, draft.finish)
    const place = draft.place.trim()
    return at > now && end > at && !!place && place.length <= 100 && !place.includes('\0')
  } catch {
    return false
  }
}

interface Outgoing {
  clientId: string
  text: string
}

export interface FriendMessage {
  id: string
  thread: string
  at: number
  text: string
  clientId: string
  mine: boolean
}

interface Batch {
  messages: FriendMessage[]
  expired: FriendMessage[]
  more: boolean
}

export class FriendHistory {
  messages: FriendMessage[] = []
  pending?: Outgoing
}

interface Saved {
  ok: boolean
}

const sources: Record<string, string> = { 'profile': '个人介绍', 'questionnaire': '性格问答', 'interests': '兴趣爱好',
  'journal': '每日复盘', 'focus': '专注记录', 'tasks': '本地待办', 'activities': '搭子需求' }
const traits: Record<string, string> = { 'values': '价值观', 'communication': '沟通方式', 'socialPreference': '相处偏好',
  'activityGoals': '活动目的', 'pace': '生活节奏', 'interests': '兴趣' }

function uuid(value: string): string {
  if (typeof value !== 'string' || !/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(value)) throw new Error('Invalid id')
  return value
}

function identity(peer: Peer): string {
  if (peer.authenticated !== true || !peer.nickname || !['male','female'].includes(peer.gender)) throw new Error('HTTP 403')
  return peer.nickname + ' · ' + genders[peer.gender] + ' · 教务已认证'
}

function basis(keys?: string[]): string {
  return (keys ?? []).filter((key: string) => Object.keys(sources).includes(key)).map((key: string) => sources[key]).join('、') || '仅基本条件'
}

function resultCard(row: ResultCard, now: number, started: number): FriendResultCard {
  const c = new FriendResultCard()
  const p = row.peer
  c.id = uuid(row.matchId)
  c.peer = uuid(p.publicId)
  c.name = identity(p)
  c.avatarVersion = p.avatarVersion ?? ''
  c.selected = row.decision === 'accept'
  c.matched = row.state === 'matched'
  c.until = stamp(row.decisionUntil)
  c.deadline = started + row.decisionUntil - now
  c.lines = [modes[row.resultMode] + (row.relaxed ? ' · 双方允许放宽 · 补充推荐' : '')]
  if (p.grade && p.showGrade !== false) c.lines.push(p.grade)
  if (p.college && p.showCollege !== false) c.lines.push(p.college)
  if (p.intro) c.lines.push(p.intro)
  if (p.interests?.length && p.showInterests !== false) c.lines.push(p.interests.join(' · '))
  const labels: string[] = []
  for (const key of ['friendship', 'partner']) {
    const score = row.scores?.[key]
    if (score !== undefined && Number.isInteger(score)) labels.push((key === 'friendship' ? '同频 ' : '搭子 ') + score + ' 分')
  }
  c.scores = labels.join(' · ')
  c.lines = c.lines.concat((row.reasons ?? []).slice(0, 2))
  for (const activity of row.commonActivities ?? []) {
    c.lines.push(activity.name + ' · ' + activity.time)
    const note = p.notes?.[activity.id]
    if (typeof note === 'string' && note) c.lines.push(note)
  }
  for (const key of Object.keys(traits)) {
    const tags = key === 'interests' ? p.portrait?.interests : ['activityGoals','pace'].includes(key) ?
      p.portrait?.partner?.[key] : p.portrait?.friendship?.[key]
    if (Array.isArray(tags) && tags.length) c.lines.push(traits[key] + ' · ' + tags.join('、'))
  }
  if (p.weeklyAnswer) c.lines.push(row.weeklyQuestion, p.weeklyAnswer)
  c.basis = ['我 · ' + basis(row.mySourceCategories), '对方 · ' + basis(row.sourceCategories)]
  if (row.commonCount !== undefined && Number.isInteger(row.commonCount)) c.basis.unshift('共同回答 ' + row.commonCount + ' 题')
  return c
}

function openers(chat: Conversation): string[] {
  const tips: string[] = []
  const activity = chat.commonActivities?.[0]?.name
  if (activity) tips.push('你平时喜欢在哪里参加「' + activity + '」活动？')
  const interest = chat.peer.interests?.find((tag: string) => !!tag && tag !== activity)
  if (interest && chat.peer.showInterests !== false) tips.push('你是怎么喜欢上「' + interest + '」的？')
  const answer = chat.weeklyAnswer?.trim()
  if (answer) tips.push('看到你本周写的「' + answer.slice(0, 30) + (answer.length > 30 ? '…' : '') + '」，愿意多聊聊吗？')
  return tips.concat(['最近食堂有什么好吃的推荐吗？', '学校里你最喜欢哪个角落？', '如果明天放假，你想怎么过？']).slice(0, 3)
}

export class FriendSocialData {
  private s: Session
  private active: () => boolean

  constructor(s: Session, active: () => boolean) {
    this.s = s
    this.active = active
  }

  private guard(): void {
    if (!this.active()) throw new Error('Session changed')
  }

  private async verify(): Promise<number> {
    const status = await fresh(new FriendDraft('social', ''), (path: string, method: string) =>
      this.s.api(path, method), this.active)
    stamp(status.serverTime)
    if (status.paused !== false) throw new Error('HTTP 403')
    return status.serverTime
  }

  private async request(path: string, method: string = 'GET', body: string = ''): Promise<string> {
    this.guard()
    const raw = await this.s.api('friendship/' + path, method, body)
    this.guard()
    return raw
  }

  private async save(path: string, body: string, method: string = 'PUT'): Promise<void> {
    const result = JSON.parse(await this.request(path, method, body)) as Saved
    if (result.ok !== true) throw new Error('Action failed')
  }

  async cards(round: string): Promise<FriendResultCard[]> {
    const start = Date.now()
    const now = await this.verify()
    const list = JSON.parse(await this.request('rounds/' + roundDate(round) + '/candidates')) as CardList
    if (list.items.length > 3 || (list.items.length > 1 && list.items.some((r: ResultCard) => r.state === 'matched'))) {
      throw new Error('HTTP 409')
    }
    return list.items.filter((r: ResultCard) => r.state === 'matched' ||
      (r.state === 'ready' && r.decisionUntil > now && ['accept','pending'].includes(r.decision)))
      .map((r: ResultCard) => resultCard(r, now, start))
  }

  async seen(card: FriendResultCard): Promise<void> {
    if (card.matched || card.deadline <= Date.now()) return
    await this.save('matches/' + uuid(card.id) + '/seen', '{}', 'POST')
  }

  async choose(round: string, id: string, decision: string): Promise<void> {
    const card = (await this.cards(round)).find((c: FriendResultCard) => c.id === id)
    if (!card || card.matched || card.deadline <= Date.now() || decision !== (card.selected ? 'pending' : 'accept')) {
      throw new Error('HTTP 409')
    }
    await this.save('matches/' + id + '/decision', JSON.stringify({ decision: decision }))
  }

  async threads(): Promise<FriendThread[]> {
    const now = await this.verify()
    const list = JSON.parse(await this.request('conversations')) as Conversations
    return list.items.map((c: Conversation): FriendThread => {
      const lines: string[] = []
      if (c.weeklyAnswer) lines.push(c.weeklyQuestion, c.weeklyAnswer)
      const invites: FriendInvite[] = []
      for (const invite of c.invitations ?? []) {
        const activity = c.commonActivities?.find((a: CommonActivity) => a.id === invite.activity)
        if (activity && invite.thread === c.id) {
          const time = stamp(invite.at) + ' — ' + stamp(invite.end) + ' · ' + invite.place
          const label = '活动邀约 · ' + activity.name + ' · ' + (invite.state === 'accepted' ? '双方已确认' :
            invite.state === 'declined' ? '已拒绝' : invite.at <= now ? '已过期' : invite.mine ? '等待对方确认' : '待确认') +
            '\n' + time
          invites.push({ id: uuid(invite.id), revision: invite.revision, label: label,
            activity: activity.id, at: invite.at, end: invite.end, place: invite.place, title: activity.name + ' · ' + time,
            editable: ['pending','accepted'].includes(invite.state) && invite.at > now,
            importable: invite.state === 'accepted' && invite.end > now,
            respond: invite.state === 'pending' && invite.mine === false && invite.at > now })
        }
      }
      return { id: uuid(c.id), peer: uuid(c.peer.id), name: identity(c.peer), avatarVersion: c.peer.avatarVersion ?? '', unread: c.unread,
        activities: ['partner','combined'].includes(c.resultMode) ? c.commonActivities ?? [] : [], now: now,
        friendship: c.friendship, partner: c.partner, lines: lines, invites: invites, openers: openers(c) }
    })
  }

  async thread(id: string): Promise<FriendThread> {
    const c = (await this.threads()).find((row: FriendThread) => row.id === id)
    if (!c) throw new Error('HTTP 403')
    return c
  }

  async relate(id: string, action: string, kind: string = ''): Promise<void> {
    const c = await this.thread(id)
    const state = kind === 'friendship' ? c.friendship : c.partner
    if (action === 'close' && !kind) {
      await this.save('relationships/' + id, JSON.stringify({ action: action }))
    } else if (['friendship','partner'].includes(kind) && ((state === 'none' && action === 'request') ||
      (state === 'received' && ['accept','decline'].includes(action)))) {
      await this.save('relationships/' + id, JSON.stringify({ action: action, kind: kind }))
    } else throw new Error('HTTP 409')
  }

  async plan(thread: string, draft: FriendPlan): Promise<void> {
    if (!validFriendPlan(draft, 0)) throw new Error('HTTP 400')
    const at = planTime(draft.day, draft.begin)
    const end = planTime(draft.day, draft.finish)
    const place = draft.place.trim()
    const c = await this.thread(thread)
    if (at <= c.now || !c.activities.some((a: CommonActivity) => a.id === draft.activity)) throw new Error('HTTP 409')
    const id = uuid(draft.id)
    if (draft.revision === 0) {
      await this.save('invitations', JSON.stringify({ id: id, thread: thread, activity: draft.activity,
        at: at, end: end, place: place }), 'POST')
    } else {
      if (!c.invites.some((i: FriendInvite) => i.id === id && i.revision === draft.revision && i.editable &&
        i.activity === draft.activity)) throw new Error('HTTP 409')
      await this.save('invitations/' + id, JSON.stringify({ action: 'edit', revision: draft.revision,
        at: at, end: end, place: place }))
    }
  }

  async addTask(thread: string, invite: FriendInvite, epoch: number, id: string): Promise<boolean> {
    const c = await this.thread(thread)
    this.guard()
    const accepted = c.invites.find((i: FriendInvite) => i.id === invite.id && i.revision === invite.revision &&
      i.importable && i.title === invite.title && i.at === invite.at && i.end === invite.end)
    if (!accepted || this.s.taskEpoch !== epoch) throw new Error('HTTP 409')
    const origin = 'friend:' + accepted.id.toLowerCase()
    if (this.s.taskDocs.some((doc: TaskDoc) => doc.origin === origin)) return false
    const task = new TaskDoc()
    task.id = uuid(id)
    task.title = accepted.title
    task.date = beijingDay(accepted.at)
    task.origin = origin
    if (!this.s.saveTasks([task], epoch)) throw new Error('Task save')
    return true
  }

  async blocks(): Promise<FriendBlock[]> {
    await this.verify()
    const list = JSON.parse(await this.request('blocks')) as Blocks
    return list.items.map((p: FriendBlock): FriendBlock => {
      return { publicId: uuid(p.publicId), nickname: p.nickname }
    })
  }

  async unblock(peer: string): Promise<void> {
    if (!(await this.blocks()).some((p: FriendBlock) => p.publicId === peer)) throw new Error('HTTP 409')
    await this.save('blocks/' + peer, JSON.stringify({ blocked: false }))
  }

  async respond(thread: string, id: string, revision: number, action: string): Promise<void> {
    const c = await this.thread(thread)
    if (!['accept','decline'].includes(action) || !Number.isSafeInteger(revision) || revision < 1 ||
      !c.invites.some((i: FriendInvite) => i.id === id && i.respond && i.revision === revision)) throw new Error('HTTP 409')
    await this.save('invitations/' + id, JSON.stringify({ action: action, revision: revision }))
  }

  async feedback(id: string, rating: number, comment: string, met: boolean): Promise<void> {
    if (!Number.isInteger(rating) || rating < 1 || rating > 5) throw new Error('HTTP 400')
    await this.verify()
    await this.save('feedback', JSON.stringify({ matchId: uuid(id), rating: rating, comment: comment, met: met }), 'POST')
  }

  async safety(peer: string, action: string, reason: string, evidence: string = ''): Promise<void> {
    await this.verify()
    if (action === '拉黑') await this.save('blocks/' + uuid(peer), JSON.stringify({ blocked: true }))
    else if (action === '举报' && reason.trim()) {
      await this.save('reports', JSON.stringify({ peer: uuid(peer), reason: reason.trim(), evidence: evidence }), 'POST')
    } else throw new Error('HTTP 400')
  }

  local(id: string): FriendHistory {
    this.guard()
    const raw = this.s.readLocal('friendship.chat.' + uuid(id))
    if (!raw) return new FriendHistory()
    const history = JSON.parse(raw) as FriendHistory
    for (const msg of history.messages) {
      if (msg.thread !== id || !uuid(msg.id)) throw new Error('Wrong thread')
      stamp(msg.at)
    }
    return history
  }

  private persist(id: string, history: FriendHistory): void {
    this.guard()
    if (!this.s.saveLocal('friendship.chat.' + uuid(id), JSON.stringify(history))) throw new Error('Storage')
  }

  private append(msg: FriendMessage): void {
    uuid(msg.id)
    stamp(msg.at)
    const history = this.local(msg.thread)
    const old = history.messages.find((m: FriendMessage) => m.id === msg.id)
    if (!old) history.messages.push(msg)
    else if (old.mine !== msg.mine || (msg.clientId && (old.clientId !== msg.clientId || old.text !== msg.text))) {
      throw new Error('Conflict')
    }
    history.messages.sort((a: FriendMessage, b: FriendMessage) => a.at - b.at)
    if (msg.mine && history.pending?.clientId === msg.clientId) history.pending = undefined
    this.persist(msg.thread, history)
  }

  async send(id: string, text: string, client: string): Promise<void> {
    await this.thread(id)
    const history = this.local(id)
    const pending: Outgoing = history.pending ?? { text: text.trim(), clientId: uuid(client) }
    if (!pending.text || pending.text !== text.trim() || pending.text.includes('\0') || pending.text.length > 1000) {
      throw new Error('HTTP 409')
    }
    history.pending = pending
    this.persist(id, history)
    const body = JSON.stringify({ text: pending.text, clientId: uuid(pending.clientId) })
    const sent = JSON.parse(await this.request('conversations/' + id + '/messages', 'POST', body)) as FriendMessage
    if (sent.thread !== id || sent.clientId !== pending.clientId) throw new Error('Wrong receipt')
    this.append({ id: sent.id, at: sent.at, thread: id, clientId: pending.clientId, text: pending.text, mine: true })
  }

  async receive(): Promise<void> {
    const allowed = (await this.threads()).map((c: FriendThread) => c.id)
    let more = true
    while (more) {
      const batch = JSON.parse(await this.request('messages/pending')) as Batch
      const ids: string[] = []
      for (const msg of batch.messages.concat(batch.expired)) {
        if (!allowed.includes(msg.thread)) throw new Error('HTTP 403')
        const expired = batch.expired.includes(msg)
        if (!expired && (typeof msg.text !== 'string' || !msg.text.trim())) throw new Error('Invalid message')
        this.append({ id: msg.id, thread: msg.thread, at: msg.at, clientId: expired ? '' : uuid(msg.clientId),
          text: expired ? '此消息超过 72 小时未收取，已过期' : msg.text, mine: false })
        ids.push(msg.id)
      }
      if (!ids.length) return
      await this.save('messages/ack', JSON.stringify({ ids: ids }), 'POST')
      more = batch.more === true
    }
  }

  async markRead(id: string): Promise<void> {
    await this.thread(id)
    const last = this.local(id).messages.reverse().find((m: FriendMessage) => !m.mine && !!m.clientId)
    if (!last) throw new Error('HTTP 409')
    await this.save('relationships/' + id, JSON.stringify({ action: 'read', lastId: last.id }))
  }
}
