import assert from 'node:assert/strict'
import {test} from 'node:test'
import {assess, calendarDays, chinaMinute, fits, keyOf, ranked, sessionState, stamp, validate,
  inRange, foldSchool, reminder, signupMode} from './src/calendarRules.ts'

const all = {colleges:[], grades:[]}
const me = {college:'甲院', grade:'大二'}
const now = '2027-01-02T12:00'
const s = {id:'A', start:'2027-01-04T10:00', end:'2027-01-04T11:30', opens:'', deadline:'', full:false, signup:''}
const credit = {type:'innovation', amount:'1', unit:'学分', scope:all}
const event = {id:'100', title:'样例', kind:'学术讲座', state:'published', eligible:all, sessions:[s], link:'',
  benefits:[credit], verified:true, creditVerified:true, source:'org'}
const p = {me, now, marks:[], busy:[], unknown:[], preferences:{goals:[
  {type:'culture', amount:'1', unit:'次'}, {type:'innovation', amount:'2', unit:'学分'}
],interests:[], time:''}, recorded:[]}
const item = (e={},opts={}) => assess({...event,...e},s,{...p,...opts})
test('按北京时间计算，跨年周一与闰月视图',() => {
  assert.equal(chinaMinute(Date.parse('2026-12-31T16:00Z')),'2027-01-01T00:00')
  assert.equal(calendarDays('2027-01-01',false)[0],'2026-12-28')
  assert.ok(calendarDays('2028-02-13',true).includes('2028-02-29'))
})
test('学院年级同时判断，未知不能算符合，参加与认定独立判断',()=>{
  assert.equal(fits({colleges:['甲院'],grades:['大三']},me),'no')
  assert.equal(fits({colleges:['甲院'],grades:['大三']},{college:'乙院',grade:''}),'no')
  assert.equal(fits({colleges:['甲院'],grades:['大三']},{...me,grade:''}),'unknown')
  assert.equal(fits(all,{}),'yes')
  assert.equal(item({eligible:{colleges:['乙院'],grades:[]}}).suggest,false)
  assert.equal(item({source:'school'}).eligibility,'unknown')
  assert.equal(item({benefits:[{...credit,scope:{colleges:['乙院'],grades:[]}}]}).matched,false)
})
test('限额不是余量，未开放、截止、已满、取消、已开始均不首推',()=>{
  assert.equal(sessionState(event,{...s,limit:1},now),'')
  for (const patch of [{opens:s.start},{deadline:now},{full:true},{start:now}])
    assert.equal(assess(event,{...s,...patch},p).suggest,false)
  assert.equal(item({state:'cancelled'}).suggest,false)
})
test('按场次处理报名、关注和冲突，边界相接可参加，已知冲突不首推',()=>{
  const span = {start:stamp(s.start),end:stamp(s.end),type:'考试'}
  assert.equal(item({},{busy:[span]}).suggest,false)
  assert.equal(item({},{busy:[{...span,start:span.end,end:span.end+60000}]}).suggest,true)
  assert.equal(item({},{busy:[{...span,id:keyOf(event,s)}]}).suggest,true)
  assert.equal(item({},{marks:[{id:event.id,session:s.id,registered:true}]}).suggest,false)
  assert.equal(item({},{marks:[{id:event.id,session:'B',registered:true}]}).suggest,true)
  assert.equal(assess(event,{...s,end:''},p).uncertain,true)
})
test('核实依据优先，组织与同学声明、同名已有记录和单位不符不能算补分',()=>{
  const peer = item({source:'student',creditVerified:false,verified:false})
  const club = item({creditVerified:false})
  const checked = item()
  assert.equal(checked.matched,true)
  assert.deepEqual([peer,club,checked].sort(ranked),[checked,club,peer])
  assert.equal(club.matched,false)
  assert.equal(peer.matched,false)
  assert.equal(item({},{recorded:[event.title]}).matched,false)
  assert.equal(item({benefits:[{...credit,unit:'小时'}]}).matched,false)
  assert.equal(item({benefits:[{...credit,amount:''}]}).matched,false)
})
test('校验多场次、时间先后和外链协议',()=>{
  assert.equal(validate(event),'')
  assert.ok(validate({...event,sessions:[s,s]}))
  assert.ok(validate({...event,sessions:[{...s,end:s.start}]}))
  assert.ok(validate({...event,sessions:[{...s,opens:s.start,deadline:now}]}))
  assert.ok(validate({...event,link:'javascript:alert(1)'}))
})
test('只合并原文、标题及场次起止都相同的官网与投稿',()=>{
  const peer = item({link:'https://example.test'})
  const other = item({id:'101',link:peer.event.link})
  const school = item({source:'school',id:'102',link:peer.event.link})
  const list = foldSchool([school,peer,other])
  assert.equal(list.length,2)
  assert.equal(list[0].official.event.id,'102')
  assert.equal(foldSchool([item(),item({source:'school'})]).length,2)
  assert.equal(foldSchool([peer,{...school,session:{...s,end:''}}]).length,2)
})
test('跨午夜的中间天可见，包含结束日零点之前的时段',()=>{
  const trip = {...s,end:'2027-01-07T00:00'}
  assert.equal(inRange(trip,'2027-01-05'),true)
  assert.equal(inRange(trip,'2027-01-07'),false)
  assert.equal(inRange(trip,'2027-01-03'),false)
  assert.equal(signupMode(event,{...s,instructions:'无需报名'},now),'无需报名')
  assert.equal(signupMode(event,{...s,signup:'https://example.test',deadline:now},now),'')
})
test('截止、开场与认定按场次计时并去重',()=>{
  const reg = {...s,deadline:'2027-01-04T09:30'}
  const mark = {id:'100',session:s.id,remind:true,version:1}
  const shown = {...event,version:1}
  const before = stamp('2027-01-03T15:00')
  const first = reminder(shown,reg,mark,before)
  assert.match(first.message,/报名/)
  assert.equal(reminder(shown,reg,{...mark,sent:[first.key]},before),undefined)
  assert.equal(reminder(shown,reg,{...mark,registered:true},before),undefined)
  assert.match(reminder(shown,reg,mark,stamp('2027-01-04T09:45')).message,/开始/)
  assert.match(reminder(shown,reg,{...mark,attended:true},stamp('2027-01-04T12:00')).message,/认定/)
})
