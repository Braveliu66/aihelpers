import { existsSync, writeFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { parseArgs } from 'node:util'
import { execFileSync } from 'node:child_process'
import { loadCatalog, rootDir, selectContext, findPatterns, edges, read } from './catalog.mjs'
import { analyzeChanges } from './changes.mjs'
import { loadEvidence } from './evidence.mjs'

const { values: args } = parseArgs({ options: {
  base:{type:'string'}, head:{type:'string'}, context:{type:'string'},
  check:{type:'boolean'}, json:{type:'boolean'}, tokens:{type:'boolean'}
}})
const graphs = loadCatalog()
const dependencies = edges(graphs.find(g=>g.file==='domains.mmd').source)
const allTests = loadEvidence(rootDir, graphs.flatMap(g=>g.tests))
let offset=0
for (const g of graphs) {
  g.tests=allTests.slice(offset, offset+g.tests.length)
  offset+=g.tests.length
}
const patterns = findPatterns(graphs)

if (args.context!==undefined) {
  const hits=selectContext(graphs,args.context)
  if (!hits.length) {
    console.error('找不到对应业务，请换用域名、图名或仓库相对路径。')
    process.exitCode=1
  } else {
    const chosen=hits.slice(0,6)
    const related=dependencies.filter(e=>chosen.some(g=>g.domain===e.from || g.domain===e.to))
    const packet=chosen.map(g=>'.arch/'+g.file+'\n'+g.source).join('\n')
    const full=graphs.map(g=>'.arch/'+g.file+'\n'+g.source).join('\n')
    const size={selected:packet.length,all:full.length}
    if (args.tokens) {
      const program='import sys,json,tiktoken;enc=tiktoken.get_encoding("o200k_base");print(json.dumps([len(enc.encode_ordinary(s)) for s in json.load(sys.stdin)]))'
      const [selected,all]=JSON.parse(execFileSync('python',['-X','utf8','-c',program],{input:JSON.stringify([packet,full]),encoding:'utf8'}))
      size.o200k_base={selected,all}
    }
    if (args.json) console.log(JSON.stringify({size,hits:hits.length,chosen,related}))
    else {
      console.log('匹配 %d 张，选读 %d 张 · 图文 %d / %d 字符',hits.length,chosen.length,size.selected,size.all)
      if (size.o200k_base) console.log('o200k_base · 选读 / 全图 Token',size.o200k_base.selected,'/',size.o200k_base.all)
      console.log('相邻依赖',related.map(e=>e.from+' → '+e.to).join('，') || '无')
      console.log(packet)
    }
  }
} else {
  const changes=analyzeChanges(rootDir,graphs,args)
  const branch=execFileSync('git',['branch','--show-current'],{cwd:rootDir,encoding:'utf8'}).trim() || 'HEAD'
  const revision=execFileSync('git',['rev-parse','--short','HEAD'],{cwd:rootDir,encoding:'utf8'}).trim()
  const data={graphs,dependencies,patterns,changes,branch,revision}
  if (args.json) console.log(JSON.stringify(data))
  else {
    console.log('图谱 %d 张 · 关联用例 %d 条 · 共性组 %d 个',graphs.length,allTests.length,patterns.length)
    console.log('%s → %s · %d 个文件 · 影响 %d 张图',changes.base,changes.head,changes.files.length,changes.affected.length)
    for (const a of changes.affected) console.log(a.changed?'图已改':'待核对',a.file,a.risks.join('、'),a.paths.slice(0,4).join(', '))
    if (changes.unmapped.length) console.log('未直接关联的业务路径（仅提示）',changes.unmapped.map(p=>[p,...changes.pathRisks[p]||[]].join(' · ')).join('\n'))
    for (const p of patterns) console.log(p.explicit?'共用规则':'相似候选',p.name,p.items.map(x=>x.domain).join(', '))
    if (!args.check) {
      const out=resolve(rootDir,'.local/arch-preview')
      if (!existsSync(resolve(out,'node_modules/mermaid/dist/mermaid.min.js'))) throw Error('请按 README 准备 Mermaid')
      const json=JSON.stringify(data).replaceAll('<','\\u003c')
      const html=read(resolve(rootDir,'docs/architecture/view.html')).replace('/*PAYLOAD*/',()=>json)
      writeFileSync(resolve(out,'index.html'),html)
      console.log('本地工作台',resolve(out,'index.html'))
    }
  }
}
