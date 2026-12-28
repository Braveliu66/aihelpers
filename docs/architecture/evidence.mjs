import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs'
import { dirname, join, relative, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const rustReport = '.local/arch-preview/rust.json'
const harmonyReport = '.local/arch-preview/harmony.json'
const harmonyFiles = ['friendSocial', 'inboxService', 'inbox', 'market', 'academic', 'academicData', 'events', 'session', 'home', 'follow', 'examBoard', 'goals', 'important'].map(name => 'harmony/test/' + name + '.test.mjs')
const modified = path => statSync(path, { throwIfNoEntry: false })?.mtimeMs ?? 0

function filesUnder(root, folders) {
  function visit(base) {
    return readdirSync(base, { withFileTypes: true }).flatMap(entry => {
      // Collector tests create locks and other runtime data outside the source inputs.
      if (entry.name === '.local') return []
      const path = join(base,entry.name)
      if (entry.isDirectory()) return visit(path)
      return entry.isFile() ? [path] : []
    })
  }
  return folders.flatMap(folder => {
    const base = join(root,folder)
    return existsSync(base) ? visit(base) : []
  })
}

// Gradle XML contains no source fingerprint. Conservatively invalidate the
// entire debug suite if any application input is newer than its run.
function androidStamp(root) {
  const files = filesUnder(root, ['Android/app/src/main', 'Android/app/src/debug', 'contracts/calendar', 'contracts/avatar'])
  files.push(join(root, 'Android/app/build.gradle.kts'), join(root, 'Android/gradle.properties'))
  return Math.max(...files.map(modified))
}

function junit(root, testPath, className, stamp) {
  const report = 'Android/app/build/test-results/testDebugUnitTest/TEST-' + className + '.xml'
  const xml = readFileSync(join(root, report), 'utf8')
  const attr = (tag, key) => tag.match(new RegExp('\\s' + key + '="([^"]*)"'))?.[1]
  const suite = xml.match(/<testsuite\b[^>]*>/)?.[0]
  if (!suite || attr(suite, 'name') !== className || !xml.trimEnd().endsWith('</testsuite>')) return
  const cases = []
  for (const [, tag, body = ''] of xml.matchAll(/<testcase\b([^<>]*?)(?:\/>|>([\s\S]*?)<\/testcase>)/g)) {
    const name = attr(tag, 'name')
    if (!name || attr(tag, 'classname') !== className) return
    const status = /<(failure|error)\b/.test(body) ? 'failed' : /<skipped\b/.test(body) ? 'skipped' : 'passed'
    cases.push({ name, status })
  }
  if (cases.length !== Number(attr(suite, 'tests'))) return
  const ended = modified(join(root, report))
  const timestamp = attr(suite, 'timestamp')
  const when = timestamp ? Math.min(ended,Date.parse(timestamp)) : ended
  const input = modified(join(root, testPath))
  return { report, cases, time: new Date(when).toISOString(), stale: !input || Math.max(input, stamp) > when }
}

function suiteStamp(root, report) {
  if (report === rustReport) {
    const files = filesUnder(root, ['server/crates','server/migrations','contracts'])
    files.push(...['server/Cargo.toml','server/Cargo.lock','scripts/verify-campus.ps1'].map(path => join(root,path)))
    return fingerprint(root, files)
  }
  const files = filesUnder(root, ['harmony/entry/src/main/ets']).filter(f => f.endsWith('.ets'))
  files.push(...harmonyFiles.map(file => join(root, file)))
  return fingerprint(root, files)
}

function fingerprint(root, files) {
  const hash = createHash('sha256')
  for (const path of files.sort()) hash.update(relative(root, path)).update('\0').update(readFileSync(path))
  return { digest: hash.digest('hex'), latest: Math.max(...files.map(modified)) }
}

function readSuite(root, report) {
  const json = JSON.parse(readFileSync(join(root, report), 'utf8'))
  if (!Array.isArray(json.cases) || !Number.isFinite(Date.parse(json.time))) return
  const stamp = suiteStamp(root, report)
  const stale = stamp.digest !== json.digest || stamp.latest > Date.parse(json.time)
  return { report, cases: json.cases, time: new Date(json.time).toISOString(), stale }
}

export function loadEvidence(root, tests) {
  const cache = new Map()
  let stamp
  return tests.map(test => {
    const { path, name } = test
    const android = path.match(/^Android\/app\/src\/test\/java\/([\w/]+)\.kt$/)
    const key = android ? path : harmonyFiles.includes(path) ? harmonyReport :
      /^server\/crates\/.+\.rs$/.test(path) ? rustReport : null
    const unknown = { ...test, status: 'unknown' }
    if (!key || !name?.trim()) return unknown
    if (!cache.has(key)) {
      try {
        cache.set(key, android
          ? junit(root, path, android[1].replaceAll('/', '.'), stamp ??= androidStamp(root))
          : readSuite(root, key))
      } catch {
        // Local test output can be missing or partially written during a build.
        cache.set(key, null)
      }
    }
    const suite = cache.get(key)
    if (!suite) return unknown
    const matches = suite.cases.filter(c => c?.name === name && (android || c.path === path))
    if (matches.length !== 1 || !['passed', 'failed', 'skipped'].includes(matches[0].status)) return unknown
    return { ...test, report: suite.report, time: suite.time, status: suite.stale ? 'stale' : matches[0].status }
  })
}

// Only the explicit CLI command runs these fixed, offline tests. Graph metadata
// never supplies an executable, command, module path or test runner argument.
async function runHarmony(root) {
  const { run } = await import('node:test')
  const time = new Date().toISOString()
  const { digest } = suiteStamp(root, harmonyReport)
  const files = harmonyFiles.map(file => resolve(root, file))
  const cases = []
  for await (const { type, data } of run({ files })) {
    if (type !== 'test:pass' && type !== 'test:fail') continue
    const status = data.skip || data.todo ? 'skipped' : type === 'test:pass' ? 'passed' : 'failed'
    if (status === 'failed') {
      console.error(data.name, data.details.error)
      process.exitCode = 1
    }
    const path = harmonyFiles[files.indexOf(data.file)]
    if (path && data.name !== data.file) cases.push({ path, name: data.name, status })
  }
  const report = join(root, harmonyReport)
  mkdirSync(dirname(report), { recursive: true })
  writeFileSync(report, JSON.stringify({ time, digest, cases }, null, 2))
  console.log('鸿蒙离线用例', cases.length, harmonyReport)
  if (!harmonyFiles.every(file => cases.some(c => c.path === file))) throw Error('部分测试文件缺少用例结果')
}

// Cargo's text output has a module path, not a source path. Only associate
// unique function names, resolving files from repository sources, never metadata.
export function rustCases(root, output) {
  const sources = new Map()
  for (const file of filesUnder(root,['server/crates']).filter(f => f.endsWith('.rs'))) {
    const path = relative(root,file).replaceAll('\\','/')
    for (const [, name] of readFileSync(file,'utf8').matchAll(/^\s*(?:async\s+)?fn\s+(\w+)\s*\(/gm))
      sources.set(name, sources.has(name) ? null : path)
  }
  const cases = []
  for (const [,module,result] of output.matchAll(/^test ([\w:]+) \.\.\. (ok|FAILED|ignored)\s*$/gm)) {
    const name = module.split('::').at(-1)
    const path = sources.get(name)
    if (path) cases.push({ path, name, module, status: {ok:'passed',FAILED:'failed',ignored:'skipped'}[result] })
  }
  return cases
}

async function runRust(root) {
  const { spawnSync } = await import('node:child_process')
  const time = new Date().toISOString()
  const { digest } = suiteStamp(root, rustReport)
  const run = spawnSync('pwsh',['-NoProfile','-File','./scripts/verify-campus.ps1'], {
    cwd:root, encoding:'utf8', stdio:['ignore','pipe','inherit'], windowsHide:true,
    // Concurrent registration fixtures compete for three process-wide hash slots.
    env:{...process.env, CARGO_TERM_COLOR:'never', RUST_TEST_THREADS:'2'}
  })
  if (run.error) throw run.error
  for (const result of run.stdout.matchAll(/^test result: .+$/gm)) console.log(result[0])
  const cases = rustCases(root,run.stdout)
  const report = join(root,rustReport)
  mkdirSync(dirname(report), {recursive:true})
  writeFileSync(report,JSON.stringify({time,digest,cases},null,2))
  console.log('可关联的 Rust 用例', cases.length, rustReport)
  for (const t of cases) if (t.status === 'failed') console.error(t.module)
  if (run.status !== 0 || !cases.length) throw Error('隔离检查未完整通过，请核对 scripts/verify-campus.ps1 的结果')
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const root = fileURLToPath(new URL('../../', import.meta.url))
  if (process.argv[2] === 'harmony') await runHarmony(root)
  else if (process.argv[2] === 'rust') await runRust(root)
  else throw Error('请选择 harmony 或 rust')
}
