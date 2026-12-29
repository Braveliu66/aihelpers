interface RoundStatus {
  authenticated: boolean
  gender: string
  registration?: Registration
  lastPreferences?: FriendPreferences
  answeredCount?: number
  coreCount?: number
  eligible: boolean
  paused?: boolean
  registered: boolean
  roundId: string
  serverTime: number
  cutoffAt: number
  revealAt: number
  resultState: string
}

interface FriendPreferences {
  mode: string
  targetGender: string
  allowLowerScore: boolean
}

interface Registration extends FriendPreferences {
  weeklyAnswer: string
  activityIds: string[]
  confirmDisplay: boolean
  confirmThree?: boolean
}

interface HistoryRow {
  roundId: string
  state: string
  matchId?: string
  resultMode?: string
}

interface History {
  items: HistoryRow[]
}

export class FriendsSnapshot {
  checkedAccess: boolean = false
  bound: boolean = false
  missingGender: boolean = false
  paused: boolean = false
  reason: string = ''
  round: string = ''
  cutoff: string = ''
  reveal: string = ''
  checked: string = ''
  registered: boolean = false
  registration: string = ''
  mode: string = 'friendship'
  answered: number = -1
  core: number = 0
  empty: boolean = false
  history: string[] = []
  openRounds: string[] = []
}

export const modes: Record<string, string> = { 'friendship': '交朋友', 'partner': '找搭子', 'combined': '综合' }
export const genders: Record<string, string> = { 'male': '男生', 'female': '女生', 'any': '不限' }
const states: Record<string, string> = {
  'computing': '计算中', 'empty': '未匹配', 'ready': '待确认', 'expired': '已结束', 'matched': '已互选'
}

export function roundDate(id: string): string {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(id) || new Date(id + 'T00:00:00Z').toISOString().slice(0, 10) !== id) {
    throw new Error('Invalid round')
  }
  return id
}

export function stamp(ms: number): string {
  if (!Number.isSafeInteger(ms) || ms <= 0) throw new Error('Invalid time')
  return new Date(ms + 8 * 3600000).toISOString().slice(5, 16).replace('T', ' ')
}

function ownRegistration(mine: Registration): string {
  if (!modes[mine.mode] || !genders[mine.targetGender] || mine.confirmDisplay !== true ||
    typeof mine.allowLowerScore !== 'boolean' || !Array.isArray(mine.activityIds) ||
    typeof mine.weeklyAnswer !== 'string') throw new Error('Registration changed')
  const lines = ['匹配方式  ' + modes[mine.mode], '希望匹配  ' + genders[mine.targetGender],
    '双方同意时放宽同频分门槛  ' + (mine.allowLowerScore ? '是' : '否'),
    '交友卡最多展示给 ' + (mine.confirmThree === true ? '3' : '1') + ' 人']
  if (mine.mode !== 'friendship') lines.push('报名活动  ' + mine.activityIds.length + ' 项')
  if (mine.weeklyAnswer) lines.push('我的本周回答\n' + mine.weeklyAnswer)
  return lines.join('\n')
}

export function friendError(message: string): string {
  if (message === 'HTTP 401') return '登录已失效，请重新登录。'
  if (message === 'HTTP 403') return '当前没有查看资格，请重新核对教务身份和交友状态。'
  if (message === 'HTTP 404' || message === 'HTTP 503') return '同频交友暂不可用，请稍后重试。'
  if (message === 'HTTP 409') return '本期状态或资料版本已改变，请刷新后重试。'
  if (message === 'HTTP 400' || message === 'HTTP 422') return '请检查填写内容及报名条件。'
  if (message === 'Registration changed') return '本期报名状态有变化，请刷新核对。'
  return '暂时无法核对交友状态，请稍后重试。'
}

type Request = (path: string, method: string, body?: string) => Promise<string>

async function get(path: string, send: Request, active: () => boolean): Promise<string> {
  if (!active()) throw new Error('Session changed')
  const raw = await send(path, 'GET')
  if (!active()) throw new Error('Session changed')
  return raw
}

// Checking status never grants verification, registers or retrieves other students.
export async function readFriends(send: Request, active: () => boolean): Promise<FriendsSnapshot> {
  const view = new FriendsSnapshot()
  const status = JSON.parse(await get('friendship/status', send, active)) as RoundStatus
  view.checkedAccess = true
  view.bound = status.authenticated === true
  view.missingGender = view.bound && !['female', 'male'].includes(status.gender)
  if (!view.bound || view.missingGender || status.eligible !== true || status.paused === true) {
    view.paused = view.bound && !view.missingGender && status.eligible === true && status.paused === true
    view.reason = !view.bound ? '请使用本校教务账号登录，或完成有效绑定。' :
      view.missingGender ? '教务个人信息缺少有效性别，请先同步个人信息。' :
      view.paused ? '交友已暂停，匹配、联系和消息收取均已暂停。' : '当前交友权限已暂停。'
    return view
  }
  if (typeof status.registered !== 'boolean' || (!states[status.resultState] && status.resultState !== 'none')) {
    throw new Error('Invalid status')
  }
  view.round = roundDate(status.roundId)
  view.checked = stamp(status.serverTime)
  view.cutoff = stamp(status.cutoffAt)
  view.reveal = stamp(status.revealAt)
  view.registered = status.registered
  view.mode = status.lastPreferences?.mode ?? 'friendship'
  view.answered = status.answeredCount ?? -1
  view.core = status.coreCount ?? 0
  view.empty = status.resultState === 'empty'
  if (status.registered) {
    const mine = status.registration ?? JSON.parse(await get('friendship/rounds/' + view.round + '/registration', send, active)) as Registration
    view.registration = ownRegistration(mine)
    view.mode = mine.mode
  }
  if (status.resultState !== 'none') {
    const history = JSON.parse(await get('friendship/history', send, active)) as History
    if (!history.items.length) throw new Error('History changed')
    view.history = history.items.map((row: HistoryRow) => {
      if (row.matchId && ['ready', 'matched'].includes(row.state)) view.openRounds.push(row.roundId)
      const mode = row.resultMode ? modes[row.resultMode] : ''
      return roundDate(row.roundId) + ' · ' + (states[row.state] ?? '状态待核对') + (mode ? ' · ' + mode : '')
    })
  }
  return view
}

export interface FriendCard {
  nickname: string
  avatar: string
  intro: string
  interests: string[]
  showGrade: boolean
  showCollege: boolean
  showInterests: boolean
  paused: boolean
  revision: number
  review?: string
}

export interface FriendQuestion {
  id: string
  text: string
  options: string[]
  dimension: string
  core?: boolean
  group?: string
  scoring?: string
  weekly?: boolean
}

export interface FriendChoice {
  id: string
  name: string
}

interface Questions {
  version: number
  tags: string[]
  activities: FriendChoice[]
  items: FriendQuestion[]
  weeklyQuestion: string
  weeklyOptions: string[]
}

interface Answers {
  version: number
  answers: Record<string, number>
  important?: string[]
}

export interface FriendActivity {
  id: string
  slots: string[]
  level: number
  desiredLevel: number
  frequency: number
  goal: string
  longTerm: boolean
  confirmed: boolean
  note?: string
}

interface Activities {
  activities: FriendActivity[]
}

interface Portrait {
  revision: number
}

interface FriendOk {
  ok: boolean
}

export class FriendDraft {
  action: string
  round: string
  confirmed: boolean = false
  display: boolean = false
  own: string = ''
  grade: string = ''
  college: string = ''
  mode: string = 'friendship'
  choice: string = ''
  lower: boolean = false
  answer: string = ''
  registered: boolean = false
  card: FriendCard = { nickname: '', avatar: '', intro: '', interests: [], showGrade: false,
    showCollege: false, showInterests: false, paused: false, revision: 0 }
  questions: Questions = { version: 0, tags: [], activities: [], items: [], weeklyQuestion: '', weeklyOptions: [] }
  answers: Record<string, number> = {}
  important: string[] = []
  supportsImportant: boolean = false
  dirty: boolean = false
  activities: FriendActivity[] = []
  portraitRevision: number = 0

  constructor(action: string, round: string) {
    this.action = action
    this.round = round
  }

  firstGap(): number {
    const index = this.questions.items.findIndex((q: FriendQuestion) => this.answers[q.id] === undefined)
    return index < 0 ? this.questions.items.length : index
  }

  extraQuestions(): number[] {
    if (this.firstGap() < this.coreSize()) return []
    const indices: number[] = []
    this.questions.items.forEach((q: FriendQuestion, i: number) => {
      if (indices.length < 2 && q.weekly !== false && this.answers[q.id] === undefined) indices.push(i)
    })
    return indices
  }

  groupEnd(index: number): boolean {
    const items = this.questions.items
    return index === 3 || index === 7 || index === items.length - 1 || items[index].group !== items[index + 1].group
  }

  coreSize(): number {
    return this.questions.items.filter((q: FriendQuestion) => q.core === true).length || Math.min(8, this.questions.items.length)
  }

  count(total: number): number {
    return this.questions.items.slice(0, total).filter((q: FriendQuestion) => this.answers[q.id] !== undefined).length
  }

  enoughAnswers(): boolean {
    const answered = this.questions.items.filter((q: FriendQuestion) => Number.isInteger(this.answers[q.id]))
    return answered.length >= 4 && answered.some((q: FriendQuestion) => q.dimension !== answered[0].dimension)
  }

  priorities(): string[] {
    return this.important.filter((id: string, i: number) => this.important.indexOf(id) === i &&
      Number.isInteger(this.answers[id])).slice(0, 2)
  }

  missing(): string {
    if (this.card.paused || !['male', 'female'].includes(this.own)) return '请核对教务身份和交友卡状态。'
    if (this.mode !== 'friendship' && !this.activities.some((a: FriendActivity) => a.confirmed)) return '请先确认活动和可用时间。'
    if (this.mode !== 'partner' && !this.enoughAnswers()) return '请先回答至少 4 题，覆盖至少 2 个维度。'
    return ''
  }
}

export function preferredGender(mode: string, own: string): string {
  if (own !== 'female' && own !== 'male') return 'any'
  if (mode === 'partner') return own
  if (mode === 'combined') return own === 'male' ? 'female' : 'male'
  return 'any'
}

export interface FriendIdentity extends RoundStatus {
  grade?: string
  college?: string
}

export async function fresh(d: FriendDraft, send: Request, active: () => boolean): Promise<FriendIdentity> {
  const status = JSON.parse(await get('friendship/status', send, active)) as FriendIdentity
  if (status.authenticated !== true || !['female', 'male'].includes(status.gender) || status.eligible !== true ||
    (status.paused && d.action !== 'profile')) throw new Error('HTTP 403')
  if (d.action === 'register' || d.action === 'cancel') {
    if (roundDate(d.round) !== status.roundId || !(status.serverTime < status.cutoffAt)) throw new Error('HTTP 409')
  }
  return status
}

export async function loadEditor(action: string, round: string, send: Request, active: () => boolean): Promise<FriendDraft> {
  const d = new FriendDraft(action, round)
  if (!['profile', 'activities', 'answers', 'register'].includes(action)) return d
  const status = await fresh(d, send, active)
  d.own = status.gender
  d.grade = status.grade ?? ''
  d.college = status.college ?? ''
  d.registered = status.registered
  d.questions = JSON.parse(await get('friendship/questions', send, active)) as Questions
  if (action === 'profile' || action === 'register') {
    d.card = JSON.parse(await get('friendship/profile', send, active)) as FriendCard
  }
  if (action === 'answers' || action === 'register') {
    const data = JSON.parse(await get('friendship/answers', send, active)) as Answers
    if (data.version !== d.questions.version) throw new Error('HTTP 409')
    d.answers = data.answers
    d.supportsImportant = Array.isArray(data.important)
    d.important = data.important ?? []
    d.important = d.priorities()
  }
  if (action === 'activities' || action === 'register') {
    d.activities = (JSON.parse(await get('friendship/activities', send, active)) as Activities).activities
  }
  if (action === 'register') {
    const p = JSON.parse(await get('friendship/portrait', send, active)) as Portrait
    d.portraitRevision = p.revision
    if (status.registered) {
      const r = status.registration ?? JSON.parse(await get('friendship/rounds/' + round + '/registration', send, active)) as Registration
      ownRegistration(r)
      d.mode = r.mode
      d.choice = r.targetGender
      d.lower = r.allowLowerScore
      d.answer = r.weeklyAnswer
    } else if (status.lastPreferences) {
      d.mode = status.lastPreferences.mode
      d.choice = status.lastPreferences.targetGender
    }
  }
  return d
}

export async function submitFriend(d: FriendDraft, send: Request, active: () => boolean): Promise<void> {
  if (!active()) throw new Error('Session changed')
  const action = d.action
  let path = 'friendship/profile'
  let method = 'PUT'
  let body = ''
  if (action === 'exit' && d.confirmed) {
    method = 'DELETE'
  } else if (['register', 'cancel', 'profile', 'answers', 'activities'].includes(action)) {
    const status = await fresh(d, send, active)
    if (action === 'register' || action === 'cancel') {
      path = 'friendship/rounds/' + d.round + '/registration'
      if (action === 'cancel') {
        if (!d.confirmed || !status.registered) throw new Error('Registration changed')
        method = 'DELETE'
      } else {
        const target = d.choice || preferredGender(d.mode, d.own)
        if (d.missing() || !d.display || !modes[d.mode] || !genders[target] || d.answer.trim().length > 200 ||
          d.own !== status.gender || d.registered !== status.registered) throw new Error('Registration changed')
        body = JSON.stringify({ mode: d.mode, targetGender: target, allowLowerScore: d.lower,
          profileRevision: d.card.revision, portraitRevision: d.portraitRevision,
          activityIds: d.mode === 'friendship' ? [] : d.activities.filter((a: FriendActivity) => a.confirmed).map((a: FriendActivity) => a.id),
          weeklyAnswer: d.answer.trim(), confirmDisplay: true, confirmThree: true })
      }
    } else if (action === 'profile') {
      const c = d.card
      if (c.intro.length > 200 || c.interests.length > 32 ||
        !Number.isSafeInteger(c.revision)) throw new Error('HTTP 400')
      body = JSON.stringify({ intro: c.intro.trim(), interests: c.interests,
        showGrade: c.showGrade, showCollege: c.showCollege, showInterests: c.showInterests, paused: c.paused,
        revision: c.revision })
    } else if (action === 'answers') {
      path = 'friendship/answers'
      const value: Answers = { version: d.questions.version, answers: d.answers }
      if (d.supportsImportant) value.important = d.priorities()
      body = JSON.stringify(value)
    } else {
      path = 'friendship/activities'
      if (d.activities.length > 12 || d.activities.some((a: FriendActivity) => !a.slots.length || !a.goal || !a.confirmed)) {
        throw new Error('HTTP 400')
      }
      body = JSON.stringify({ activities: d.activities })
    }
  } else throw new Error('Consent required')
  if (!active()) throw new Error('Session changed')
  const result = JSON.parse(await send(path, method, body)) as FriendOk
  if (!active() || result.ok !== true) throw new Error('Action failed')
}
