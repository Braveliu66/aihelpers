import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { stripTypeScriptTypes } from 'node:module'

const read = name => readFileSync(new URL('../' + name, import.meta.url), 'utf8')
const tools = read('../Android/app/src/main/java/cn/youpu/campus/CampusTools.kt')

test('picker, sections, defaults and search follow Android tool order and aliases', async () => {
  const source = stripTypeScriptTypes(read('entry/src/main/ets/Preview.ets'))
  const { groups, categories, matchTool } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'))
  const sections = tools.split(/"([^"]+)" to listOf\(/).slice(1)
  assert.equal(categories.length * 2, sections.length)
  for (const [index, title] of categories.entries()) {
    assert.equal(title, sections[index * 2])
    const entries = [...sections[index * 2 + 1].matchAll(/Tool\("([^"]+)", Art\.\w+, Tone\.\w+(?:, "([^"]+)")?\)/g)]
    assert.deepEqual(groups[index], entries.map(entry => entry[1]))
    for (const [, name, aliases] of entries) {
      for (const query of (aliases ?? name).split(' ')) assert.ok(matchTool(name, query), query)
    }
  }
})

test('feature tiles use the Android glyph and tone in both themes and when pinned', () => {
  execFileSync(process.execPath, ['prepare.mjs'], { cwd: new URL('../', import.meta.url) })
  const features = read('entry/src/main/ets/Features.ets')
  const tones = new Map([...tools.matchAll(/(\w+)\(Color\(0xFF(\w{6})\)\)/g)].map(m => [m[1], '#' + m[2]]))
  const entries = [...tools.matchAll(/Tool\("([^"]+)", Art\.(?:mint|ic)_(\w+), Tone\.(\w+)/g)]
  assert.ok(entries.length >= 21)
  for (const [, name, glyph, tone] of entries) {
    const id = tone.toLowerCase() + '_' + glyph
    const row = features.split('\n').find(line => line.includes("'" + name + "':"))
    assert.ok(row?.includes('mint_' + id + "'") && row.includes('mint_pin_' + id + "'"), name)
    const asset = path => read('entry/src/main/resources/' + path + id + '.svg')
    const regular = asset('base/media/mint_')
    assert.ok(regular.includes('stroke="' + tones.get(tone) + '"'), name)
    assert.notEqual(regular, asset('dark/media/mint_'), name)
    const pin = asset('base/media/mint_pin_')
    assert.ok(pin.includes('stroke="#FFFFFF"') && pin.includes('stop-color="' + tones.get(tone) + '"'), name)
  }
})
