import { useEffect, useRef, useState } from 'react'
import { Check, FileDown, Paperclip, Plus, Star, X } from 'lucide-react'
import { marked } from 'marked'
import DOMPurify from 'dompurify'
import type { Task, Host } from './shared'
import { active, combine, same, waitFor } from './taskRules'

export type Goals = { id: string; title: string }[]
type Props = {
  host: Host
  item: Task
  folders: Task[]
  goals: Goals
  commit: (list: Task[]) => Promise<boolean>
  open: (t?: Task) => void
  action: (t: Task, action: string) => void
  dirty: React.MutableRefObject<boolean>
}
const intervals = [
  '每天',
  '工作日',
  '每周',
  '单周',
  '双周',
  '每月',
  '每年',
  '自定义',
  '农历每年',
  '调休工作日',
]
const timeFields = { available: '可做时间', start: '执行开始', end: '执行结束', deadline: '截止时间' }
function Markdown({ text }: { text: string }) {
  const html = DOMPurify.sanitize(marked.parse(text, { async: false }), {
    ALLOWED_TAGS: [
      'p',
      'b',
      'strong',
      'i',
      'em',
      'code',
      'pre',
      'h1',
      'h2',
      'h3',
      'h4',
      'ol',
      'ul',
      'li',
      'blockquote',
      'br',
      'del',
      'hr',
    ],
    ALLOWED_ATTR: [],
  })
  return <div className="td-notes" dangerouslySetInnerHTML={{ __html: html }} />
}

export function TaskDetails({ item, folders, goals, host, commit, open, action, dirty }: Props) {
  const [original, setOriginal] = useState(item)
  const [draft, setDraft] = useState(item)
  const [extra, setExtra] = useState<string[]>([])
  const [unlink, setUnlink] = useState<string[]>([])
  const [preview, setPreview] = useState(!!item.notes)
  const [busy, setBusy] = useState(false)
  const file = useRef<HTMLInputElement>(null)
  const tasks = host.tasks
  const folder = item.kind === 'folder'
  const checks = Array.from((draft.notes || '').matchAll(/^- \[([ xX])\] (.+)$/gm))
  const hasDraftFile = draft.attachments?.some((f) => host.board.isDraft(f)) ?? false
  const editing = hasDraftFile || !same(draft, original) || !!extra.length || !!unlink.length
  dirty.current = editing
  useEffect(() => {
    if (!editing && !same(item, original)) {
      setDraft(item)
      setOriginal(item)
    }
  }, [item, editing])
  const patch = (part: Partial<Task>) => setDraft((old) => ({ ...old, ...part }))
  const save = async () => {
    if (busy) return
    if (!draft.title.trim()) return host.toast('请填写名称')
    if (draft.start && draft.end && draft.start >= draft.end) return host.toast('执行结束须晚于开始')
    if (draft.end && !draft.start) return host.toast('请选择执行开始时间')
    if (draft.available && draft.deadline && draft.available > draft.deadline)
      return host.toast('可做时间不能晚于截止时间')
    if (draft.until && (draft.deadline || draft.date).slice(0, 10) > draft.until)
      return host.toast('重复结束日早于本次任务')
    const merged = combine(original, { ...draft, title: draft.title.trim() }, item)
    if (!merged) return host.toast('此事项已在其他位置修改，请保留草稿内容并重新打开')
    const linked = tasks
      .filter((t) => extra.includes(t.id) || unlink.includes(t.id))
      .map((t) => ({
        ...t,
        parents: extra.includes(t.id)
          ? [...new Set([...(t.parents || []), item.id])]
          : t.parents?.filter((p) => p !== item.id),
      }))
    // A reselected file may have identical metadata but supply a missing original.
    const saved = hasDraftFile && same(merged.attachments, draft.attachments)
      ? { ...merged, attachments: draft.attachments }
      : merged
    if (await commit([saved, ...linked])) {
      dirty.current = false
      open()
    }
  }
  const run = (name: string) => {
    if (editing) return host.toast('请先保存正在编辑的内容')
    action(item, name)
  }
  const pending = active(item) ? waitFor(item, tasks) : ''
  function dependency(side: '前置' | '后续') {
    const prev = side === '前置'
    const picked = (t: Task) =>
      prev
        ? draft.parents?.includes(t.id)
        : (t.parents?.includes(item.id) && !unlink.includes(t.id)) || extra.includes(t.id)
    const candidates = tasks.filter((t) => t.id !== item.id)
    return (
      <div>
        <label>
          {side}事项
          <select
            value=""
            onChange={(e) => {
              const id = e.target.value
              if (!id) return
              if (prev) patch({ parents: [...(draft.parents || []), id] })
              else {
                setUnlink(unlink.filter((x) => x !== id))
                setExtra([...extra, id])
              }
            }}
          >
            <option value="">＋ 选择{side}</option>
            {candidates
              .filter((t) => !picked(t))
              .map((t) => (
                <option key={t.id} value={t.id}>
                  {folders.find((f) => f.id === t.folder)?.title || '收集箱'} / {t.title}
                </option>
              ))}
          </select>
        </label>
        {candidates.filter(picked).map((t) => (
          <div className="td-pair" key={t.id}>
            <button type="button" onClick={() => open(t)}>
              {t.title}
            </button>
            <button
              type="button"
              aria-label={'移除' + side + t.title}
              onClick={() => {
                if (prev) patch({ parents: draft.parents?.filter((id) => id !== t.id) })
                else {
                  setExtra(extra.filter((x) => x !== t.id))
                  setUnlink([...unlink, t.id])
                }
              }}
            >
              <X />
            </button>
          </div>
        ))}
      </div>
    )
  }
  return (
    <form
      className="td-detail"
      aria-label={folder ? '文件夹详情' : '事项详情'}
      onSubmit={(e) => {
        e.preventDefault()
        save()
      }}
    >
      <div className="td-pair">
        <small>
          {folder ? '文件夹详情' : item.abandoned ? '已放弃' : item.done ? '已完成' : pending || '可做'}
        </small>
        <button type="button" aria-label="关闭详情" onClick={() => open()}>
          <X />
        </button>
      </div>
      <div className="td-pair">
        <input
          className="td-title"
          aria-label="名称"
          value={draft.title}
          required
          onChange={(e) => patch({ title: e.target.value })}
        />
        {!folder && (
          <button type="button" aria-label="标星" onClick={() => patch({ star: !draft.star })}>
            <Star fill={draft.star ? 'currentColor' : 'none'} />
          </button>
        )}
      </div>
      <label>
        {folder ? '上级目录' : '文件夹'}
        <select value={draft.folder || ''} onChange={(e) => patch({ folder: e.target.value || undefined })}>
          <option value="">{folder ? '根目录' : '收集箱'}</option>
          {folders
            .filter((f) => f.id !== item.id)
            .map((f) => (
              <option key={f.id} value={f.id}>
                {f.icon} {f.title}
              </option>
            ))}
        </select>
      </label>
      {folder ? (
        <div className="td-cols">
          <label>
            图标
            <input
              value={draft.icon || ''}
              placeholder="📂"
              maxLength={8}
              onChange={(e) => patch({ icon: e.target.value })}
            />
          </label>
          <label>
            颜色
            <input
              type="color"
              value={draft.color || '#85ced1'}
              onChange={(e) => patch({ color: e.target.value })}
            />
          </label>
        </div>
      ) : (
        <>
          <div className="td-pair">
            <small>描述与清单</small>
            <button type="button" onClick={() => setPreview(!preview)}>
              {preview ? '编辑' : '预览'}
            </button>
            <button
              type="button"
              onClick={() => {
                setPreview(false)
                patch({ notes: (draft.notes ? draft.notes + '\n' : '') + '- [ ] ' })
              }}
            >
              <Plus /> 清单
            </button>
          </div>
          {preview ? (
            <>
              <Markdown text={(draft.notes || '').replace(/^- \[[ xX]\] .+$/gm, '')} />
              {checks.map((m) => (
                <label key={m.index} className="td-check">
                  <input
                    type="checkbox"
                    checked={m[1] !== ' '}
                    onChange={() =>
                      patch({
                        notes:
                          draft.notes!.slice(0, m.index! + 3) +
                          (m[1] === ' ' ? 'x' : ' ') +
                          draft.notes!.slice(m.index! + 4),
                      })
                    }
                  />
                  {m[2]}
                </label>
              ))}
            </>
          ) : (
            <textarea
              aria-label="描述"
              rows={4}
              value={draft.notes || ''}
              placeholder="支持 Markdown，输入 - [ ] 添加清单"
              onChange={(e) => patch({ notes: e.target.value })}
            />
          )}
          <div className="td-cols">
            <label>
              计划日期
              <input
                type="date"
                required
                value={draft.date}
                onChange={(e) => patch({ date: e.target.value })}
              />
            </label>
            <label>
              优先级
              <select
                value={draft.priority ?? 1}
                onChange={(e) => patch({ priority: Number(e.target.value) })}
              >
                <option value={2}>高</option>
                <option value={1}>中</option>
                <option value={0}>低</option>
              </select>
            </label>
          </div>
          {Object.entries(timeFields).map(([key, label]) => (
            <label key={key}>
              {label}
              <input
                type="datetime-local"
                value={draft[key as keyof typeof timeFields] || ''}
                onChange={(e) => patch({ [key]: e.target.value || undefined })}
              />
            </label>
          ))}
          <label>
            预计耗时（分钟）
            <input
              type="number"
              min="1"
              value={draft.minutes || ''}
              onChange={(e) => patch({ minutes: Number(e.target.value) || undefined })}
            />
          </label>
          {draft.deadline && (
            <div>
              <small>截止前提醒</small>
              {(draft.alerts || [30]).map((n, i, alerts) => (
                <div key={i} className="td-pair">
                  <input
                    aria-label="提前分钟"
                    type="number"
                    min={0}
                    required
                    value={n}
                    onChange={(e) =>
                      patch({ alerts: alerts.map((v, j) => (i === j ? Number(e.target.value) : v)) })
                    }
                  />
                  <small>分钟</small>
                  <button
                    type="button"
                    aria-label="取消提醒"
                    onClick={() => patch({ alerts: alerts.filter((_, j) => j !== i) })}
                  >
                    <X />
                  </button>
                </div>
              ))}
              <button type="button" onClick={() => patch({ alerts: [...(draft.alerts || [30]), 0] })}>
                <Plus /> 添加提醒
              </button>
            </div>
          )}
          <label>
            重复
            <select
              value={draft.repeat || ''}
              onChange={(e) => patch({ repeat: e.target.value || undefined, until: undefined })}
            >
              <option value="">不重复</option>
              {intervals.map((n) => (
                <option key={n}>{n}</option>
              ))}
            </select>
          </label>
          {draft.repeat && (
            <>
              {draft.repeat === '自定义' && (
                <label>
                  每隔天数
                  <input
                    type="number"
                    min={1}
                    max={3650}
                    value={draft.interval || 1}
                    onChange={(e) => patch({ interval: Number(e.target.value) })}
                  />
                </label>
              )}
              {draft.repeat === '调休工作日' && (
                <label>
                  补班用 + 日期，放假用 − 日期
                  <input
                    placeholder="+2027-01-02,-2027-01-04"
                    value={draft.exceptions || ''}
                    onChange={(e) => patch({ exceptions: e.target.value })}
                  />
                </label>
              )}
              {['单周', '双周'].includes(draft.repeat) && (
                <small>以首个计划日或截止日为起点，每两周重复</small>
              )}
              <label>
                结束日期
                <input
                  type="date"
                  value={draft.until || ''}
                  onChange={(e) => patch({ until: e.target.value || undefined })}
                />
              </label>
            </>
          )}
          {dependency('前置')}
          {dependency('后续')}
          <label>
            标签
            <input
              value={(draft.tags || []).join(' ')}
              placeholder="用空格分隔"
              onChange={(e) => patch({ tags: e.target.value.split(' ') })}
            />
          </label>
          <label>
            课程
            <input value={draft.course || ''} onChange={(e) => patch({ course: e.target.value })} />
          </label>
          <label>
            目标
            <input
              list="td-goals"
              value={draft.goal || ''}
              onChange={(e) => patch({ goal: e.target.value })}
            />
          </label>
          <datalist id="td-goals">
            {goals.map((g) => (
              <option key={g.id}>{g.title}</option>
            ))}
          </datalist>
          <input
            hidden
            ref={file}
            type="file"
            multiple
            onChange={async (e) => {
              const files = Array.from(e.target.files || [])
              e.target.value = ''
              setBusy(true)
              try {
                for (const f of files) {
                  const entry = await host.board.attach(f)
                  setDraft((t) => ({
                    ...t,
                    attachments: [...(t.attachments || []).filter((a) => a.hash !== entry.hash), entry],
                  }))
                }
              } catch (error) {
                host.toast(error instanceof Error ? error.message : '文件添加失败')
              } finally {
                setBusy(false)
              }
            }}
          />
          <button type="button" className="btn" disabled={busy} onClick={() => file.current?.click()}>
            <Paperclip /> {busy ? '正在读取' : '添加附件'}
          </button>
          {draft.attachments?.map((f, i) => (
            <div key={f.hash} className="td-pair">
              <button
                type="button"
                onClick={() => host.board.download(f).catch((e) => host.toast(e.message || '暂时无法下载'))}
              >
                <FileDown /> {f.name}
              </button>
              <button
                type="button"
                aria-label={'移除附件' + f.name}
                onClick={() => patch({ attachments: draft.attachments?.filter((_, j) => j !== i) })}
              >
                <X />
              </button>
            </div>
          ))}
          {!!draft.history?.length && (
            <details>
              <summary>完成记录 · {draft.history.filter((x) => !x.skip).length} 次</summary>
              {[...draft.history].reverse().map((h) => (
                <p key={h.at}>
                  {new Date(h.at).toLocaleString()} · {h.skip ? '跳过' : '完成'}
                </p>
              ))}
              <button type="button" onClick={() => run('撤销')}>
                撤销上一次
              </button>
            </details>
          )}
        </>
      )}
      <div className="pl-line">
        {!folder && active(item) && (
          <>
            <button type="button" onClick={() => run(item.paused ? '恢复' : '暂停')}>
              {item.paused ? '恢复' : '暂停'}
            </button>
            <button type="button" onClick={() => run('放弃')}>
              放弃
            </button>
            {item.repeat && (
              <button type="button" onClick={() => run('跳过')}>
                跳过这次
              </button>
            )}
          </>
        )}
        <button type="button" onClick={() => run('复制')}>
          复制
        </button>
        <button type="button" onClick={() => run('删除')}>
          移入回收站
        </button>
      </div>
      <footer className="td-pair">
        {!folder && (
          <button type="button" className="btn" onClick={() => run('完成')}>
            {active(item) ? '完成' : '撤销完成'}
          </button>
        )}
        <button type="submit" className="btn primary" disabled={!editing || busy}>
          <Check />
          保存
        </button>
      </footer>
    </form>
  )
}
