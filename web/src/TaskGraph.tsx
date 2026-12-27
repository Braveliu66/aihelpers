import { useRef, useState } from 'react'
import { Link2, Minus, Plus, Scan } from 'lucide-react'
import type { Task } from './shared'
import { active, waitFor } from './taskRules'

// Place each node below its last prerequisite. Unrelated roots occupy separate columns.
export function layout(tasks: Task[]) {
  const nodes = new Map(tasks.map((t) => [t.id, t]))
  const counts = new Map<string, number>()
  const edges: { from: string; to: string }[] = []
  const children = new Map<string, string[]>()
  for (const t of tasks) {
    counts.set(t.id, 0)
    for (const p of t.parents || []) {
      if (!nodes.has(p)) continue
      edges.push({ from: p, to: t.id })
      counts.set(t.id, counts.get(t.id)! + 1)
      if (!children.has(p)) children.set(p, [])
      children.get(p)!.push(t.id)
    }
  }
  const order = tasks.filter((t) => !counts.get(t.id)).map((t) => t.id)
  const level = new Map<string, number>()
  const position = new Map<string, { x: number; y: number }>()
  const rows: number[] = []
  for (const id of order) {
    const row = level.get(id) || 0
    rows[row] = (rows[row] || 0) + 1
    position.set(id, { x: (rows[row] - 1) * 190 + 20, y: row * 116 + 20 })
    for (const c of children.get(id) || []) {
      level.set(c, Math.max(level.get(c) || 0, row + 1))
      counts.set(c, counts.get(c)! - 1)
      if (!counts.get(c)) order.push(c)
    }
  }
  const columns = rows.reduce((max, value) => Math.max(max, value), 0)
  for (const [id, p] of position) {
    const row = level.get(id) || 0
    p.x += (columns - rows[row]) * 95
  }
  return { position, edges, order, width: columns * 190 + 10 }
}

type Props = {
  tasks: Task[]
  all: Task[]
  selected: string
  open: (t: Task) => void
  commit: (items: Task[]) => Promise<boolean>
}
export function TaskGraph({ tasks, all, selected, open, commit }: Props) {
  const [link, setLink] = useState(false)
  const [first, setFirst] = useState('')
  const [showDone, setDone] = useState(true)
  const [scale, zoom] = useState(1)
  const [pan, move] = useState({ x: 0, y: 0 })
  const drag = useRef<{ x: number; y: number } | null>(null)
  const shown = tasks.filter((t) => !t.removed && !t.kind && (showDone || active(t)))
  const { position, edges, width } = layout(shown)
  const byId = new Map(shown.map((t) => [t.id, t]))
  const related = new Set([first || selected])
  for (const backwards of [true, false]) {
    const seen = new Set([first || selected])
    const map = new Map<string, string[]>()
    for (const e of edges) {
      const from = backwards ? e.to : e.from
      if (!map.has(from)) map.set(from, [])
      map.get(from)!.push(backwards ? e.from : e.to)
    }
    for (const id of seen)
      for (const next of map.get(id) || []) {
        seen.add(next)
        related.add(next)
      }
  }
  const adjust = (s: number) => zoom(Math.max(0.3, Math.min(2, s)))
  async function tap(t: Task) {
    if (!link) return open(t)
    if (!first) return setFirst(t.id)
    if (first === t.id) return setFirst('')
    if (await commit([{ ...t, parents: [...new Set([...(t.parents || []), first])] }])) setFirst('')
  }
  return (
    <div>
      <div className="pl-line">
        <button
          className={'btn' + (link ? ' primary' : '')}
          onClick={() => {
            setLink(!link)
            setFirst('')
          }}
        >
          <Link2 />
          {link ? '结束连线' : '连线'}
        </button>
        <label>
          <input
            type="checkbox"
            checked={showDone}
            onChange={() => {
              setDone(!showDone)
              setFirst('')
            }}
          />
          显示已完成
        </label>
        <button aria-label="缩小" onClick={() => adjust(scale - 0.15)}>
          <Minus />
        </button>
        <small>{Math.round(scale * 100)}%</small>
        <button aria-label="放大" onClick={() => adjust(scale + 0.15)}>
          <Plus />
        </button>
        <button
          aria-label="复位"
          onClick={() => {
            move({ x: 0, y: 0 })
            zoom(1)
          }}
        >
          <Scan />
        </button>
      </div>
      <small>
        {link
          ? first
            ? '请选择后续事项，重复点击前置可取消'
            : '请选择前置事项'
          : '拖动画布平移，滚轮缩放，点击连线移除关系'}
      </small>
      <div
        className="td-map"
        onWheel={(e) => adjust(scale * (e.deltaY > 0 ? 0.9 : 1.1))}
        onPointerDown={(e) => {
          if ((e.target as Element).closest('button,path')) return
          e.currentTarget.setPointerCapture(e.pointerId)
          drag.current = { x: e.clientX - pan.x, y: e.clientY - pan.y }
        }}
        onPointerMove={(e) => {
          if (drag.current) move({ x: e.clientX - drag.current.x, y: e.clientY - drag.current.y })
        }}
        onLostPointerCapture={() => (drag.current = null)}
      >
        <div
          style={{
            left: 'max(0px, calc(50% - ' + (width * scale) / 2 + 'px))',
            transform: 'translate(' + pan.x + 'px,' + pan.y + 'px) scale(' + scale + ')',
          }}
        >
          <svg className="td-curves">
            <defs>
              <marker
                id="td-arrow"
                markerUnits="userSpaceOnUse"
                markerWidth="12"
                markerHeight="9"
                refX="10"
                refY="4.5"
                orient="auto"
              >
                <polygon points="0 0,10 4.5,0 9" fill="var(--green)" />
              </marker>
            </defs>
            {edges.map(({ from, to }) => {
              const a = position.get(from),
                b = position.get(to)
              if (!a || !b) return null
              const child = byId.get(to)!
              const label = '取消 ' + byId.get(from)?.title + ' → ' + child.title
              const remove = () => {
                if (confirm(label + '？'))
                  commit([{ ...child, parents: child.parents?.filter((p) => p !== from) }])
              }
              const mid = (a.y + b.y + 60) / 2
              return (
                <path
                  key={from + '-' + to}
                  role="button"
                  aria-label={label}
                  tabIndex={0}
                  className={related.has(from) && related.has(to) ? 'td-highlight' : ''}
                  markerEnd="url(#td-arrow)"
                  d={
                    'M' +
                    (a.x + 80) +
                    ' ' +
                    (a.y + 60) +
                    ' C' +
                    (a.x + 80) +
                    ' ' +
                    mid +
                    ' ' +
                    (b.x + 80) +
                    ' ' +
                    mid +
                    ' ' +
                    (b.x + 80) +
                    ' ' +
                    b.y
                  }
                  onClick={remove}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter') remove()
                  }}
                >
                  <title>{label}</title>
                </path>
              )
            })}
          </svg>
          {shown.map((t) => {
            const p = position.get(t.id)
            if (!p) return null
            return (
              <button
                key={t.id}
                className={t.id === (first || selected) ? 'on' : related.has(t.id) ? 'td-highlight' : ''}
                style={{ left: p.x, top: p.y }}
                onClick={() => tap(t)}
                title={t.title}
              >
                <strong>{t.title}</strong>
                <small>{t.abandoned ? '已放弃' : t.done ? '已完成' : waitFor(t, all) || '可做'}</small>
              </button>
            )
          })}
        </div>
      </div>
    </div>
  )
}
