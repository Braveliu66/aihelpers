import { useEffect, useRef, useState } from 'react'
import {
  ArrowRight,
  ArrowUpRight,
  BookOpen,
  ChevronRight,
  FileText,
  Folder,
  FolderInput,
  Link2,
  NotebookPen,
  Plus,
  RotateCcw,
  ShieldCheck,
  Star,
  Trash2,
  Upload,
  X,
} from 'lucide-react'
import { isLive, same, useLocal, type Host } from './shared'
import {
  demos,
  discardOriginal,
  docLink,
  inspect,
  newId,
  original,
  seedNotes,
  type Doc,
  type Mark,
} from './libraryData'
import { Reader } from './libraryReader'
import { NotePanel } from './libraryNote'
import './library.css'
export { NotePanel } from './libraryNote'
export { clearLibraryFiles, useLibrarySearch } from './libraryData'

const sections = ['全部资料', '课程资料', '文件夹', '笔记', '批注', '标签', '集合', '收件箱', '回收站']
type Picker = () => Promise<FileSystemFileHandle[]>
const pick = (window as Window & { showOpenFilePicker?: Picker }).showOpenFilePicker
function Cover({ id }: { id: string }) {
  return (
    <svg
      className={'libCover ' + id}
      viewBox="0 0 116 100"
      fill="none"
      stroke="currentColor"
      strokeWidth="1"
      aria-hidden="true"
    >
      {id === 'math'
        ? Array.from({ length: 16 }, (_, i) => (
            <path key={i} d={`M -8,${78 + i * 3} C 44,${94 - i * 3} 50,${9 + i * 5} 122,${12 + i * 2}`} />
          ))
        : id === 'physics'
          ? Array.from({ length: 14 }, (_, i) => (
              <ellipse key={i} cx="60" cy="65" rx="54" ry="23" transform={`rotate(${i * 13} 60 65)`} />
            ))
          : Array.from({ length: 10 }, (_, i) => (
              <rect
                key={i}
                x={12 + i * 3}
                y={10 + i * 4}
                width="72"
                height="72"
                transform="rotate(35,60,65)"
              />
            ))}
    </svg>
  )
}

export function Library({ host }: { host: Host }) {
  const [docs, setDocs] = useLocal('lib-docs', demos)
  const [notes, setNotes] = useLocal('lib-notes', seedNotes)
  const [marks] = useLocal<Mark[]>('lib-marks', [])
  const [tabs, setTabs] = useLocal<string[]>('lib-tabs', [])
  const [active, setActive] = useLocal('lib-active', isLive ? '' : 'n1')
  const [filter, setFilter] = useState('')
  const [editing, edit] = useState<Doc>()
  const [busy, loading] = useState('')
  const [over, drag] = useState(false)
  const [quick, setQuick] = useState(false)
  const upload = useRef<HTMLInputElement>(null)
  const pending = useRef<AbortController | null>(null)
  useEffect(() => () => pending.current?.abort(), [host.account])
  const { sub, id } = host
  const section = sections.includes(sub) ? sub : '全部资料'
  const reading = sub === '阅读'
  const doc = docs.find((d) => d.id === id.split('~')[0])
  const opened = host.popup
    ? []
    : tabs.map((t) => docs.find((d) => d.id === t && !d.bin)).filter((d): d is Doc => !!d)
  useEffect(() => {
    setFilter(sub === '课程资料' ? id : '')
    edit(undefined)
    if (reading && doc && !doc.bin && !host.popup)
      setTabs((prev) => (prev.includes(doc.id) ? prev : [...prev, doc.id]))
  }, [sub, id])
  function go(sub: string, id = '') {
    host.go('资料库', sub, id)
  }
  async function add(files: File[], handle?: FileSystemFileHandle) {
    if (pending.current || !files.length) return
    const controller = new AbortController()
    pending.current = controller
    try {
      const imported = [...docs]
      for (const [i, file] of files.entries()) {
        const label = files.length === 1 ? file.name : `${i + 1} / ${files.length} · ${file.name}`
        loading(label)
        const parsed = await inspect(file, controller.signal, (page, count) =>
          loading(`${label} · ${page} / ${count} 页`)
        )
        controller.signal.throwIfAborted()
        if (imported.some((d) => d.hash === parsed.hash && !d.bin)) {
          host.toast('该文件已经在资料库中')
          continue
        }
        const ver = 1 + Math.max(0, ...imported.filter((d) => d.title === file.name).map((d) => d.ver))
        const d: Doc = {
          id: newId(),
          title: file.name,
          folder: '收件箱',
          course: '',
          tags: '',
          linked: !!handle,
          ver,
          hash: parsed.hash,
          pdf: parsed.pdf,
          pageCount: parsed.pages.length,
          pages: [],
        }
        await original(host.account, d.id, handle || file, parsed.pages)
        try {
          controller.signal.throwIfAborted()
          setDocs((prev) => [d, ...prev])
        } catch (error) {
          await discardOriginal(host.account, d.id)
          throw error
        }
        imported.push(d)
        go('收件箱')
        host.toast(handle ? '已关联文件，原件保留在原处' : '已导入至收件箱')
      }
    } catch (error) {
      if (controller.signal.aborted) return
      host.toast(
        error instanceof Error && error.message.startsWith('请选择')
          ? error.message
          : '导入失败，请检查文件格式、权限和存储空间'
      )
    } finally {
      pending.current = null
      loading('')
    }
  }
  async function link() {
    if (!pick || pending.current) return
    try {
      const [handle] = await pick.call(window)
      await add([await handle.getFile()], handle)
    } catch (error) {
      if ((error as Error).name !== 'AbortError') host.toast('无法关联，请改用复制导入')
    }
  }
  function patch(id: string, fields: Partial<Doc>) {
    setDocs((prev) => prev.map((d) => (d.id === id ? { ...d, ...fields } : d)))
  }
  const recycle = section === '回收站'
  const live = docs.filter((d) => !d.bin)
  const empty = isLive && section === '全部资料' && !live.length
  const key = (d: Doc) =>
    section === '课程资料'
      ? [d.course || '未关联']
      : section === '文件夹'
        ? [d.folder]
        : section === '标签'
          ? d.tags.split(/\s+/).filter(Boolean)
          : section === '集合'
            ? (d.groups || '').split(/\s+/).filter(Boolean)
            : []
  const groups = Array.from(new Set(live.flatMap(key)))
  if (filter && !groups.includes(filter)) groups.push(filter)
  const visible = docs.filter(
    (d) =>
      !!d.bin === recycle &&
      (!filter || key(d).includes(filter)) &&
      (section !== '收件箱' || d.folder === '收件箱')
  )
  const related = notes.filter((n) => !n.bin && (!filter || filter === n.course))
  function newNote() {
    const id = newId()
    setNotes((prev) => [
      { id, course: filter, title: filter ? filter + '课堂笔记' : '新建笔记', body: '', refs: [] },
      ...prev,
    ])
    setActive(id)
    host.dirty('文字笔记')
    go('笔记', id)
  }
  const nav = (
    <nav className="libTabs">
      <button className={!reading && section !== '笔记' ? 'sel' : ''} onClick={() => go('全部资料')}>
        <Folder size={15} /> 资料目录
      </button>
      {opened.map((d) => (
        <span key={d.id} className={reading && d.id === doc?.id ? 'sel' : ''}>
          <button title={d.title} onClick={() => go('阅读', d.id)}>
            {d.title}
          </button>
          <button
            title={'关闭 ' + d.title}
            onClick={() => {
              setTabs((prev) => prev.filter((t) => t !== d.id))
              if (doc?.id === d.id) go('全部资料')
            }}
          >
            <X size={13} />
          </button>
        </span>
      ))}
      <button className={section === '笔记' ? 'sel' : ''} onClick={() => go('笔记')}>
        <NotebookPen size={15} /> 笔记
      </button>
    </nav>
  )
  if (reading)
    return (
      <div className="libWorkspace">
        {!host.popup && nav}
        {doc && !doc.bin ? (
          <Reader key={doc.id} host={host} d={doc} />
        ) : (
          <div className="libHint">
            资料已移除，笔记与引用仍保留。
            <button className="btn" onClick={() => go('回收站')}>
              查看回收站
            </button>
          </div>
        )}
      </div>
    )
  if (section === '笔记')
    return (
      <div className="libWorkspace">
        {!host.popup && nav}
        <div className="libDesk">
          {!host.popup && (
            <div className="libNotebook">
              <button className="btn primary" onClick={newNote}>
                <Plus size={16} /> 新建笔记
              </button>
              {related.map((n) => (
                <button
                  className={'libNoteRow ' + ((host.id || active) === n.id ? 'sel' : '')}
                  key={n.id}
                  onClick={() => {
                    setActive(n.id)
                    go('笔记', n.id)
                  }}
                >
                  {n.title || '无标题'}
                  <small>
                    {n.course || '未关联课程'} · {n.refs.length} 条引用
                  </small>
                </button>
              ))}
            </div>
          )}
          <NotePanel host={host} full />
        </div>
      </div>
    )
  return (
    <section
      className={'page libPage' + (over ? ' libDrag' : '')}
      onDragOver={(e) => {
        e.preventDefault()
        drag(true)
      }}
      onDragLeave={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) drag(false)
      }}
      onDrop={(e) => {
        e.preventDefault()
        drag(false)
        void add(Array.from(e.dataTransfer.files))
      }}
    >
      <div className="libHeading">
        <h1 className="page-title">资料库</h1>
        {pick && (
          <button className="btn" disabled={!!busy} onClick={link}>
            <Link2 size={16} /> 关联文件
          </button>
        )}
        <button className="btn primary" disabled={!!busy} onClick={() => upload.current?.click()}>
          <Upload size={16} />
          {busy ? '正在导入' : '导入资料'}
        </button>
        <input
          ref={upload}
          hidden
          multiple
          type="file"
          accept=".txt,.md,.markdown,.pdf"
          onChange={(e) => {
            void add(Array.from(e.target.files || []))
            e.target.value = ''
          }}
        />
      </div>
      <div className="tabs">
        {sections.map((s) => (
          <button key={s} className={s === section ? 'active' : ''} onClick={() => go(s)}>
            {s}
          </button>
        ))}
      </div>
      {opened.length > 0 && nav}
      {busy && (
        <div className="libHint" role="status">
          <span>正在导入 {busy}</span>
          <button className="btn" onClick={() => pending.current?.abort()}>
            取消导入
          </button>
        </div>
      )}
      {isLive && (
        <div className="libPrivate">
          <ShieldCheck size={16} />
          资料与笔记按账号保存在此浏览器，导入时不上传。仅在自用电脑使用，清除站点数据前请备份。
        </div>
      )}
      {empty && (
        <div className="libWelcome">
          <div className="libStack" aria-hidden="true">
            <Cover id="physics" />
            <Cover id="data" />
            <Cover id="math" />
          </div>
          <h2>{docs.length ? '重新整理你的资料' : '把课件和笔记放在一起'}</h2>
          <p>拖入 PDF、TXT 或 Markdown 文件，阅读时选中文字，就能摘录到笔记并随时回到原页。</p>
          <div>
            <button className="btn primary" disabled={!!busy} onClick={() => upload.current?.click()}>
              <Upload size={16} /> {busy ? '正在导入' : '选择本机文件'}
            </button>
            <button className="btn" onClick={related.length ? () => go('笔记') : newNote}>
              <NotebookPen size={16} /> {related.length ? '查看笔记' : '先写笔记'}
            </button>
          </div>
        </div>
      )}
      {section === '全部资料' && !empty && (
        <>
          <div className="libHeading">
            <h3>继续阅读</h3>
            <button className="btn" onClick={() => host.panel('笔记')}>
              <NotebookPen size={15} /> 打开笔记
            </button>
          </div>
          <div className="libShelf">
            {[...opened.slice().reverse(), ...live.filter((d) => !tabs.includes(d.id))]
              .slice(0, 3)
              .map((d) => (
                <button className="libBook" key={d.id} onClick={() => go('阅读', d.id)}>
                  <Cover id={['math', 'physics'].includes(d.id) ? d.id : 'data'} />
                  <span>
                    {d.title}
                    <small>
                      {d.folder}　/　{d.pageCount ?? d.pages.length} 页
                    </small>
                  </span>
                  <ArrowUpRight size={16} />
                </button>
              ))}
          </div>
        </>
      )}
      {['课程资料', '文件夹', '标签', '集合'].includes(section) && (
        <div className="libGroups">
          {['', ...groups].map((s) => (
            <button key={s} className={filter === s ? 'sel' : ''} onClick={() => setFilter(s)}>
              <Folder size={16} /> {s || '全部'}
            </button>
          ))}
        </div>
      )}
      {section === '课程资料' && (
        <>
          <div className="libHeading">
            <h3>课堂笔记</h3>
            <button className="btn" onClick={newNote}>
              <Plus size={15} /> 记笔记
            </button>
          </div>
          {related.map((n) => (
            <button
              className="libLine"
              key={n.id}
              onClick={() => {
                setActive(n.id)
                go('笔记', n.id)
              }}
            >
              <NotebookPen size={17} /> {n.title}
              <ArrowRight size={16} />
            </button>
          ))}
        </>
      )}
      {empty ? null : section === '批注' ? (
        <>
          <div className="libHeading">
            <h3>批注、高亮与书签</h3>
          </div>
          {marks.map((m) => {
            const d = live.find((doc) => doc.id === m.doc)
            return (
              d && (
                <button key={m.id} className="libRef" onClick={() => go('阅读', m.doc + '~' + m.id)}>
                  <b>{m.comment || (!m.quote ? '书签' : '高亮')}</b> {m.quote}
                  <small>
                    {d.title}　·　第 {m.page + 1} 页　·　v{d.ver}
                  </small>
                </button>
              )
            )
          })}
          {!marks.some((m) => live.some((d) => m.doc === d.id)) && (
            <p className="muted">阅读时选中文字，点击「高亮」或「批注」。</p>
          )}
        </>
      ) : (
        <>
          <div className="libHeading">
            <h3>
              {section === '全部资料' ? '文档' : section} <small>　{visible.length} 份</small>
            </h3>
            {!recycle && (
              <button className="btn" onClick={() => setQuick(!quick)}>
                <BookOpen size={15} />
                {quick ? '结束整理' : '整理资料'}
              </button>
            )}
          </div>
          {visible.map((d) => (
            <div className="libRow" key={d.id}>
              <button className="libLine" disabled={recycle} onClick={() => go('阅读', d.id)}>
                <FileText size={18} />
                <span>{d.title}</span>
                <small>
                  v{d.ver}
                  {d.linked ? ' · 关联' : ''}
                </small>
              </button>
              <small>{d.course || d.folder}</small>
              {recycle ? (
                <button className="btn" onClick={() => patch(d.id, { bin: false })}>
                  <RotateCcw size={15} /> 恢复
                </button>
              ) : (
                <>
                  <button title="收藏" onClick={() => host.star(docLink(d))}>
                    <Star
                      size={16}
                      fill={host.stars.some((x) => same(x, docLink(d))) ? 'currentColor' : 'none'}
                    />
                  </button>
                  <button title="文件夹、标签与课程" onClick={() => edit(d)}>
                    <FolderInput size={17} />
                    {quick && ' 分类'}
                  </button>
                  {quick ? (
                    <button title="移入回收站" onClick={() => patch(d.id, { bin: true })}>
                      <Trash2 size={16} />
                    </button>
                  ) : (
                    <button title="打开" onClick={() => go('阅读', d.id)}>
                      <ChevronRight size={16} />
                    </button>
                  )}
                </>
              )}
            </div>
          ))}
          {recycle &&
            notes
              .filter((n) => n.bin)
              .map((n) => (
                <div className="libRow" key={n.id}>
                  <span>{n.title} · 笔记</span>
                  <button
                    className="btn"
                    onClick={() =>
                      setNotes((prev) => prev.map((v) => (n.id === v.id ? { ...v, bin: false } : v)))
                    }
                  >
                    恢复
                  </button>
                </div>
              ))}
          {visible.length === 0 && <p className="muted">暂无文档</p>}
          {!recycle && (
            <button className="libDrop" disabled={!!busy} onClick={() => upload.current?.click()}>
              <Upload size={16} /> 拖放 PDF、TXT 或 Markdown 到此处，导入至本机收件箱
            </button>
          )}
        </>
      )}
      {editing && (
        <dialog
          className="libDialog"
          ref={(el) => {
            if (el && !el.open) el.showModal()
          }}
          onCancel={() => edit(undefined)}
        >
          <form
            onSubmit={(e) => {
              e.preventDefault()
              patch(editing.id, {
                course: editing.course.trim(),
                folder: editing.folder.trim() || '收件箱',
                tags: editing.tags.trim(),
                groups: editing.groups?.trim(),
              })
              edit(undefined)
              host.toast('分类已更新')
            }}
          >
            <b>{editing.title}</b>
            <label>
              所属课程
              <input value={editing.course} onChange={(e) => edit({ ...editing, course: e.target.value })} />
            </label>
            <label>
              文件夹
              <input value={editing.folder} onChange={(e) => edit({ ...editing, folder: e.target.value })} />
            </label>
            <label>
              标签 · 用空格分隔
              <input value={editing.tags} onChange={(e) => edit({ ...editing, tags: e.target.value })} />
            </label>
            <label>
              集合 · 同一文件可加入多个集合，用空格分隔
              <input
                value={editing.groups || ''}
                onChange={(e) => edit({ ...editing, groups: e.target.value })}
              />
            </label>
            <div className="libTools">
              <button type="button" onClick={() => edit(undefined)}>
                取消
              </button>
              <button className="btn primary">保存分类</button>
            </div>
          </form>
        </dialog>
      )}
    </section>
  )
}
