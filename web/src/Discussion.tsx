import { useEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { ChevronDown, X } from 'lucide-react'
import { Avatar } from './TradeMessages'
import './discussion.css'

export function Sheet({ title, close, children, full = false }: {
  title: string; close: () => void; children: ReactNode; full?: boolean
}) {
  const dialog = useRef<HTMLDialogElement>(null)
  const drag = useRef(0)
  const [large, expand] = useState(full)
  useEffect(() => {
    const el = dialog.current!
    el.showModal()
    const vp = window.visualViewport
    const resize = () => {
      el.style.height = (vp?.height ?? innerHeight) + 'px'
      el.style.top = (vp?.offsetTop ?? 0) + 'px'
    }
    resize()
    vp?.addEventListener('resize', resize)
    vp?.addEventListener('scroll', resize)
    return () => {
      vp?.removeEventListener('resize', resize)
      vp?.removeEventListener('scroll', resize)
      el.close()
    }
  }, [])
  return createPortal(
    <dialog className="wx-layer" ref={dialog} aria-label={title} onCancel={close}
      onClick={e => { if (e.target === e.currentTarget) close() }}>
      <div className={'wx-sheet' + (large ? ' tall' : '')}>
        <div className="wx-grip" onPointerDown={e => {
          if ((e.target as HTMLElement).closest('button')) return
          drag.current = e.clientY
          e.currentTarget.setPointerCapture(e.pointerId)
        }} onPointerUp={e => {
          if (!e.currentTarget.hasPointerCapture(e.pointerId)) return
          const delta = e.clientY - drag.current
          if (delta < -28) expand(true)
          if (delta > 48) large ? expand(false) : close()
        }}>
          <button onClick={() => expand(!large)}>{large ? '收起' : '展开'}</button>
          <strong>{title}</strong>
          <button aria-label="关闭" onClick={close}><X size={19}/></button>
        </div>
        {children}
      </div>
    </dialog>, document.querySelector('.app') ?? document.body)
}

export type Comment = {
  id: string; parent?: string | null; replyTo?: string | null; author: string; body: string
  created?: number; createdAt?: number; byline?: { avatarVersion?: string }
}

export function Discussion<T extends Comment>({ posts, help, close, actions, children, reply, accepted }: {
  posts: T[]; help: boolean; close: () => void; actions?: (r: T) => ReactNode; children: ReactNode
  reply: (id: string) => void; accepted?: string | null
}) {
  const [expanded, set] = useState<string[]>([])
  const index = new Map(posts.map(r => [r.id, r]))
  const groups = new Map<T,T[]>()
  const form = useRef<HTMLDivElement>(null)
  const parent = (r: T) => index.get(r.parent || r.replyTo || '')
  for (const row of posts) {
    let root = row
    const seen = new Set<T>()
    while (parent(root) && !seen.has(root)) {
      seen.add(root)
      root = parent(root)!
    }
    if (!groups.has(root)) groups.set(root, [])
    if (root !== row) groups.get(root)!.push(row)
  }
  function entry(r: T, nested = false) {
    const time = r.created || r.createdAt
    return <div key={r.id} className={'wx-row' + (nested ? ' child' : '')}>
      <Avatar name={r.author} version={r.byline?.avatarVersion}/>
      <div>
        <small>{r.author} {accepted === r.id && <b>✓ 已采纳</b>}</small>
        <p>{parent(r) && <b>回复 {parent(r)?.author}　</b>}{r.body}</p>
        <div className="wx-meta">
          {time && <time>{new Date(time*1000).toLocaleString('zh-CN',{month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit'})}</time>}
          <button onClick={() => {
            reply(r.id)
            form.current?.querySelector('textarea')?.focus()
          }}>{help && !r.parent ? '追问' : '回复'}</button>
          {actions?.(r)}
        </div>
      </div>
    </div>
  }
  return <Sheet title={(help ? '回答与追问' : '评论') + ' · ' + posts.length} close={close}>
    <div className="wx-list">
      {!posts.length && <p>还没有{help ? '回答' : '评论'}</p>}
      {[...groups].map(([root, replies]) => {
        const open = expanded.includes(root.id)
        return <div key={root.id}>
          {entry(root)}
          {(open ? replies : replies.slice(0,1)).map(r => entry(r,true))}
          {replies.length > 1 && <button className="wx-more" onClick={() =>
            set(open ? expanded.filter(x => x !== root.id) : [...expanded,root.id])}>
            {open ? '收起回复' : '展开另外 ' + (replies.length-1) + ' 条回复'} <ChevronDown size={14}/>
          </button>}
        </div>
      })}
    </div>
    <div className="wx-entry" ref={form}>{children}</div>
  </Sheet>
}
