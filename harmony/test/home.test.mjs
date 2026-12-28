import { test } from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {stripTypeScriptTypes} from 'node:module'
const code=readFileSync(new URL('../entry/src/main/ets/HomeLayout.ets',import.meta.url),'utf8').replaceAll('export ','')
const {dayOff,displayRows,dropHome,courseFocus,decodeLayout,homeLibrary,nearestCard,splitHome,visibleHighlights,hiddenKeys,placeHome,homeDropZone,homeRowsForDay}=Function(stripTypeScriptTypes(code)+'\nreturn {dayOff,displayRows,dropHome,courseFocus,decodeLayout,homeLibrary,nearestCard,splitHome,visibleHighlights,hiddenKeys,placeHome,homeDropZone,homeRowsForDay}')()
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
test('drag preview pairs only at either side of a card, top and bottom insert banners',()=>{
  const box={x:18,y:100,w:320,h:140}
  assert.equal(homeDropZone(box,52,162,true),'left')
  assert.equal(homeDropZone(box,315,162,true),'right')
  assert.equal(homeDropZone(box,178,162,true),'move')
  assert.equal(homeDropZone(box,30,105,true),'before')
  assert.equal(homeDropZone(box,285,248,true),'after')
  assert.equal(homeDropZone(box,315,162,false),'move')
})
test('dragging to either edge creates an ordered pair. pulling a member above a row restores full width',()=>{
  const order=[c,i,t,g]
  const left=placeHome(order,[],g,c,'left')
  assert.deepEqual(displayRows(left.order,left.small,true,false),[[g,c],[i],[t]])
  const right=placeHome(order,[],g,c,'right')
  assert.deepEqual(displayRows(right.order,right.small,true,false),[[c,g],[i],[t]])
  const apart=placeHome(right.order,right.small,g,t,'before')
  assert.deepEqual(displayRows(apart.order,apart.small,true,false),[[c],[i],[g],[t]])
  assert.deepEqual(order,[c,i,t,g])
})
test('dragging across existing pairs keeps unrelated rows and never splits the requested pair',()=>{
  const order=[c,i,t,g,a,f]
  const next=placeHome(order,order.slice(),c,t,'right')
  const rows=displayRows(next.order,next.small,true,false)
  assert.ok(rows.some(row=>row.join() === [t,c].join()))
  assert.ok(rows.some(row=>row.join() === [a,f].join()))
  assert.deepEqual(rows.flat().sort(),order.slice().sort())
  const odd=placeHome(order,[c],g,a,'left')
  assert.ok(displayRows(odd.order,odd.small,true,false).some(row=>row.join() === [g,a].join()))
})
test('one half fills the row, auto-pairs when another becomes visible and fills again when its peer disappears',()=>{
  const small=[i,t,g]
  assert.deepEqual(displayRows([i,c],small,true,false),[[i],[c]])
  assert.deepEqual(displayRows([i,c,t,g],small,true,false),[[i,t],[c],[g]])
  assert.deepEqual(displayRows([c,t,g],small,true,false),[[c],[t,g]])
  assert.deepEqual(displayRows([i,c,t,g],small,false,false),[[i],[c],[t],[g]])
})
test('explicit widths beat automatic empty task pairing and day-off replacement never changes saved widths',()=>{
  assert.deepEqual(homeRowsForDay([c,t,g],[],true,true,1,false,true),[[c],[t],[g]])
  assert.deepEqual(homeRowsForDay([c,t,g],[],true,true,1,false,false),[[c],[t,g]])
  assert.deepEqual(homeRowsForDay([c,t,g,a],[t,a],true,true,0,false,true),[[t,a],[g]])
  assert.deepEqual(homeRowsForDay([c,t,g,a],[c,t],true,true,1,false,true),[[c,t],[g],[a]])
})
test('a half can be pulled above or below its own row without hunting for a second row',()=>{
  for (const zone of ['before','after']) {
    const result=placeHome([t,g],[t,g],g,g,zone)
    assert.deepEqual(displayRows(result.order,result.small,true,false),zone==='before'?[[g],[t]]:[[t],[g]])
  }
})
test('all resize and drop combinations keep the cards unique and round-trip the same aligned rows',()=>{
  const order=[c,i,t,g,a]
  for (let mask=0;mask<32;mask++) {
    const small=order.filter((_,idx)=>mask & (1<<idx))
    for(const from of order) for(const to of order) for(const zone of ['left','right','before','after','move']) {
      const next=placeHome(order,small,from,to,zone)
      assert.deepEqual(next.order.slice().sort(),order.slice().sort())
      const rows=displayRows(next.order,next.small,true,false)
      const saved=decodeLayout(JSON.stringify({...next,links:[]}),[])
      assert.deepEqual(displayRows(saved.order,saved.small,true,false),rows)
      assert.ok(rows.every(row=>row.length===1||row.length===2))
      if(from===to)continue
      if(zone==='before'||zone==='after')assert.ok(rows.some(row=>row.length===1&&row[0]===from))
      if(zone==='left'||zone==='right')assert.ok(rows.some(row=>row.join() === (zone==='left'?[from,to]:[to,from]).join()))
    }
  }
})
// Exercise the page's drag callbacks with measured vp rectangles, without touching a device.
const view=readFileSync(new URL('../entry/src/main/ets/Home.ets',import.meta.url),'utf8').replaceAll('\r','')
const handlers=view.slice(view.indexOf('  private change(action:'),view.indexOf('  @Builder\n  editControls('))
const Edit=Function(stripTypeScriptTypes(code+'\nclass Edit {\n'+handlers+'\n}')+'\nreturn Edit')()
test('home drag keeps the initial grip, previews the correct side, cancels safely and saves only on finish',()=>{
  const page=new Edit(), saved=[]
  Object.assign(page,{moving:'',hover:'',split:true,top:0,viewport:600,heights:{[c]:148,[t]:110},
    s:{layout:[c,t],small:[],links:[],homeEditing:false,motion:false,pulse(){},saveHome(...args){saved.push(args);return true}},
    bounds:{[c]:{x:18,y:100,w:320,h:148},[t]:{x:18,y:260,w:320,h:110}},
    rows(){return displayRows(this.s.homeEditing?this.draft:this.s.layout,this.small||[],true,false)},
    wide(k){return !this.rows().some(row=>row.length===2&&row.includes(k))}})
  const at=(globalX,globalY)=>({fingerList:[{globalX,globalY}]})
  page.beginHold(at(118,300))
  assert.equal(page.held,t)
  try {
    page.drag(t,at(44,165))
    assert.equal(page.zone,'left')
    assert.equal(page.dx,-74)
    page.stopDrag(false)
    assert.deepEqual(page.rows(),[[c],[t]])
    page.drag(t,at(309,165))
    assert.equal(page.zone,'right')
    page.stopDrag(true)
    assert.deepEqual(page.rows(),[[c,t]])
    assert.equal(page.heightFor(t,c),148)
    assert.equal(page.heightFor(c,t),148)
    assert.equal(saved.length,0)
    page.finish(true)
    assert.deepEqual(saved,[[[c,t],[c,t],[]]])
  } finally {clearInterval(page.edgeTimer)}
})
