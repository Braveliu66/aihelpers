import test from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { tmpdir } from 'node:os'
import { analyzeChanges } from './changes.mjs'

const file = 'tasks/flow.mmd'
const path = 'harmony/待办 页面.ets'
const diagrams = [{ file, refs: [path], tests: [{ path: 'harmony/test/tasks.test.mjs' }], adrs: ['docs/decisions/ADR-待办.md'] }]

function setup(t) {
  const root = mkdtempSync(join(tmpdir(), 'arch-git-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const git = (...args) => execFileSync('git', ['-c', 'user.name=Test', '-c', 'user.email=test@example.org',
    '-c', 'commit.gpgSign=false', '-c', 'core.autocrlf=false', ...args], { cwd: root, encoding: 'utf8', windowsHide: true }).trim()
  const write = (name, content) => {
    mkdirSync(dirname(join(root, name)), { recursive: true })
    writeFileSync(join(root, name), content)
  }
  git('init', '-q', '-b', 'main')
  write(path, 'fetch(old)\n')
  write('.arch/' + file, 'flowchart TD\n')
  write('.arch/旧图.mmd', 'flowchart LR\n')
  git('add', '.')
  git('commit', '-qm', 'start')
  return { root, git, write }
}

test('merge-base to working tree covers staged and untracked changes without exposing source or local data', t => {
  const { root, git, write } = setup(t)
  const start = git('rev-parse', '--short', 'HEAD')
  git('checkout', '-qb', 'topic')
  write(path, '检查授权()\n')
  git('add', path)
  write('harmony/新功能.ets', 'private-string')
  write('docs/decisions/ADR-待办.md', '修订')
  write('harmony/test/tasks.test.mjs', 'tests')
  write('.local/private.kt', 'unrelated')
  write('server/.env', 'sensitive')
  write('.arch/' + file, 'flowchart RL\n')
  write('.arch/新增.mmd', 'graph TD\n')
  const report = analyzeChanges(root, diagrams)
  assert.equal(report.base, start)
  assert.match(report.head, /工作区/)
  assert.deepEqual(report.unmapped, ['harmony/新功能.ets'])
  assert.deepEqual(report.affected[0].paths.sort(), ['.arch/' + file, path, 'docs/decisions/ADR-待办.md', 'harmony/test/tasks.test.mjs'].sort())
  assert.equal(report.affected[0].changed, true)
  assert.deepEqual(report.affected[0].risks, ['授权'])
  assert.doesNotMatch(JSON.stringify(report), /private-string|\.env|\.local|检查授权/)
  assert.equal(report.graphs.find(g => g.file === file).after, 'flowchart RL\n')
  assert.equal(report.graphs.find(g => g.file === '新增.mmd').before, '')
})

test('historical comparison includes both sides of graph changes and ignores later working edits', t => {
  const { root, git, write } = setup(t)
  git('rm', '-q', '.arch/旧图.mmd')
  write('.arch/新增.mmd', 'graph TB\n  A[中文] --> B\n')
  write('.github/pull_request_template.md', 'PR')
  write('.arch/' + file, 'flowchart LR\n')
  write(path, 'saveTasks(list)\nfetch(url)\n')
  git('add', '.')
  git('commit', '-qm', 'follow up')
  const auto = analyzeChanges(root, diagrams)
  assert.equal(auto.base, git('rev-parse', '--short', 'HEAD^'))
  write('.arch/' + file, 'never commit this')
  const report = analyzeChanges(root, diagrams, { base: 'HEAD^', head: 'HEAD' })
  assert.deepEqual(report.graphs, auto.graphs)
  assert.ok(report.files.includes('.github/pull_request_template.md'))
  assert.equal(report.graphs.find(g => g.file === '新增.mmd').after, 'graph TB\n  A[中文] --> B\n')
  assert.deepEqual(report.graphs.find(g => g.file === file), { file, before: 'flowchart TD\n', after: 'flowchart LR\n' })
  assert.equal(report.graphs.find(g => g.file === '旧图.mmd').after, '')
  assert.equal(report.graphs.find(g => g.file === '新增.mmd').before, '')
  assert.deepEqual(report.affected[0].risks.sort(), ['网络请求', '存储'].sort())
  assert.equal(report.head, git('rev-parse', '--short', 'HEAD'))
})

test('root commits and invalid refs', t => {
  const { root } = setup(t)
  assert.deepEqual(analyzeChanges(root, diagrams).files, [])
  for (const ref of ['--help', 'not-a-commit', 'HEAD:README.md', 'HEAD..HEAD']) {
    assert.throws(() => analyzeChanges(root, diagrams, { base: ref }))
    assert.throws(() => analyzeChanges(root, diagrams, { head: ref }))
  }
})

test('a clean topic at the tip of main starts empty, not with the previous main delivery', t => {
  const { root, git, write } = setup(t)
  write(path, 'main-only change\n')
  git('commit', '-qam', 'main delivery')
  assert.deepEqual(analyzeChanges(root, diagrams).files, [path])
  git('checkout', '-qb', 'brand-new-feature')
  assert.deepEqual(analyzeChanges(root, diagrams).files, [])
  git('checkout', '--detach', '-q')
  assert.deepEqual(analyzeChanges(root, diagrams).files, [])
})

test('a topic compares against its branch point, even after main advances', t => {
  const { root, git, write } = setup(t)
  const start = git('rev-parse', '--short', 'HEAD')
  git('branch', 'feature')
  write('harmony/main.ets', 'not on the feature branch')
  git('add', '.')
  git('commit', '-qm', 'main change')
  git('checkout', '-q', 'feature')
  write(path, 'updated\n')
  git('commit', '-qam', 'topic change')
  const report = analyzeChanges(root, diagrams)
  assert.equal(report.base, start)
  assert.deepEqual(report.files, [path])
  assert.deepEqual(report.affected, [{ file, paths: [path], changed: false, risks: [] }])
  assert.deepEqual(report.graphs, [])
})

test('Android permission changes are visible on a detached CI checkout with only origin/main', t => {
  const { root, git, write } = setup(t)
  const manifest = 'Android/app/src/main/AndroidManifest.xml'
  const start = git('rev-parse', '--short', 'HEAD')
  git('update-ref', 'refs/remotes/origin/main', 'HEAD')
  git('checkout', '--detach', '-q')
  git('branch', '-D', 'main')
  write(manifest, '<uses-permission android:name="android.permission.READ_CALENDAR" />\n')
  git('add', manifest)
  git('commit', '-qm', 'calendar permission')
  const report = analyzeChanges(root, [{ file: 'access/flow.mmd', refs: [manifest] }])
  assert.equal(report.base, start)
  assert.deepEqual(report.pathRisks[manifest], ['授权'])
  assert.deepEqual(report.affected[0].risks, ['授权'])
})

test('untracked permission settings are included without local signing files, private configs or resources', t => {
  const { root, write } = setup(t)
  const paired = 'Android/app/src/paired/AndroidManifest.xml'
  const network = 'Android/app/src/main/res/xml/network_security_config.xml'
  const harmony = 'harmony/entry/src/main/module.json5'
  write(paired, '<receiver android:exported="true"/>')
  write(network, '<base-config cleartextTrafficPermitted="false"/>')
  write(harmony, '{"requestPermissions":[]}')
  for (const name of ['Android/app/src/main/res/drawable/icon.xml', 'harmony/.sign/bundle.json5',
    'Android/app/google-services.json', 'server/credentials.json', 'server/.private/profile.ts']) {
    write(name, 'must-be-excluded')
  }
  const report = analyzeChanges(root, [])
  assert.deepEqual(report.unmapped, [paired, network, harmony].sort())
  assert.deepEqual(report.files, report.unmapped)
  assert.deepEqual(report.pathRisks[paired], ['授权'])
  assert.deepEqual(report.pathRisks[network], ['网络请求'])
  assert.deepEqual(report.pathRisks[harmony], ['授权'])
})
