import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import assert from 'node:assert/strict'

const file = key => readFileSync(new URL('../entry/src/main/ets/' + key + '.ets',import.meta.url),'utf8')
const moduleOf = source => import('data:text/javascript;base64,' + Buffer.from(stripTypeScriptTypes(source)).toString('base64'))
const data = file('ModelData')
const { modelInfo, credential, parseAnswer, chatBody, recordCall, reportUsage } = await moduleOf(data)
const endpoint = 'https://test.example:443/v1'
const config = modelInfo(endpoint,'test-1','2','6')
const key = 'test-only-token'
const answer = usage => JSON.stringify({choices:[{message:{content:'结果'}}],usage})

test('bound HTTPS endpoint rejects redirects through credentials, fragments and ambiguous paths', () => {
  assert.equal(config.endpoint,endpoint + '/chat/completions')
  assert.equal(config.host,'test.example:443')
  assert.equal(modelInfo(config.endpoint + '/','test').endpoint,config.endpoint)
  for (const url of ['http://test.example','https://test.example?q=1','https://test.example#x','https://me@test.example',
    'https://a\\@other.example','https://a:0','https://a:65536','https://a/../foo','https://a/%2e%2e','https://a\n.example']) {
    assert.throws(() => modelInfo(url,'m'), url)
  }
  assert.throws(() => modelInfo(endpoint,'m','1',''))
  assert.throws(() => modelInfo(endpoint,'','1','1'))
  const original = credential(config,key)
  assert.equal(credential(config,'',original).key,key)
  assert.throws(() => credential(modelInfo('https://other.example','test-1'),'',original))
  assert.throws(() => credential(config,'x\ry'))
})

test('only one user message is sent, no tool, context or credential in body', () => {
  assert.deepEqual(JSON.parse(chatBody(config,' 单条问题 ')), {model:'test-1',messages:[{role:'user',content:'单条问题'}]})
  assert.throws(() => chatBody(config,'  '))
  assert.throws(() => parseAnswer(JSON.stringify({error:'secret'})))
})

const imageJpeg = '/9j/4AAQ'
const tasksTool = {type:'function',function:{name:'get_tasks',description:'待办',parameters:{type:'object',properties:{},additionalProperties:false}}}
const proposed = (name='get_tasks', args='{}') => ({id:'c1',type:'function',function:{name,arguments:args}})
const toolsResponse = call => JSON.stringify({choices:[{message:{content:null,tool_calls:[call]},finish_reason:'tool_calls'}]})

test('a hand-picked JPEG goes only in the current user message, tool messages retain provider call ids', () => {
  const additions = [{role:'assistant',content:'',tool_calls:[proposed()]},{role:'tool',tool_call_id:'c1',content:'待办摘要'}]
  const body = JSON.parse(chatBody(config,'识图',['上题','上次回答'],false,'',{photo:imageJpeg,additions,tools:[tasksTool]}))
  assert.deepEqual(body.messages[2],{role:'user',content:[{type:'text',text:'识图'},
    {type:'image_url',image_url:{url:'data:image/jpeg;base64,'+imageJpeg}}]})
  assert.deepEqual(body.messages.slice(3),additions)
  assert.deepEqual(body.tools,[tasksTool])
  assert.throws(()=>chatBody(config,'test',[],false,'',{photo:'https://example.com/'}))
  assert.throws(()=>chatBody(config,'test',[],false,'',{photo:imageJpeg+'A'.repeat(800000)}))
})

test('usage separates missing or conflicting totals, estimates only verified splits and uses Beijing days', () => {
  const t = Date.parse('2026-12-31T16:00:00Z')
  const known = parseAnswer(answer({prompt_tokens:10,completion_tokens:20}))
  assert.equal(known.text,'结果')
  let log = recordCall('',config,known,t)
  for (const usage of [undefined,{total_tokens:20},{total_tokens:1,prompt_tokens:10,completion_tokens:20}]) {
    log = recordCall(log,config,parseAnswer(answer(usage)),t - 1)
  }
  assert.ok(!log.includes('结果'))
  const today = reportUsage(log,'今日',t)
  assert.equal(today.length,1)
  assert.equal(today[0].calls,1)
  assert.equal(today[0].cost,140)
  assert.equal(today[0].tokens,30)
  assert.deepEqual(reportUsage(log,'本月',t),today)
  const all = reportUsage(log,'累计',t)[0]
  assert.equal(all.calls,4)
  assert.equal(all.tokens,50)
  assert.equal(all.missing,2)
  assert.equal(all.unknown,3)
  assert.throws(() => recordCall('garbage',config,known,t))
})

const service = file('ModelService').replace(/^import .+$/gm,'')
const stub = `
let mock
export function setup(value) { mock = value }
const http = { createHttp: () => mock, RequestMethod:{POST:'POST'}, HttpDataType:{STRING:'STRING'} }
const util = {TextDecoder:{create() {
  const decoder = new TextDecoder()
  return {decodeToString:(v, options) => decoder.decode(v, options)}
}}}
const messageKey = v => v
const homeAdvice = s => s.note
`
const transport = service.slice(service.indexOf('export class ModelRequest'))
const { ModelRequest, setup } = await moduleOf(data + '\n' + stub + '\n' + transport)

test('HTTPS transport disables redirects, rejects echoed keys and never repeats failed calls', async () => {
  let count = 0
  const secret = credential(config,key)
  setup({ destroy:() => {}, request:async (url, options) => {
    count++
    assert.equal(options.maxRedirects,0)
    assert.equal(options.usingCache,false)
    assert.equal(url,config.endpoint)
    assert.equal(options.header.Authorization,'Bearer '+key)
    assert.equal(options.extraData,chatBody(config,'test'))
    return {responseCode:302,result:key}
  }})
  const client = new ModelRequest()
  await assert.rejects(client.send(secret,'test'),/Redirect/)
  assert.equal(count,1)
  setup({ destroy:() => {}, request:async () => ({responseCode:200,result:answer().replace('结果',key)}) })
  await assert.rejects(new ModelRequest().send(secret,'test'),/Response/)
})

const ui = file('ModelPanel')
const logic = ui.slice(ui.indexOf('  private owner:'), ui.indexOf('  @Builder')).replaceAll('@State ','')
const panelStub = 'class Scroller {} let saved; export function configure(v) { saved=v }; async function loadModel() {return await saved}'
const { Panel, configure, setup:setupPanel } = await moduleOf([data,stub,transport,panelStub,'export class Panel {',logic,'}'].join('\n'))

test('draft needs one-shot consent, config changes, switching account and repeated clicks cannot send', async () => {
  let calls = 0
  const logs = []
  setupPanel({destroy:() => {},request:async () => {
    calls++
    return { responseCode:200, result:answer({total_tokens:50}) }
  }})
  const s = { account:{expiresAt:Date.now()/1000+3600}, demo:false, signedIn:true, readLocal:() =>'', saveLocal:(k,v)=>logs.push(v), notify:()=>{} }
  const view = Object.assign(new Panel(), { s, page:'聊一聊', param:'草稿', busy:false, consent:false, turns:[], streaming:false })
  configure(credential(config,key))
  await view.aboutToAppear()
  assert.equal(view.question,'草稿')
  await view.send()
  assert.equal(calls,0)
  view.openReview()
  view.consent = true
  configure(credential(modelInfo('https://other.example','test-1'),key))
  await view.send()
  assert.equal(calls,0)
  configure(credential(config,key))
  await view.reload()
  view.openReview()
  view.consent = true
  const first = view.send()
  await view.send()
  await first
  assert.equal(calls,1)
  assert.equal(view.consent,false)
  assert.equal(logs.length,1)
  assert.ok(!logs[0].includes(key) && !logs[0].includes('草稿'))
  view.question = '第二次'
  view.openReview()
  view.consent = true
  const changed = view.send()
  s.account = {}
  await changed
  assert.equal(calls,1)
})

function chat(page='聊一聊',param='') {
  const logs = []
  const s = {account:{expiresAt:Date.now()/1000+3600},signedIn:true,readLocal:()=>'',saveLocal:(k,v)=>logs.push([k,v]),notify:()=>{}}
  configure(credential(config,key))
  return Object.assign(new Panel(),{s,page,param,busy:false,consent:false,turns:[],streaming:false,logs})
}

test('complete turns go to the same model once per confirmation, never after switching target or clearing', async () => {
  const sent = []
  setupPanel({destroy(){},async request(url, options) {
    sent.push(JSON.parse(options.extraData).messages)
    return {responseCode:200,result:answer()}
  }})
  const v = chat()
  await v.aboutToAppear()
  v.question = '问题一'
  v.openReview()
  v.consent = true
  await v.send()
  v.question = '问题二'
  await v.send()
  assert.equal(sent.length,1)
  v.openReview()
  v.consent = true
  await v.send()
  assert.deepEqual(sent[1], [{role:'user',content:'问题一'},{role:'assistant',content:'结果'},{role:'user',content:'问题二'}])
  assert.equal(v.turns.length,4)
  assert.ok(!JSON.stringify(v.logs).includes('问题'))
  configure(credential(modelInfo(endpoint,'changed'),key))
  await v.reload()
  assert.deepEqual(v.turns,[])
  v.question='下一次'
  v.openReview()
  v.consent = true
  await v.send()
  assert.deepEqual(sent.at(-1),[{role:'user',content:'下一次'}])
  v.clearChat()
  assert.deepEqual(v.turns,[])
  assert.equal(v.question,'')
  assert.equal(v.consent,false)
})

test('home follow-up contains only selected facts and complete turns, rechecks on consent and before showing results', async () => {
  const sent = []
  const v = chat('继续追问','fresh')
  const note = {key:'fresh',page:'考试安排',title:'数学',detail:'周三 10 点',reason:'另一个待办'}
  v.s.note = note
  await v.aboutToAppear()
  assert.ok(v.context.includes('数学') && !v.context.includes('另一个待办'))
  setupPanel({destroy(){},async request(url, options) {
    sent.push(JSON.parse(options.extraData).messages)
    if (sent.length===2) v.s.note = undefined
    return {responseCode:200,result:answer()}
  }})
  v.question='怎么准备'
  v.openReview()
  v.consent=true
  await v.send()
  assert.match(sent[0][0].content,/考试安排.*数学.*周三 10 点.*怎么准备/s)
  assert.doesNotMatch(JSON.stringify(sent),/另一个待办|fresh/)
  v.question='继续'
  v.openReview()
  v.consent=true
  await v.send()
  assert.match(JSON.stringify(sent[1]),/怎么准备.*结果.*继续/)
  assert.deepEqual(v.turns,[])
  assert.equal(v.context,'')
  v.question='不可再发送'
  v.consent=true
  await v.send()
  assert.equal(sent.length,2)
  assert.doesNotMatch(JSON.stringify(v.logs),/数学|结果/)
  v.aboutToDisappear()
  assert.equal(v.question,'')
})

test('stop before loading credentials or during transport keeps the draft, ignores late replies, never resends', async () => {
  let calls = 0, done
  setupPanel({destroy(){},request() { calls++;return new Promise(resolve=>done=resolve) }})
  const v = chat()
  await v.aboutToAppear()
  v.question = '保留这句'
  v.openReview()
  v.consent = true
  const pending = v.send()
  v.stop()
  await pending
  assert.equal(calls,0)
  v.openReview()
  v.consent = true
  const request = v.send()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(calls,1)
  v.stop()
  assert.equal(v.busy,false)
  done({responseCode:200,result:answer()})
  await request
  assert.deepEqual(v.turns,[])
  assert.equal(v.question,'保留这句')
  assert.equal(v.logs.length,1)
  await v.send()
  assert.equal(calls,1)
})

function stream(text, status=200) {
  const events = {}
  return {destroy(){},on(type,handler){ events[type]=handler },async requestInStream(url,options){
    assert.equal(JSON.parse(options.extraData).stream,true)
    assert.equal(options.maxRedirects,0)
    for (const byte of new TextEncoder().encode(text)) events.dataReceive(Uint8Array.of(byte).buffer)
    events.dataEnd()
    return status
  }}
}

test('JSON and fragmented stream proposals need registered tools, never expose key echoes or unfinished calls',async()=>{
  const secret = credential(config,key)
  setup({destroy(){},async request(){return {responseCode:200,result:toolsResponse(proposed())}}})
  const options = {tools:[tasksTool]}
  assert.deepEqual((await new ModelRequest().send(secret,'test',[],undefined,'',options)).calls,[proposed()])
  await assert.rejects(new ModelRequest().send(secret,'test'),/Response/)
  for(const call of [proposed('get_grades'),proposed('get_tasks','x'.repeat(2049)),{...proposed(),type:'invalid'}]) {
    setup({destroy(){},async request(){return {responseCode:200,result:toolsResponse(call)}}})
    await assert.rejects(new ModelRequest().send(secret,'test',[],undefined,'',options),/Response/)
  }
  assert.throws(()=>parseAnswer(JSON.stringify({choices:[{message:{tool_calls:[proposed(),proposed()]},finish_reason:'tool_calls'}]})),/Response/)
  const packet = (item,reason=null) => 'data: '+JSON.stringify({choices:[{delta:{tool_calls:[item]},finish_reason:reason}]})+'\n\n'
  const begin = packet({index:0,...proposed('get_tasks','{"keyword":"')})
  const end = value => packet({index:0,function:{arguments:value+'"}'}},'tool_calls')+'data: [DONE]\n\n'
  const run = data => {setup(stream(data));return new ModelRequest().send(secret,'test',[],()=>{},'',options)}
  assert.deepEqual((await run(begin+end('报告'))).calls,[proposed('get_tasks','{"keyword":"报告"}')])
  await assert.rejects(run(begin+end(key)),/Response/)
  await assert.rejects(run(begin+'data: [DONE]\n\n'),/Response/)
})

test('streamed UTF-8 handles split events, usage, complete JSON, error status, interrupted replies and key echoes', async () => {
  const chunk = text => 'data: '+JSON.stringify({choices:[{delta:{content:text}}]})+'\r\n\r\n'
  const complete = 'data: {"choices":[],"usage":{"total_tokens":5}}\n\ndata: [DONE]\n\n'
  const seen = []
  const run = (value,status) => {
    setup(stream(value,status))
    return new ModelRequest().send(credential(config,key),'test',[],text=>seen.push(text))
  }
  const reply = await run(chunk('分段')+chunk('😄')+complete)
  assert.equal(reply.text,'分段😄')
  assert.equal(reply.tokens,5)
  assert.ok(seen.includes('分段'))
  assert.equal((await run(answer())).text,'结果')
  await assert.rejects(run(chunk('中断')),/Response/)
  await assert.rejects(run(chunk('test-only-')+chunk('token')+complete),/Response/)
  await assert.rejects(run(chunk('回复 '+key.slice(0,-1))+chunk(key.at(-1))+complete),/Response/)
  assert.ok(!seen.some(text=>text.includes('test-only-')))
  assert.ok(!seen.some(text=>text.includes(key)))
  await assert.rejects(run('error',401),/Access/)
  assert.throws(()=>parseAnswer(JSON.stringify({choices:[{message:{content:'未完'},finish_reason:'length'}]})))
})

test('asset operations isolate gateway and username, never sync or reuse key on endpoint changes', async () => {
  const storage = service.slice(0,service.indexOf('export class ModelRequest'))
  const aliases = []
  const mocks = {
    util:{ TextEncoder:{create:()=>({encodeInto:v=>v})}, TextDecoder:{create:()=>({decodeToString:v=>v})} },
    cryptoFramework:{createMd:() => {
      let id
      return { update:async ({data}) => { id=data },digest:async () => ({data:id}) }
    }},
    asset:{
      Tag:{ ALIAS:'id', SECRET:'secret', SYNC_TYPE:'sync', ACCESSIBILITY:'access' },
      ReturnType:{ ALL:'all' }, SyncType:{ NEVER:'never' }, Accessibility:{ DEVICE_UNLOCKED:'unlocked' },
      ConflictResolution:{ OVERWRITE:'overwrite' }, ErrorCode:{ NOT_FOUND:123 },
      add:async value => {
        assert.equal(value.get('sync'),'never')
        assert.equal(value.get('access'),'unlocked')
        assert.ok(!value.get('id').includes(key))
        aliases.push(value)
      },
      query:async query => aliases.filter(a => a.get('id') === query.get('id')),
      remove:async query => aliases.splice(aliases.findIndex(a => a.get('id') === query.get('id')),1)
    }
  }
  const header = 'let asset, util, cryptoFramework; export function inject(v) { asset=v.asset; util=v.util; cryptoFramework=v.cryptoFramework }'
  const api = await moduleOf([data,header,storage].join('\n'))
  api.inject(mocks)
  const owner = {gateway:'demo',username:'test'}
  await api.saveModel(owner,config,key)
  assert.equal((await api.loadModel(owner)).key,key)
  assert.equal(await api.loadModel({...owner,username:'other'}),undefined)
  assert.equal(await api.loadModel({...owner,gateway:'other'}),undefined)
  await assert.rejects(api.saveModel(owner,modelInfo('https://other.example','m'),''),/Key/)
  await api.removeModel(owner)
  assert.equal(await api.loadModel(owner),undefined)
})
