import {test} from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {stripTypeScriptTypes} from 'node:module'

const source = readFileSync(new URL('../entry/src/main/ets/Feedback.ets',import.meta.url),'utf8')
  .replace(/^import .*$/gm,'').replace(/@Component|@State |@ObjectLink /g,'')
  .replace('export struct','class').split('  build()')[0] + '}'
const Feedback = Function('util','bundleManager',stripTypeScriptTypes(source)+'\nreturn Feedback')(
  {generateRandomUUID:()=>crypto.randomUUID()}, {BundleFlag:{GET_BUNDLE_INFO_DEFAULT:0},
    getBundleInfoForSelfSync:()=>({versionName:'0.0.10'})})
const receipt=JSON.stringify({id:crypto.randomUUID()})
function fixture(send) {
  const f=new Feedback()
  const calls=[]
  f.s={account:{username:'secret'},api:async(path,method,body)=>{
    assert.equal(path,'feedback')
    assert.equal(method,'POST')
    calls.push(JSON.parse(body))
    return send()
  }}
  f.aboutToAppear()
  f.content='  课表没有更新  '
  return {f,calls}
}

test('feedback requires the current login and valid text',async()=>{
  for(const mutate of [f=>f.s.account=undefined,f=>f.s.demo=true,f=>f.content='  ',f=>f.content='a'.repeat(1001)]) {
    const {f,calls}=fixture(()=>receipt)
    mutate(f)
    await f.submit()
    assert.equal(calls.length,0)
  }
})
test('failed feedback keeps text and retries the same request until content changes',async()=>{
  let reply='{}'
  const {f,calls}=fixture(()=>reply)
  await f.submit()
  assert.ok(f.content)
  await f.submit()
  assert.deepEqual(calls[1],calls[0])
  assert.deepEqual(calls[0],{requestId:calls[0].requestId,category:'bug',content:'课表没有更新',version:'0.0.10',platform:'harmony'})
  f.category='suggestion'
  reply=receipt
  await f.submit()
  assert.notEqual(calls[2].requestId,calls[0].requestId)
  assert.equal(f.content,'')
  assert.ok(f.sent)
})
test('double taps and late results cannot submit twice or affect another user',async()=>{
  let resolve
  const {f,calls}=fixture(()=>new Promise(r=>resolve=r))
  const first=f.submit()
  await f.submit()
  f.s.account={username:'second'}
  resolve(receipt)
  await first
  await f.submit()
  assert.equal(calls.length,1)
  assert.ok(!f.sent)
})
test('feedback rate limits and unavailability are distinguished without leaking error details',async()=>{
  for(const [reason,pattern] of [['HTTP 429',/小时/],['HTTP 404',/未开放/],['private',/重试/]]) {
    const {f}=fixture(()=>{throw Error(reason)})
    await f.submit()
    assert.match(f.error,pattern)
    assert.doesNotMatch(f.error,/private/)
    assert.ok(f.content)
  }
})
