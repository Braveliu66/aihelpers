import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'
import { createHash } from 'node:crypto'
import { test } from 'node:test'
import assert from 'node:assert/strict'

const read = file => readFileSync(new URL('../entry/src/main/ets/' + file + '.ets', import.meta.url), 'utf8')
const code = stripTypeScriptTypes(read('LibraryData') + '\n' + read('LibraryFiles').replace(/^import .*$/gm, ''))
const factory = new Function('fs', 'picker', 'cryptoFramework', 'util', code.replace(/^export /gm, '') +
  '\nreturn { importFile, exportFile }')

function fixture(input, name = '课堂笔记.md') {
  let pos = 0
  const data = new Map()
  const state = { selected: ['chosen'], active: true, exported: [], closed: [], output: [] }
  const fs = {
    OpenMode: { READ_ONLY: 0, WRITE_ONLY: 1, TRUNC: 2 },
    open: async fd => ({ fd, name }),
    close: async file => state.closed.push(file.fd),
    stat: async () => ({ size: input.length }),
    read: async (fd, buffer, options) => {
      const bytes = input.subarray(pos, pos + Math.min(64000, options?.length ?? buffer.byteLength))
      new Uint8Array(buffer).set(bytes)
      pos += bytes.length
      return bytes.length
    },
    write: async (fd, buffer) => {
      const bytes = Buffer.from(buffer).subarray(0, 63000)
      state.output.push(bytes)
      return bytes.length
    }
  }
  const picker = { DocumentViewPicker: class {
    async select() { return state.selected }
    async save(options) { state.exported.push(...options.newFileNames); return ['target'] }
  } }
  const crypto = { createMd: alg => {
    const md = createHash(alg)
    return { update: async ({ data }) => md.update(data), digest: async () => ({ data: md.digest() }) }
  } }
  const util = {
    TextDecoder: { create: charset => ({ decodeToString: bytes => new TextDecoder(charset).decode(bytes) }) },
    Base64Helper: class {
      async encodeToString(bytes) { return Buffer.from(bytes).toString('base64') }
      async decode(encoded) { return Buffer.from(encoded, 'base64') }
    }
  }
  const { importFile, exportFile } = factory(fs, picker, crypto, util)
  const session = {
    readLocal: key => data.get(key) ?? '',
    saveLocal: (key, value) => { data.set(key, value); return true }
  }
  const active = () => state.active
  return { data, state, session, pick: (existing = []) => importFile({}, session, active, existing),
    save: file => exportFile({}, session, file, active) }
}

test('short reads and writes preserve the entire original beyond the preview limit', async () => {
  const bytes = Buffer.from('前言\n' + '笔记'.repeat(150000))
  const f = fixture(bytes)
  const file = await f.pick()
  assert.equal(file.text.length, 256 * 1024)
  assert.equal(file.text.slice(0, 5), '前言\n笔记')
  assert.equal(file.hash, createHash('sha256').update(bytes).digest('hex'))
  assert.ok(f.data.size > 1)
  assert.equal(await f.save(file), true)
  assert.deepEqual(Buffer.concat(f.state.output), bytes)
  assert.deepEqual(f.state.exported, ['课堂笔记.md'])
  assert.deepEqual(f.state.closed, ['chosen', 'target'])
})

test('binary content stays opaque and damaged or missing originals never open a save target', async () => {
  const f = fixture(Buffer.from([0, 1, 2, 3]), '练习.bin')
  const file = await f.pick()
  assert.equal(file.text, '')
  f.data.set(f.data.keys().next().value, 'AAAAAAAA'.slice(0, 6) + '==')
  await assert.rejects(f.save(file), /校验失败/)
  f.data.clear()
  await assert.rejects(f.save(file), /不完整/)
  assert.deepEqual(f.state.exported, [])
})

test('cancel, account change and duplicate imports do not write to the account store', async () => {
  const f = fixture(Buffer.from('fixture'))
  f.state.selected = []
  assert.equal(await f.pick(), undefined)
  f.state.selected = ['chosen']
  const pending = f.pick()
  f.state.active = false
  assert.equal(await pending, undefined)
  f.state.active = true
  await assert.rejects(f.pick([createHash('sha256').update('fixture').digest('hex')]), /已在知识库/)
  assert.equal(f.data.size, 0)
})

test('Office only reads the bounded text entry and never expands document entities', async () => {
  function docx(text) {
    const name = Buffer.from('word/document.xml')
    const xml = Buffer.from(text)
    const local = Buffer.alloc(30)
    local.writeUInt32LE(0x04034b50)
    local.writeUInt16LE(name.length, 26)
    const central = Buffer.alloc(46)
    central.writeUInt32LE(0x02014b50)
    central.writeUInt32LE(xml.length, 20)
    central.writeUInt32LE(xml.length, 24)
    central.writeUInt16LE(name.length, 28)
    const end = Buffer.alloc(22)
    end.writeUInt32LE(0x06054b50)
    end.writeUInt16LE(1, 10)
    end.writeUInt32LE(local.length + name.length + xml.length, 16)
    return fixture(Buffer.concat([local, name, xml, central, name, end]), '复习.docx').pick()
  }
  assert.equal((await docx('<w:p><w:t>高数 &amp; 期末</w:t></w:p>')).text, '高数 & 期末')
  assert.equal((await docx('<!DOCTYPE x><w:t>秘密</w:t>')).text, '')
})
