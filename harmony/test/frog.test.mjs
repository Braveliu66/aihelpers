import { test } from 'node:test'
import assert from 'node:assert/strict'
import { stripTypeScriptTypes } from 'node:module'
import { readFileSync } from 'node:fs'
const code=readFileSync(new URL('../entry/src/main/ets/Frog.ets',import.meta.url),'utf8').split('const bodyLayers')[0].replace(/^import .*$/gm,'')
const { lookParts, encodeLook }=await import('data:text/javascript;base64,'+Buffer.from(stripTypeScriptTypes(code)).toString('base64'))
test('Android frog looks round trip, including legacy classic layers and distinct yellow decorations',()=>{
  assert.equal(encodeLook(lookParts('')),'0,0,0,0,Solo,0,0')
  assert.equal(encodeLook(lookParts('2,3,2,4')),'2,3,2,4,Classic,0,0')
  for(const style of ['Solo','Duo','Classic']) {
    const saved='5,1,2,4,'+style+',1,2'
    assert.equal(encodeLook(lookParts(saved)),saved)
  }
  assert.equal(encodeLook(lookParts('6,4,5,6,unknown,3,-1')),'0,0,0,0,Solo,0,0')
})
