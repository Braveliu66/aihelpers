import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { resolve, relative, sep } from 'node:path'

const root = fileURLToPath(new URL('../../', import.meta.url))
const out = resolve(root, '.local/arch-preview')
const read = path => readFileSync(resolve(root, path), 'utf8').replaceAll('\r\n', '\n')
const docs = read('docs/02-系统架构.md')
const diagrams = []
const files = new Set(readdirSync(resolve(root, '.arch'), { recursive: true })
  .filter(path => path.endsWith('.mmd')).map(path => path.split(sep).join('/')))

for (const section of docs.split(/^## /m)) {
  const group = section.split('\n')[0].replace(/^# /, '')
  for (const [, label, file] of section.matchAll(/\[([^\]]+)\]\(\.\.\/\.arch\/([^)]+\.mmd)\)/g)) {
    if (!files.delete(file)) throw Error('图文件重复或不存在 ' + file)
    const source = read('.arch/' + file)
    const title = source.match(/^title: (.+)$/m)?.[1]
    const refs = source.match(/^%% 核对依据（仓库根目录） (.+)$/m)?.[1].split(/\s+/)
    if (!title || !refs) throw Error('缺少标题或核对依据 ' + file)
    for (const ref of refs) {
      const path = resolve(root, ref)
      if (relative(root, path).startsWith('..') || !existsSync(path)) throw Error(file + ' 引用无效 ' + ref)
    }
    diagrams.push({ group, label, file, source, title, refs })
  }
}
if (files.size || !diagrams.length) throw Error('请在系统架构中链接所有图 ' + [...files].join(', '))
if (!existsSync(resolve(out, 'node_modules/mermaid/dist/mermaid.min.js'))) {
  throw Error('请按 README 中的步骤准备 Mermaid')
}
const json = JSON.stringify(diagrams).replaceAll('<', '\\u003c')
const html = read('docs/architecture/view.html').replace('/*DIAGRAMS*/', () => json)
writeFileSync(resolve(out, 'index.html'), html)
console.log('架构图已生成', diagrams.length, resolve(out, 'index.html'))
