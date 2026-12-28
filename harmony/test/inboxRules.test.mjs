import { test } from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {stripTypeScriptTypes} from 'node:module'
const code=['InboxModel','InboxRules'].map(name=>readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
  .replace(/^import .*$/gm,'').replaceAll('export ','')).join('\n')
const {InboxPrefs,InboxBook,parseLeads,quietWindow,isMuted,taskAlarms,checkAlarms,reminder,actLocal,articleSignals,visibleLocal}=
  Function(stripTypeScriptTypes(code)+'\nreturn {InboxPrefs,InboxBook,parseLeads,quietWindow,isMuted,taskAlarms,checkAlarms,reminder,actLocal,articleSignals,visibleLocal}')()
const digest=v=>v
const prefs=new InboxPrefs()
const now=new Date(2026,11,30,12).getTime(),min=60000
test('quiet window includes its start, supports midnight and respects Android defaults',()=>{
 assert.equal(quietWindow(1320,1320,420),true)
 assert.equal(quietWindow(419,1320,420),true)
 assert.equal(quietWindow(420,1320,420),false)
 assert.equal(quietWindow(0,0,0),false)
 assert.ok(isMuted(prefs,now,false,true,false))
 assert.ok(!isMuted({...prefs,urgent:true},now,false,true,true))
 assert.ok(!isMuted(prefs,now,true,false,false))
 assert.deepEqual(parseLeads('0， 15, 0,60'),[60,15,0])
 for(const value of ['','90,','-1','15.5','a','2147483648'])assert.equal(parseLeads(value),undefined)
})
test('tasks use local end of day, explicit off overrides defaults, no alerts for inactive records',()=>{
 const doc={id:'t',title:'报告',deadline:'2026-12-30'}
 const rows=taskAlarms([doc,{...doc,alerts:[]},{...doc,done:true},{...doc,removed:1},{...doc,paused:true},{...doc,kind:'folder'}],prefs)
 assert.equal(rows.length,1)
 assert.equal(rows[0].at,new Date(2026,11,30,23,59).getTime())
 assert.deepEqual(rows[0].leads,[30,0])
})
test('known alarms only, latest crossed lead, no duplicate or late early warning, conflict resolves',()=>{
 const a={key:'task:1',type:'task',title:'报告',at:now+60*min,leads:[45,30,0],end:0}
 const exam={key:'exam:2',type:'exam',title:'考试',at:now+50*min,end:now+80*min,leads:[120]}
 const book=new InboxBook()
 checkAlarms(book,[a,exam],now,digest)
 assert.equal(book.rows.length,1)
 assert.match(book.rows[0].title,/冲突/)
 checkAlarms(book,[a],now+35*min,digest)
 assert.deepEqual(book.rows.map(m=>m.title),['待办即将截止'])
 checkAlarms(book,[a],now+36*min,digest)
 assert.equal(book.rows.length,1)
 checkAlarms(book,[a],now+90*min,digest)
 assert.equal(book.rows.length,2)
 assert.ok(book.rows.some(m=>m.title==='待办已到截止时间'))
 const cold=new InboxBook()
 checkAlarms(cold,[a],now+90*min,digest)
 assert.equal(cold.rows.length,0)
})
test('local state, stale account scope, favorite and delete survive rescan',()=>{
 const book=new InboxBook()
 const m=reminder('grade','grade:1','成绩有更新','',now,digest)
 book.rows=[m]
 assert.deepEqual(visibleLocal(book,false,false,now),[])
 assert.deepEqual(visibleLocal(book,true,true,now),[])
 actLocal(book,[m.key],'favorite')
 assert.equal(visibleLocal(book,true,false,now)[0].favorite,true)
 actLocal(book,[m.key],'delete')
 assert.equal(visibleLocal(book,true,false,now).length,0)
})
test('article baseline is silent, new revision supersedes old, revoked sources vanish',()=>{
 const book=new InboxBook()
 const row={id:'2799b34f-4308-447e-b678-e8d9cf143f2e',revision:1,channel:'job'}
 articleSignals(book,[row],now,digest)
 assert.equal(book.rows.length,0)
 articleSignals(book,[{...row,revision:2}],now,digest)
 assert.equal(book.rows.length,1)
 assert.equal(book.rows[0].target,row.id)
 articleSignals(book,[],now,digest)
 assert.deepEqual(book.rows,[])
})
