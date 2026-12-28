import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
const read = name => readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
const model = read('Important').split('@Component')[0].replace(/^import .*$/gm,'').replaceAll('export ','')
const {urgent,rank,loadImportant} = Function('cardsFor','messageKey',stripTypeScriptTypes(model)+'\nreturn {urgent,rank,loadImportant}')( (_, rows)=>rows, s=>s)
const hour=3600000

test('only active, urgent or soon expiring campus notices surface',()=>{
  assert.equal(urgent('临时调课',0,1),true)
  assert.equal(urgent('重要通知',500,500),false)
  assert.equal(urgent('竞赛',48*hour+1,1),true)
  assert.equal(urgent('竞赛',48*hour+2,1),false)
  assert.equal(urgent('竞赛',0,1),false)
})
test('today then next 48 hours, newest update then earliest deadline',()=>{
  const items=[{due:0,changed:100},{due:50*hour,changed:1},{due:36*hour,changed:2},{due:23*hour,changed:1}]
  assert.deepEqual(rank(items,0).map(i=>i.due),[23*hour,36*hour,0,50*hour])
})
test('no guest or stale highlights, versioned dismissal, failure per source',async()=>{
  const s={signedIn:false,account:undefined,rows:[],replace:(_,rows)=>s.rows=rows,readLocal:()=>'',schoolCopy:()=>'',api:()=>{throw Error()}}
  await loadImportant(s)
  s.account={schoolLogin:true}
  s.signedIn=true
  s.api=async path=>{
    if(path.includes('school'))throw Error('HTTP 403')
    return JSON.stringify({items:[{id:'11111111-1111-4111-a111-111111111111',title:'紧急公告',revision:1,publishedAt:'2026-01-01'}],nextCursor:null})
  }
  const result=await loadImportant(s)
  assert.ok(result.issue)
  assert.equal(s.rows.length,1)
  s.readLocal=()=>JSON.stringify([result.items[0].key])
  await loadImportant(s)
  assert.deepEqual(s.rows,[])
  s.api=async()=>{s.account=undefined;return JSON.stringify({items:[]})}
  assert.equal((await loadImportant(s)).items.length,0)
})
test('hidden grades remove both the card and alert, unmasked alerts contain no score',async()=>{
  const s={signedIn:true,school:true,account:{schoolLogin:true},replace:(_,rows)=>s.rows=rows,readLocal:()=>'',schoolCopy:()=>'[]',
    cache:{currentDay:()=>true,changeTime:p=>p==='school/scores'?12345:0},api:async()=>JSON.stringify({items:[]})}
  assert.equal((await loadImportant(s)).items[0].title,'成绩有更新')
  assert.deepEqual(s.rows,['成绩有更新|点开查看本人课程成绩'])
  s.gradesHidden=true
  assert.deepEqual((await loadImportant(s)).items,[])
  assert.deepEqual(s.rows,[])
})
