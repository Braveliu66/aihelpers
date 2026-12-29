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

export interface ModelFunction {
  name: string
  arguments: string
}

export interface ModelCall {
  id: string
  type: string
  function: ModelFunction
  index?: number
}

export interface ToolParameter {
  type: string
  description: string
  enum?: string[]
  minimum?: number
  maximum?: number
}

interface ToolSchema {
  type: string
  additionalProperties: boolean
  properties: Record<string, ToolParameter>
}

interface ToolDefinition {
  name: string
  description: string
  parameters: ToolSchema
}

export interface ModelTool {
  type: string
  function: ToolDefinition
}

interface Picture {
  url: string
}

interface Part {
  type: string
  text?: string
  image_url?: Picture
}

export interface ModelMessage {
  role: string
  content: string | Part[]
  tool_calls?: ModelCall[]
  tool_call_id?: string
}

export interface ModelExtras {
  photo?: string
  tools?: ModelTool[]
  additions?: ModelMessage[]
  instruction?: string
}

interface Completion {
  model: string
  messages: ModelMessage[]
  tools?: ModelTool[]
  stream?: boolean
  stream_options?: StreamOptions
}

interface StreamOptions {
  include_usage: boolean
}

export function chatBody(info: ModelInfo, question: string, turns: string[] = [], streaming: boolean = false,
  context: string = '', extra: ModelExtras = {}): string {
  const content = question.trim()
  if (!content || content.length > 20000 || turns.length % 2 !== 0) throw new Error('Question')
  const messages: ModelMessage[] = []
  if (extra.instruction) messages.push({role:'system', content:extra.instruction})
  turns.concat([content]).forEach((turn: string, i: number) => {
    const text = i === 0 && context ? context + '\n\n' + turn : turn
    if (i === turns.length && extra.photo) {
      if (extra.photo.length > 699052 || !/^\/9j\/[a-zA-Z0-9+/]*={0,2}$/.test(extra.photo)) throw new Error('Question')
      const parts: Part[] = [{ type:'text', text:text },
        { type:'image_url', image_url:{ url:'data:image/jpeg;base64,' + extra.photo } }]
      messages.push({role:'user',content:parts})
    } else messages.push({role: i % 2 === 0 ? 'user' : 'assistant', content:text})
  })
  if (extra.additions) messages.push(...extra.additions)
  const request: Completion = { model: info.model, messages: messages }
  if (extra.tools?.length) request.tools = extra.tools
  if (streaming) {
    request.stream = true
    request.stream_options = { include_usage: true }
  }
  return JSON.stringify(request)
}

interface Choice {
  index?: number
  message?: ModelMessage
  delta?: ModelMessage
  finish_reason?: string
}

interface Meter {
  prompt_tokens?: number
  completion_tokens?: number
  total_tokens?: number
}

interface ResponseBody {
  error?: string
  usage?: Meter
  choices: Choice[]
}

export interface ModelAnswer {
  text: string
  input: number
  output: number
  tokens: number
  calls?: ModelCall[]
}

function tokens(value?: number): number {
  return value && Number.isSafeInteger(value) && value > 0 && value <= 10000000 ? value : 0
}

export function parseAnswer(raw: string): ModelAnswer {
  const data = JSON.parse(raw) as ResponseBody
  const choice = data.choices[0]
  if (!data.error && choice?.finish_reason === 'tool_calls') {
    return toolAnswer(choice.message?.content ?? '', choice.message?.tool_calls ?? [], data.usage)
  }
  if (choice?.message?.tool_calls?.length) throw new Error('Response')
  if (data.error || choice?.finish_reason && choice.finish_reason !== 'stop') throw new Error('Response')
  return finishAnswer(choice?.message?.content ?? '', data.usage)
}

function toolAnswer(content: string | Part[], calls: ModelCall[], usage?: Meter): ModelAnswer {
  if (typeof content !== 'string' || !Array.isArray(calls) || !calls.length || calls.length > 10 ||
    new Set(calls.map((c:ModelCall) => c.id)).size !== calls.length) throw new Error('Response')
  const answer = finishAnswer('tool',usage)
  answer.text = content
  answer.calls = calls.map((call:ModelCall):ModelCall => {
    const fn = call.function
    if (call.type !== 'function' || typeof call.id !== 'string' || !/^[\w.-]{1,128}$/.test(call.id) ||
      !fn || typeof fn.name !== 'string' || typeof fn.arguments !== 'string' ||
      fn.arguments.length > 2048) throw new Error('Response')
    return {id:call.id,type:'function',function:{name:fn.name,arguments:fn.arguments}}
  })
  return answer
}

function finishAnswer(text: string | Part[], usage?: Meter): ModelAnswer {
  if (typeof text !== 'string' || !text.trim()) throw new Error('Response')
  const input = tokens(usage?.prompt_tokens)
  const output = tokens(usage?.completion_tokens)
  const total = tokens(usage?.total_tokens)
  if (input && output && (usage?.total_tokens === undefined || total === input + output)) {
    return { text: text.trim(), input: input, output: output, tokens: input + output }
  }
  return { text: text.trim(), input: 0, output: 0, tokens: input && output ? 0 : total }
}

// Chat Completions may return a normal JSON response even when streaming was requested.
export class ModelStream {
  private buffer: string = ''
  private event: string[] = []
  private text: string = ''
  private usage?: Meter
  private done: boolean = false
  private lastShown: number = 0
  private calls: ModelCall[] = []
  private finishedCalls: boolean = false

  add(chunk: string, key: string, show: (value: string) => void): void {
    this.buffer += chunk
    if (this.buffer.trimStart().startsWith('{')) return
    let end = this.buffer.indexOf('\n')
    while (end !== -1) {
      const line = this.buffer.slice(0, end).replace(/\r$/, '')
      this.buffer = this.buffer.slice(end + 1)
      if (line.startsWith('data:')) {
        this.event.push(line.slice(5).trimStart())
      } else if (!line && this.event.length) {
        this.accept(this.event.join('\n'))
        this.event = []
      }
      end = this.buffer.indexOf('\n')
    }
    if (this.text && Date.now() - this.lastShown >= 48) {
      if (this.text.includes(key)) throw new Error('Response')
      this.lastShown = Date.now()
      // 凭据可能被拆到相邻两段。等下一段消除歧义再展示尾部。
      let hold = Math.min(key.length - 1, this.text.length)
      while (hold > 0 && !this.text.endsWith(key.slice(0, hold))) hold--
      if (hold < this.text.length) show(this.text.slice(0, this.text.length - hold))
    }
  }

  private accept(value: string): void {
    if (this.done) throw new Error('Response')
    if (value.trim() === '[DONE]') {
      this.done = true
      return
    }
    const data = JSON.parse(value) as ResponseBody
    if (data.error) throw new Error('Response')
    if (data.usage) this.usage = data.usage
    const choice = data.choices?.[0]
    if (!choice || choice.index) return
    if (choice.finish_reason && !['stop','tool_calls'].includes(choice.finish_reason)) throw new Error('Response')
    if (this.finishedCalls) throw new Error('Response')
    for (const fragment of choice.delta?.tool_calls ?? []) {
      const index = fragment.index ?? -1
      if (!Number.isInteger(index) || index < 0 || index > this.calls.length || index >= 10) throw new Error('Response')
      if (index === this.calls.length) {
        this.calls.push({id:'',type:'',function:{name:'',arguments:''}})
      }
      const call = this.calls[index]
      call.id += fragment.id ?? ''
      call.type += fragment.type ?? ''
      call.function.name += fragment.function?.name ?? ''
      call.function.arguments += fragment.function?.arguments ?? ''
      if (call.function.arguments.length > 2048) throw new Error('Response')
    }
    this.finishedCalls = choice.finish_reason === 'tool_calls'
    const part = choice.delta?.content ?? choice.message?.content
    if (typeof part === 'string') this.text += part
  }

  finish(): ModelAnswer {
    if (this.buffer.trimStart().startsWith('{') && !this.text) return parseAnswer(this.buffer)
    if (!this.done) throw new Error('Response')
    if (this.finishedCalls) return toolAnswer(this.text,this.calls,this.usage)
    if (this.calls.length) throw new Error('Response')
    return finishAnswer(this.text, this.usage)
  }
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
