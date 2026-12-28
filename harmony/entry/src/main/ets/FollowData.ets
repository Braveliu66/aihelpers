import type { Session } from './Session'
import { examTime, parseWeeks, todayIndex, schoolDay, roomCards, cardsFor, Card } from './Timetable'
import type { SchoolRow, Batch, Week } from './Timetable'
import { beijingDay, parseGoals, progress } from './GoalData'
import { Article, articlePath, detailPath, readFeed, readDetail, channels } from './Feed'
import type { DailyItem } from './DailyData'
import { readLatest } from './DailyData'

export const followKey = 'assistant.follow.v1'

export class FollowSource {
  key: string
  label: string
  page: string
  school: boolean
  constructor(key: string, label: string, page: string, school: boolean = false) {
    this.key = key
    this.label = label
    this.page = page
    this.school = school
  }
}

export const sources: FollowSource[] = [
  new FollowSource('SCHEDULE', '本周课表', '课程表', true),
  new FollowSource('TASKS', '目标、进度与待办', '待办清单'),
  new FollowSource('GPA', '学分绩与排名', '学分绩', true),
  new FollowSource('GRADES', '个人成绩', '查成绩', true),
  new FollowSource('EXAMS', '考试安排', '考试安排', true),
  new FollowSource('ROOMS', '空闲教室', '空闲教室', true),
  new FollowSource('NOTICES', '学校通知', '校园资讯'),
  new FollowSource('LECTURES', '校园讲座', '校园资讯'),
  new FollowSource('JOBS', '校招实习', '校招信息'),
  new FollowSource('DAILY', 'AI 日报', 'AI 日报')
]

export function sourceOf(key: string): FollowSource {
  const source = sources.find((v: FollowSource) => v.key === key)
  if (!source) throw new Error('Invalid source')
  return source
}

export interface FollowWatch {
  source: string
  id: string
  title: string
}

export interface FollowState {
  enabled: string[]
  watches: FollowWatch[]
}

export class FollowRow implements FollowWatch {
  source: string
  id: string
  title: string
  note: string
  page: string
  param: string
  constructor(source: string, id: string, title: string, note: string, page: string = '', param: string = '') {
    this.source = source
    this.id = id
    this.title = title
    this.note = note
    this.page = page || sourceOf(source).page
    this.param = param
  }
}

export function parseFollow(raw: string): FollowState {
  if (!raw) return { enabled: [], watches: [] }
  const state = JSON.parse(raw) as FollowState
  if (!Array.isArray(state.enabled) || !Array.isArray(state.watches)) throw new Error('Invalid permissions')
  for (const key of state.enabled) sourceOf(key)
  for (const item of state.watches) {
    sourceOf(item.source)
    if (typeof item.id !== 'string' || !item.title.trim()) throw new Error('Invalid watch')
  }
  return state
}

export function changeSource(state: FollowState, key: string, on: boolean, school: boolean): FollowState {
  if (sourceOf(key).school && on && !school) throw new Error('School required')
  const others = state.enabled.filter((old: string) => old !== key)
  return { enabled: on ? others.concat([key]) : others,
    watches: on ? state.watches : state.watches.filter((row: FollowWatch) => row.source !== key) }
}

export function watching(state: FollowState, row: FollowWatch): boolean {
  return state.watches.some((v: FollowWatch) => v.source === row.source && (v.id ? v.id === row.id : v.title === row.title))
}

export function accepts(state: FollowState, row: FollowWatch): boolean {
  return state.enabled.includes(row.source) || watching(state, row)
}

export function toggleWatch(state: FollowState, row: FollowWatch, school: boolean): FollowState {
  const remove = watching(state, row)
  if (!remove && sourceOf(row.source).school && !school) throw new Error('School required')
  const item: FollowWatch = { source: row.source, id: row.id, title: row.title }
  const kept = state.watches.filter((v: FollowWatch) => v.source !== row.source ||
    (v.id ? v.id !== row.id : v.title !== row.title))
  return { enabled: state.enabled, watches: remove ? kept : kept.concat([item]) }
}

function localRows(s: Session, all: boolean): FollowRow[] {
  const rows: FollowRow[] = []
  for (const task of s.rows('待办清单')) {
    if (s.done.includes(task)) continue
    const parts = task.split('|')
    const due = parts[1] || ''
    const timing = due && due < beijingDay() && /^\d{4}-\d\d-\d\d$/.test(due) ? '已过计划日期，核对是否需要调整' : '待完成'
    rows.push(new FollowRow('TASKS', s.taskId(task), parts[0], [due, timing].filter((v: string) => !!v).join(' · ')))
  }
  if (all) {
    const goals = parseGoals(s.readLocal('goals'))
    for (const goal of goals) {
      if (goal.status !== '进行中') continue
      rows.push(new FollowRow('TASKS', 'goal:' + goal.id, goal.title, progress(goals, goal) || goal.status, '目标与规划'))
    }
  }
  return rows
}

interface SchoolItem extends SchoolRow {
  key: string
}

async function academic(s: Session, key: string, current: () => boolean): Promise<FollowRow[]> {
  if (!s.school) throw new Error('School required')
  if (s.gradesHidden && (key === 'GRADES' || key === 'GPA')) return []
  const now = Date.now()
  if (key === 'SCHEDULE' || key === 'ROOMS') {
    const weeks = parseWeeks(await s.api('school/schedule/snapshot'))
    const week: Week = weeks[todayIndex(weeks, now)]
    if (!week || !current() || !s.school) return []
    if (key === 'SCHEDULE') {
      const courses = new Map<string, string[]>()
      for (const lesson of week.lessons) {
        const times: string[] = courses.get(lesson.name) || []
        times.push('周' + '一二三四五六日'.charAt(lesson.day) + ' 第' + lesson.period + '节 ' + lesson.place)
        courses.set(lesson.name, times)
      }
      return Array.from(courses.keys()).map((name: string) =>
        new FollowRow(key, '', name, (courses.get(name) || []).join('，')))
    }
    const batch = JSON.parse(await s.api('school/rooms')) as Batch | null
    if (!batch || batch.term !== week.term || beijingDay(Date.parse(batch.checked_at)) !== beijingDay(now)) return []
    return roomCards(batch.rooms, week.number, schoolDay(now)).map((card: Card) =>
      new FollowRow(key, card.note + ':' + card.title, card.title, card.note + ' · 今日空闲 ' + card.value))
  }
  const section = key === 'EXAMS' ? 'exams' : key === 'GRADES' ? 'scores' : 'gpa'
  const items = JSON.parse(await s.api('school/' + section)) as SchoolItem[]
  const rows: FollowRow[] = []
  for (const item of items) {
    if (item.data['cancelled'] || String(item.data['考试具体时间']).includes('取消')) continue
    const card = cardsFor(section, [item], now)[0]
    if (!card || card.group === '已结束' || card.value === '待公布') continue
    const title = key === 'GPA' ? card.title + ' ' + card.note : card.title
    rows.push(new FollowRow(key, item.key ? item.scope + ':' + item.key : '', title,
      key === 'EXAMS' ? card.note : '有成绩记录，请在教务页核对。'))
  }
  return rows
}

interface ChannelState {
  channel: string
  state: string
}
interface FeedState {
  items: ChannelState[]
}

async function articles(s: Session, key: string, all: boolean, watches: FollowWatch[],
  current: () => boolean): Promise<FollowRow[]> {
  const status = JSON.parse(await s.api('campus/sources')) as FeedState
  const jobs = key === 'JOBS'
  const channel = key === 'NOTICES' ? 'notice' : 'lecture'
  const wanted = jobs ? ['job', 'internship', 'fair', 'startup'] : [channel]
  const ready = status.items.filter((item: ChannelState) => item.state === 'ready' && wanted.includes(item.channel))
    .map((item: ChannelState) => channels[item.channel])
  if (!current() || !ready.length) return []
  const items: Article[] = all ? readFeed(await s.api(articlePath(jobs, jobs ? '' : channel, '', true, '')), []).items : []
  for (const watch of watches) {
    if (!current()) return []
    if (!items.some((item: Article) => item.id === watch.id)) {
      items.push(readDetail(await s.api(detailPath(watch.id)), watch.id))
    }
  }
  return items.filter((item: Article) => !item.status && ready.includes(item.category)).map((item: Article) =>
    new FollowRow(key, item.id, item.title, item.date + ' · ' + (item.preview || item.category), '资讯正文', item.id))
}

export async function readFollow(s: Session, state: FollowState, key: string, current: () => boolean,
  picking: boolean = false): Promise<FollowRow[]> {
  const all = state.enabled.includes(key)
  const watches = state.watches.filter((item: FollowWatch) => item.source === key)
  if (!current() || (!all && !watches.length && !picking)) return []
  let rows: FollowRow[] = []
  if (key === 'TASKS') {
    rows = localRows(s, all && !picking)
  } else if (sourceOf(key).school) {
    rows = await academic(s, key, current)
  } else if (key === 'DAILY') {
    const report = readLatest(await s.api('ai-daily/latest')).report
    if (report) rows = report.items.map((v: DailyItem) => new FollowRow(key, v.id, v.title, report.date + ' · ' + v.source))
  } else {
    rows = await articles(s, key, all || picking, watches, current)
  }
  if (!current() || (sourceOf(key).school && !s.school)) return []
  return rows.filter((row: FollowRow) => row.title.trim().length > 0 && (picking || accepts(state, row)))
}
export interface HomeAdvice {
  title:string
  reason:string
  detail:string
  page:string
  key:string
  rank:number
}

export const dismissedAdvice = 'home.ignored'

// 只预览本机已获准的事实。展示不触发联网、分析历史写入或消息发送。
export function homeAdvice(s:Session,now:number,digest:(value:string)=>string):HomeAdvice | undefined {
  if (!s.account || s.account.expiresAt*1000 <= now || !s.signedIn || s.demo) return undefined
  const state = parseFollow(s.readLocal(followKey))
  if (!state.enabled.length && !state.watches.length) return undefined
  const ignored = JSON.parse(s.readLocal(dismissedAdvice) || '[]') as string[]
  const allowed = (key:string):boolean => state.enabled.includes(key) ||
    state.watches.some((w:FollowWatch) => w.source === key)
  const today = beijingDay(now)
  const notes:HomeAdvice[] = []
  const add = (row:FollowRow,reason:string,rank:number):void => {
    if (!row.title || !accepts(state,row)) return
    const key = digest(JSON.stringify([row.source,row.id,row.title,row.note]))
    if (!ignored.includes(key)) notes.push({title:row.title,detail:row.note,page:row.page,reason:reason,key:key,rank:rank})
  }
  if (s.school && allowed('EXAMS')) {
    const items = JSON.parse(s.schoolCopy('school/exams') || '[]') as SchoolItem[]
    for (const item of items) {
      const data = item.data
      const text = String(data['考试具体时间'] ?? '')
      if (data['cancelled'] || text.includes('取消') || String(data['pending']) === 'true') continue
      const start = examTime(text,String(data['start'] ?? ''))
      const end = examTime(text,String(data['end'] ?? ''))
      if (!(end > start && end > now)) continue
      const days = (Date.parse(beijingDay(start))-Date.parse(today))/86400000
      const row = new FollowRow('EXAMS',item.key ? item.scope+':'+item.key : '',String(data['课程名称'] ?? ''),
        text+' · '+String(data['考试地点'] || '考场待定'))
      add(row,days === 0 ? '今天考试，请核对考场、证件和出发时间。' :
        '距离考试还有 '+days+' 天，建议先核对考场，再安排复习和模拟练习。',days === 0 ? 90 : 60)
    }
  }
  if (s.school && allowed('SCHEDULE')) {
    const raw = s.schoolCopy('school/schedule/snapshot')
    const weeks = raw ? parseWeeks(raw) : []
    const week = weeks[todayIndex(weeks,now)]
    if (week) {
      const changed = s.cache.changeTime('school/schedule/snapshot')
      for (const lesson of week.lessons) {
        const row = new FollowRow('SCHEDULE','',lesson.name,'第'+week.number+'周 · 周'+
          '一二三四五六日'.charAt(lesson.day)+' 第'+lesson.period+'节 '+lesson.place)
        if (changed || watching(state,row)) add(row,changed ? '课表有变化，请核对上课地点和节次。' : '留意已关注课程的时间与地点。',74)
      }
    }
  }
  if (allowed('TASKS')) {
    for (const doc of s.taskDocs) {
      if (doc.kind === 'folder' || doc.removed || doc.done || doc.paused || doc.abandoned) continue
      const row = new FollowRow('TASKS',doc.id,doc.title,doc.date || '待完成')
      if (watching(state,row) || (doc.date && doc.date < today)) {
        add(row,'尚未勾选完成，可先核对进度。需要时把任务拆小或调整日期。',50)
      }
    }
  }
  return notes.sort((a:HomeAdvice,b:HomeAdvice) => b.rank-a.rank)[0]
}
