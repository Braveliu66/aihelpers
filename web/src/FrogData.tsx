import { useState } from 'react'
import { account, day, isLive, storageKey, useLocal, type Host } from './shared'
import { active } from './taskRules'
import { request } from './client'
import { parseExams, parseWeeks, today, type SchoolRecord, type Snapshot } from './academicData'
import { original, discardOriginal, readBytes, type Doc } from './libraryData'

type RecordItem = {
  id: string
  kind: string
  title: string
  date: string
  role: string
  skills: string
  detail: string
  file?: string
  name?: string
  allow: boolean
}
const fresh = (): RecordItem => ({
  id: crypto.randomUUID(),
  kind: '项目',
  title: '',
  date: day(),
  role: '',
  skills: '',
  detail: '',
  allow: false,
})
function load<T>(key: string, init: T): T {
  return JSON.parse(localStorage.getItem(storageKey(key)) || JSON.stringify(init))
}
const portfolio = () => load<RecordItem[]>('frog-portfolio', [])
const info = (x: RecordItem) =>
  [x.date, x.kind, x.title, x.role, x.skills, x.detail, x.file ? '有附件，未核验' : '自述']
    .filter(Boolean)
    .join(' · ')
const dateOk = (s: unknown): s is string =>
  typeof s === 'string' &&
  /^\d{4}-\d\d-\d\d$/.test(s) &&
  Number.isFinite(Date.parse(s)) &&
  new Date(s).toISOString().startsWith(s)
export function parseAction(text: string) {
  let obj
  try {
    obj = JSON.parse(text.replace(/^```(?:json)?\s*|\s*```$/g, ''))
  } catch {
    return
  }
  if (Array.isArray(obj?.read)) {
    const read = Array.from(new Set<string>(obj.read.filter((x: unknown) => typeof x === 'string')))
    return { read, date: dateOk(obj.date) ? obj.date : today() }
  }
  if (
    typeof obj?.answer === 'string' &&
    obj.answer.trim() &&
    dateOk(obj.date) &&
    Array.isArray(obj.steps) &&
    obj.steps.length >= 1 &&
    obj.steps.length <= 20 &&
    obj.steps.every(
      (x: unknown) => typeof x === 'string' && x.trim() && x.length <= 100 && !/[\x00-\x1f]/.test(x),
    )
  )
    return { answer: obj.answer as string, steps: obj.steps as string[], date: obj.date as string }
}

export async function previewTools(host: Host, names: string[], date: string, signal: AbortSignal) {
  const lines: string[] = []
  const owner = account
  const inWeek = (d: string) => dateOk(d) && d >= date && Date.parse(d) - Date.parse(date) < 7 * 86400000
  for (const name of names.slice(0, 9)) {
    if (signal.aborted || owner !== account) throw Error()
    let rows: string[] = []
    if (name === '待办')
      rows = host.tasks
        .filter(
          (x) =>
            active(x) &&
            (inWeek(x.date) || inWeek(x.start?.slice(0, 10) || '') || inWeek(x.deadline?.slice(0, 10) || '')),
        )
        .map((x) =>
          [x.start || x.date + ' ' + (x.time || ''), x.title, x.deadline ? '截止 ' + x.deadline : '']
            .filter(Boolean)
            .join(' '),
        )
    else if (name === '目标') rows = load<{ title: string }[]>('planner-goals', []).map((x) => x.title)
    else if (name === '成长档案')
      rows = portfolio()
        .filter((x) => x.allow)
        .map(info)
    else if (name === '记忆' || name === '技能')
      rows = load<{ enabled: boolean; text: string }[]>('na-entries-' + name, [])
        .filter((x) => x.enabled)
        .map((x) => x.text)
    else if (name === '日程')
      rows = load<{ date: string; title: string; time: string }[]>('events', [])
        .filter((x) => inWeek(x.date))
        .map((x) => [x.date, x.time, x.title].join(' '))
    else if (['课表', '考试', '成绩'].includes(name)) {
      if (!host.verified || !isLive) rows = ['本次没有已核验的教务资料']
      else if (name === '课表')
        rows = parseWeeks(await request<Snapshot>('/school/schedule/snapshot', { signal }))
          .flatMap((w) => w.lessons)
          .filter((x) => inWeek(x.date))
          .map((x) => x.date + ' 第' + x.period + '节 ' + x.title + ' ' + x.room)
      else if (name === '考试')
        rows = parseExams(await request<SchoolRecord[]>('/school/exams', { signal }))
          .filter((x) => inWeek(x.date))
          .map((x) => [x.date, x.time, x.title, x.room].join(' '))
      else if (!load('grade-hidden', false))
        rows = (await request<SchoolRecord[]>('/school/scores', { signal })).flatMap((x) => {
          const c = x.data.course as Record<string, unknown> | undefined
          return c ? [x.scope + ' ' + c.课程名称 + ' ' + (c.最终成绩 ?? c.成绩 ?? c.总成绩 ?? '待公布')] : []
        })
    } else continue
    lines.push(
      name + '（只读，最多 40 条）\n' + (rows.slice(0, 40).join('\n') || '无可用记录，不推断未提供的内容'),
    )
  }
  return lines.length ? '日程范围自 ' + date + ' 起七天\n' + lines.join('\n\n') : '没有已授权的可用资料'
}

export function Portfolio({ host }: { host: Host }) {
  const [items, write] = useLocal<RecordItem[]>('frog-portfolio', [])
  const [draft, edit] = useState(fresh)
  const [file, pick] = useState<File>()
  const [busy, setBusy] = useState(false)
  const owner = account
  function reset() {
    edit(fresh())
    pick(undefined)
  }
  async function commit(remove = false) {
    const old = items.find((x) => x.id === draft.id)
    if (remove && !confirm('删除本条经历及本机证明文件？')) return
    if (!remove && (!draft.title.trim() || !dateOk(draft.date))) return host.toast('请填写标题与日期')
    if (!remove && file && (!file.size || file.size > 32 * 1024 * 1024))
      return host.toast('请选取不超过 32 MiB 的非空原件')
    const id = !remove && file ? 'proof-' + crypto.randomUUID() : ''
    setBusy(true)
    try {
      if (id && file) await original('growth:' + owner, id, file)
      try {
        if (owner !== account) throw Error()
        write((list) => {
          if (JSON.stringify(list.find((x) => x.id === draft.id)) !== JSON.stringify(old)) throw Error()
          const next = list.filter((x) => x.id !== draft.id)
          if (!remove) next.push(id ? { ...draft, file: id, name: file?.name } : draft)
          return next.sort((a, b) => b.date.localeCompare(a.date))
        })
      } catch (e) {
        if (id) await discardOriginal('growth:' + owner, id)
        throw e
      }
      reset()
      if (old?.file && (id || remove)) await discardOriginal('growth:' + owner, old.file)
      host.toast(remove ? '已删除' : '已保存到本机')
    } catch {
      host.toast('保存或文件清理失败，请检查存储和最新记录')
    } finally {
      setBusy(false)
    }
  }
  return (
    <section className="card na-box frog-settings">
      <h2>成长档案</h2>
      <p>
        按账号保存在当前浏览器，清理站点数据前请备份。证明文件只在本机保存，奶蛙只会在确认后使用所选经历的文字。
      </p>
      <select
        aria-label="经历类型"
        value={draft.kind}
        onChange={(e) => edit({ ...draft, kind: e.target.value })}
      >
        {['项目', '荣誉', '实习', '竞赛', '志愿服务', '其他'].map((k) => (
          <option key={k}>{k}</option>
        ))}
      </select>
      <label>
        日期
        <input type="date" value={draft.date} onChange={(e) => edit({ ...draft, date: e.target.value })} />
      </label>
      {(['title', 'role', 'skills'] as const).map((k, i) => (
        <label key={k}>
          {['标题', '角色或级别', '能力与技能'][i]}
          <input maxLength={150} value={draft[k]} onChange={(e) => edit({ ...draft, [k]: e.target.value })} />
        </label>
      ))}
      <label>
        个人贡献与成果
        <textarea
          maxLength={2000}
          value={draft.detail}
          onChange={(e) => edit({ ...draft, detail: e.target.value })}
        />
      </label>
      <label>
        证明文件 {draft.name}
        <input key={draft.id} type="file" onChange={(e) => pick(e.target.files?.[0])} />
      </label>
      <button
        className="btn"
        aria-pressed={draft.allow}
        onClick={() => edit({ ...draft, allow: !draft.allow })}
      >
        {draft.allow ? '✓ 可供奶蛙本次询问时选择' : '仅自己可见 · 点此允许奶蛙选择'}
      </button>
      <div>
        <button className="btn primary" disabled={busy} onClick={() => commit()}>
          保存经历
        </button>{' '}
        <button className="btn" onClick={reset}>
          新建
        </button>
        {items.some((x) => x.id === draft.id) && (
          <button className="btn" disabled={busy} onClick={() => commit(true)}>
            删除经历
          </button>
        )}
      </div>
      {items.map((x) => (
        <button
          className="btn"
          style={{ whiteSpace: 'normal', height: 'auto' }}
          key={x.id}
          onClick={() => {
            edit(x)
            pick(undefined)
          }}
        >
          {info(x)} · 编辑
        </button>
      ))}
    </section>
  )
}

const modules = ['成长档案', '待办', '学习记录', '资料库', '奶蛙', '收藏', '个性化']
function markdown(data: unknown): string {
  if (!data || typeof data !== 'object') return String(data ?? '')
  return Object.entries(data)
    .map(([k, v]) =>
      typeof v === 'object' ? '\n### ' + k + '\n' + markdown(v) : '- **' + k + '** ' + String(v),
    )
    .join('\n')
}
export function Backup({ host }: { host: Host }) {
  const [chosen, pick] = useState(modules)
  const [busy, set] = useState(false)
  async function download() {
    if (chosen.includes('待办') && !host.board.ready) return host.toast('请等待本机待办加载完成后再导出')
    if (!confirm('将生成未加密的 ZIP，包含所选个人文字和本机原件。请妥善保管。')) return
    const owner = account
    set(true)
    try {
      const { zip, strToU8 } = await import('fflate')
      const files: Record<string, Uint8Array> = {}
      const missing: string[] = []
      const add = (name: string, value: unknown) => {
        files[name + '.md'] = strToU8('# ' + name + '\n\n' + markdown(value))
      }
      const records = portfolio()
      const docs = load<Doc[]>('lib-docs', []).filter((d) => !d.bin)
      if (chosen.includes('待办')) {
        const tasks = host.board.all.filter((x) => !x.removed && !x.purged)
        add('待办', tasks)
        for (const [i, task] of tasks.entries())
          for (const [j, file] of (task.attachments || []).entries()) {
            if (owner !== account) throw Error()
            const path =
              '待办原件/' + (i + 1) + '-' + (j + 1) + '-' + file.name.replace(/[\\/:*?"<>|\x00-\x1f]/g, '_')
            const bytes = await host.board.localOriginal(file)
            if (bytes) files[path] = new Uint8Array(bytes)
            else missing.push(path)
          }
      }
      if (chosen.includes('收藏')) {
        add('收藏/收藏夹', host.stars)
        for (const k of ['history', 'activity-marks', 'watched-articles', 'campus-read'])
          add('收藏/' + k, load(k, []))
      }
      if (chosen.includes('个性化'))
        for (const k of [
          'theme',
          'palette',
          'frog-look',
          'home-side',
          'home-resized',
          'order',
          'hidden',
          'activity-settings',
          'advice-hours',
          'advice-quiet',
        ])
          add('个性化/' + k, load(k, []))
      if (chosen.includes('学习记录'))
        for (const k of ['events', 'planner-goals', 'planner-reflection', 'focus-session'])
          add('学习记录/' + k, load(k, []))
      if (chosen.includes('奶蛙'))
        for (const k of [
          'na-threads',
          'na-plans',
          'na-entries-记忆',
          'na-entries-技能',
          'na-entries-关注',
          'na-usage',
          'frog-ledger',
        ])
          add('奶蛙/' + k, load(k, []))
      if (chosen.includes('资料库')) {
        add('资料库/笔记', load('lib-notes', []))
        add('资料库/批注', load('lib-marks', []))
        add('资料库/目录', docs)
        add(
          '资料库/阅读位置',
          docs.map((d) => ({ title: d.title, position: load('lib-location:' + d.id, null) })),
        )
      }
      if (chosen.includes('成长档案')) add('成长档案/经历', records)
      const all = [
        ...(chosen.includes('成长档案')
          ? records
              .filter((x) => x.file)
              .map((x) => ({ id: x.file!, title: x.name || '附件', group: '成长档案' }))
          : []),
        ...(chosen.includes('资料库') ? docs.map((d) => ({ ...d, group: '资料库' })) : []),
      ]
      for (const [i, x] of all.entries()) {
        if (owner !== account) throw Error()
        const path = x.group + '/原件/' + (i + 1) + '-' + x.title.replace(/[\\/:*?"<>|\x00-\x1f]/g, '_')
        try {
          files[path] = new Uint8Array(await readBytes(x.group === '成长档案' ? 'growth:' + owner : owner, x))
        } catch {
          missing.push(path)
        }
      }
      if (owner !== account) throw Error()
      files['manifest.json'] = strToU8(
        JSON.stringify(
          {
            version: 1,
            created: new Date().toISOString(),
            modules: chosen,
            files: Object.keys(files),
            missing,
          },
          null,
          2,
        ),
      )
      add('说明', { 内容: '本浏览器当前账号的个人明文备份，未包含登录凭证与密钥配置。', 未取得原件: missing })
      const a = document.createElement('a')
      const zipped = await new Promise<Uint8Array>((resolve, reject) =>
        zip(files, { level: 1 }, (e, data) => (e ? reject(e) : resolve(data))),
      )
      if (owner !== account) throw Error()
      a.href = URL.createObjectURL(new Blob([zipped.slice()], { type: 'application/zip' }))
      a.download = '问小懂-' + day() + '.zip'
      a.click()
      setTimeout(() => URL.revokeObjectURL(a.href), 60000)
      host.toast(missing.length ? '有 ' + missing.length + ' 份原件未取得，请查看说明' : '已生成明文备份')
    } catch {
      host.toast('备份失败，请检查存储空间或减少选项')
    } finally {
      set(false)
    }
  }
  return (
    <section className="card na-box frog-settings">
      <h2>个人数据备份</h2>
      <p>当前账号 · Markdown 文字与本机原件。明文文件可能包含对话、学习和经历中的隐私信息。</p>
      {modules.map((k) => (
        <button
          className="btn"
          key={k}
          aria-pressed={chosen.includes(k)}
          onClick={() => pick(chosen.includes(k) ? chosen.filter((x) => x !== k) : [...chosen, k])}
        >
          {chosen.includes(k) ? '✓ ' : ''}
          {k}
        </button>
      ))}
      <button className="btn primary" disabled={!chosen.length || busy} onClick={download}>
        导出明文 ZIP
      </button>
    </section>
  )
}
