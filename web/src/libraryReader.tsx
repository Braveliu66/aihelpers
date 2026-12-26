import { useMemo, useEffect, useRef, useState, type RefObject } from 'react'
import {
  ArrowUpRight,
  Bookmark,
  ChevronLeft,
  ChevronRight,
  Highlighter,
  NotebookPen,
  PenLine,
  Sparkles,
  Star,
} from 'lucide-react'
import type { PDFDocumentLoadingTask, PDFDocumentProxy, TextLayer } from 'pdfjs-dist'
import { isLive, same, useLocal, type Host } from './shared'
import {
  demos,
  docLink,
  digest,
  newId,
  original,
  textPages,
  readBytes,
  seedNotes,
  type Doc,
  type Mark,
} from './libraryData'

function highlight(root: HTMLElement, marks: Mark[], target?: Mark) {
  const walk = document.createTreeWalker(root, NodeFilter.SHOW_TEXT)
  const nodes: Text[] = []
  for (let n = walk.nextNode(); n; n = walk.nextNode()) nodes.push(n as Text)
  function locate(i: number): [Text, number] | null {
    for (const n of nodes) {
      if (i <= n.length) return [n, i]
      i -= n.length
    }
    return null
  }
  const ranges: Range[] = []
  for (const m of marks) {
    if (!m.quote) continue
    const a = locate(m.start),
      b = locate(m.start + m.quote.length)
    if (!a || !b) continue
    const range = new Range()
    range.setStart(...a)
    range.setEnd(...b)
    if (range.toString() !== m.quote) continue
    ranges.push(range)
    if (target?.id === m.id) range.startContainer.parentElement?.scrollIntoView({ block: 'center' })
  }
  if (typeof Highlight !== 'undefined') CSS.highlights.set('lib-mark', new Highlight(...ranges))
}

function Graph() {
  return (
    <svg viewBox="0 0 340 128" className="libGraph" aria-hidden="true">
      <g fill="#b9e1cb" stroke="#fff">
        {Array.from({ length: 13 }, (_, i) => (
          <rect key={i} x={65 + 15 * i} width="15" height={18 + i * i * 0.45} y={86 - i * i * 0.45} />
        ))}
      </g>
      <path d="M22 104H320 M42 116V10" fill="none" stroke="#94a5a1" />
      <path d="M42 89 Q191 83 282 10" stroke="#26735d" fill="none" strokeWidth="2" />
      <g fontFamily="Georgia" fontStyle="italic" fill="#23493b" fontSize="12">
        <text x="67" y="120">
          a
        </text>
        <text x="256" y="120">
          b
        </text>
        <text x="287" y="16">
          f(x)
        </text>
      </g>
    </svg>
  )
}
function Page({
  root,
  d,
  page,
  marks,
  target,
  host,
}: {
  root: RefObject<HTMLDivElement | null>
  d: Doc
  page: number
  marks: Mark[]
  target?: Mark
  host: Host
}) {
  const [status, setStatus] = useState(d.hash ? '正在打开原件…' : '')
  const [pass, setPass] = useState(0)
  const [ready, setReady] = useState(0)
  const [zoom, setZoom] = useState(1)
  const [book, setBook] = useState<PDFDocumentProxy>()
  const [pages, setPages] = useState(d.pages)
  // Reuse the decoded file and PDF worker while paging or zooming.
  useEffect(() => {
    if (!d.hash) return
    let cancelled = false
    let task: PDFDocumentLoadingTask | undefined
    async function open() {
      setStatus('正在打开原件…')
      const bytes = await readBytes(host.account, d)
      if (cancelled) return
      if (!d.pdf) {
        setPages(textPages(bytes))
        setStatus('')
        return
      }
      const { pdfOpen } = await import('./libraryPdf')
      if (cancelled) return
      task = pdfOpen(bytes)
      const pdf = await task.promise
      if (!cancelled) setBook(pdf)
    }
    open().catch(() => {
      if (!cancelled) setStatus('原件失联、版本变化或暂时无法读取。笔记和批注已保留。')
    })
    return () => {
      cancelled = true
      void task?.destroy()
    }
  }, [host.account, d.id, pass])
  useEffect(() => {
    if (!book) return
    const parent = root.current!
    let cancelled = false
    let layer: TextLayer | undefined
    let task: { cancel(): void } | undefined
    async function render(pdf: PDFDocumentProxy) {
      setStatus('正在排版…')
      const [{ TextLayer }, p] = await Promise.all([import('./libraryPdf'), pdf.getPage(page + 1)])
      if (cancelled) return
      const width = Math.min(950, parent.clientWidth || 950)
      const scale =
        Math.min(width / p.getViewport({ scale: 1 }).width, 1440 / p.getViewport({ scale: 1 }).height) * zoom
      const viewport = p.getViewport({ scale })
      const canvas = document.createElement('canvas')
      const text = document.createElement('div')
      const sheet = document.createElement('div')
      sheet.className = 'libPdf'
      sheet.style.width = viewport.width + 'px'
      sheet.style.setProperty('--total-scale-factor', String(scale))
      text.className = 'libPdfText'
      canvas.width = viewport.width
      canvas.height = viewport.height
      sheet.append(canvas, text)
      parent.replaceChildren(sheet)
      layer = new TextLayer({ container: text, textContentSource: p.streamTextContent(), viewport })
      const paint = p.render({ canvas, viewport })
      task = paint
      await Promise.all([layer.render(), paint.promise])
      if (!cancelled) {
        setStatus('')
        setReady((v) => v + 1)
      }
    }
    render(book).catch(() => {
      if (!cancelled) setStatus('暂时无法显示此页，请尝试其他页。')
    })
    return () => {
      cancelled = true
      layer?.cancel()
      task?.cancel()
      parent.replaceChildren()
    }
  }, [book, page, zoom])
  useEffect(() => {
    const parent = root.current!
    if (!d.hash || !status) highlight(parent, marks, target)
    return () => {
      CSS.highlights?.delete('lib-mark')
    }
  }, [page, marks, target, ready, status])
  const [heading, ...paragraphs] = (pages[page] || '').split('\n')
  return (
    <>
      {status && (
        <div className="libHint">
          {status}
          {status.includes('失联') && (
            <label className="btn">
              重新定位
              <input
                hidden
                type="file"
                onChange={async (e) => {
                  const f = e.target.files?.[0]
                  if (!f) return
                  try {
                    if ((await digest(await f.arrayBuffer())) !== d.hash) {
                      host.toast('文件内容不一致，请选择原版本')
                      return
                    }
                    await original(host.account, d.id, f)
                    setPass(pass + 1)
                  } catch {
                    host.toast('无法读取文件，请重试')
                  }
                }}
              />
            </label>
          )}
        </div>
      )}
      {d.pdf && (
        <div className="libZoom">
          <button onClick={() => setZoom(Math.max(0.3, zoom - 0.1))}>−</button>
          {Math.round(zoom * 100)}%<button onClick={() => setZoom(Math.min(2, zoom + 0.1))}>＋</button>
        </div>
      )}
      {d.pdf ? (
        <div ref={root} className="libCanvas" />
      ) : (
        <div ref={root} className="libSheet" hidden={!!status}>
          {d.hash ? (
            <div style={{ whiteSpace: 'pre-wrap' }}>{pages[page]}</div>
          ) : (
            <>
              <small>
                {d.course}　 /　 {d.folder}　 /　 0{page + 1}
              </small>
              <h2>{heading}</h2>
              <p>{paragraphs[0]}</p>
              {d.id === 'math' && page === 0 && <Graph />}
              {d.id === 'math' && page === 1 && <div className="libEq">∫ₐᵇ f(x) dx = F(b) − F(a)</div>}
              {paragraphs.slice(1).map((line, i) => (
                <p key={i}>{line}</p>
              ))}
              <footer>{page + 1}</footer>
            </>
          )}
        </div>
      )}
    </>
  )
}

export function Reader({ host, d }: { host: Host; d: Doc }) {
  const [docs] = useLocal('lib-docs', demos)
  const [page, setPage] = useLocal('lib-location:' + d.id, 0)
  const [marks, setMarks] = useLocal<Mark[]>('lib-marks', [])
  const [notes, setNotes] = useLocal('lib-notes', seedNotes)
  const [active, setActive] = useLocal('lib-active', isLive ? '' : 'n1')
  const [selection, select] = useState<{ quote: string; start: number } | null>(null)
  const [comment, setComment] = useState<string | null>(null)
  const root = useRef<HTMLDivElement>(null)
  const item = docLink(d)
  const saved = host.stars.some((x) => same(x, item))
  const target = marks.find((m) => m.doc === d.id && m.id === host.id.split('~')[1])
  const current = useMemo(() => marks.filter((m) => m.doc === d.id && m.page === page), [marks, d.id, page])
  const count = d.pageCount ?? d.pages.length
  const bookmark = current.find((m) => !m.quote && !m.comment)
  const versions = docs.filter((v) => v.title === d.title && !v.bin)
  useEffect(() => {
    host.visit(item)
  }, [d.id])
  useEffect(() => {
    if (target) setPage(target.page)
  }, [target?.id])
  useEffect(() => {
    select(null)
    setComment(null)
    const el = root.current?.parentElement
    el?.scrollTo(0, 0)
    function readSelection() {
      const sel = window.getSelection()
      if (!sel?.rangeCount || sel.isCollapsed) return
      const range = sel.getRangeAt(0)
      if (!root.current?.contains(range.commonAncestorContainer)) return
      const before = range.cloneRange()
      before.selectNodeContents(root.current)
      before.setEnd(range.startContainer, range.startOffset)
      select({ quote: range.toString(), start: before.toString().length })
    }
    document.addEventListener('selectionchange', readSelection)
    return () => document.removeEventListener('selectionchange', readSelection)
  }, [d.id, page, host.id])
  function mark(kind: '高亮' | '批注' | '摘录' | '书签') {
    const m: Mark = {
      id: newId(),
      doc: d.id,
      page,
      quote: kind === '书签' ? '' : selection?.quote || '',
      start: selection?.start || 0,
      comment: kind === '批注' ? comment || '' : '',
    }
    setMarks((prev) => [m, ...prev])
    if (kind === '摘录') {
      const note = notes.find((n) => n.id === active && !n.bin) || notes.find((n) => !n.bin)
      const id = note?.id || newId()
      setNotes((prev) =>
        note
          ? prev.map((n) => (n.id === id ? { ...n, refs: [...n.refs, m] } : n))
          : [{ id, title: d.title + ' · 笔记', body: '', refs: [m], course: d.course }, ...prev]
      )
      setActive(id)
      host.panel('笔记')
      host.dirty('文字笔记')
    }
    setComment(null)
    select(null)
    window.getSelection()?.removeAllRanges()
    host.toast(kind === '摘录' ? '已摘录至笔记，点击引用可回原页' : kind + '已保存')
  }
  function turn(offset: number) {
    if (target) host.go('资料库', '阅读', d.id)
    setPage(page + offset)
    host.dirty('阅读位置')
  }
  return (
    <section className="libReader">
      <div className="libTools">
        <strong>{d.title}</strong>
        {versions.length > 1 ? (
          <select
            aria-label="历史版本"
            value={d.id}
            onChange={(e) => host.go('资料库', '阅读', e.target.value)}
          >
            {versions.map((v) => (
              <option key={v.id} value={v.id}>
                v{v.ver}
              </option>
            ))}
          </select>
        ) : (
          <small>v{d.ver}</small>
        )}
        <button title="收藏资料" onClick={() => host.star(item)}>
          <Star size={17} fill={saved ? 'currentColor' : 'none'} />
        </button>
        <button
          title="书签"
          onClick={() =>
            bookmark ? setMarks((prev) => prev.filter((m) => m.id !== bookmark.id)) : mark('书签')
          }
        >
          <Bookmark size={17} fill={bookmark ? 'currentColor' : 'none'} />
        </button>
        <button title="打开笔记" onClick={() => host.panel('笔记')}>
          <NotebookPen size={16} /> 笔记
        </button>
        {!host.popup && (
          <button title="独立阅读窗口" onClick={() => host.pop('资料库', '阅读', host.id)}>
            <ArrowUpRight size={18} />
          </button>
        )}
      </div>
      <div className="libTools libActions">
        <span className="muted">{selection ? '已选 ' + selection.quote.length + ' 字' : '选中文字后'}</span>
        <button disabled={!selection} onClick={() => mark('高亮')}>
          <Highlighter size={15} /> 高亮
        </button>
        <button onClick={() => setComment('')}>
          <PenLine size={15} /> 批注
        </button>
        <button disabled={!selection} onClick={() => mark('摘录')}>
          <NotebookPen size={15} /> 摘录
        </button>
        <button disabled={!selection} onClick={() => host.ask(selection!.quote)}>
          <Sparkles size={15} /> 问奶蛙
        </button>
      </div>
      {comment !== null && (
        <form
          className="libTools"
          onSubmit={(e) => {
            e.preventDefault()
            if (comment.trim()) mark('批注')
          }}
        >
          <input
            autoFocus
            aria-label="批注内容"
            placeholder="写下批注"
            value={comment}
            onChange={(e) => setComment(e.target.value)}
          />
          <button className="btn primary">保存批注</button>
          <button type="button" onClick={() => setComment(null)}>
            取消
          </button>
        </form>
      )}
      <div className="libScroll">
        <Page root={root} host={host} d={d} page={page} marks={current} target={target} />
        {current
          .filter((m) => m.comment)
          .map((m) => (
            <div className="libHint" key={m.id}>
              {m.comment}
            </div>
          ))}
      </div>
      <div className="libTools libPager">
        <button disabled={!page} title="上一页" onClick={() => turn(-1)}>
          <ChevronLeft size={17} />
        </button>
        <form
          key={page}
          onSubmit={(e) => {
            e.preventDefault()
            const n = Number(new FormData(e.currentTarget).get('page'))
            if (Number.isInteger(n) && n >= 1 && n <= count) turn(n - 1 - page)
          }}
        >
          <input aria-label="页码" name="page" type="number" min="1" max={count} defaultValue={page + 1} /> /{' '}
          {count}
        </form>
        <button disabled={page >= count - 1} title="下一页" onClick={() => turn(1)}>
          <ChevronRight size={17} />
        </button>
      </div>
    </section>
  )
}
