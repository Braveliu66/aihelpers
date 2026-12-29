import { execFileSync } from 'node:child_process'
import { lstatSync, readFileSync, realpathSync } from 'node:fs'
import { resolve } from 'node:path'

const graph = /^\.arch\/(?!\.).+\.mmd$/
const sourcePath = /^(Android|harmony|web|server|contracts)\/.+\.(kt|java|ets|jsx?|tsx?|mjs|rs|sql|html|css|ya?ml|json5?)$/i
const androidPolicy = /^Android\/.*\/(?:AndroidManifest|res\/xml(?:-[\w-]+)?\/(?:network_security_config|file_paths|backup_rules|data_extraction_rules))\.xml$/i
const business = path => sourcePath.test(path) || androidPolicy.test(path)
const testPath = /\/(?:androidTest|tests?)\/|(?:\.test|Test|_tests?)\.[^.]+$/
const privatePath = /[\r\n]|\/\.|(^|\/)(?:(?:\.local|\.git|node_modules|oh_modules)(?:\/|$)|(?:\.env|private|secrets?|credentials?|api[-_]?key|google-services|agconnect-services)(?:[-_./]|$))|(?:\.pem|\.key|\.jks|\.p12|\.keystore|\.der|\.crt)$/i

function includeUntracked(path) {
  if (privatePath.test(path)) return false
  if (graph.test(path) || /^\.github\/workflows\/.+\.ya?ml$/.test(path)) return true
  if (/^docs\/(?:.+\.md|architecture\/.+\.(?:m?js|html|cmd|css|py))$/.test(path)) return true
  // Local JSON and YAML outside the repository contracts can contain deployment credentials.
  if (/\.(?:json5?|ya?ml)$/i.test(path)) return /^(?:contracts\/|harmony\/.+\/(?:module|app)\.json5$)/.test(path)
  return business(path)
}
const patterns = [
  ['授权', /授权|撤权|验证身份|权限|consent|authoriz|permission|grant|revoke|verif(y|ication)|android:(?:exported|allowBackup|fullBackupContent|dataExtractionRules)/i],
  ['存储', /保存|持久化|落盘|写入|save|persist|insert into|update .+ set|delete from|storage|writeFile|create table/i],
  ['网络请求', /上传|外发|网络请求|fetch\(|https?:|request\(|\.post\(|websocket|httpclient|cleartextTraffic|networkSecurityConfig/i],
  ['跨端同步', /跨端|同步|回执|游标|\bsync[A-Z]|cursor|\.ack\(/],
]

export function analyzeChanges(root, diagrams, { base, head } = {}) {
  const cwd = realpathSync(root)
  function git(args, { optional, input } = {}) {
    try {
      return execFileSync('git', ['-c', 'core.quotepath=false', '--literal-pathspecs', ...args], {
        cwd, windowsHide: true, input, encoding: input ? 'buffer' : 'utf8', stdio: 'pipe', maxBuffer: 32 * 1024 * 1024,
      })
    } catch (error) {
      if (optional && error.status === 1) return ''
      throw Error('Git 差异读取失败，请在仓库中检查版本和历史是否可用')
    }
  }
  function rev(ref, optional = false) {
    if (typeof ref !== 'string' || !ref || ref.startsWith('-') || ref.includes(':') || ref.includes('..')) throw Error('无效的 Git 版本')
    const sha = git(['rev-parse', '--verify', '--quiet', '--end-of-options', ref + '^{commit}'], { optional: true }).trim()
    if (!sha && !optional) throw Error('找不到指定的 Git 提交，请核对版本或获取历史')
    return sha
  }
  const end = rev(head ?? 'HEAD')
  const main = base == null && (rev('main', true) || rev('origin/main', true))
  let start = base != null ? rev(base) : main ? git(['merge-base', main, end]).trim() : end
  const diff = ['diff', '--no-renames', '--no-ext-diff', '--no-textconv', '--no-color']
  const range = () => head ? [start, end] : [start]
  const names = args => git(args).split('\0').filter(Boolean)
  const untracked = new Set(head ? [] : names(['ls-files', '--others', '--exclude-standard', '-z']).filter(includeUntracked))
  function changes() {
    const parts = names([...diff, '--name-status', '-z', ...range(), '--'])
    const status = new Map()
    for (let i = 0; i < parts.length; i += 2) {
      if (!privatePath.test(parts[i + 1])) status.set(parts[i + 1], parts[i])
    }
    for (const path of untracked) status.set(path, status.has(path) ? 'M' : 'A')
    return status
  }
  let status = changes()
  // A checkout of the current main has no topic delta. Show its last delivery instead.
  if (!base && !head && end === main && !status.size && git(['branch', '--show-current']).trim() === 'main') {
    start = rev('HEAD^', true) || end
    status = changes()
  }
  const files = [...status.keys()].sort()
  function local(path) {
    const full = resolve(cwd, path)
    if (!lstatSync(full).isFile() || realpathSync(full) !== full) throw Error('差异只允许读取工作树内的普通文件')
    return readFileSync(full, 'utf8').replaceAll('\r\n', '\n')
  }
  // Read all changed diagrams in one Git invocation. Batch headers give byte lengths, not character counts.
  const graphPaths = files.filter(p => graph.test(p))
  const versions = []
  for (const p of graphPaths) {
    if (status.get(p) !== 'A') versions.push(start + ':' + p)
    if (head && status.get(p) !== 'D') versions.push(end + ':' + p)
  }
  const blobs = new Map()
  if (versions.length) {
    const batch = git(['cat-file', '--batch'], { input: Buffer.from(versions.join('\n') + '\n') })
    let offset = 0
    for (const version of versions) {
      const newline = batch.indexOf(10, offset)
      const header = batch.toString('ascii', offset, newline).match(/ blob (\d+)$/)
      if (!header) throw Error('无法读取指定版本的架构图')
      offset = newline + 1 + Number(header[1])
      blobs.set(version, batch.toString('utf8', newline + 1, offset))
      offset++
    }
  }
  const graphs = graphPaths.map(p => ({
    file: p.slice('.arch/'.length),
    before: blobs.get(start + ':' + p) ?? '',
    after: status.get(p) === 'D' ? '' : head ? blobs.get(end + ':' + p) : local(p),
  }))

  // Retain only risk categories. Deleted lines and the unchanged context don't count.
  const code = files.filter(p => business(p) && !testPath.test(p))
  const risks = new Map()
  function scan(path, line) {
    for (const [name, pattern] of patterns) if (pattern.test(line)) {
      if (!risks.has(path)) risks.set(path, new Set())
      risks.get(path).add(name)
    }
  }
  const tracked = code.filter(p => !untracked.has(p))
  for (let i = 0; i < tracked.length; i += 64) {
    const patch = git([...diff, '-U0', '--dst-prefix=b/', ...range(), '--', ...tracked.slice(i, i + 64)])
    let path
    for (const line of patch.split('\n')) {
      if (line.startsWith('diff --git ')) path = undefined
      else if (!path && line.startsWith('+++ b/')) path = line.slice(6).trimEnd()
      else if (path && line.startsWith('+')) scan(path, line)
    }
  }
  for (const p of code) if (untracked.has(p)) {
    for (const line of local(p).split('\n')) scan(p, line)
  }
  const unmapped = new Set(code)
  const affected = []
  for (const { file, refs = [], tests = [], adrs = [], topics = [] } of diagrams) {
    const self = '.arch/' + file
    const topicPaths = topics.flatMap(t => [t.requirement.path.split('#')[0], t.acceptance.path.split('#')[0],
      ...t.related.map(file => '.arch/' + file)])
    const evidence = new Set([self, ...refs, ...tests.map(t => t.path), ...adrs, ...topicPaths])
    const paths = files.filter(p => evidence.has(p))
    if (!paths.length) continue
    for (const path of paths) unmapped.delete(path)
    const hints = new Set(paths.flatMap(path => [...(risks.get(path) || [])]))
    affected.push({ file, paths, changed: status.has(self), risks: [...hints] })
  }
  const short = sha => git(['rev-parse', '--short', sha]).trim()
  return { base: short(start), head: short(end) + (head ? '' : ' 工作区'), files, affected, unmapped: [...unmapped], pathRisks: Object.fromEntries([...risks].map(([p,tags])=>[p,[...tags]])), graphs }
}
