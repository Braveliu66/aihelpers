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
const logic = ui.slice(ui.indexOf('  async aboutToAppear()'), ui.indexOf('  @Builder'))
const panelStub = 'let saved; export function configure(v) { saved=v }; async function loadModel() {return await saved}'
const { Panel, configure, setup:setupPanel } = await moduleOf([data,stub,transport,panelStub,'export class Panel {',logic,'}'].join('\n'))

test('draft needs one-shot consent, config changes, switching account and repeated clicks cannot send', async () => {
  let calls = 0
  const logs = []
  setupPanel({destroy:() => {},request:async () => {
    calls++
    return { responseCode:200, result:answer({total_tokens:50}) }
  }})
  const s = { account:{}, demo:false, signedIn:true, readLocal:() =>'', saveLocal:(k,v)=>logs.push(v), notify:()=>{} }
  const view = Object.assign(new Panel(), { s, page:'聊一聊', param:'草稿', busy:false, consent:false, turns:[] })
  configure(credential(config,key))
  await view.aboutToAppear()
  assert.equal(view.question,'草稿')
  await view.send()
  assert.equal(calls,0)
  view.consent = true
  configure(credential(modelInfo('https://other.example','test-1'),key))
  await view.send()
  assert.equal(calls,0)
  configure(credential(config,key))
  await view.reload()
  view.consent = true
  const first = view.send()
  await view.send()
  await first
  assert.equal(calls,1)
  assert.equal(view.consent,false)
  assert.equal(logs.length,1)
  assert.ok(!logs[0].includes(key) && !logs[0].includes('草稿'))
  view.question = '第二次'
  view.consent = true
  const changed = view.send()
  s.account = {}
  await changed
  assert.equal(calls,1)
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
