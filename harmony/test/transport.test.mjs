import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const calls = []
let status = 401
let closed = 0
let payload='private'
const http = {
  RequestMethod: { GET: 'GET', POST: 'POST', PUT: 'PUT', DELETE: 'DELETE' }, HttpDataType: { STRING: 1, ARRAY_BUFFER: 2 },
  createHttp: () => ({
    request: async (url, options) => {
      calls.push({url, ...options})
      if (!status) throw Error('private transport failure')
      return {responseCode:status, result:payload, header:{etag:'"demo"'}}
    },
    destroy: () => closed++
  })
}
const source = readFileSync(new URL('../entry/src/main/ets/Transport.ets', import.meta.url),'utf8')
const util = {Base64Helper: class { decodeSync(s){return Uint8Array.from(Buffer.from(s,'base64'))} }}
const gateway = readFileSync(new URL('../entry/src/main/ets/Gateway.ets', import.meta.url),'utf8')
const { request, probe, getPhoto, libraryFile } = Function('http','util',stripTypeScriptTypes((gateway + '\n' + source).replace(/^import .*$/gm,'').replaceAll('export ','')) + '\nreturn {request, probe, getPhoto,libraryFile}')(http,util)

test('probe accepts only expected unauthorized challenge and carries no user data', async () => {
  assert.ok(await probe())
  const call = calls.at(-1)
  assert.equal(call.url,'https://appa.braveniu.top/api/v1/me')
  assert.equal(call.header.Authorization, undefined)
  assert.equal(call.maxRedirects,0)
  assert.equal(call.caData,undefined)
  assert.equal(call.usingCache,false)
  status = 200
  assert.equal(await probe(),false)
})
test('request stays under gateway and never returns server or network errors with secrets', async () => {
  for (const path of ['../auth/login','https://evil.com','/me','a/../b','%2e%2e/me']) await assert.rejects(request(path))
  status = 403
  await assert.rejects(request('auth/login','POST','{}','test'), {message:'HTTP 403'})
  assert.equal(calls.at(-1).header.Authorization,'Bearer test')
  status = 0
  await assert.rejects(request('campus/articles?limit=5'),{message:'Network unavailable'})
  assert.equal(closed,calls.length)
})
test('library originals stay binary and bounded, and upload keeps version and JSON receipt',async()=>{
  status=200
  const id='11111111-1111-4111-a111-111111111111'
  const data=Uint8Array.from([0,255,0]).buffer
  payload=data
  assert.deepEqual(await libraryFile(id,'test'),data)
  const read=calls.at(-1)
  assert.equal(read.method,'GET')
  assert.equal(read.header.Authorization,'Bearer test')
  assert.equal(read.expectDataType,2)
  assert.equal(read.maxRedirects,0)
  assert.equal(read.maxLimit,32*1024*1024)
  assert.ok(read.url.endsWith('/library/items/'+id+'/file'))
  payload='{"version":2}'
  assert.equal(await libraryFile(id,'test',1,data),payload)
  const put=calls.at(-1)
  assert.equal(put.method,'PUT')
  assert.ok(put.url.endsWith('/file?base=1'))
  assert.equal(put.header['Content-Type'],'application/octet-stream')
  assert.deepEqual(put.extraData,data)
  const n=calls.length
  await assert.rejects(libraryFile('../me','test'))
  await assert.rejects(libraryFile(id,'test',NaN,data))
  await assert.rejects(libraryFile(id,'test',1,new ArrayBuffer(0)))
  assert.equal(calls.length,n)
})
test('daily updates keep method and JSON body, empty delete sends no body', async () => {
  status=204
  await request('ai-daily/subscription','PUT','{"enabled":true}','t')
  assert.equal(calls.at(-1).method,'PUT')
  assert.equal(calls.at(-1).extraData,'{"enabled":true}')
  await request('ai-daily/favorites/id','DELETE','','t')
  assert.equal(calls.at(-1).method,'DELETE')
  assert.equal(calls.at(-1).extraData,undefined)
  await assert.rejects(request('me','OPTIONS'))
})
test('authorized JPEG endpoints have separate binary and JSON formats',async()=>{
  status=200
  const id='11111111-1111-4111-a111-111111111111'
  payload=JSON.stringify({jpeg:'/9j/2Q=='})
  for (const path of ['market/photo','experiences/photos','shares/photos']) {
    const data=await getPhoto(path+'/'+id,'test')
    assert.deepEqual([...new Uint8Array(data)],[255,216,255,217])
    assert.equal(calls.at(-1).header.Authorization,'Bearer test')
  }
  payload=Uint8Array.from([255,216,255,217]).buffer
  await getPhoto('campus/events/photos/'+id,'test')
  assert.equal(calls.at(-1).expectDataType,2)
  payload=new ArrayBuffer(16)
  await assert.rejects(getPhoto('campus/events/photos/'+id,'test'))
  const count=calls.length
  await assert.rejects(getPhoto('me','test'))
  assert.equal(calls.length,count)
})
test('unchanged pages reuse original data only with a matching conditional request', async()=>{
  status=200
  payload='{"items":[]}'
  const check={tag:'',body:''}
  check.body=await request('shares','GET','','t',check)
  assert.equal(check.received,'"demo"')
  check.tag=check.received
  status=304
  payload=''
  assert.equal(await request('shares','GET','','t',check),'{"items":[]}')
  assert.equal(calls.at(-1).header['If-None-Match'],'"demo"')
  await assert.rejects(request('shares'),/304/)
})
