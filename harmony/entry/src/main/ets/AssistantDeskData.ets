import type { Session } from './Session'
import type { Account } from './Account'

export interface DeskVersion {
  title: string
  body: string
}

export interface DeskCard extends DeskVersion {
  id: string
  enabled: boolean
  locked: boolean
  history: DeskVersion[]
}

export interface SkillPreview extends DeskVersion {
  warning: string
}

export function deskKey(memory: boolean): string {
  return memory ? 'assistant.memory.v1' : 'assistant.skills.v1'
}

export function revise(previous: DeskCard | undefined, id: string, title: string, body: string, memory: boolean): DeskCard {
  if (!id || !title.trim() || !body.trim() || title.includes('\u0000') || body.includes('\u0000')) {
    throw new Error('请填写有效标题与内容')
  }
  if (previous?.locked) throw new Error('请先解锁版本')
  const saved: DeskVersion[] = []
  if (previous && !memory) {
    if (previous.title === title.trim() && previous.body === body.trim()) return previous
    saved.push({ title: previous.title, body: previous.body })
  }
  return { id: id, title: title.trim(), body: body.trim(), enabled: previous?.enabled ?? true, locked: false,
    history: previous && !memory ? saved.concat(previous.history) : [] }
}

function builtIn(title: string, body: string): DeskCard {
  return revise(undefined, title, title, body, false)
}

function valid(v: DeskVersion): boolean {
  return !!v.title.trim() && !!v.body.trim()
}

export function loadDesk(raw: string, memory: boolean): DeskCard[] {
  if (!raw) {
    if (memory) return []
    return [
      builtIn('备考规划', '核对考试日期及范围\n标出最薄弱的两章\n避开固定课程，把复习和模拟题分开安排'),
      builtIn('听力陪练', '选一小段听力材料，先盲听\n写下听到的词，对照原文找出漏听的连读\n跟读两遍，再脱离原文复测'),
      builtIn('错题分析', '先让我说出思路\n找出第一处错误，只给一个提示\n等我再试，再按需要给出完整解答'),
      builtIn('课程复习', '选一门刚学的课\n合上讲义回忆三个知识点\n打开资料核对，再做一道变式题'),
      builtIn('资料整理', '核对资料主题和出处\n按概念、证据、疑问分组\n标注原始页码和仍需查证的内容'),
      builtIn('招聘筛选', '选定岗位和地区\n逐条核对学历、专业与截止日期，缺失项标为待核实\n按优先级整理申请清单'),
      builtIn('每周复盘', '回看本周目标和完成情况\n记录收获和实际障碍\n挑一件下周可以立即开始的事'),
      builtIn('空闲时间安排', '检查课程和待办\n确定可用时长并留出路程\n选择一项能完成的练习或休息')
    ]
  }
  const cards = JSON.parse(raw) as DeskCard[]
  if (!Array.isArray(cards) || new Set(cards.map((c: DeskCard) => c.id)).size !== cards.length ||
    !cards.every((c: DeskCard) => !!c.id.trim() && valid(c) && typeof c.enabled === 'boolean' &&
      typeof c.locked === 'boolean' && Array.isArray(c.history) && c.history.every(valid) &&
      (!memory || (!c.history.length && !c.locked)))) throw new Error('无法读取本机资料')
  return cards
}

export function saveDesk(s: Session, owner: Account | undefined, memory: boolean, raw: string, next: DeskCard[]): string {
  const key = deskKey(memory)
  if (!owner || s.demo || !s.signedIn || owner !== s.account || s.readLocal(key) !== raw) {
    throw new Error('账号或资料已变化，请重新打开')
  }
  const value = JSON.stringify(next)
  if (!s.saveLocal(key, value)) throw new Error('本机保存失败，请重试')
  return value
}

export function replaceCard(cards: DeskCard[], id: string, card?: DeskCard): DeskCard[] {
  const others = cards.filter((c: DeskCard) => c.id !== id)
  return card ? [card].concat(others) : others
}

export function searchDesk(cards: DeskCard[], query: string): DeskCard[] {
  const words = query.trim().toLowerCase().split(/\s+/)
  return cards.filter((c: DeskCard) => {
    const value = (c.title + '\n' + c.body).toLowerCase()
    return words.every((word: string) => value.includes(word))
  })
}

export function practice(card: DeskCard): string[] {
  return card.enabled ? card.body.split(/\r?\n/).map((line: string) => line.trim()).filter((v: string) => !!v) : []
}

export function draftText(card: DeskCard, memory: boolean): string {
  if (!card.enabled) throw new Error('请先恢复使用')
  return (memory ? '本次参考记忆' : '本次练习方法') + '「' + card.title + '」\n' + card.body
}

export function skillDraft(raw: string): SkillPreview {
  const invalid = '请检查 SKILL.md 的名称、描述和正文'
  const lines = raw.replace(/^\ufeff/, '').split(/\r\n?|\n/)
  if (raw.includes('\u0000') || lines.shift()?.trim() !== '---') throw new Error(invalid)
  const end = lines.findIndex((v: string) => v.trimEnd() === '---')
  if (end < 0) throw new Error(invalid)
  const fields = new Map<string, string>()
  let key = ''
  for (const line of lines.slice(0, end)) {
    if (!line.trim() || line.trimStart().startsWith('#')) continue
    if (key && /^\s/.test(line)) {
      fields.set(key, (fields.get(key) + ' ' + line.trim()).trim())
      continue
    }
    const match = /^([A-Za-z][\w-]*):\s*(.*)$/.exec(line)
    if (!match || fields.has(match[1]) || /^[&*!]/.test(match[2])) throw new Error(invalid)
    key = match[1]
    fields.set(key, match[2].trim().replace(/^['"]|['"]$/g, '').replace(/^[>|][-+]?$/, ''))
  }
  const title = fields.get('name') || ''
  const description = fields.get('description') || ''
  const text = lines.slice(end + 1).join('\n').trim()
  if (!/^[a-z0-9]+(-[a-z0-9]+)*$/.test(title) || title.length > 64 || !description ||
    description.length > 1024 || !text) throw new Error(invalid)
  const extra = Array.from(fields.keys()).filter((v: string) => !['name', 'description', 'version', 'license'].includes(v))
  return { title: title, body: description + '\n\n' + text,
    warning: '仅保存文本。不会调用工具、运行脚本或下载附件。' + (extra.length ? '未启用的声明 · ' + extra.join('、') : '') }
}

export function unsupportedSkill(body: string): boolean {
  return /\b(bash|sh|zsh|powershell|cmd|python\d*|node|npm|pip\d*|curl|wget|sudo|terminal|mcp|shell)\b/i.test(body) ||
    /(?:scripts|assets|references)[/\\]|\.(?:py|sh|ps1|bat|exe|js)\b|~~~|\x60{3}/i.test(body) ||
    /执行脚本|运行脚本|终端执行|调用工具|调用\s*API|下载文件|上传文件|发送邮件|自动删除|删除所有/i.test(body)
}
