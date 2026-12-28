import { examTime } from './Timetable'

interface ExamRecord {
  data: Record<string, Object>
}

export class ExamEntry {
  title: string = ''
  type: string = ''
  time: string = ''
  place: string = ''
  start: number = NaN
  end: number = NaN
  pending: boolean = true
}

function field(data: Record<string, Object>, name: string): string {
  const value = data[name]
  return typeof value === 'number' || typeof value === 'string' ? String(value).trim() : ''
}

function shortDate(start: number, end: number): string {
  const day = new Date(start + 28800000)
  return (day.getUTCMonth() + 1) + '月' + day.getUTCDate() + '日 周' + '日一二三四五六'.charAt(day.getUTCDay()) +
    ' ' + day.toISOString().slice(11, 16) + ' – ' + new Date(end + 28800000).toISOString().slice(11, 16)
}

export function examEntries(raw: string, excludeCancelled: boolean = false): ExamEntry[] {
  const records = JSON.parse(raw) as ExamRecord[]
  if (!Array.isArray(records)) throw new Error('考试记录格式异常')
  const rows: ExamEntry[] = []
  for (const record of records) {
    const data = record?.data
    if (!data || typeof data !== 'object' || Array.isArray(data)) continue
    const row = new ExamEntry()
    const text = field(data, '考试具体时间')
    if (excludeCancelled && (String(data['cancelled']) === 'true' || text.includes('取消'))) continue
    row.start = examTime(text, field(data, 'start'))
    row.end = examTime(text, field(data, 'end'))
    row.pending = String(data['pending']).toLowerCase() === 'true' || !(row.end > row.start)
    row.title = field(data, '课程名称')
    row.type = field(data, 'type') || field(data, '考试时间段') || '类型未提供'
    row.time = row.pending ? text || '时间待定' : shortDate(row.start, row.end)
    row.place = (field(data, '考试地点') || '考场待定') + '   ·   座位 ' + (field(data, '座位号') || '待定')
    rows.push(row)
  }
  // Android sortedBy(start) places missing starts first, including in the pending group.
  return rows.sort((a: ExamEntry, b: ExamEntry) =>
    (Number.isFinite(a.start) ? a.start : -Infinity) - (Number.isFinite(b.start) ? b.start : -Infinity))
}

export function countdown(row: ExamEntry, now: number): string {
  if (row.pending || row.end <= now) return ''
  const seconds = Math.floor((row.start - now) / 1000)
  if (seconds <= 0) return '进行中'
  if (seconds < 3600) return '还有 ' + Math.ceil(seconds / 60) + ' 分钟'
  if (seconds < 86400) return '还有 ' + Math.floor(seconds / 3600) + ' 小时'
  return '还有 ' + Math.floor(seconds / 86400) + ' 天'
}

export class ExamList {
  labels: string[] = []
  rows: ExamEntry[] = []
  empty: string = ''
}

export function examList(entries: ExamEntry[], selected: number, now: number): ExamList {
  const view = new ExamList()
  const counts = [0, 0, 0]
  for (const row of entries) {
    const group = row.pending ? 1 : row.end <= now ? 2 : 0
    counts[group]++
    if (group === selected) view.rows.push(row)
  }
  if (selected === 2) view.rows.reverse()
  view.labels = ['待考试', '时间待定', '已结束'].map((name: string, i: number) => name + ' ' + counts[i])
  if (!view.rows.length) view.empty = entries.length ? '本组暂无考试' : '暂无已核实的考试记录'
  return view
}

export function sampleExams(now: number): string {
  const today = new Date(now + 28800000)
  const year = today.getUTCFullYear() + (today.getUTCMonth() === 0 && today.getUTCDate() < 5 ? 0 : 1)
  const yesterday = new Date(now + 28800000 - 86400000).toISOString().slice(0, 10)
  const rows: ExamRecord[] = [
    { data: { '课程名称': '大学物理', '考试具体时间': year + '年1月5日', 'start': '9:00', 'end': '11:00',
      '考试地点': '实验楼 301', '座位号': '11', 'type': '期末' } },
    { data: { '课程名称': '高等数学', '考试具体时间': year + '年1月8日', 'start': '14:00', 'end': '16:00',
      '考试地点': '主楼 203', '座位号': '18', 'type': '期末' } },
    { data: { '课程名称': '程序设计', '考试具体时间': '上机时间待定', 'pending': true, '考试时间段': '上机' } },
    { data: { '课程名称': '大学英语', '考试具体时间': yesterday, 'start': '8:30', 'end': '10:00',
      '考试地点': '主楼 101', '座位号': '7', 'type': '期中' } }
  ]
  return JSON.stringify(rows)
}
