import test from 'node:test'
import assert from 'node:assert/strict'
import { summary, mergeTopic } from './handoff.mjs'
import { planRead, outline } from './reading.mjs'
import { edges, selectContext, loadCatalog } from './catalog.mjs'

const marker='[SG0123456789ab]'
const latest='已合入。真实回复待验证。图 奶蛙推荐'
const hit={id:'note-1',project:'AIHelper',snippet:'旧记录说未推送。'+marker+latest+'〔完〕 下一条交接'}
test('按完整标记提取单条交接，截断、串项目、歧义和过时片段退回核对',()=>{
  assert.deepEqual(summary([hit],marker,'note-1'),{id:hit.id,body:latest})
  for (const rows of [[],[hit,hit],[{...hit,project:'其它'}],[{...hit,snippet:'旧记录说未推送'}],
      [{...hit,snippet:marker+'已合入…'}],[{...hit,snippet:hit.snippet+marker}],
      [{...hit,snippet:marker+'前文[SG000000000000]新交接〔完〕'}],
      [{...hit,snippet:marker+'前文\n另一段〔完〕'}],[{...hit,snippet:null}]])
    assert.equal(summary(rows,marker,'note-1'),null)
  assert.equal(summary([hit],marker),null)
  assert.equal(summary([hit],marker,'note-2'),null)
})
test('仅合并本题，其他窗口的变化保留，同题更新和超限不覆盖',()=>{
  const key='07通信'
  const old=key+'｜待核对 [SG000000000001]'
  const other='07鸿蒙｜已实现 [SG000000000002]'
  const next=key+'｜已验证 '+marker
  const expected=[next,other].join('\n')
  assert.equal(mergeTopic(old,old+'\n'+other,key,next),expected)
  assert.equal(mergeTopic(old,expected,key,next),expected)
  assert.equal(mergeTopic('',other,key,next),other+'\n'+next)
  assert.throws(()=>mergeTopic(old,old.replace('待核对','已变更'),key,next),/已更新/)
  assert.throws(()=>mergeTopic(old,old+'\n'+old,key,next),/重复/)
  assert.throws(()=>mergeTopic(old,old+'\n'+other,key,next.replace(marker,'[SG000000000002]')),/标记/)
  assert.throws(()=>mergeTopic(old,old,key,next.replace(marker,'[SG000000000001]')),/标记/)
  assert.throws(()=>mergeTopic('','无关'.repeat(250),key,next),/过长/)
})
test('读图范围随任务扩大，多个专题、授权缺口及跨端依赖均不隐藏',()=>{
  const graphs=loadCatalog()
  const deps=edges(graphs.find(g=>g.file==='domains.mmd').source)
  const select=(context,depth)=>planRead(graphs,selectContext(graphs,context),deps,{context,depth})
  assert.match(outline(select('首页布局')),/界面入口/)
  assert.match(outline(select('账号同步','咨询')),/OpenAPI|openapi/)
  const file=outline(select('TaskSync.kt','界面'))
  assert.match(file,/openapi/)
  assert.match(file,/拒绝与失败/)
  assert.match(outline(select('AssistantSession.kt')),/费用和数据边界/)
  assert.match(outline(select('账号同步与跨端待办','咨询')),/各端实现/)
  assert.match(outline(select('模型授权','界面')),/历史决定/)
  assert.match(outline(select('模型授权')),/待验证.*换模型/)
  const plan=select('奶蛙推荐与组织认证','架构')
  assert.equal(plan.topic,null)
  assert.equal(plan.topics.length,2)
  for (const f of ['context.mmd','domains.mmd','assistant/flow.mmd','experience/flow.mmd'])
    assert.ok(plan.chosen.some(g=>g.file===f),f)
  assert.throws(()=>select('奶蛙推荐','未知'),/读取范围/)
})
