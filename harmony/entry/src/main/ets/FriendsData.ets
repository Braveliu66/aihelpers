interface Verification {
  bound: boolean
  authorized: boolean
  verified: boolean
  pending?: boolean
}

interface RoundStatus {
  eligible: boolean
  paused?: boolean
  registered: boolean
  roundId: string
  serverTime: number
  cutoffAt: number
  revealAt: number
  resultState: string
}

interface Registration {
  mode: string
  targetGender: string
  allowLowerScore: boolean
  weeklyAnswer: string
  activityIds: string[]
  confirmDisplay: boolean
  confirmThree?: boolean
}

interface HistoryRow {
  roundId: string
  state: string
  resultMode?: string
}

interface History {
  items: HistoryRow[]
}

export class FriendsSnapshot {
  reason: string = ''
  round: string = ''
  cutoff: string = ''
  reveal: string = ''
  checked: string = ''
  registered: boolean = false
  registration: string = ''
  history: string[] = []
}

const modes: Record<string, string> = { 'friendship': '交朋友', 'partner': '找搭子', 'combined': '综合' }
const genders: Record<string, string> = { 'male': '男生', 'female': '女生', 'any': '不限' }
const states: Record<string, string> = {
  'computing': '计算中', 'empty': '未匹配', 'ready': '待确认', 'expired': '已结束', 'matched': '已互选'
}

function roundDate(id: string): string {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(id) || new Date(id + 'T00:00:00Z').toISOString().slice(0, 10) !== id) {
    throw new Error('Invalid round')
  }
  return id
}

function stamp(ms: number): string {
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
  if (message === 'HTTP 403') return '当前没有查看资格，请重新核对学籍授权和交友状态。'
  if (message === 'HTTP 404' || message === 'HTTP 503') return '同频交友暂不可用，请稍后重试。'
  if (message === 'Registration changed') return '本期报名状态有变化，请刷新核对。'
  return '暂时无法核对交友状态，请稍后重试。'
}

type Request = (path: string, method: string) => Promise<string>

async function get(path: string, send: Request, active: () => boolean): Promise<string> {
  if (!active()) throw new Error('Session changed')
  const raw = await send(path, 'GET')
  if (!active()) throw new Error('Session changed')
  return raw
}

// Never grant verification, start matching or request candidates from this screen.
export async function readFriends(send: Request, active: () => boolean): Promise<FriendsSnapshot> {
  const view = new FriendsSnapshot()
  const check = JSON.parse(await get('school/profile/verification', send, active)) as Verification
  if (check.bound !== true || check.authorized !== true || check.verified !== true) {
    view.reason = !check.bound ? '当前账号未关联本校教务身份。' : check.pending ? '学籍正在核验，请稍后刷新。' :
      !check.authorized ? '还没有本校学籍核验授权。' : '没有有效的在读核验结果，请先完成学籍核验。'
    return view
  }
  const status = JSON.parse(await get('friendship/status', send, active)) as RoundStatus
  if (status.eligible !== true || status.paused === true) {
    view.reason = status.paused === true ? '交友已暂停，匹配、联系和消息收取均已暂停。' : '当前账号暂不具备同频交友资格。'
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
  if (status.registered) {
    const mine = await get('friendship/rounds/' + view.round + '/registration', send, active)
    view.registration = ownRegistration(JSON.parse(mine) as Registration)
  }
  if (status.resultState !== 'none') {
    const history = JSON.parse(await get('friendship/history', send, active)) as History
    if (!history.items.length) throw new Error('History changed')
    view.history = history.items.map((row: HistoryRow) => {
      const mode = row.resultMode ? modes[row.resultMode] : ''
      return roundDate(row.roundId) + ' · ' + (states[row.state] ?? '状态待核对') + (mode ? ' · ' + mode : '')
    })
  }
  return view
}
