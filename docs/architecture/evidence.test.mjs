import { createHash } from 'node:crypto'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, readFileSync, rmSync, utimesSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { loadEvidence, rustCases } from './evidence.mjs'

function fixture(t) {
  const root = mkdtempSync(join(tmpdir(), 'arch-evidence-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  function write(file, text) {
    mkdirSync(dirname(join(root, file)), { recursive: true })
    writeFileSync(join(root, file), text)
  }
  return { root, write }
}

test('JUnit keeps order and duplicates, never guessing a missing or ambiguous test', t => {
  const { root, write } = fixture(t)
  const path = 'Android/app/src/test/java/example/PolicyTest.kt'
  const source = 'Android/app/src/main/java/example/Policy.kt'
  const report = 'Android/app/build/test-results/testDebugUnitTest/TEST-example.PolicyTest.xml'
  write(path, 'class PolicyTest')
  write(source, 'class Policy')
  const inputs = ['allowed','denied','deniedSlow','skipped','allowed','missing','den'].map(name => ({ path, name, rule: name }))
  const states = () => loadEvidence(root, inputs).map(r => r.status)
  assert.ok(states().every(s => s === 'unknown'))
  write(report, `<testsuite name="example.PolicyTest" tests="5">
    <testcase name="allowed" classname="example.PolicyTest"/>
    <testcase name="refusingPreloadedFactsStopsBeforeRequest" classname="example.PolicyTest"/>
    <testcase name="denied" classname="example.PolicyTest"><failure message="x"/></testcase>
    <testcase name="deniedSlow" classname="example.PolicyTest"><error/></testcase>
    <testcase name="skipped" classname="example.PolicyTest"><skipped/></testcase>
  </testsuite>`)
  // A new report and its input may share the same fractional millisecond on Linux.
  for (const file of [source,path,report]) utimesSync(join(root,file),10.0005,10.0005)
  assert.deepEqual(states(), ['passed','failed','failed','skipped','passed','unknown','unknown'])
  const names = ['refusingPreloadedFacts', 'refusingPreloadedFactsStopsBeforeRequest']
  const results = loadEvidence(root, names.map(name => ({ path, name })))
  assert.deepEqual(results.map(r => r.status), ['unknown', 'passed'])
  assert.equal(loadEvidence(root, inputs)[0].report, report)
  const later = new Date(Date.now() + 60_000)
  utimesSync(join(root, source), later, later)
  assert.equal(states()[0], 'stale')
  write(report, '<testsuite><testcase name="allowed" classname="example.PolicyTest"/>')
  assert.ok(states().every(s => s === 'unknown'))
})

test('Harmony reports are opt-in, scoped to the test file and invalidated by source changes', t => {
  const { root, write } = fixture(t)
  const tool = 'docs/architecture/evidence.mjs'
  write(tool, readFileSync(fileURLToPath(new URL('./evidence.mjs', import.meta.url))))
  const path = 'harmony/test/friendSocial.test.mjs'
  const source = 'harmony/entry/src/main/ets/Session.ets'
  for (const name of ['friendSocial', 'inboxService', 'inbox', 'market', 'academic', 'academicData', 'events', 'session', 'home', 'follow', 'examBoard', 'goals', 'important']) {
    write('harmony/test/' + name + '.test.mjs', "import {test} from 'node:test'; test('" + name + " account check',()=>{});")
  }
  write(source, 'version A')
  const inputs = [
    { path, name:'friendSocial account check' }, { path, name:'account check' },
    { path, name:'inboxService account check' }, { path:'web/test.mjs', name:'friendSocial account check' }
  ]
  const states = () => loadEvidence(root, inputs).map(r => r.status)
  assert.deepEqual(states(), ['unknown','unknown','unknown','unknown'])
  const env = { ...process.env }
  delete env.NODE_TEST_CONTEXT
  execFileSync(process.execPath, [join(root, tool), 'harmony'], { env })
  assert.deepEqual(states(), ['passed','unknown','unknown','unknown'])
  write(source, 'version B')
  utimesSync(join(root, source), 1, 1)
  assert.equal(states()[0], 'stale')
  write('.local/arch-preview/harmony.json', '{bad')
  assert.equal(states()[0], 'unknown')
})

test('Rust evidence follows unique function declarations and exact Cargo results', t => {
  const { root, write } = fixture(t)
  const path = 'server/crates/demo/src/tests.rs'
  write(path,'async fn expiry() {}\nfn conditional() {}\nfn ambiguous() {}\nfn error_case() {}')
  write('server/crates/admin/src/tests.rs','fn ambiguous() {}')
  const cases = rustCases(root,[
    'test auth_tests::expiry ... ok','test other::expiry_extra ... ok',
    'test events::conditional ... ignored','test foo::ambiguous ... ok','test foo::error_case ... FAILED',
  ].join('\r\n'))
  assert.deepEqual(cases.map(t=>[t.path,t.name,t.status]),[
    [path,'expiry','passed'],[path,'conditional','skipped'],[path,'error_case','failed']
  ])
})

test('Rust collector runtime files do not invalidate test evidence, source edits do', t => {
  const { root, write } = fixture(t)
  const path = 'server/crates/school/src/collector.rs'
  const cases = [{ path, name:'recipient', status:'passed' }]
  const hash = createHash('sha256')
  for (const file of ['scripts/verify-campus.ps1','server/Cargo.lock','server/Cargo.toml',path]) {
    write(file, 'source')
    utimesSync(join(root,file),1,1)
    hash.update(join(file)).update('\0').update('source')
  }
  write('.local/arch-preview/rust.json', JSON.stringify({
    time:new Date().toISOString(), digest:hash.digest('hex'), cases
  }))
  const status = () => loadEvidence(root,cases)[0].status
  assert.equal(status(),'passed')
  write('server/crates/school/.local/school-rooms/fixture/collector.lock','locked')
  assert.equal(status(),'passed')
  write(path,'new source')
  assert.equal(status(),'stale')
})
