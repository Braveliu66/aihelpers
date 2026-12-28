import { useRef, useState } from 'react'
import { ImagePlus } from 'lucide-react'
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

export function TradeBubble({ name, mine, text, photo, time }: {
  name: string; mine?: boolean; text: string; photo?: string; time?: string
}) {
  const viewer = useRef<HTMLDialogElement>(null)
  const src = photo && 'data:image/jpeg;base64,' + photo
  return (
    <div className={'trade-row' + (mine ? ' own' : '')}>
      <span className="trade-avatar" title={name} aria-label={mine ? '我' : name}>{Array.from(name.trim())[0] || (mine ? '我' : '对')}</span>
      <div className="trade-content">
        {src ? <>
          <button className="trade-thumbnail" onClick={() => viewer.current?.showModal()} aria-label="查看聊天图片">
            <img src={src} alt="聊天图片" />
          </button>
          <dialog className="trade-viewer" ref={viewer} aria-label="聊天图片" onClick={() => viewer.current?.close()}>
            <img src={src} alt="聊天图片大图" />
            <button type="button">关闭</button>
          </dialog>
        </> : <div className="trade-text">{text}</div>}
        {time && <time>{time}</time>}
      </div>
    </div>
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
