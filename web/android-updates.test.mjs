import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { serveUpdate } from './android-updates.mjs'

test('updates only serve a fresh manifest and versioned student packages', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'student-updates-'))
  const server = createServer((req, res) => serveUpdate(req, res, dir))
  t.after(() => {
    server.close()
    rmSync(dir, { recursive: true })
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  const get = (file, method = 'GET') => fetch('http://127.0.0.1:' + server.address().port + '/android/' + file, { method })
  writeFileSync(join(dir, 'latest.json'), '{"version":"0.31"}')
  writeFileSync(join(dir, 'WenXiaoDong-0.31.apk'), 'fixture')
  writeFileSync(join(dir, 'WenXiaoDong-Admin-0.31.apk'), 'admin')
  const first = await get('latest.json')
  assert.equal(first.headers.get('cache-control'), 'no-store')
  assert.equal((await first.json()).version, '0.31')
  writeFileSync(join(dir, 'latest.json'), '{"version":"0.32"}')
  assert.equal((await (await get('latest.json')).json()).version, '0.32')
  const apk = await get('WenXiaoDong-0.31.apk')
  assert.equal(apk.headers.get('content-type'), 'application/vnd.android.package-archive')
  assert.equal(await apk.text(), 'fixture')
  const head = await get('WenXiaoDong-0.31.apk', 'HEAD')
  assert.equal(head.headers.get('content-length'), '7')
  assert.equal(await head.text(), '')
  for (const file of ['WenXiaoDong-Admin-0.31.apk', 'WenXiaoDong-0.32.apk', 'latest.json.bak', '..%2flatest.json'])
    assert.equal((await get(file)).status, 404)
  assert.equal((await get('latest.json', 'POST')).status, 405)
})
