import { Session } from './Session'
import { TaskDoc } from './TaskData'

export const teamLabels: Record<string, string[]> = {
  '比赛': ['赛事','需要的角色','参赛经验','目标'],
  '课设': ['课程','分工','协作方式','专业'],
  '运动': ['项目','区域','水平','强度','装备'],
  '拼车': ['出发区域','目的区域','行李','出发时间弹性']
}

export interface TeamInfo {
  kind: string
  fields: string[]
  custom: string
  note: string
  capacity: number
  deadline: number
  start: number
  end: number
}

export interface TeamName {
  nickname: string
  orgId?: string
  orgVerified?: boolean
  avatarVersion?: string
}

export interface TeamMember extends TeamName {
  id: string
  confirmed: boolean
  leader: boolean
  college: string
  grade: string
  experience: string
  role: string
  note: string
}

export interface TeamPost {
  seq: number
  name: string
  byline?: TeamName
  created: number
  own: boolean
  body: string
  reply?: number
}

export interface TeamRow extends TeamInfo {
  id: string
  title: string
  count: number
  colleges: string[]
  captain: string
  byline?: TeamName
  finish: number
  closed: boolean
  leader: boolean
  joined: boolean
  offered: boolean
  draft?: TeamInfo
  pending: boolean
  noteAdmin: string
  muted: boolean
  confirmed: boolean
  unread: number
  requested: string
  waiting: number
  members: TeamMember[]
  requests: TeamMember[]
}

export interface TeamApplication {
  id: string
  room: string
  title: string
  state: string
  reason: string
}

export interface TeamSetup {
  templates: Record<string, string[][]>
  colleges: string[]
  organizations: Record<string, string>
}

interface TeamSummary {
  unread: number
  waiting: number
}

export interface TeamList extends TeamSetup {
  items: TeamRow[]
  requests: TeamApplication[]
  mine: TeamSummary
  more: boolean
}

export interface TeamDetail {
  me: string
  college: string
  grade: string
  team: TeamRow
  posts: TeamPost[]
  more: boolean
  pin?: TeamPost
}

export interface TeamCommand {
  op: string
  id?: string
  target?: string
  seq?: number
  reason?: string
  body?: string
  nonce?: string
  reply?: number
  consent?: boolean
  role?: string
  experience?: string
  note?: string
  info?: TeamInfo
  colleges?: string[]
  orgId?: string
}

interface TeamResult {
  id: string
  pending?: boolean
}

export function teamNow(): number { return Math.floor(Date.now() / 1000) }

export function teamTime(seconds: number): string {
  return new Date((seconds + 28800) * 1000).toISOString().slice(0,16).replace('T',' ')
}

export class TeamFilter {
  query: string = ''
  kind: string = ''
  sort: string = ''
  college: string = ''
  hours: number = 0
  full: boolean = false

  path(offset: number, now: number): string {
    return 'teams?kind=' + encodeURIComponent(this.kind) + '&q=' + encodeURIComponent(this.query.trim()) +
      '&sort=' + this.sort + '&college=' + encodeURIComponent(this.college) +
      '&until=' + (this.hours ? now + this.hours * 3600 : 0) + '&full=' + this.full + '&offset=' + offset +
      (offset ? '' : '&view=home')
  }
}

export function teamTitle(info: TeamInfo): string {
  return info.custom.trim() || (info.kind === '拼车' ? info.fields.slice(0,2).join(' → ') : info.fields[0])
}

export function teamDraft(setup: TeamSetup, kind: string, now: number, row?: TeamRow): TeamInfo {
  const base = row?.draft ?? row
  const start = base?.start ?? (Math.floor(now / 3600) + 2) * 3600
  return { kind: kind, custom: base?.custom ?? '', note: base?.note ?? '',
    fields: base ? base.fields.slice() : setup.templates[kind].map((group: string[]) => group[0]),
    capacity: base?.capacity ?? (kind === '比赛' ? 3 : 4), start: start, deadline: base?.deadline ?? start - 1800,
    end: base?.end ?? start + (['比赛','课设'].includes(kind) ? 604800 : 7200) }
}

export function teamProblem(info: TeamInfo, now: number, row?: TeamRow): string {
  if (info.deadline <= now || info.deadline > info.start || info.start >= info.end || info.end > 4102444800) {
    return '招募截止须晚于现在且不晚于开始时间，结束须晚于开始时间'
  }
  if (info.capacity < Math.max(2,row?.count ?? 0) || info.capacity > 50) return '请核对人数与已入队人数'
  if (info.kind === '拼车' && (info.fields[0] === info.fields[1] || info.custom)) return '请选择不同的出发和目的区域'
  return ''
}

export function teamSubmit(info: TeamInfo, colleges: string[], org: string, row?: TeamRow): TeamCommand {
  if (row) return { op: 'edit', id: row.id, info: info, colleges: row.colleges }
  const command: TeamCommand = { op: 'create', info: info, colleges: colleges }
  if (org) command.orgId = org
  return command
}

export function teamStatus(row: TeamRow, now: number): string {
  if (row.finish <= now) return '已结束'
  if (!row.title && row.draft) return row.pending ? '招募待审核' : '已退回'
  if (row.closed || row.deadline <= now) return '招募已结束'
  return row.count >= row.capacity ? '已满员' : '还差 ' + (row.capacity - row.count) + ' 人'
}

export function teamMessage(id: string, kind: string, body: string, nonce: string, reply: number): TeamCommand {
  const command: TeamCommand = { op: kind, id: id, body: body.trim(), nonce: nonce }
  if (kind !== 'pin' && reply > 0) command.reply = reply
  return command
}

export function mergePosts(old: TeamPost[], fresh: TeamPost[]): TeamPost[] {
  const map = new Map<number, TeamPost>()
  old.concat(fresh).forEach((p: TeamPost) => map.set(p.seq, p))
  return Array.from(map.values()).sort((a: TeamPost, b: TeamPost) => a.seq - b.seq)
}

export function teamError(reason: string, room: boolean): string {
  switch (reason) {
    case 'HTTP 401': return '登录后可使用临时组队'
    case 'HTTP 403': return '请使用本校教务账号登录或完成绑定。以组织发布还需有效的负责人权限'
    case 'HTTP 404': return room ? '队伍不可见或已过期' : '组队服务暂未开放'
    case 'HTTP 409': return '名额、成员资格或安排已变化，请刷新后核对'
    case 'HTTP 400': return '请核对时间、人数和填写内容'
    case 'Task save': return '未能保存本机待办'
    default: return '未能确认结果，请检查网络并刷新核对'
  }
}

export class TeamData {
  private s: Session
  private active: () => boolean
  constructor(s: Session, active: () => boolean) {
    this.s = s
    this.active = active
  }

  private async request(path: string, command?: TeamCommand): Promise<string> {
    if (!this.active()) throw new Error('Session changed')
    const raw = await this.s.api(path, command ? 'POST' : 'GET', command ? JSON.stringify(command) : '')
    if (!this.active()) throw new Error('Session changed')
    return raw
  }

  async list(path: string): Promise<TeamList> {
    return JSON.parse(await this.request(path)) as TeamList
  }

  async detail(id: string, view: string, offset: number = 0, before: number = 0, after: number = 0): Promise<TeamDetail> {
    const raw = await this.request('teams?id=' + encodeURIComponent(id) + '&view=' + view +
      (view === 'requests' ? '&offset=' + offset : before ? '&before=' + before : after ? '&after=' + after : ''))
    const data = JSON.parse(raw) as TeamDetail
    const row = data.team
    if (row.id !== id || row.finish + 604800 <= teamNow()) throw new Error('HTTP 404')
    if (!row.joined) {
      row.members = []
      data.pin = undefined
      data.posts = []
      data.more = false
    }
    if (!row.joined || !row.leader || view !== 'requests') row.requests = []
    return data
  }

  async send(command: TeamCommand): Promise<TeamResult> {
    if (command.op === 'apply' && !command.consent) throw new Error('HTTP 400')
    const result = JSON.parse(await this.request('teams',command)) as TeamResult
    if (!result.id || (command.id && result.id !== command.id)) throw new Error('HTTP 409')
    return result
  }

  async addTask(row: TeamRow, epoch: number, id: string, now: number): Promise<boolean> {
    const latest = (await this.detail(row.id, 'members')).team
    if (!this.active() || !latest.joined || !latest.title || latest.title !== row.title ||
      latest.start !== row.start || latest.finish <= now || this.s.taskEpoch !== epoch) throw new Error('HTTP 409')
    const origin = 'team:' + row.id.toLowerCase()
    if (this.s.taskDocs.some((d: TaskDoc) => d.origin === origin)) return false
    const doc = new TaskDoc()
    doc.id = id
    doc.origin = origin
    doc.title = latest.title + ' · ' + teamTime(latest.start).slice(5)
    doc.date = teamTime(latest.start).slice(0,10)
    if (!this.s.saveTasks([doc],epoch)) throw new Error('Task save')
    return true
  }
}
