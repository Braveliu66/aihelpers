import { test } from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {stripTypeScriptTypes} from 'node:module'
const code=readFileSync(new URL('../entry/src/main/ets/HomeLayout.ets',import.meta.url),'utf8').replaceAll('export ','')
const {dayOff,displayRows,dropHome,courseFocus,decodeLayout,homeLibrary,nearestCard,splitHome,visibleHighlights,hiddenKeys}=Function(stripTypeScriptTypes(code)+'\nreturn {dayOff,displayRows,dropHome,courseFocus,decodeLayout,homeLibrary,nearestCard,splitHome,visibleHighlights,hiddenKeys}')()
const c='今日课程',i='重要事情',t='待办清单',a='奶蛙',g='目标与规划',f='番茄专注',l='快捷入口'
test('unknown date and completed classes leave schedule in place',()=>{
  for(const count of [-1,1]) assert.deepEqual(dayOff([c,t,a],[],count,false).order,[c,t,a])
})
test('a verified free day uses important then actual advice then even empty tasks, never a bare frog',()=>{
  const saved=[c,t,a,i]
  assert.deepEqual(dayOff(saved,[],0,true).order,[i,t,a])
  assert.deepEqual(dayOff([c,t,a],[],0,true).order,[a,t])
  assert.deepEqual(dayOff([c,t,a],[],0,false).order,[t,a])
  assert.deepEqual(dayOff([c,a],[],0,false).order,[a])
  assert.deepEqual(dayOff([t,c,a],[],0,false).order,[t,a])
  assert.deepEqual(dayOff([c,t,a],[c],0,false).small,[t])
  assert.deepEqual(dayOff([c,t,a],[t],0,false).small,[])
  assert.deepEqual(saved,[c,t,a,i])
})
test('two empty planning cards stay together, half widths fill earlier gaps and collapse for large fonts',()=>{
  const order=[f,g,c,t,a,l], small=[f,a,l]
  assert.deepEqual(displayRows(order,small,true,true),[[f,a],[g,t],[c],[l]])
  assert.deepEqual(displayRows(order,small,false,true),order.map(k=>[k]))
  assert.deepEqual(displayRows(order,small,true,false),[[f,a],[g],[c],[t],[l]])
  assert.equal(splitHome(300,1.34),true)
  assert.equal(splitHome(299,1),false)
  assert.equal(splitHome(400,1.35),false)
})
test('drop over a whole row moves peers together, drop on peer swaps halves',()=>{
  const order=[c,t,g,a], small=[t,g]
  assert.deepEqual(dropHome(order,small,t,c),[t,g,c,a])
  assert.deepEqual(dropHome(order,small,g,t),[c,g,t,a])
  assert.deepEqual(dropHome(order,small,c,'unknown'),order)
  assert.deepEqual(order,[c,t,g,a])
})
test('gaps in the grid use nearest card and ignore invisible cards',()=>{
  const bounds={a:{x:0,y:0,w:100,h:100},b:{x:112,y:0,w:100,h:100}}
  assert.equal(nearestCard(['a','b'],bounds,110,50),'b')
  assert.equal(nearestCard(['a'],bounds,170,50),'a')
})
test('course selection uses configured bell times including class end and missing time fallback',()=>{
  const x='甲|08:00–09:35 · 主楼', y='乙|10:00–11:45'
  assert.deepEqual(courseFocus([x,y],479),{row:x,badge:'下一节课'})
  assert.deepEqual(courseFocus([y,x],480),{row:x,badge:'正在上课'})
  assert.deepEqual(courseFocus([x,y],575),{row:y,badge:'下一节课'})
  assert.equal(courseFocus([x,y],705).row,'')
  assert.deepEqual(courseFocus([x,'乙|第3-4节'],705),{row:x,badge:'今日课表'})
})
test('13 kinds of cards, intentional empty layout and validated shortcuts survive reload',()=>{
  assert.equal(homeLibrary.length,13)
  const raw=JSON.stringify({order:[l,c,c,'未知'],small:[l,g],links:['a','a','x','b','c','d','e']})
  assert.deepEqual(decodeLayout(raw,['a','b','c','d','e']),{order:[l,c],small:[l],links:['a','b','c','d']})
  assert.deepEqual(decodeLayout(raw,[]).order,[c])
  assert.deepEqual(decodeLayout('{"order":[],"links":[],"small":[]}',[]).order,[])
})
test('home highlights exclude revoked, hidden, expired and duplicate rows, undo preserves other changes',()=>{
  const events=[{page:'查成绩',key:'grade',due:0},{page:'考试安排',key:'exam',due:123},
    {page:'资讯正文',key:'item',due:0},{page:'资讯正文',key:'item',due:0}]
  assert.deepEqual(visibleHighlights(events,[],true,true,124).map(v=>v.key),['item'])
  assert.deepEqual(visibleHighlights(events,[],false,false,100).map(v=>v.key),['item'])
  const keys=hiddenKeys(['other'],'item',true)
  assert.deepEqual(visibleHighlights(events,keys,true,false,100).map(v=>v.key),['grade','exam'])
  assert.deepEqual(hiddenKeys(keys,'item',false),['other'])
})
