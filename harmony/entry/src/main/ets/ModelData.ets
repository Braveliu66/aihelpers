export interface ModelInfo {
  endpoint: string
  host: string
  model: string
  input: string
  output: string
}

export interface ModelCredential {
  info: ModelInfo
  key: string
}

export interface Preset {
  name: string
  base: string
  model: string
}

export const presets: Preset[] = [
  { name: 'DeepSeek', base: 'https://api.deepseek.com', model: 'deepseek-flash' },
  { name: '通义千问', base: 'https://dashscope.aliyuncs.com/compatible-mode/v1', model: 'qwen-plus' },
  { name: 'OpenAI', base: 'https://api.openai.com/v1', model: 'gpt-4.1-mini' },
  { name: '自定义', base: '', model: '' }
]

function rate(value: string): boolean {
  return /^[0-9]{1,6}(\.[0-9]{1,6})?$/.test(value) && Number(value) > 0 && Number(value) <= 100000
}

export function modelInfo(base: string, name: string, input: string = '', output: string = ''): ModelInfo {
  const url = base.trim().replace(/\/+$/, '')
  const match = /^https:\/\/([a-zA-Z0-9.-]+)(:[0-9]{1,5})?((?:\/[a-zA-Z0-9._~-]+)*)$/.exec(url)
  if (!match || url.length > 512 || match[1].length > 253 ||
    !match[1].split('.').every((label: string) => /^[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?$/.test(label)) ||
    (match[2] && (Number(match[2].slice(1)) < 1 || Number(match[2].slice(1)) > 65535)) ||
    match[3].split('/').some((part: string) => part === '.' || part === '..')) throw new Error('Endpoint')
  const model = name.trim()
  if (!/^[A-Za-z0-9_./:-]{1,128}$/.test(model)) throw new Error('Model')
  if ((input || output) && !(rate(input) && rate(output))) throw new Error('Rates')
  return { endpoint: url.endsWith('/chat/completions') ? url : url + '/chat/completions',
    host: match[1] + (match[2] ?? ''), model: model, input: input, output: output }
}

export function credential(info: ModelInfo, value: string, previous?: ModelCredential): ModelCredential {
  const key = value || (previous?.info.endpoint === info.endpoint ? previous.key : '')
  if (typeof key !== 'string' || !/^[!-~]{1,2048}$/.test(key) ||
    info.model === key || info.endpoint.includes('/' + key + '/')) throw new Error('Key')
  return { info: info, key: key }
}

interface Message {
  role: string
  content: string
}

interface Completion {
  model: string
  messages: Message[]
}

export function chatBody(info: ModelInfo, question: string): string {
  const content = question.trim()
  if (!content || content.length > 20000) throw new Error('Question')
  const request: Completion = { model: info.model, messages: [{ role: 'user', content: content }] }
  return JSON.stringify(request)
}

interface Choice {
  message: Message
}

interface Meter {
  prompt_tokens?: number
  completion_tokens?: number
  total_tokens?: number
}

interface ResponseBody {
  usage?: Meter
  choices: Choice[]
}

export interface ModelAnswer {
  text: string
  input: number
  output: number
  tokens: number
}

function tokens(value?: number): number {
  return value && Number.isSafeInteger(value) && value > 0 && value <= 10000000 ? value : 0
}

export function parseAnswer(raw: string): ModelAnswer {
  const data = JSON.parse(raw) as ResponseBody
  const text = data.choices[0]?.message?.content
  if (typeof text !== 'string' || !text.trim()) throw new Error('Response')
  const input = tokens(data.usage?.prompt_tokens)
  const output = tokens(data.usage?.completion_tokens)
  const total = tokens(data.usage?.total_tokens)
  if (input && output && (data.usage?.total_tokens === undefined || total === input + output)) {
    return { text: text.trim(), input: input, output: output, tokens: input + output }
  }
  return { text: text.trim(), input: 0, output: 0, tokens: input && output ? 0 : total }
}

export class ModelUsage {
  day: string = ''
  name: string = ''
  calls: number = 0
  tokens: number = 0
  input: number = 0
  output: number = 0
  missing: number = 0
  unknown: number = 0
  cost: number = 0
}

function day(ms: number): string {
  return new Date(ms + 28800000).toISOString().slice(0, 10)
}

function usageRows(raw: string): ModelUsage[] {
  const rows: ModelUsage[] = raw ? JSON.parse(raw) as ModelUsage[] : []
  if (!Array.isArray(rows) || !rows.every((r: ModelUsage) => typeof r.name === 'string' &&
    /^[0-9]{4}-[0-9]{2}-[0-9]{2}$/.test(r.day) &&
    [r.calls, r.tokens, r.input, r.output, r.missing, r.unknown, r.cost]
      .every((v: number) => Number.isSafeInteger(v) && v >= 0))) throw new Error('Usage')
  return rows
}

export function recordCall(raw: string, info: ModelInfo, answer?: ModelAnswer, now: number = Date.now()): string {
  const rows = usageRows(raw)
  const date = day(now)
  let row = rows.find((r: ModelUsage) => r.day === date && r.name === info.model)
  if (!row) {
    row = new ModelUsage()
    row.day = date
    row.name = info.model
    rows.push(row)
  }
  row.calls++
  row.tokens += answer?.tokens ?? 0
  row.input += answer?.input ?? 0
  row.output += answer?.output ?? 0
  if (!answer?.tokens) row.missing++
  if (info.input && info.output && answer?.input && answer.output) {
    row.cost += Math.ceil((Math.round(Number(info.input) * 1000000) * answer.input +
      Math.round(Number(info.output) * 1000000) * answer.output) / 1000000)
  } else row.unknown++
  return JSON.stringify(rows)
}

export function reportUsage(raw: string, period: string, now: number = Date.now()): ModelUsage[] {
  const today = day(now)
  const models = new Map<string, ModelUsage>()
  usageRows(raw).forEach((row: ModelUsage) => {
    if (period === '今日' && row.day !== today ||
      period === '本月' && (!row.day.startsWith(today.slice(0, 7)) || row.day > today)) return
    const sum = models.get(row.name) ?? new ModelUsage()
    sum.name = row.name
    sum.calls += row.calls
    sum.tokens += row.tokens
    sum.input += row.input
    sum.output += row.output
    sum.missing += row.missing
    sum.unknown += row.unknown
    sum.cost += row.cost
    models.set(row.name, sum)
  })
  return Array.from(models.values())
}
