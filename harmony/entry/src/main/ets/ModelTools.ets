import type { Session } from './Session'
import type { TaskDoc } from './TaskData'
import type { ModelCall, ModelTool, ToolParameter } from './ModelData'
import { FollowRow, readFollow } from './FollowData'
import { ExamEntry, examEntries } from './ExamBoardData'
import { GradeEntry, records, gradeTerm } from './SchoolTrendsData'
import type { Batch, Lesson, SchoolRow } from './Timetable'
import { Card, checkedTime, parseWeeks, roomCards, schoolDay, todayIndex } from './Timetable'

export class CampusTool {
  name: string
  label: string
  section: string
  fields: string[]
  constructor(name: string, label: string, section: string, fields: string[]) {
    this.name = name
    this.label = label
    this.section = section
    this.fields = fields.concat(['limit','operation','order'])
  }
}

export const campusTools: CampusTool[] = [
  new CampusTool('get_schedule','课表','schedule/snapshot',['course','text']),
  new CampusTool('get_tasks','待办','',['keyword','text']),
  new CampusTool('get_exams','考试安排','exams',['course','text']),
  new CampusTool('get_grades','课程成绩','scores',['course','term','kind','all']),
  new CampusTool('get_gpa','学分绩与排名','gpa',['scope','term']),
  new CampusTool('get_rooms','空教室','rooms',['text']),
  new CampusTool('search_notices','学校通知','NOTICES',['keyword']),
  new CampusTool('search_lectures','校园讲座','LECTURES',['keyword']),
  new CampusTool('search_jobs','校招实习','JOBS',['keyword']),
  new CampusTool('get_daily','AI 日报','DAILY',['keyword'])
]

const parameters: Record<string,ToolParameter> = {
  'course': {type:'string',description:'本人指定的课程原词'},
  'term': {type:'string',description:'本人指定的学期，如 2026秋'},
  'keyword': {type:'string',description:'本人指定的关键词'},
  'text': {type:'string',description:'本人的日期或节次原词，默认今天'},
  'kind': {type:'string',description:'考试类型或修读类型原词'},
  'all': {type:'boolean',description:'只有本人要求列全部成绩时才为真'},
  'limit': {type:'integer',description:'最多返回条数',minimum:1,maximum:100},
  'scope': {type:'string',description:'单学期、学年、累计、累计历史',enum:['semester','year','cumulative','history']},
  'operation': {type:'string',description:'列出或统计条数',enum:['list','count']},
  'order': {type:'string',description:'原顺序或反向',enum:['default','reverse']}
}

function parameter(name:string,key:string):ToolParameter {
  if (key === 'operation' && name === 'get_grades') {
    return {type:'string',description:'仅在本人要求统计时使用汇总，不列出单科分数',
      enum:['list','count','summary','compare','trend','average','weighted_average']}
  }
  return parameters[key]
}

function definition(name: string): CampusTool {
  const item = campusTools.find((v:CampusTool) => v.name === name)
  if (!item) throw new Error('Tool')
  return item
}

export function toolsFor(names: string[]): ModelTool[] {
  return names.map((name:string):ModelTool => {
    const tool = definition(name)
    const props: Record<string,ToolParameter> = {}
    for (const key of tool.fields) props[key] = parameter(name,key)
    return {type:'function',function:{name:name,description:'按本人要求只读查询' + tool.label,
      parameters:{type:'object',properties:props,additionalProperties:false}}}
  })
}

export function availableTool(s: Session, name: string): boolean {
  if (!s.account || !(s.account.expiresAt * 1000 > Date.now()) || !s.signedIn || s.demo) return false
  const key = definition(name).section
  if (!key || key === key.toUpperCase()) return true
  return s.school && (!s.gradesHidden || !['scores','gpa'].includes(key))
}

interface Filters {
  course?: string
  term?: string
  kind?: string
  keyword?: string
  text?: string
  scope?: string
  operation?: string
  order?: string
  limit?: number
  all?: boolean
}

export interface ToolQuery {
  name: string
  args: Filters
}

export class ModelFact {
  query: ToolQuery
  text: string
  trend: GradeEntry[] = []
  constructor(query: ToolQuery, text: string) {
    this.query = query
    this.text = text
  }
}

export function refusesTools(q: string): boolean {
  return /(?:别|禁止|不(?:要|用|想)|无需)(?:再|去)?(?:查|看|读|获取|调用|使用|显示|列|发|传|给|分享)|只想聊|不授权|不满意|害怕|担心|焦虑|难受|如何提高|怎样提高|怎么提高|想提高/.test(q)
}

function allGrades(q: string): boolean {
  return /(?:全部|所有|完整|历年|每门)(?:的|课程|科目|各科)*(?:成绩|分数)|成绩(?:单)?(?:全部|全都)(?:列出|显示)/.test(q)
}

function metric(q:string):string {
  if (/加权/.test(q)) return 'weighted_average'
  if (/均分|平均分/.test(q)) return 'average'
  if (/比较|对比|趋势|变化/.test(q)) return 'compare'
  if (/统计|汇总|不及格|挂科|几门|多少门/.test(q)) return 'summary'
  return ''
}

function defaults(name: string, args: Filters, question: string): ToolQuery {
  if (refusesTools(question)) throw new Error('Tool')
  const semester = /(\d{4})\s*年?\s*([春夏秋])季?(?:学期)?/.exec(question)
  if ((name === 'get_grades' || name === 'get_gpa') && semester) args.term = semester[1] + semester[2]
  if (name === 'get_grades') {
    const operation = metric(question)
    if (args.all && (!allGrades(question) || operation)) throw new Error('Tool')
    if (/(?:上|本|这)个?学期/.test(question) && !semester) throw new Error('Tool')
    if (args.operation && !['list','count'].includes(args.operation) && !operation) throw new Error('Tool')
    if (operation) args.operation = operation
    if (!args.kind) args.kind = /期中|期末|补考|重修/.exec(question)?.[0]
    if (!args.course && !args.all) {
      args.course = question.replace(semester?.[0] ?? '','').replace(/^(请|帮我|我|的|查询|查|看|一下|刷新|期中|期末|补考|重修|\s)+/,'')
        .replace(/的?(成绩|分数|考了多少分|呢).*$/,'').trim()
      if (operation) args.course = args.course
        .replace(/统计|汇总|比较|对比|计算|查询|全部|所有|课程|各科|[按各每分]?学期|我|的|[\s，。？?]/g,'')
        .replace(/(?:加权|均分|平均分|挂科|不及格|几门|多少门|趋势|变化).*$/,'')
    }
  }
  if (name === 'get_gpa' && !args.scope) args.scope = /累计/.test(question) ?
    (/变化|趋势|历史/.test(question) ? 'history' : 'cumulative') : /学年/.test(question) ? 'year' : 'semester'
  return {name:name,args:args}
}

export function manualQueries(names: string[], question: string): ToolQuery[] {
  return names.map((name:string):ToolQuery => {
    const args: Filters = {}
    if (name === 'get_grades') args.all = !metric(question) && allGrades(question)
    return defaults(name,args,question)
  })
}

export function toolQueries(calls: ModelCall[], names: string[], question: string): ToolQuery[] {
  return calls.map((call:ModelCall):ToolQuery => {
    const name = call.function.name
    if (!names.includes(name)) throw new Error('Tool')
    const fields = definition(name).fields
    const args = JSON.parse(call.function.arguments) as Record<string,Object>
    if (!args || typeof args !== 'object' || Array.isArray(args)) throw new Error('Tool')
    for (const key of Object.keys(args)) {
      if (!fields.includes(key)) throw new Error('Tool')
      const schema = parameter(name,key)
      const value = args[key]
      if (schema.type === 'boolean') {
        if (typeof value !== 'boolean') throw new Error('Tool')
      } else if (schema.type === 'integer') {
        if (typeof value !== 'number' || !Number.isInteger(value) || value < 1 || value > 100) throw new Error('Tool')
      } else if (typeof value !== 'string' || value.length > 128 || (schema.enum ?
        !schema.enum.includes(value) : !question.includes(value))) throw new Error('Tool')
    }
    return defaults(name,JSON.parse(call.function.arguments) as Filters,question)
  })
}

function datesFor(phrase: string, now: number): number[] {
  const weekday = schoolDay(now)
  const date = /(?:(\d{4})[年/-])?(\d{1,2})[月/](\d{1,2})[日号]?/.exec(phrase) ??
    /(\d{4})-(\d{1,2})-(\d{1,2})/.exec(phrase)
  if (date) {
    const day = (date[1] || calendarDay(now).slice(0,4)) + '-' + date[2].padStart(2,'0') + '-' + date[3].padStart(2,'0')
    const stamp = Date.parse(day + 'T12:00:00+08:00')
    if (!Number.isFinite(stamp) || calendarDay(stamp) !== day) throw new Error('Tool')
    return [stamp]
  }
  const day = /(?:周|星期)([一二三四五六日天])/.exec(phrase)
  const start = (/下周|下星期/.test(phrase) ? 7 : 0) - weekday
  if (day) return [now + (start + '一二三四五六日'.indexOf(day[1].replace('天','日'))) * 86400000]
  if (/[本这下](周|星期)/.test(phrase)) return [0,1,2,3,4,5,6].map((i:number) => now + (start+i)*86400000)
  return [now + (/大后天/.test(phrase) ? 3 : /后天/.test(phrase) ? 2 : /明天|明日/.test(phrase) ? 1 : 0)*86400000]
}

function calendarDay(stamp: number): string {
  return new Date(stamp+28800000).toISOString().slice(0,10)
}

function lines(query: ToolQuery, origin: string, values: string[], trend: GradeEntry[] = []): ModelFact {
  const args = query.args
  const limit = args.limit ?? 20
  if (args.order === 'reverse') values.reverse()
  const body = args.operation === 'count' ? '匹配 ' + values.length + ' 条' :
    values.slice(0,limit).join('\n') + (values.length > limit ? '\n仅列前 ' + limit + ' 条' : '')
  const fact = new ModelFact(query,definition(query.name).label + ' · ' + origin + '\n' + (body || '没有匹配记录，不能推断为空闲'))
  if (args.operation !== 'count') fact.trend = (args.order === 'reverse' ? trend.slice(-limit) : trend.slice(0,limit))
  return fact
}

function schoolTime(raw: string): string {
  const dates = (JSON.parse(raw) as SchoolRow[]).map((r:SchoolRow) => checkedTime(r.checkedAt)).filter((d:string) => !!d)
  return dates.sort()[0] || '时间未知'
}

function scoreSummary(query:ToolQuery, entries:GradeEntry[], origin:string, question:string):ModelFact {
  const args = query.args
  const byTerm = /学期|对比|比较|变化|趋势/.test(question)
  const selected = entries.filter((v:GradeEntry) => !!args.kind || !v.note.includes('期中'))
  if (args.course && new Set(selected.map((v:GradeEntry) => v.title)).size > 1) {
    return lines(query,origin,['请先明确课程名称，再统计成绩。'])
  }
  const periods = byTerm ? Array.from(new Set(selected.map((v:GradeEntry) => v.term))) : ['所选范围']
  const summaries:string[] = []
  for (const term of periods) {
    const rows = selected.filter((v:GradeEntry) => !byTerm || v.term === term)
    let n = 0
    let sum = 0
    let weighted = 0
    let credits = 0
    let failed = 0
    for (const row of rows) {
      const score = Number(row.mark)
      if (!row.mark || !(score >= 0 && score <= 100)) {
        if (['不及格','不合格','未通过'].includes(row.mark)) failed++
        continue
      }
      if (score < 60) failed++
      n++
      sum += score
      const weight = Number(/(\d+(?:\.\d+)?) 学分$/.exec(row.note)?.[1] ?? 0)
      if (weight > 0 && Number.isFinite(weight)) {
        credits += weight
        weighted += weight * score
      }
    }
    let label = term + ' · 共 ' + rows.length + ' 次，百分制 ' + n + ' 次'
    if (args.operation !== 'weighted_average') label += '，均分 ' + (n ? (sum/n).toFixed(2) : '无可用数据')
    if (args.operation !== 'average') label += '，有效学分加权 ' + (credits ? (weighted/credits).toFixed(2) : '无可用数据')
    if (!['average','weighted_average'].includes(args.operation ?? '')) label += '，不及格 ' + failed + ' 次'
    summaries.push(label)
  }
  return lines(query,origin + ' · 本机按修读次数统计，' + (args.kind || '不含期中') + '，非校方学分绩',summaries)
}

function grades(query:ToolQuery, raw:string, origin:string, question:string): ModelFact {
  const args = query.args
  const scores = query.name === 'get_grades'
  const group = scores ? 'scores' : args.scope || 'semester'
  const entries = records(raw,group).filter((row:GradeEntry) =>
    (!args.term || gradeTerm(row.term) === gradeTerm(args.term)) &&
    (!args.kind || row.note.includes(args.kind) || row.details.includes(args.kind)) &&
    (!args.course || row.title.includes(args.course)))
  if (scores) {
    if (metric(question)) return scoreSummary(query,entries,origin,question)
    if (!args.all && (!args.course || entries.length > 1)) {
      return lines(query,origin,['请先明确课程、学期和修读类型，再查询具体成绩。'])
    }
    return lines(query,origin,entries.map((row:GradeEntry) => row.title + ' · ' + row.note + ' · ' + row.mark))
  }
  const label = group === 'semester' ? '各学期' : group === 'year' ? '各学年' : group === 'history' ? '累计历史' : '累计'
  return lines(query,origin + ' · ' + label,entries.map((row:GradeEntry) =>
    row.title + ' 学分绩 ' + (row.mark || '未知') + ' 排名 ' + (row.rank || '未知')),group === 'semester' ? entries : [])
}

function freeRoom(row: Card, text: string): boolean {
  const place = /([a-zA-Z]楼)\s*([0-9]{3})?/.exec(text)
  if (place && (!(row.note + row.title).includes(place[1]) || place[2] && !row.title.includes(place[2]))) return false
  const range = /第?(\d{1,2})(?:[-–—至到](\d{1,2}))?节/.exec(text)
  if (!range) return true
  const first = Number(range[1])
  const last = Number(range[2] ?? range[1])
  if (first < 1 || last < first || last > 12) return false
  for (let n = first; n <= last; n++) {
    const end = Math.ceil(n/2)*2
    if (!row.value.split('、').includes((end-1) + '-' + end + '节')) return false
  }
  return true
}

export async function readFact(s:Session, query: ToolQuery, question:string, current:()=>boolean): Promise<ModelFact> {
  const owner = s.account
  const check = ():boolean => current() && owner === s.account && availableTool(s,query.name)
  if (!check() || refusesTools(question)) throw new Error('Permission')
  const tool = definition(query.name)
  const args = query.args
  const now = Date.now()
  const text = question
  const dates = datesFor(text,now)
  const days = dates.map((d:number) => calendarDay(d))
  const specific = /今[天日]|明[天日]|后天|星期|周|\d{4}-\d{1,2}-\d{1,2}|\d{1,2}[月/]\d{1,2}/.test(text)
  if (query.name === 'get_tasks') {
    const rows = s.taskDocs.filter((d:TaskDoc) => {
      const due = (d.date || d.deadline || '').slice(0,10)
      return d.kind !== 'folder' && !d.removed && !d.done && !d.abandoned && !d.paused &&
        (specific ? days.includes(due) : due <= days[0]) && d.title.includes(args.keyword || '')
    })
    return lines(query,'本机未完成 · ' + (specific ? days.join('、') : '今天、此前及未定日期'),
      rows.map((d:TaskDoc) => d.title + ' · ' + (d.date || d.deadline || '未定日期')))
  }
  if (tool.section === tool.section.toUpperCase()) {
    const rows = await readFollow(s,{enabled:[],watches:[]},tool.section,check,true)
    if (!check()) throw new Error('Permission')
    return lines(query,'平台当前可见的首批条目',rows.map((row:FollowRow) => row.title + ' · ' + row.note)
      .filter((v:string) => v.includes(args.keyword || '')))
  }

  // 只读已有教务记录。没有本机副本或本人要求刷新时仅向平台取快照。
  let local = true
  const snapshot = async (section:string):Promise<string> => {
    if (!check()) throw new Error('Permission')
    const path = 'school/' + section
    const copy = s.schoolCopy(path)
    if (copy && !['[]','null'].includes(copy) && !/刷新|重新获取/.test(question)) return copy
    local = false
    const value = await s.api(path)
    if (!check()) throw new Error('Permission')
    return value
  }
  const raw = await snapshot(tool.section)
  if (!check()) throw new Error('Permission')
  const origin = ():string => (local ? '本机副本' : '平台快照') + '，未核实最新变化 · '
  if (tool.section === 'scores' || tool.section === 'gpa') return grades(query,raw,origin()+schoolTime(raw),question)
  if (tool.section === 'exams') {
    const available = examEntries(raw,true)
    const named = available.filter((exam:ExamEntry) => exam.title && question.includes(exam.title))
    const next = /下一场|下次/.test(question)
    const exams = (named.length ? named : available).filter((exam:ExamEntry) =>
      (!next || !exam.pending && exam.start > now) &&
      (exam.pending || exam.end > now) && (!specific || !exam.pending && days.includes(calendarDay(exam.start))) &&
      exam.title.includes(args.course || ''))
    return lines(query,origin()+schoolTime(raw),(next ? exams.slice(0,1) : exams).map((exam:ExamEntry) =>
      exam.title + ' · ' + exam.time + ' · ' + exam.place))
  }
  const rooms = tool.section === 'rooms'
  const batch = rooms ? JSON.parse(raw) as Batch | null : null
  const weeks = parseWeeks(rooms ? await snapshot('schedule/snapshot') : raw)
  if (!check()) throw new Error('Permission')
  const values: string[] = []
  for (const date of dates) {
    const week = weeks[todayIndex(weeks,date)]
    const day = schoolDay(date)
    const label = calendarDay(date) + ' · '
    if (!week || rooms && (!batch || batch.term !== week.term || !checkedTime(batch.checked_at))) {
      values.push(label + '学期或日期待核实')
    } else if (batch) {
      for (const card of roomCards(batch.rooms,week.number,day)) {
        if (freeRoom(card,text)) values.push(label + card.note + ' ' + card.title + ' 空闲 ' + card.value)
      }
    } else {
      const lessons = week.lessons.filter((v:Lesson) => v.day === day && v.name.includes(args.course || ''))
      for (const lesson of lessons) values.push(label + lesson.name + ' 第' + lesson.period + '节 ' + lesson.place + ' · 核实 ' + week.checked)
    }
  }
  return lines(query,origin()+(batch ? checkedTime(batch.checked_at)+' · 课表空闲不代表实际无人' : days.join('、')),values)
}
