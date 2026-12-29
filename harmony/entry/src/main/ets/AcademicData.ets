import { Session } from './Session'
import { request } from './Transport'
import { SchoolRow, checkedTime } from './Timetable'

export const sections: Record<string,string> = {
  '教务个人数据': 'jobs', '个人信息': 'profile', '课程表': 'schedule/snapshot', '查成绩': 'scores',
  '考试安排': 'exams', '空闲教室': 'rooms', '学分绩': 'gpa', '成绩排名': 'gpa', '学分绩与排名': 'gpa',
  '学习进度': 'progress', '四六级成绩': 'cet', '创新学分': 'innovation'
}

export const syncTitles: string[] = ['个人信息','课程表','考试安排','学分绩','查成绩','学习进度','四六级成绩','创新学分']

export interface SchoolJob {
  section: string
  state: string
  reason?: string
  updatedAt: string
}

export function schoolJobStatus(job: SchoolJob): string {
  if (job.reason === 'term_not_open') return job.section === 'exams' ?
    '相邻学期补考未开放，已保留本学期考试' : '部分学期尚未开放'
  const labels: Record<string,string> = { 'done': '已完成', 'partial': '部分完成', 'queued': '等待同步',
    'running': '同步中', 'verification': '需重新验证', 'cancelled': '已取消' }
  return labels[job.state] ?? '未能更新，保留上次核实结果'
}

export function taskLabel(jobs: SchoolJob[], section: string): string {
  const job = jobs.find((j: SchoolJob) => j.section === section)
  if (!job) return '暂无任务'
  return [schoolJobStatus(job), checkedTime(job.updatedAt).slice(5)].filter((x: string) => !!x).join(' · ')
}

export function schoolError(reason: string, fallback: string = '资料格式异常，暂时无法更新。'): string {
  const errors: Record<string,string> = {
    'HTTP 401':'登录已过期，请重新登录。', 'HTTP 403':'请使用已核验的本人教务账号登录。',
    'HTTP 429':'操作频繁，请稍后重试。', 'Network unavailable':'无法连接问小懂，请检查网络。',
    'cancel':'本次同步已取消。', 'failed':'本次同步未完成，请核对学校身份后重试。',
    'verify':'请重新登录教务处并完成本人验证。',
    'rooms_busy':'空教室正在更新，请稍后刷新。', 'rooms_unavailable':'暂时无法获取空教室，请稍后刷新。',
    'outside_term':'当前不在教学期，暂无可同步的空教室。',
    'identity_mismatch':'教务个人信息与登录学号不符，请核对账号。', 'identity_inactive':'当前教务身份已停用。',
    'school_https_warning':'校方页面不支持安全连接，已停止同步。', 'school_tls_error':'校方网站证书或安全连接异常，已停止同步。',
    'school_network_timeout':'连接校方网站超时，请稍后再试。', 'school_dns_error':'暂时无法解析校方网站地址。',
    'school_proxy_error':'暂时无法通过代理连接校方网站。',
    'jwts_connection_reset':'新教务平台连接被重置。', 'jwts_connection_closed':'新教务平台连接意外关闭。',
    'jwts_connection_refused':'新教务平台拒绝连接。', 'jwts_browser_error':'浏览器未能打开新教务平台。'
  }
  return errors[reason] ?? (reason.startsWith('jwts_') ? '暂时无法进入新教务学生端，请稍后再试。' :
    reason.startsWith('HTTP ') ? '教务服务暂时不可用。' : fallback)
}

export interface SectionInfo {
  empty: string
  caption: string
}

export function schoolInfo(section: string, raw: string, jobs: SchoolJob[]): SectionInfo {
  const rows = JSON.parse(raw) as SchoolRow[]
  const job = jobs.find((j: SchoolJob) => j.section === section)
  const stamp = rows.map((r: SchoolRow) => checkedTime(r.checkedAt)).sort().pop() ?? ''
  const caption = [stamp ? '最近核实 ' + stamp.slice(5) : '', job ? schoolJobStatus(job) : '']
    .filter((x: string) => !!x).join(' · ')
  return { empty: rows.length ? '' : job?.state === 'done' ? '校方暂无记录' : '暂未获取到完整记录', caption: caption }
}

export interface SchoolField {
  name: string
  value: string
  date: string
}

function fieldText(data: Record<string,Object>, name: string): string {
  const raw = data[name]
  return raw === null || raw === undefined ? '' : String(raw).trim()
}

export function profileFields(raw: string): SchoolField[] {
  const data: Record<string,Object> = (JSON.parse(raw) as SchoolRow[])[0]?.data ?? {}
  return ['姓名','学号','性别','学院','专业','班级','年级','学校','校区'].map((key: string): SchoolField => {
    return { name: key, value: fieldText(data,key) || '未提供', date: '' }
  })
}

export function cetRows(raw: string): SchoolField[] {
  const rows = JSON.parse(raw) as SchoolRow[]
  return rows.filter((r: SchoolRow) => !!r.data).map((r: SchoolRow): SchoolField => {
    return { name: fieldText(r.data,'level'), value: fieldText(r.data,'score') || '未公布', date: fieldText(r.data,'date') }
  }).sort((a: SchoolField, b: SchoolField) => b.date.localeCompare(a.date))
}

interface TaskReply {
  id?: number
  token?: string
}

interface RefreshBody {
  deviceKey?: string
}

export interface SyncState {
  state: string
  step?: string
  section?: string
  reason?: string
  warning?: string
  position?: number
  hint?: string
}

// Only the explicit sync button creates a job. Reading the page uses cached/platform records.
export async function syncSection(s: Session, section: string, active: () => boolean, update: (label:string) => void,
  verify: (state: SyncState) => Promise<string>, wait: (ms: number) => Promise<void>): Promise<string> {
  const owner = s.account
  const current = (): boolean => !!owner && owner === s.account && !s.demo && active()
  if (!owner || !current() || !s.school || (section === 'rooms' ? !owner.schoolLogin :
    !syncTitles.some((t: string) => sections[t].split('/')[0] === section))) {
    throw new Error('HTTP 403')
  }
  const body: RefreshBody = {}
  if (owner.schoolLogin) {
    if (!/^[a-f0-9]{64}$/.test(owner.deviceKey)) throw new Error('verify')
    body.deviceKey = owner.deviceKey
  }
  const reply = JSON.parse(await s.api('school/' + section + '/refresh', 'POST', JSON.stringify(body))) as TaskReply
  if (reply.id && Number.isSafeInteger(reply.id) && reply.id > 0) return '已提交同步任务，可在同步管理查看进度。'
  const token = reply.token
  if (!token || !/^[a-f0-9]{64}$/.test(token)) throw new Error('failed')
  let ready = false
  try {
    while (current()) {
      const status = JSON.parse(await request('school/login', 'GET', '', token)) as SyncState
      if (!current()) break
      const stage = status.state
      if (status.reason === 'identity_mismatch' || status.reason === 'identity_inactive') throw new Error(status.reason)
      if (stage === 'ready') {
        if (status.section && status.section !== section) throw new Error('failed')
        ready = true
        if (!status.warning) return '同步完成'
        if (status.warning === 'term_not_open') return '部分学期尚未开放，已保留核实结果。'
        return schoolError(status.warning, '本次未能完整更新，保留上次核实结果。')
      }
      if (stage === 'failed' || stage === 'schedule_failed') throw new Error(status.reason || 'failed')
      if (['choose','selected','code','password'].includes(stage)) {
        if (stage === 'selected' && !status.hint?.trim()) throw new Error('verify')
        const action = await verify(status)
        if (!action || !current()) break
        await request('school/login/verify', 'POST', action, token)
      } else if (!['queued','login','working','opening','portal'].includes(stage)) throw new Error('failed')
      if (!current()) break
      update(stage === 'queued' ? '教务排队中 · 第 ' + (status.position ?? 1) + ' 位' :
        status.step === 'rooms_waiting' ? '已有同学正在更新空教室，等待同步完成…' :
        status.step === 'rooms_collecting' ? '正在查询校区空教室…' : '正在同步…')
      await wait(stage === 'queued' ? 3000 : 1000)
    }
    throw new Error('cancel')
  } finally {
    if (!ready) await request('auth/logout', 'POST', '{}', token).catch(() => '')
  }
}
