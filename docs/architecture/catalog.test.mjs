import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { rootDir, loadCatalog, selectContext, findPatterns, edges } from './catalog.mjs'

test('图源跟随目录，测试必须能反查到声明，缺失、重复和越界均阻止交付', t => {
  const root = mkdtempSync(join(tmpdir(),'aihelper-graph-'))
  t.after(() => rmSync(root,{ recursive:true,force:true }))
  for (const dir of ['docs','.arch/a']) mkdirSync(join(root,dir),{recursive:true})
  const set = (path, value) => writeFileSync(join(root,path), value)
  const source = '---\ntitle: 示例\n---\n%% 核对依据（仓库根目录） sample.kt\n%% @test spec.kt | one | 示例约束\nflowchart TD\n A --> B'
  const index = '## 示例\n[测试](../.arch/a/flow.mmd)'
  const graph = value => set('.arch/a/flow.mmd',value)
  set('docs/02-系统架构.md',index)
  set('sample.kt','sample')
  set('spec.kt','fun one()')
  graph(source)
  assert.equal(loadCatalog(root)[0].tests[0].name,'one')
  graph(source.replace('one','on'))
  assert.throws(()=>loadCatalog(root),/缺少测试/)
  graph(source.replace(/^%% @test.*$/m,''))
  assert.throws(()=>loadCatalog(root),/验证缺口/)
  graph(source.replace('one','missing'))
  assert.throws(()=>loadCatalog(root),/missing/)
  graph(source.replace('sample.kt','../sample.kt'))
  assert.throws(()=>loadCatalog(root),/sample/)
  graph(source)
  const line='%% @topic 示例 | docs/需求.md#授权 · 步骤 1 | docs/验收.md#结论 | a/impl/detail.mmd | 本人确认'
  mkdirSync(join(root,'.arch/a/impl'))
  set('.arch/a/impl/detail.mmd',source)
  set('docs/需求.md','## 授权 · 步骤 1')
  set('docs/验收.md','## 结论')
  set('docs/02-系统架构.md',index+'\n[机制](../.arch/a/impl/detail.mmd)')
  graph(source+'\n'+line)
  assert.equal(loadCatalog(root)[0].topics[0].requirement.path,'docs/需求.md#授权--步骤-1')
  for(const bad of [line.replace('结论','未找到'),line.replace('示例','a&b'),line.replace('detail','missing'),line+'\n'+line]){
    graph(source+'\n'+bad)
    assert.throws(()=>loadCatalog(root),/专题/)
  }
  graph(source)
  set('docs/02-系统架构.md',index+index)
  assert.throws(()=>loadCatalog(root),/重复/)
  set('docs/02-系统架构.md','')
  assert.throws(()=>loadCatalog(root),/flow.mmd/)
})
test('业务名、机制、代码路径与跨域边界',()=>{
  const graphs=loadCatalog()
  assert.ok(graphs.some(g=>g.file==='context.mmd'))
  assert.ok(graphs.some(g=>g.file==='domains.mmd'))
  assert.equal(selectContext(graphs,'奶蛙记忆')[0].domain,'memory')
  const file='Android/app/src/main/java/cn/youpu/campus/TaskSync.kt'
  for (const q of ['TaskSync.kt','./'+file,join(rootDir,file)])
    assert.deepEqual(selectContext(graphs,q).map(g=>g.file),['tasks/flow.mmd','tasks/impl/merge.mmd'])
  assert.deepEqual(selectContext(graphs,'web/unknown.ts'),[])
  assert.deepEqual(selectContext(graphs,'nothing.app'),[])
  assert.deepEqual(edges('    A["一"] -->|授权| B["二"]'),[{from:'a',to:'b',label:'授权'}])
  assert.ok(findPatterns(graphs).some(p=>p.items.length>=2))
})
