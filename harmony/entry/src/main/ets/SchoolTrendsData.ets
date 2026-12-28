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
  courseNote: string = ''
  details: string = ''
  mark: string = ''
  rank: string = ''
  markChange: string = ''
  rankChange: string = ''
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

export function gradeTerm(term: string): string {
  return term.replace(/学期$/, '').replace(/季$/, '')
}

export function gradeSummary(rows: GradeEntry[], cumulative: GradeEntry[], term: string): GradeEntry {
  if (!term) return cumulative[0] ?? new GradeEntry()
  const match = rows.filter((row: GradeEntry) => gradeTerm(row.term) === gradeTerm(term))
  return match.length === 1 ? match[0] : new GradeEntry()
}

// 对齐校方原文的小数位，避免差值出现浮点尾数。
function markChange(current: string, previous: string): string {
  if (!/^\d+(\.\d+)?$/.test(current) || !/^\d+(\.\d+)?$/.test(previous)) return ''
  const a = current.split('.')
  const b = previous.split('.')
  const scale = Math.max(a[1]?.length ?? 0, b[1]?.length ?? 0)
  const delta = BigInt(a[0] + (a[1] ?? '').padEnd(scale, '0')) - BigInt(b[0] + (b[1] ?? '').padEnd(scale, '0'))
  if (delta === BigInt(0)) return '持平'
  const digits = delta.toString().replace('-', '').padStart(scale + 1, '0')
  const value = scale === 0 ? digits : digits.slice(0, -scale) + ('.' + digits.slice(-scale)).replace(/0+$/, '').replace(/\.$/, '')
  return (delta > BigInt(0) ? '↑ ' : '↓ ') + value
}

function compareTerms(rows: GradeEntry[]): void {
  for (let i = 0; i < rows.length - 1; i++) {
    const row = rows[i]
    const prior = rows[i + 1]
    if (!prior.order || row.order !== prior.order + 1 ||
      rows[i - 1]?.order === row.order || rows[i + 2]?.order === prior.order) continue
    row.markChange = markChange(row.mark, prior.mark)
    const before = prior.rank.split(' / ')
    const after = row.rank.split(' / ')
    if (prior.rank && row.rank && before[1] === after[1]) {
      const change = Number(before[0]) - Number(after[0])
      row.rankChange = change === 0 ? '持平' : (change > 0 ? '↑ ' : '↓ ') + Math.abs(change) + ' 名'
    }
  }
}

function summary(data: Record<string, Object>): GradeEntry {
  const row = new GradeEntry()
  row.term = field(data, 'from')
  const to = field(data, 'to')
  row.title = row.term && to && to !== row.term ? row.term + ' – ' + to : row.term || to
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
  const type = row.exam ? '考试课' : flag === '否' ? '非考试课' : '类型未标明'
  const extra = [kind, credit ? credit + ' 学分' : ''].filter((v: string) => !!v)
  row.note = [row.term].concat(extra).join(' · ')
  row.courseNote = [type].concat(extra).join(' · ')
  const fields = text(c, ['补考重修标记', '学生成绩类别', '开课院系', '课程性质', '课程类别', '参与学分绩',
    '成绩', '总成绩', '最终成绩', '成绩备注', '成绩提交时间'])
  row.details = row.term + ' · ' + type + (fields ? '\n' + fields : '')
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
  out.sort((a: GradeEntry, b: GradeEntry) => b.order - a.order)
  if (group === 'semester') compareTerms(out)
  return out
}

export function scores(rows: GradeEntry[], term: string, query: string, examOnly: boolean): GradeEntry[] {
  const word = query.trim().toLowerCase()
  return rows.filter((row: GradeEntry) => (!term || row.term === term) &&
    (!examOnly || row.exam) && row.title.toLowerCase().includes(word))
}

export interface GradePoint {
  term: string
  label: string
  value: number
  y: number
  connect: boolean
}

export function chartTicks(points: GradePoint[], rank: boolean): number[] {
  if (!points.length) return []
  const values = points.map((point: GradePoint) => point.value)
  const low = Math.floor(Math.min(...values))
  const step = Math.max(1, Math.ceil((Math.max(...values) - low) / 3))
  return [0, 1, 2, 3].map((i: number) => low + (rank ? i : 3 - i) * step)
}

export function termAt(points: GradePoint[], x: number, width: number): string {
  if (!points.length || width <= 0) return ''
  return points[Math.min(points.length - 1, Math.max(0, Math.floor(x / width)))].term
}

export function chart(rows: GradeEntry[], rank: boolean): GradePoint[] {
  const points: GradePoint[] = []
  let previous = 0
  let cohort = ''
  for (const row of rows.slice().reverse()) {
    const parts = row.rank.split(' / ')
    const value = rank ? parts[0] : row.mark
    if (!value || !row.order || !Number.isFinite(Number(value))) continue
    points.push({ term: row.term, label: rank ? '第' + value + '名' : value, value: Number(value), y: 0,
      connect: row.order === previous + 1 && (!rank || cohort === parts[1]) })
    previous = row.order
    cohort = parts[1]
  }
  const ticks = chartTicks(points, rank)
  for (const point of points) {
    point.y = 32 + 98 * (point.value - ticks[0]) / (ticks[3] - ticks[0])
  }
  return points
}
