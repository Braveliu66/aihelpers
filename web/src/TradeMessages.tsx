import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { ArrowDown, Copy, ImagePlus, Reply, Undo2, Flag } from 'lucide-react'
import { canRecall } from './teamRules'
import { imageUrl } from './client'
import './trade-messages.css'

// Chat and community posts use 512 KiB. Drawing on canvas removes original metadata.
export async function jpeg(file: File, kib = 512) {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type))
    throw Error('仅支持 JPG、PNG 和 WebP 图片')
  const img = await createImageBitmap(file)
  try {
    const canvas = document.createElement('canvas')
    for (const max of kib === 128 ? [480, 320, 240] : [1440, 1024, 720]) {
      const scale = Math.min(1, max / Math.max(img.width, img.height))
      canvas.width = Math.max(1, Math.round(img.width * scale))
      canvas.height = Math.max(1, Math.round(img.height * scale))
      const ctx = canvas.getContext('2d')
      if (!ctx) break
      ctx.fillStyle = '#ffffff'
      ctx.fillRect(0, 0, canvas.width, canvas.height)
      ctx.drawImage(img, 0, 0, canvas.width, canvas.height)
      const result = canvas.toDataURL('image/jpeg', 0.84).split(',')[1]
      if (result && result.length <= Math.ceil(kib * 1024 / 3) * 4) return result
    }
    throw Error('图片过大，请换一张图片')
  } finally {
    img.close()
  }
}

export function ChatLog({ last, children, onFollow }: {
  last?: string | number; children: ReactNode; onFollow?: (atEnd: boolean) => void
}) {
  const log = useRef<HTMLDivElement>(null)
  const follow = useRef(true)
  const [below, badge] = useState(false)
  useLayoutEffect(() => { onFollow?.(follow.current) }, [onFollow])
  useLayoutEffect(() => {
    const el = log.current!
    if (follow.current) el.scrollTop = el.scrollHeight
    else if (last) badge(true)
  }, [last])
  useLayoutEffect(() => {
    const el = log.current!
    const room = el.closest<HTMLElement>('.team-room,.market-layout,.friend-chat')
    const view = window.visualViewport
    if (!room || !view) return
    // Some mobile keyboards shrink the visual viewport without changing CSS viewport units.
    const resize = () => {
      if (view.scale === 1 && view.height + 80 < innerHeight) {
        const available = view.height + view.offsetTop - room.getBoundingClientRect().top - 6
        room.style.setProperty('--chat-available', Math.max(160, available) + 'px')
      } else room.style.removeProperty('--chat-available')
      if (follow.current) el.scrollTop = el.scrollHeight
    }
    resize()
    view.addEventListener('resize', resize)
    view.addEventListener('scroll', resize)
    return () => {
      room.style.removeProperty('--chat-available')
      view.removeEventListener('resize', resize)
      view.removeEventListener('scroll', resize)
    }
  }, [])
  return <div className="chat-window">
    <div ref={log} className="ll-log" role="log" onScroll={e => {
      const el = e.currentTarget
      const atEnd = el.scrollHeight - el.scrollTop - el.clientHeight < 42
      if (atEnd !== follow.current) onFollow?.(atEnd)
      follow.current = atEnd
      if (follow.current) badge(false)
    }}>{children}</div>
    {below && <button className="btn chat-jump" onClick={() => {
      const el = log.current!
      el.scrollTop = el.scrollHeight
    }}><ArrowDown size={16}/> 有新消息</button>}
  </div>
}

export function Avatar({ name, version }: { name: string; version?: string }) {
  const [src, set] = useState('')
  useEffect(() => {
    set('')
    if (!version) return
    let alive = true, uri = ''
    void imageUrl('/avatars/' + encodeURIComponent(version)).then(value => {
      if (alive) set(uri = value)
      else URL.revokeObjectURL(value)
    }).catch(() => {})
    return () => {
      alive = false
      if (uri) URL.revokeObjectURL(uri)
    }
  }, [version])
  return <span className="trade-avatar" title={name} aria-label={name}>
    {src ? <img src={src} alt=""/> : Array.from(name.trim())[0] || '同'}
  </span>
}

export function TradeBubble({ name, mine, text, photo, time, at, recalled, group, creator, version, quote, continued,
  onReply, onRecall, onReport, toast }: {
  name: string; mine?: boolean; text: string; photo?: string; time?: string; at?: number
  recalled?: boolean; group?: boolean; creator?: boolean; version?: string; quote?: string; continued?: boolean
  onReply?: () => void; onRecall?: () => void; onReport?: () => void; toast?: (msg: string) => void
}) {
  const viewer = useRef<HTMLDialogElement>(null)
  const trigger = useRef<HTMLDivElement>(null)
  const menu = useRef<HTMLDivElement>(null)
  const timer = useRef(0)
  const [opened, open] = useState(false)
  const src = photo && 'data:image/jpeg;base64,' + photo
  const stop = () => window.clearTimeout(timer.current)
  useEffect(() => stop, [])
  useLayoutEffect(() => {
    const bar = menu.current, el = trigger.current
    if (!opened || !bar || !el) return
    const rect = el.getBoundingClientRect()
    bar.style.left = Math.max(6, Math.min(innerWidth - bar.offsetWidth - 6, rect.left + (rect.width - bar.offsetWidth) / 2)) + 'px'
    bar.style.top = Math.max(6, Math.min(innerHeight - bar.offsetHeight - 6,
      rect.top > bar.offsetHeight + 12 ? rect.top - bar.offsetHeight - 8 : rect.bottom + 8)) + 'px'
    bar.querySelector('button')?.focus({ preventScroll: true })
    const close = () => open(false)
    const outside = (e: Event) => { if (!bar.contains(e.target as Node)) close() }
    const escape = (e: KeyboardEvent) => { if (e.key === 'Escape') { close(); el.focus({ preventScroll: true }) } }
    document.addEventListener('pointerdown', outside)
    document.addEventListener('keydown', escape)
    window.addEventListener('scroll', close, true)
    window.addEventListener('resize', close)
    return () => {
      document.removeEventListener('pointerdown', outside)
      document.removeEventListener('keydown', escape)
      window.removeEventListener('scroll', close, true)
      window.removeEventListener('resize', close)
    }
  }, [opened, recalled])
  if (recalled) return <div className="chat-stamp">{mine ? '你' : name}撤回了一条消息</div>
  return (
    <>
    {time && <time className="chat-stamp">{time}</time>}
    <div className={'trade-row' + (mine ? ' own' : '')}>
      {continued ? <span className="trade-spacer"/> : <Avatar name={name} version={version}/>}
      <div className="trade-content">
        {group && !continued && <div className="chat-by">{name}{creator && <span>发起者</span>}</div>}
        <div ref={trigger} tabIndex={0} className="chat-bubble" aria-haspopup="menu" aria-expanded={opened}
          onContextMenu={e => { e.preventDefault(); stop(); open(true) }}
          onPointerDown={e => { if (e.button === 0) timer.current = window.setTimeout(() => open(true), 480) }}
          onPointerUp={stop} onPointerCancel={stop} onPointerLeave={stop}
          onKeyDown={e => {
            if (e.key === 'ContextMenu' || (e.shiftKey && e.key === 'F10') || (e.target === e.currentTarget && e.key === 'Enter')) {
              e.preventDefault()
              open(true)
            }
          }}>
        {src ? <>
          <button className="trade-thumbnail" onClick={() => !opened && viewer.current?.showModal()} aria-label="查看聊天图片">
            <img src={src} alt="聊天图片" />
          </button>
          <dialog className="trade-viewer" ref={viewer} aria-label="聊天图片" onClick={() => viewer.current?.close()}>
            <img src={src} alt="聊天图片大图" />
            <button type="button">关闭</button>
          </dialog>
        </> : <div className="trade-text">{quote && <blockquote>{quote}</blockquote>}{text}</div>}
        </div>
        {opened && createPortal(<div ref={menu} className="chat-menu" role="menu" aria-label="消息操作" onClick={() => open(false)}>
          {photo ? <button role="menuitem" onClick={() => viewer.current?.showModal()}>查看图片</button>
            : <button role="menuitem" onClick={async () => {
              try { await navigator.clipboard.writeText(text); toast?.('已复制') }
              catch { toast?.('无法访问剪贴板，请手动复制') }
            }}><Copy/>复制</button>}
          {onReply && <button role="menuitem" onClick={onReply}><Reply/>回复</button>}
          {onRecall && at && canRecall(at, Date.now()) && <button role="menuitem" onClick={() => {
            if (confirm('撤回这条消息？对方可能已读。')) onRecall()
          }}><Undo2/>撤回</button>}
          {onReport && <button role="menuitem" onClick={onReport}><Flag/>举报</button>}
        </div>, document.querySelector('.app') || document.body)}
      </div>
    </div>
    </>
  )
}

export function TradePicker({ busy, send, peer }: {
  busy: boolean; send: (photo: string, done: () => void) => void; peer: string
}) {
  const file = useRef<HTMLInputElement>(null)
  const [photo, preview] = useState('')
  const [loading, setLoading] = useState(false)
  const [error, warn] = useState('')
  return (
    <div className="trade-picker">
      <input ref={file} hidden type="file" accept="image/jpeg,image/png,image/webp" onChange={async e => {
        const picked = e.target.files?.[0]
        e.target.value = ''
        if (!picked) return
        setLoading(true)
        warn('')
        try { preview(await jpeg(picked)) }
        catch { warn('图片无法读取或过大，请重新选择') }
        finally { setLoading(false) }
      }} />
      <button type="button" className="btn" disabled={busy || loading} onClick={() => file.current?.click()}>
        <ImagePlus size={17} />{loading ? '处理中' : '图片'}
      </button>
      {error && <small role="alert">{error}</small>}
      {photo && <dialog className="trade-preview" ref={el => { if (el && !el.open) el.showModal() }}
        onCancel={e => { e.preventDefault(); if (!busy) preview('') }}>
        <h3>发给 {peer}</h3>
        <img src={'data:image/jpeg;base64,' + photo} alt="图片预览" />
        <div>
          <button type="button" className="btn" disabled={busy} onClick={() => preview('')}>取消</button>
          <button type="button" className="btn primary" disabled={busy} onClick={() => send(photo, () => preview(''))}>发送图片</button>
        </div>
      </dialog>}
    </div>
  )
}
