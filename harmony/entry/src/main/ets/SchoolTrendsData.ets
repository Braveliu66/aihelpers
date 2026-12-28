interface Snapshot {
  data: Record<string, Object>
  checkedAt: string
}

interface SchoolRecord extends Snapshot {
  scope: string
  history?: Snapshot[]
}

export class GradeEntry {
  title: string = ''
  term: string = ''
  note: string = ''
  details: string = ''
  mark: string = ''
  rank: string = ''
  exam: boolean = false
  order: number = 0
}

export function mayRead(owner: string, current: string, hidden: boolean): boolean {
  return !hidden && !!owner && owner === current
}

function field(data: Record<string, Object>, name: string): string {
  const value = data[name]
  return typeof value === 'number' || typeof value === 'string' ? String(value).trim() : ''
}

function text(data: Record<string, Object>, names: string[], labels: string[] = []): string {
  const lines: string[] = []
  names.forEach((name: string, i: number) => {
    const value = field(data, name)
    if (value) lines.push((labels[i] ?? name) + '  ' + value)
  })
  return lines.join('\n')
}

function order(term: string): number {
  const parts = /^(\d{4})(春|夏|秋)/.exec(term)
  return parts ? Number(parts[1]) * 3 + '春夏秋'.indexOf(parts[2]) : 0
}

function summary(data: Record<string, Object>): GradeEntry {
  const row = new GradeEntry()
  row.term = field(data, 'from')
  const to = field(data, 'to')
  row.title = row.term + (to && to !== row.term ? ' – ' + to : '')
  row.order = order(row.term)
  row.mark = field(data, 'average_text') || field(data, 'average')
  const rank = data['rank'] as number[]
  if (Array.isArray(rank) && rank.length === 2 && rank.every((v: number) => Number.isInteger(v)) &&
    rank[0] > 0 && rank[0] <= rank[1]) row.rank = rank.join(' / ')
  return row
}

function history(rows: SchoolRecord[]): GradeEntry[] {
  const timeline = new Map<number, GradeEntry>()
  for (const row of rows) {
    if (row.scope !== 'cumulative') continue
    const items: Snapshot[] = Array.isArray(row.history) ? row.history.slice() : []
    items.push(row)
    for (const snap of items) {
      if (!snap?.data || !/(Z|[+-]\d\d:\d\d)$/.test(snap.checkedAt)) continue
      const stamp = Date.parse(snap.checkedAt)
      const point = summary(snap.data)
      if (!Number.isFinite(stamp) || (!point.mark && !point.rank)) continue
      point.note = point.title
      point.title = new Date(stamp + 28800000).toISOString().slice(0, 19).replace('T', ' ')
      timeline.set(stamp, point)
    }
  }
  const points: GradeEntry[] = []
  for (const stamp of Array.from(timeline.keys()).sort((a: number, b: number) => a - b)) {
    const point = timeline.get(stamp)
    if (!point) continue
    const last = points[points.length - 1]
    if (last && last.rank === point.rank && last.note === point.note &&
      (last.mark === point.mark || (last.mark && point.mark && Number(last.mark) === Number(point.mark)))) continue
    points.push(point)
  }
  return points.reverse()
}

function score(record: SchoolRecord): GradeEntry {
  const row = new GradeEntry()
  const c = record.data['course'] as Record<string, Object>
  if (!c) return row
  row.term = record.scope
  row.order = order(row.term)
  row.title = field(c, '课程名称')
  row.mark = field(c, '最终成绩') || field(c, '成绩') || field(c, '总成绩') || '待公布'
  const flag = field(c, '是否考试课')
  row.exam = flag === '是'
  const kind = field(record.data, 'kind').replace(/成绩查询$/, '')
  const credit = field(c, '学分')
  row.note = [row.term, kind, credit ? credit + ' 学分' : ''].filter((v: string) => !!v).join(' · ')
  const fields = text(c, ['补考重修标记', '学生成绩类别', '开课院系', '课程性质', '课程类别', '参与学分绩',
    '成绩', '总成绩', '最终成绩', '成绩备注', '成绩提交时间'])
  row.details = (row.exam ? '考试课' : flag === '否' ? '非考试课' : '类型未标明') + (fields ? '\n' + fields : '')
  return row
}

export function records(raw: string, group: string): GradeEntry[] {
  if (!raw) return []
  const rows = JSON.parse(raw) as SchoolRecord[]
  if (!Array.isArray(rows)) throw new Error('records')
  if (group === 'history') return history(rows)
  const out: GradeEntry[] = []
  for (const record of rows) {
    const data = record.data
    if (!data) continue
    if (group === 'scores') {
      const entry = score(record)
      if (entry.title) out.push(entry)
      continue
    }
    if (record.scope !== group) continue
    const row = summary(data)
    if (group === 'courses') {
      row.title = field(data, 'name')
      row.note = ['term', 'nature', 'category'].map((key: string) => field(data, key)).filter((v: string) => !!v).join(' · ')
      row.order = order(field(data, 'term'))
      row.mark = field(data, 'score')
      row.details = text(data, ['credits', 'points'], ['学分', '学分绩'])
    } else {
      row.details = text(data, ['exam_points', 'exam_credits', 'failed_non_exam_credits', 'calculated_terms'],
        ['考试课学分绩之和', '考试课学分数之和', '考查课未通过学分', '计算学期数'])
      if (data['totalsScopeVerified'] === false) row.details += '\n合计项按校方原值展示，统计范围待核实。'
    }
    out.push(row)
  }
  return out.sort((a: GradeEntry, b: GradeEntry) => b.order - a.order)
}

export function scores(rows: GradeEntry[], term: string, query: string, examOnly: boolean): GradeEntry[] {
  const word = query.trim().toLowerCase()
  return rows.filter((row: GradeEntry) => (!term || row.term === term) &&
    (!examOnly || row.exam) && row.title.toLowerCase().includes(word))
}

export interface GradePoint {
  term: string
  label: string
  y: number
  connect: boolean
}

export function chart(rows: GradeEntry[], rank: boolean): GradePoint[] {
  const points: GradePoint[] = []
  let previous = 0
  let cohort = ''
  for (const row of rows.slice().reverse()) {
    const parts = row.rank.split(' / ')
    const value = rank ? parts[0] : row.mark
    if (!value || !row.order || !Number.isFinite(Number(value))) continue
    points.push({ term: row.term, label: rank ? '第' + value + '名' : value, y: Number(value),
      connect: row.order === previous + 1 && (!rank || cohort === parts[1]) })
    previous = row.order
    cohort = parts[1]
  }
  const values = points.map((point: GradePoint) => point.y)
  const low = Math.min(...values)
  const high = Math.max(...values)
  for (const point of points) {
    point.y = high === low ? 60 : 24 + (rank ? point.y - low : high - point.y) * 76 / (high - low)
  }
  return points
}
