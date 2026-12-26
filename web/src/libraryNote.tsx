import { useEffect, useRef, useState } from 'react'
import {
  ArrowUpRight,
  Bold,
  Code,
  Eye,
  FileText,
  Image,
  ListChecks,
  PenLine,
  Plus,
  Quote,
  Sigma,
  Trash2,
} from 'lucide-react'
import { isLive, storageKey, useLocal, type Host } from './shared'
import { demos, newId, noteLink, seedNotes } from './libraryData'

function Preview({ body }: { body: string }) {
  const [result, show] = useState<string>()
  const [failed, fail] = useState(false)
  useEffect(() => {
    let active = true
    import('./libraryPreview')
      .then(({ preview }) => {
        if (active) {
          show(preview(body))
          fail(false)
        }
      })
      .catch(() => {
        if (active) fail(true)
      })
    return () => {
      active = false
    }
  }, [body])
  if (failed) return <div className="libHint">暂时无法加载排版工具，请切回源码查看或编辑。</div>
  return result === undefined ? (
    <p className="muted">正在排版…</p>
  ) : (
    <div className="libRendered" dangerouslySetInnerHTML={{ __html: result }} />
  )
}

// Queue readers behind the current writer. Explicit takeover interrupts only this note's lock.
function useWriter(id: string) {
  const [owner, setOwner] = useState('')
  const [request, retry] = useState({ id: '', take: false })
  const name = storageKey('note-lock:' + id)
  useEffect(() => {
    if (!id || !navigator.locks) return
    const ctrl = new AbortController()
    let release: (() => void) | undefined
    async function acquire(steal: boolean) {
      try {
        await navigator.locks.request(name, steal ? { steal: true } : { signal: ctrl.signal }, async () => {
          if (ctrl.signal.aborted) return
          setOwner(id)
          await new Promise<void>((r) => {
            release = r
          })
        })
      } catch {
        if (!ctrl.signal.aborted) {
          setOwner('')
          if (steal || release) void acquire(false)
        }
      }
    }
    void acquire(request.id === id && request.take)
    return () => {
      ctrl.abort()
      release?.()
      setOwner('')
    }
  }, [id, request, name])
  return { editable: owner === id, take: () => retry({ id, take: true }) }
}
export function NotePanel({ host, full = false }: { host: Host; full?: boolean }) {
  const [notes, setNotes] = useLocal('lib-notes', seedNotes)
  const [active, setActive] = useLocal('lib-active', isLive ? '' : 'n1')
  const [docs] = useLocal('lib-docs', demos)
  const [mode, setMode] = useState(false)
  const body = useRef<HTMLTextAreaElement>(null)
  const image = useRef<HTMLInputElement>(null)
  const list = notes.filter((n) => !n.bin)
  const note =
    full && host.id ? list.find((n) => n.id === host.id) : list.find((n) => n.id === active) || list[0]
  const { editable, take } = useWriter(note?.id || '')
  function select(id: string) {
    setActive(id)
    setMode(false)
    if (full) host.go('资料库', '笔记', id)
  }
  function create() {
    const id = newId()
    const course = docs.find((d) => d.id === host.id.split('~')[0])?.course || ''
    setNotes((prev) => [{ id, title: '新建笔记', course, body: '', refs: [] }, ...prev])
    select(id)
    host.dirty('文字笔记')
  }
  function update(patch: Partial<(typeof seedNotes)[number]>) {
    if (!editable || !note) return
    setNotes((prev) => prev.map((n) => (n.id === note.id ? { ...n, ...patch } : n)))
    host.dirty('文字笔记')
  }
  function insert(left: string, right = '', sample = '') {
    const el = body.current
    if (!el || !note) return
    const { selectionStart: a, selectionEnd: b } = el
    const mid = note.body.slice(a, b) || sample
    update({ body: note.body.slice(0, a) + left + mid + right + note.body.slice(b) })
    requestAnimationFrame(() => {
      el.focus()
      el.setSelectionRange(a + left.length, a + left.length + mid.length)
    })
  }
  useEffect(() => {
    if (note && full) host.visit(noteLink(note))
  }, [note?.id, full])
  return (
    <div className={'libNote' + (full ? ' full' : '')}>
      <div className="libTools">
        <select aria-label="选择笔记" value={note?.id || ''} onChange={(e) => select(e.target.value)}>
          {!note && <option value="">选择笔记</option>}
          {list.map((n) => (
            <option key={n.id} value={n.id}>
              {n.title || '无标题'}
            </option>
          ))}
        </select>
        <button title="新建笔记" onClick={create}>
          <Plus size={17} />
        </button>
        {note && !host.popup && (
          <button title="在独立窗口打开笔记" onClick={() => host.pop('资料库', '笔记', note.id)}>
            <ArrowUpRight size={18} />
          </button>
        )}
        {editable && note && (
          <button
            title="移到回收站"
            onClick={() => {
              update({ bin: true })
              select(list.find((n) => n.id !== note.id)?.id || '')
            }}
          >
            <Trash2 size={15} />
          </button>
        )}
      </div>
      {!note ? (
        <div className="libBlank">
          <span>
            <PenLine size={24} />
          </span>
          <h3>从一条笔记开始</h3>
          <p>写下想法，或打开课件，选中文字摘录到这里。</p>
          <button className="btn primary" onClick={create}>
            <Plus size={15} /> 新建笔记
          </button>
          {isLive && <small>笔记保存在此浏览器的当前账号下，清除站点数据前请先导出。</small>}
        </div>
      ) : (
        <>
          {!editable && (
            <div className="libHint">
              {navigator.locks ? (
                <>
                  <span>只读跟随</span>
                  <button className="btn" onClick={take}>
                    接管编辑
                  </button>
                </>
              ) : (
                '当前浏览器不支持安全分窗编辑，请使用新版 Chrome 或 Edge。'
              )}
            </div>
          )}
          <input
            aria-label="笔记标题"
            className="libTitle"
            value={note.title}
            disabled={!editable}
            onChange={(e) => update({ title: e.target.value })}
          />
          <div className="libTools">
            {editable && !mode && (
              <>
                <button title="粗体" onClick={() => insert('**', '**', '重点')}>
                  <Bold size={15} />
                </button>
                <button title="引用" onClick={() => insert('\n> ')}>
                  <Quote size={15} />
                </button>
                <button title="公式" onClick={() => insert('$', '$', 'x^2')}>
                  <Sigma size={15} />
                </button>
                <button title="代码块" onClick={() => insert('\n\x60\x60\x60\n', '\n\x60\x60\x60\n', '代码')}>
                  <Code size={15} />
                </button>
                <button title="插入图片" onClick={() => image.current?.click()}>
                  <Image size={15} />
                </button>
                <input
                  hidden
                  type="file"
                  ref={image}
                  accept="image/png,image/jpeg,image/webp"
                  onChange={(e) => {
                    const f = e.target.files?.[0]
                    if (!f) return
                    if (f.size > 256000) {
                      host.toast('请选择小于 250 KB 的图片')
                      return
                    }
                    const reader = new FileReader()
                    reader.onload = () => insert('\n![图片](' + reader.result + ')\n')
                    reader.readAsDataURL(f)
                  }}
                />
                <button title="插入待办" onClick={() => insert('\n- [ ] ')}>
                  <ListChecks size={16} />
                </button>
              </>
            )}
            <button title={mode ? '编辑 Markdown' : '预览排版'} onClick={() => setMode(!mode)}>
              {mode ? <PenLine size={16} /> : <Eye size={16} />} {mode ? '源码' : '预览'}
            </button>
          </div>
          {mode ? (
            <Preview key={note.id} body={note.body} />
          ) : (
            <textarea
              ref={body}
              aria-label="笔记正文"
              placeholder="写下你的想法，支持 Markdown…"
              value={note.body}
              readOnly={!editable}
              onChange={(e) => update({ body: e.target.value })}
            />
          )}
          {note.refs.map((m) => {
            const d = docs.find((d) => d.id === m.doc)
            return (
              <button
                key={m.id}
                className="libRef"
                onClick={() => host.go('资料库', '阅读', m.doc + '~' + m.id)}
              >
                <span>{m.quote}</span>
                <small>
                  <FileText size={13} /> {d?.title || '原件失联'} · 第 {m.page + 1} 页 · v{d?.ver}
                </small>
              </button>
            )
          })}
          <div className="libTools">
            <span className="muted">{note.body.length} 字 · 本机笔记</span>
            <button
              className="btn"
              onClick={() => host.task(note.body.match(/- \[ \] (.+)/)?.[1] || note.title, note.title)}
            >
              转为待办
            </button>
          </div>
        </>
      )}
    </div>
  )
}
