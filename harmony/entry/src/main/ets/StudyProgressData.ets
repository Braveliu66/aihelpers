export const progressLabels: string[] = ['门数', '学分', '学分类别', '课程模块']
const keys: string[] = ['counts', 'credits', 'categories', 'modules']
const fields: string[] = ['是否必修', '要求门数', '已完成门数', '未完成门数', '要求学分', '已完成学分',
  '未完成学分', '已完成门数|要求门数', '已完成学分|要求学分', '已完成模块数|要求模块数', '模块是否通过']

interface SchoolProgress {
  data: Record<string, Record<string, Object>[]>
}

export interface ProgressField {
  label: string
  value: string
}

export interface ProgressRow {
  title: string
  fields: ProgressField[]
}

export class StudyReport {
  message: string = '暂无已核实的学习进度'
  groups: ProgressRow[][] = []
}

function field(row: Record<string, Object>, key: string): string {
  const value = row[key]
  return typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean' ? String(value).trim() : ''
}

function progressRow(row: Record<string, Object>, label: string): ProgressRow {
  const title = field(row, '学分类别') || field(row, '模块名称') || '学习进度 · ' + label
  const lines: ProgressField[] = []
  for (const name of fields) {
    const value = field(row, name)
    if (value) lines.push({ label: name.replace('|', ' / '), value: value })
  }
  return { title: title, fields: lines }
}

export function studyReport(raw: string): StudyReport {
  const result = new StudyReport()
  let rows: SchoolProgress[]
  try {
    rows = JSON.parse(raw) as SchoolProgress[]
  } catch {
    return result
  }
  if (!Array.isArray(rows)) return result
  if (rows.length === 0) result.message = '暂未获取到完整记录'
  const data = rows[0]?.data
  if (!data || typeof data !== 'object' || Array.isArray(data)) return result
  result.message = ''
  result.groups = keys.map((key: string, index: number): ProgressRow[] => {
    const items = data[key]
    if (!Array.isArray(items)) return []
    return items.filter((row: Record<string, Object>) => row !== null && typeof row === 'object' && !Array.isArray(row))
      .map((row: Record<string, Object>) => progressRow(row, progressLabels[index]))
  })
  return result
}
