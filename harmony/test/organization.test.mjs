import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
const source = readFileSync(new URL('../entry/src/main/ets/OrganizationPanel.ets', import.meta.url), 'utf8')
const logic = source.slice(source.indexOf('  aboutToAppear()'),source.indexOf('  @Builder'))
const code = stripTypeScriptTypes('export class Panel {\n' + logic + '\n}')
const { Panel } = await import('data:text/javascript;base64,' + Buffer.from(code).toString('base64'))
const endpoint = 'campus/events/organizations'
const codeValue = 'a'.repeat(32)
const org = { id:'00000000-0000-4000-8000-000000000001', name:'测试社' }
const check = { name:org.name }
function panel(direct=true) {
  const calls = []
  const s = { account:{ schoolLogin:direct }, signedIn:true, demo:false,
    async api(path,method,body) {
      const data = body ? JSON.parse(body) : null
      calls.push([path,method,data])
      return JSON.stringify(data?.op === 'claim' ? org : data ? check : {items:[]})
    }
  }
  const p = Object.assign(new Panel(), {s,calls,busy:false,items:[],name:'',code:'',avatar:'',intro:''})
  p.aboutToAppear()
  return p
}

test('organization requires direct school sign-in, never sends bad codes or claims before check', async () => {
  const blocked = panel(false)
  blocked.code = codeValue
  await blocked.run('check')
  assert.deepEqual(blocked.calls,[])
  const p = panel()
  await Promise.resolve()
  p.code = 'wrong'
  await p.run('check')
  p.code = codeValue
  await p.run('claim')
  assert.deepEqual(p.calls,[[endpoint,'GET',null]])
})

test('check is separate from claim, personal byline stays private and invite is cleared', async () => {
  const p = panel()
  await Promise.resolve()
  p.code = codeValue
  await p.run('check')
  assert.equal(p.name,org.name)
  assert.deepEqual(p.calls.at(-1),[endpoint,'POST',{op:'check',code:codeValue}])
  p.intro = ' 欢迎 '
  await p.run('claim')
  assert.deepEqual(p.calls.at(-1),[endpoint,'POST',{op:'claim',code:codeValue,avatar:'',intro:'欢迎'}])
  assert.equal(p.items[0].id, org.id)
  assert.equal(p.code,'')
  assert.equal(p.name,'')
  assert.equal(p.intro,'')
})

test('duplicate requests, lost access, stale callbacks and expired code never show a new organization', async () => {
  const p = panel()
  await Promise.resolve()
  p.code = codeValue
  p.s.api = async () => { throw new Error('HTTP 404') }
  await p.run('check')
  assert.match(p.message,/邀请码/)
  assert.equal(p.name,'')
  let resolve, calls = 0
  p.code = codeValue
  p.s.api = () => new Promise(done => { calls++; resolve=done })
  const operation = p.run('check')
  await p.run('check')
  p.aboutToDisappear()
  resolve(JSON.stringify(check))
  await operation
  assert.equal(calls,1)
  assert.equal(p.code,'')
  assert.equal(p.name,'')
  assert.deepEqual(p.items,[])
})
