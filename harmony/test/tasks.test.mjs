import {test} from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {stripTypeScriptTypes} from 'node:module'
const years=JSON.parse(readFileSync(new URL('../../contracts/calendar/lunar-years.json',import.meta.url)))
const src=readFileSync(new URL('../entry/src/main/ets/TaskData.ets', import.meta.url),'utf8')
  .replace(/^import .*$/gm,'').replaceAll('export ','')
const {quickTask,taskFilter,taskFinish,taskUndo,taskCycle,taskWait,taskHistory,taskError,taskMove,taskLayout,taskShift,duplicateBranch,dropFolder,folderOrder,taskTags,taskChecklist}=
  Function('lunarYears',stripTypeScriptTypes(src)+'\nreturn {quickTask,taskFilter,taskFinish,taskUndo,taskCycle,taskWait,taskHistory,taskError,taskMove,taskLayout,taskShift,duplicateBranch,dropFolder,folderOrder,taskTags,taskChecklist}')(years)
const today='2026-12-28'
const time=new Date(2026,11,28,10,30,10).getTime()
const task=(id,props={})=>Object.assign(quickTask(id,id,[],'',today),props)
const folder=task('实验',{kind:'folder'})
const filter=(all,tab,q='',f='')=>taskFilter(all,tab,f,q,time,false).map(d=>d.id)
test('Android quick entry keeps unmatched folders and invalid times, consumes tags, dates and repeat',()=>{
 const d=quickTask('明天下午3点半 每周 交报告 #物理 @实验','a',[folder],'',today)
 assert.deepEqual([d.title,d.date,d.deadline,d.repeat,d.folder,d.tags],['交报告','2026-12-29','2026-12-29T15:30','每周','实验',['物理']])
 assert.equal(quickTask('25:99 @未知','a',[],'',today).title,'25:99 @未知')
})
test('next prioritizes deadlines and respects dependencies, changes to parent unlock dependents',()=>{
 const a=task('a',{deadline:today+'T10:30'}),b=task('b',{parents:['a']}),c=task('c',{priority:3})
 const all=[a,b,task('d'),c,task('e',{paused:true,deadline:'2026-12-27'})]
 assert.deepEqual(filter(all,'接下来'),['a','c','d'])
 assert.deepEqual(filter(all,'逾期'),['a'])
 assert.deepEqual(filter(all,'等待中'),['b','e'])
 assert.equal(taskWait(b,all,time),'等待 a')
 assert.equal(taskCycle([a,b]),false)
 assert.equal(taskCycle([{...a,parents:['b']},b]),true)
 a.done=true
 assert.ok(filter(all,'接下来').includes('b'))
})
test('nested folders, combined words and full seven-day half open window, trash exclusion',()=>{
 const folder2=task('f',{kind:'folder',folder:'实验'})
 const a=task('a',{folder:'f',course:'PHY',tags:['习题'],date:'2027-01-03'})
 const all=[a,folder,folder2,task('b',{removed:1}),task('c',{date:'2027-01-04'})]
 assert.deepEqual(filter(all,'未来七天'),['a'])
 assert.deepEqual(filter(all,'全部','phy #习题','实验'),['a'])
 assert.deepEqual(filter(all,'回收站'),['b'])
 assert.ok(taskCycle([folder2,{...folder,folder:'f'}]))
})
test('skip, finish, undo, exceptions and history for recurring tasks',()=>{
 const d=task('a',{repeat:'调休工作日',date:'2026-12-25',deadline:'2026-12-25T14:00',start:'2026-12-25T12:00',exceptions:'-2026-12-28,+2027-01-02'})
 const next=taskFinish(d,false,time)
 assert.equal(next.date,'2026-12-29')
 assert.equal(next.start,'2026-12-29T12:00')
 assert.equal(taskHistory([next])[0].at,time)
 assert.equal(taskWait(task('b',{parents:['a']}),[next],time),'')
 assert.equal(taskUndo(next).deadline,d.deadline)
 assert.equal(taskHistory([taskFinish(d,true,time)]).length,0)
 assert.equal(taskFinish({...d,until:'2026-12-28'},false,time).done,true)
 assert.equal(taskHistory([taskFinish({...d,until:'2026-12-28'},false,time)]).length,1)
})
test('month-end clamping, Chinese new year and shift of schedule fields',()=>{
 const a=task('a',{date:'2026-01-31',repeat:'每月'})
 const at=new Date(2026,0,31).getTime()
 assert.equal(taskFinish(a,false,at).date,'2026-02-28')
 assert.equal(taskFinish({...a,date:'2026-02-17',repeat:'农历每年'},false,at).date,'2027-02-06')
 assert.ok(taskError({...a,deadline:'2026-02-30'}))
 assert.ok(taskError({...a,available:'2026-01-03',deadline:'2026-01-02'}))
 assert.equal(taskMove(today,4),'2027-01-01')
})
test('graph uses Android layers and calendar drags keep the deadline fixed',()=>{
 const a=task('a'),b=task('b',{parents:['a']}),c=task('c',{parents:['a']}),d=task('d',{parents:['c','b']})
 const layout=taskLayout([d,c,b,a])
 assert.deepEqual(layout.map(n=>[n.doc.id,n.x,n.y]),[['a',0,0],['c',0,1],['b',1,1],['d',0,2]])
 const row=task('r',{date:today,deadline:today+'T22:00',start:today+'T13:00',end:today+'T14:00'})
 const moved=taskShift(row,2,false)
 assert.deepEqual([moved.date,moved.deadline],['2026-12-30',row.deadline])
 const later=taskShift(row,1,true)
 assert.deepEqual([later.start,later.end,later.deadline],[today+'T13:30',today+'T14:30',row.deadline])
})
test('copy keeps internal links only, resets history, removal lifts immediate children',()=>{
 const root=task('root',{kind:'folder'}),nested=task('n',{kind:'folder',folder:'root'})
 const rows=[nested,root,task('a',{folder:'n',done:true,finished:123}),task('b',{folder:'root',parents:['a','outside']}),task('outside')]
 let index=0
 const copy=duplicateBranch(rows,root,()=>String(++index))
 assert.equal(copy.length,4)
 assert.ok(copy.every(d=>!d.done && !d.finished))
 assert.deepEqual(copy.find(d=>d.title==='b').parents,[copy.find(d=>d.title==='a').id])
 assert.equal(copy.find(d=>d.title==='root 副本').folder,'')
 assert.deepEqual(folderOrder(rows).map(n=>n.depth),[0,1])
 const changed=dropFolder(rows,root,42)
 assert.equal(changed.find(d=>d.id==='root').removed,42)
 assert.equal(changed.find(d=>d.id==='n').folder,'')
 assert.equal(rows[0].folder,'root')
})
test('tag editor de-duplicates and Markdown checklist preserves adjacent text',()=>{
 assert.deepEqual(taskTags('#图书馆,考试，图书馆   #周末'),['图书馆','考试','周末'])
 const raw='实验\n- [ ] 交报告\n- [X] 预习'
 assert.equal(taskChecklist(raw,1,true),'实验\n- [x] 交报告\n- [X] 预习')
 assert.equal(taskChecklist(raw,0,true),raw)
})
