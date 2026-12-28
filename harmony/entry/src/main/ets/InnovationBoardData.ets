interface InnovationRow {
  data?: Record<string, Object>
}

export interface InnovationField {
  label: string
  value: string
}

export interface InnovationItem {
  title: string
  credits: string
  fields: InnovationField[]
}

export interface InnovationGroup {
  category: string
  items: InnovationItem[]
}

const names = ['课程名称', '讲座名称', '项目名称', '竞赛名称', '公司名称', '论文名称', '专利名称']
const labels = ['学年学期', '年度', '类别', '类别名称', '项目类型', '成立时间', '发表时间', '出版年份', '发表年份',
  '结题状态', '审核状态']

function field(detail: Record<string, Object>, key: string): string {
  const value = detail[key]
  return typeof value === 'string' || typeof value === 'number' ? String(value).trim() : ''
}

function innovationItem(detail: Record<string, Object>, category: string): InnovationItem {
  const title = names.map((name: string) => field(detail, name)).find((value: string) => !!value)
  const credits = field(detail, '学分')
  const fields: InnovationField[] = []
  for (const label of labels) {
    const value = field(detail, label)
    if (value) fields.push({ label: label, value: value })
  }
  return { title: title ?? category, credits: credits ? credits + ' 学分' : '', fields: fields }
}

export function innovationGroups(raw: string): InnovationGroup[] {
  const rows = JSON.parse(raw) as InnovationRow[]
  if (!Array.isArray(rows)) throw new Error('innovation')
  const groups: InnovationGroup[] = []
  for (const row of rows) {
    const data = row?.data
    if (!data || typeof data !== 'object' || Array.isArray(data)) continue
    const category = typeof data['category'] === 'string' ? String(data['category']) : ''
    let group = groups.find((entry: InnovationGroup) => entry.category === category)
    if (!group) {
      group = { category: category, items: [] }
      groups.push(group)
    }
    const detail = data['detail'] as Record<string, Object>
    if (detail && typeof detail === 'object' && !Array.isArray(detail)) {
      group.items.push(innovationItem(detail, category))
    }
  }
  return groups
}
