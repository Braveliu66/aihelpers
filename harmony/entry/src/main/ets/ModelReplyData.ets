export function imageDomain(url:string): string {
  if (url.length > 2048 || /[\s\\\u0000-\u001f\u007f\u200b-\u200f\u202a-\u202e\u2066-\u2069]/.test(url)) return ''
  const match = /^https:\/\/([a-zA-Z0-9.-]+)(?::443)?(?:[/?][^#]*)?$/.exec(url)
  const host = match?.[1].toLowerCase() ?? ''
  if (host.length > 253 || !/\.[a-z]+$/.test(host) || /\.(local|localhost|internal|lan|home)$/.test(host) ||
    !host.split('.').every((part:string) => /^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$/.test(part))) return ''
  return host
}

export function publicAddress(value:string): boolean {
  if (value.includes(':')) return /^[23][0-9a-f]{3}:[0-9a-f:]+$/i.test(value) &&
    !/^(2001:0*:|2001:0?db8:|2002:)/i.test(value)
  const parts = value.split('.')
  if (parts.length !== 4 || !parts.every((part:string) => /^(0|[1-9]\d{0,2})$/.test(part) && Number(part) < 256)) return false
  const a = Number(parts[0])
  const b = Number(parts[1])
  return a > 0 && a < 224 && a !== 10 && a !== 127 && !(a === 100 && b >= 64 && b <= 127) &&
    !(a === 169 && b === 254) && !(a === 172 && b >= 16 && b <= 31) &&
    !(a === 192 && (b === 168 || b === 0)) && !(a === 198 && (b === 18 || b === 19))
}

export class ReplyBlock {
  kind: string
  value: string
  url: string = ''
  table: string[][] = []
  language: string = ''
  constructor(kind:string, value:string) {
    this.kind = kind
    this.value = value
  }
}

function cells(row:string):string[] {
  const columns:string[] = []
  let word = ''
  let inCode = false
  const line = row.trim().replace(/^\||\|$/g,'')
  for (let i = 0; i < line.length; i++) {
    const char = line.charAt(i)
    if (char === '`') inCode = !inCode
    if (char === '\\' && line.charAt(i + 1) === '|') {
      word += '|'
      i++
    } else if (char === '|' && !inCode) {
      columns.push(word.trim())
      word = ''
    } else word += char
  }
  columns.push(word.trim())
  return columns
}

// 只生成原生文本、表格和图片占位。长文本保持原样，避免流式分片反复创建大量组件。
export function replyBlocks(value:string):ReplyBlock[] {
  if (value.length > 64000) return [new ReplyBlock('text',value)]
  const rows = value.replace(/\r\n?/g,'\n').split('\n')
  const out:ReplyBlock[] = []
  for (let i = 0; i < rows.length; i++) {
    if (out.length >= 160) {
      out.push(new ReplyBlock('text',rows.slice(i).join('\n')))
      break
    }
    const line = rows[i].trim()
    if (!line) continue
    const fence = /^(```|~~~)(.*)$/.exec(line)
    if (fence) {
      const start = ++i
      while (i < rows.length && rows[i].trim() !== fence[1]) i++
      const language = fence[2].trim()
      const content = rows.slice(start,i).join('\n')
      const steps = content.split('\n').map((v:string) => v.trim()).filter((v:string) => !!v)
      const flow = language === 'flow' && i < rows.length && steps.length >= 2 && steps.length <= 6 &&
        steps.every((v:string) => v.length <= 60)
      const block = new ReplyBlock(flow ? 'flow' : 'code',flow ? steps.join('\n') : content)
      block.language = language
      out.push(block)
      continue
    }
    if (line.includes('|') && rows[i+1]?.includes('|')) {
      const headings = cells(line)
      const separator = cells(rows[i+1])
      if (headings.length > 1 && headings.length <= 12 && separator.length === headings.length &&
        separator.every((v:string) => /^:?-{3,}:?$/.test(v))) {
        const block = new ReplyBlock('table','')
        block.table.push(headings)
        i++
        while (rows[i+1]?.includes('|') && block.table.length < 80) {
          const row = cells(rows[i+1])
          if (row.length !== headings.length) break
          block.table.push(row)
          i++
        }
        out.push(block)
        continue
      }
    }
    const picture = /!\[([^\]]{0,180})\]\((https:\/\/[^\s)]{1,2048})\)/.exec(line)
    if (picture && imageDomain(picture[2])) {
      const before = line.slice(0,picture.index).trim()
      if (before) out.push(new ReplyBlock('text',before))
      const block = new ReplyBlock('image',picture[1])
      block.url = picture[2]
      out.push(block)
      const after = line.slice(picture.index + picture[0].length).trim()
      if (after) out.push(new ReplyBlock('text',after))
    } else if (/^#{1,6}\s/.test(line)) {
      out.push(new ReplyBlock('heading',line.replace(/^#{1,6}\s+/,'')))
    } else out.push(new ReplyBlock('text',line.replace(/^[-*+]\s+/,'• ')))
  }
  return out
}
