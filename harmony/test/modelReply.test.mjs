import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'

const file = name => readFileSync(new URL('../entry/src/main/ets/'+name+'.ets',import.meta.url),'utf8')
const harness = 'let connection,http,image;export function setup(a,b,c){connection=a;http=b;image=c}'
const source = [file('ModelReplyData'),harness,file('ModelPicture').replace(/^import .+$/gm,'')].join('\n')
const {replyBlocks, imageDomain, publicAddress, setup, ModelPicture} =
  await import('data:text/javascript;base64,'+Buffer.from(stripTypeScriptTypes(source)).toString('base64'))
const url='https://img.example/path?size=100'

test('reply blocks preserve interrupted code, tables, flow and inert markup',()=>{
  const reply=['## 计划','- **第一步**','| 课程 | 地点 |','| --- | --- |','| 语文 | A\\|2 |',
    '~~~flow','备课','练习','~~~','![配图]('+url+')','<script>text</script>','~~~java','code()'].join('\n')
  const blocks=replyBlocks(reply)
  assert.deepEqual(blocks.map(b=>b.kind),['heading','text','table','flow','image','text','code'])
  assert.deepEqual(blocks[2].table[1],['语文','A|2'])
  assert.equal(blocks[4].url,url)
  assert.equal(blocks[5].value,'<script>text</script>')
  assert.equal(blocks[6].value,'code()')
  assert.equal(replyBlocks('~~~flow\n1\n~~~')[0].kind,'code')
  assert.equal(replyBlocks('~~~flow\n1\n2\n3\n4\n5\n6\n7\n~~~')[0].kind,'code')
  assert.equal(replyBlocks('~~~\n![alt]('+url+')\n~~~')[0].kind,'code')
  assert.equal(replyBlocks('![alt](http://img.example/a)')[0].kind,'text')
})

test('image domain rejects credentials, private names, IPs, spoofed paths and non-public DNS answers',()=>{
  assert.equal(imageDomain(url),'img.example')
  for (const value of ['http://img.example/x','https://u:p@img.example/x','https://a/','https://a.local','https://a.localhost',
    'https://img.example:8080','https://127.0.0.1','https://[::1]','https://a.example\\@b.example','https://img.example/\u202eabc']) {
    assert.equal(imageDomain(value),'',value)
  }
  for (const value of ['127.0.0.1','10.0.0.1','169.254.12.34','172.16.0.8','192.168.0.2','::','::1','::ffff:127.0.0.1',
    'fd00::1','fe80::20','ff01::2','100.64.0.5']) assert.equal(publicAddress(value),false,value)
  assert.equal(publicAddress('8.8.8.8'),true)
  assert.equal(publicAddress('2606:4700:4700::1111'),true)
})

test('single image requests carry no credentials and reject redirects, oversized images and stale pages',async()=>{
  let ip='127.0.0.1', status=302, size=123, width=2000, calls=0
  const mock={createHttp:()=>({destroy(){},request:async(address,opts)=>{
    calls++
    assert.equal(address,url)
    assert.equal(opts.maxRedirects,0)
    assert.equal(opts.usingCache,false)
    assert.equal(opts.header,undefined)
    return {responseCode:status,result:new ArrayBuffer(size)}
  }}),RequestMethod:{GET:'GET'},HttpDataType:{ARRAY_BUFFER:1}}
  setup({getAddressesByName:async()=>[{address:ip}]},mock,
    {createImageSource:()=>({release(){},getImageInfo:async()=>({size:{width,height:100},mimeType:'image/jpeg'}),
      createPixelMap:async opts=>opts.desiredSize})})
  const load=(active=true)=>new ModelPicture().load(url,()=>active)
  await assert.rejects(load())
  ip='8.8.8.8'
  await assert.rejects(load(false))
  assert.equal(calls,0)
  await assert.rejects(load())
  assert.equal(calls,1)
  status=200
  size=4200000
  await assert.rejects(load())
  size=1
  width=8300
  await assert.rejects(load())
  width=2000
  assert.deepEqual(await load(),{width:1600,height:80})
})

test('an external illustration needs one confirmation per attempt and discards results after exit',async()=>{
  const ui=file('ModelReply')
  const logic=ui.slice(ui.indexOf('  url:string'),ui.indexOf('  build()')).replaceAll('@State ','')
  const script=stripTypeScriptTypes('class ModelPicture{};export class PicturePanel {\n'+logic+'\n}')
  const {PicturePanel}=await import('data:text/javascript;base64,'+Buffer.from(script).toString('base64'))
  let calls=0,released=0,done
  const p=Object.assign(new PicturePanel(),{s:{account:{expiresAt:Date.now()/1000+3600},signedIn:true,modelRevision:0},url,
    request:{cancel(){},async load(target,active){
      assert.equal(target,url)
      assert.ok(active())
      if(++calls===1) throw Error('connection')
      return new Promise(resolve=>done=resolve)
    }}})
  p.aboutToAppear()
  await p.load()
  assert.equal(calls,0)
  p.confirm=true
  await p.load()
  assert.equal(p.failed,true)
  await p.load()
  assert.equal(calls,1)
  p.confirm=true
  const pending=p.load()
  await p.load()
  p.aboutToDisappear()
  done({release(){released++}})
  await pending
  assert.equal(calls,2)
  assert.equal(released,1)
  assert.equal(p.pixels,undefined)
})
