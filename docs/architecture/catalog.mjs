import { readdirSync, readFileSync, realpathSync, statSync } from 'node:fs'
import { resolve, relative, isAbsolute } from 'node:path'
import { fileURLToPath } from 'node:url'

export const rootDir = fileURLToPath(new URL('../../', import.meta.url))
export const read = path => readFileSync(path,'utf8').replaceAll('\r\n','\n')

// Dependency arrows are intentionally limited to the domain overview, not arbitrary Mermaid.
export function edges(source) {
  return Array.from(source.matchAll(/^\s*(\w+)(?:\["[^"]+"\])?\s*-->\s*(?:\|([^|]*)\|\s*)?(\w+)/gm),
    ([,from,label='',to]) => ({from:from.toLowerCase(),to:to.toLowerCase(),label}))
}

// Match declarations in the three test conventions used by this repository.
function declared(path, source, name) {
  const re = path.endsWith('.kt') ? /^\s*(?:@Test\s+)?fun\s+(\w+)\s*\(/gm
    : path.endsWith('.rs') ? /^\s*(?:async\s+)?fn\s+(\w+)\s*\(/gm
    : /^\s*test\(\s*['"](.+?)['"]\s*,/gm
  return [...source.matchAll(re)].some(match=>match[1]===name)
}

export function loadCatalog(root = rootDir) {
  const docs = read(resolve(root,'docs/02-系统架构.md'))
  const files = new Set(readdirSync(resolve(root,'.arch'), {recursive:true})
    .filter(f=>f.endsWith('.mmd')).map(f=>f.replaceAll('\\','/')))
  const diagrams = []
  const topicsByName = new Set()
  for (const section of docs.split(/^## /m)) {
    const group = section.split('\n')[0].replace(/^# /,'')
    for (const match of section.matchAll(/\[([^\]]+)\]\(\.\.\/\.arch\/([^)]+\.mmd)\)/g)) {
      const [,label,file] = match
      const fail = msg => { throw Error(file+' · '+msg) }
      if (!files.delete(file)) fail('图文件重复或不存在')
      function check(path) {
        if (!path || /[:\\?#]/.test(path) || path.split('/').some(x=>!x || x==='..' || (x.startsWith('.') && x!=='.arch')))
          fail('非法路径 '+path)
        const target = resolve(root,path)
        if (!statSync(target,{throwIfNoEntry:false})?.isFile()) fail('找不到 '+path)
        const rel = relative(realpathSync(root),realpathSync(target))
        if (rel.startsWith('..') || isAbsolute(rel)) fail('路径越界 '+path)
        return target
      }
      const source = read(check('.arch/'+file))
      const title = source.match(/^title: (.+)$/m)?.[1].trim()
      const refs = source.match(/^%% 核对依据（仓库根目录） (.+)$/m)?.[1].trim().split(/\s+/)
      if (!title || !refs || !/^(flowchart |sequenceDiagram|stateDiagram-v2|classDiagram|erDiagram)/m.test(source))
        fail('缺少标题、核对依据或图类型')
      refs.forEach(check)
      function sectionLink(value) {
        const [path,label,...extra]=value.split('#')
        if (!path.startsWith('docs/') || !path.endsWith('.md') || !label || extra.length) fail('专题章节格式错误 '+value)
        const headings=read(check(path)).split('\n').filter(s=>/^#{1,6} /.test(s)).map(s=>s.replace(/^#+ +/,'').trim())
        const slug=s=>s.toLowerCase().replace(/[^\p{L}\p{N}_ -]/gu,'').replaceAll(' ','-')
        if (!headings.includes(label) || headings.filter(s=>slug(s)===slug(label)).length!==1)
          fail('专题章节不存在或不唯一 '+value)
        return {label,path:path+'#'+slug(label)}
      }
      const tests=[], adrs=[], patterns=[], scope={}, gaps=[], topics=[]
      for (const line of source.split('\n').filter(l=>l.startsWith('%% @'))) {
        const parts = line.slice(3).trim().split(/\s*\|\s*/)
        const [kind,...rest] = parts[0].split(/\s+/)
        const path = rest.join(' ')
        if (!path || parts.some(x=>!x)) fail('注释不完整 '+line)
        if (kind==='@test' && parts.length===3) {
          const [,name,rule] = parts
          if (!declared(path,read(check(path)),name)) fail('缺少测试 '+path+' · '+name)
          tests.push({path,name,rule})
        } else if (kind==='@topic' && parts.length===5) {
          if (!/^[\p{L}\p{N}][\p{L}\p{N} _-]*$/u.test(path) || topicsByName.has(path.toLowerCase()))
            fail('专题名重复或包含不安全字符 '+path)
          topicsByName.add(path.toLowerCase())
          topics.push({ name:path, requirement:sectionLink(parts[1]), acceptance:sectionLink(parts[2]),
            related:parts[3].split(/\s+/), rule:parts[4] })
        } else if (kind==='@adr' && parts.length===1) {
          check(path)
          adrs.push(path)
        } else if (kind==='@platform' && parts.length===2 && ['Android','鸿蒙','学生 Web'].includes(path)) {
          if (scope[path]) fail('重复的端差异 '+path)
          scope[path]=parts[1]
        } else if (kind==='@gap' && parts.length===1) {
          gaps.push(path)
        } else if (kind==='@pattern' && parts.length===2) {
          patterns.push({name:path,boundary:parts[1]})
        } else fail('无法识别 '+line)
      }
      if (!tests.length && !gaps.length) fail('请注明关联用例或验证缺口')
      const domain = file.includes('/') ? file.split('/')[0] : ''
      const row = section.slice(match.index).split('\n')[0]
      const acceptance = row.match(/\[([^\]]+)\]\((05-测试与验收\.md#[^)]+)\)/)
      diagrams.push({group,domain,label,file,source,title,refs,tests,adrs,patterns,scope,gaps,topics,
        acceptance:acceptance && {label:acceptance[1],path:'docs/'+acceptance[2]}})
    }
  }
  if (files.size || !diagrams.length) throw Error('请在系统架构中链接所有图 '+[...files].join(', '))
  for (const d of diagrams) for (const t of d.topics) for (const file of t.related)
    if (file===d.file || !diagrams.some(g=>g.file===file)) throw Error('专题关联图错误 '+t.name+' · '+file)
  const overview = diagrams.find(g=>g.file==='domains.mmd')
  if (overview) {
    const ids = new Set(diagrams.filter(d=>d.file.endsWith('/flow.mmd')).map(d=>d.domain))
    const nodes = [...overview.source.matchAll(/\b(\w+)\["/g)].map(m=>m[1]).filter(n=>/^[A-Z]/.test(n))
    for (const n of [...nodes.map(x=>x.toLowerCase()),...edges(overview.source).flatMap(e=>[e.from,e.to])])
      if (!ids.has(n)) throw Error('总图没有对应业务主图 '+n)
    for (const d of diagrams) if (d.domain && (!ids.has(d.domain) || !nodes.some(n=>n.toLowerCase()===d.domain)))
      throw Error('缺少总图节点或主流程 '+d.file)
  }
  return diagrams
}

export function selectContext(graphs, query) {
  const normalized=query.trim().replaceAll('\\','/')
  const path=isAbsolute(normalized) ? relative(rootDir,normalized).replaceAll('\\','/') : normalized
  const q=path.toLowerCase().replace(/^\.\//,'').replace(/^\.arch\//,'')
  if (!q) return []
  const exact=graphs.filter(g=>g.topics.some(t=>t.name.toLowerCase()===q))
  if (exact.length) return exact
  const hits=graphs.filter(g=>[g.file,g.domain,...g.refs,...g.adrs,...g.tests.map(t=>t.path)]
    .some(x=>x.toLowerCase()===q || x.toLowerCase().endsWith('/'+q)))
  const primary=hits.filter(g=>g.domain)
  if (hits.length) return (primary.length ? primary : hits).sort((a,b)=>a.file.length-b.file.length)
  if (q.includes('/') || /\.\w+$/.test(q)) return []
  const named=graphs.filter(g=>g.topics.some(t=>q.includes(t.name.toLowerCase())))
  if (named.length) return named
  const words=[...new Intl.Segmenter('zh',{granularity:'word'}).segment(q)]
    .filter(w=>w.isWordLike && w.segment.length>1).map(w=>w.segment)
  const ranked=graphs.map(g=>{
    const title=(g.label+' '+g.title).toLowerCase()
    const text=g.source.split('\n').filter(s=>!s.startsWith('%%')).join('\n').toLowerCase()
    const score=(title.includes(q)?15:0)+words.reduce((n,w)=>n+(title.includes(w)?5:text.includes(w)?1:0),0)
    return {g,score}
  }).filter(r=>r.score>0).sort((a,b)=>b.score-a.score)
  return ranked.filter(r=>r.score>=ranked[0].score*0.75).map(r=>r.g)
}

export function findPatterns(graphs) {
  const groups=new Map()
  const add=(name,graph,boundary,explicit)=>{
    const group=groups.get(name) || {name,explicit,items:[]}
    if (!group.items.some(i=>i.domain===graph.domain))
      group.items.push({domain:graph.domain,file:graph.file,boundary})
    groups.set(name,group)
  }
  for (const g of graphs) {
    if (!g.domain) continue
    for (const p of g.patterns) add(p.name,g,p.boundary,true)
    const lines=g.source.split('\n').filter(line=>!line.startsWith('%%') && !line.startsWith('title:'))
    for (const [name,a,b] of [
      ['授权与撤回',/授权|许可/,/撤销|撤权|失效/],['按版本处理冲突',/版本/,/冲突|覆盖/],
      ['确认与去重',/确认|本人选择/,/去重|避免重复/],['审核后公开',/审核|待审/,/发布|公开/],
      ['消息持久化与确认',/收妥|送达/,/保存|落盘/]
    ]) {
      const sample=[...new Set([a,b].map(r=>lines.find(l=>r.test(l))))]
      if (sample.every(Boolean)) add(name,g,sample.map(s=>s.trim()).join('\n'),false)
    }
  }
  return [...groups.values()].filter(g=>g.items.length>=2)
}
