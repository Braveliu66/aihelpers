import { useEffect, useId, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { Check, Dices, RotateCcw, Shirt, X } from 'lucide-react'
import { FrogAvatar, type FrogLook } from './FrogAvatar'
import { useLocal } from './shared'
import './frog.css'

const classic = { color: 0, face: 0, outfit: 0, accessory: 0 }
const initial: FrogLook = { ...classic, style: 'solo', solo: 0, duo: 0 }
const styles = [['solo','单人款'], ['duo','双人款'], ['classic','经典款']] as const
const decorations = ['原样', '星光', '爱心']
const colors = ['#BADC68', '#85CED1', '#FFAFAC', '#C6B1F3', '#FFD66D', '#94BFF4']
const choices = [
  ['color', '颜色', ['草芽绿', '水漾蓝', '蜜桃粉', '香芋紫', '柠檬黄', '海盐蓝']],
  ['face', '表情', ['微笑', '开心', '眨眼', '专注']],
  ['outfit', '服装', ['经典', '水手服', '连帽衫', '背带裤']],
  ['accessory', '配件', ['无', '小芽', '贝雷帽', '圆眼镜', '星星发卡']],
] as const

export function useFrogLook() {
  const [look, save] = useLocal<FrogLook>('frog-look', initial)
  // Saved looks without a style predate the two yellow variants.
  return [look.style ? look : { ...initial, ...look, style: 'classic' as const }, save] as const
}

type Props = {
  look: FrogLook
  save: (look: FrogLook) => void
  compact?: boolean
}

export function FrogEditor({ look, save, compact }: Props) {
  const [draft, change] = useState<FrogLook>()
  const [error, warn] = useState('')
  const dialog = useRef<HTMLDialogElement>(null)
  const title = useId()
  const visible = !!draft
  const decoration = draft && draft.style !== 'classic' ? draft[draft.style] : 0
  useEffect(() => {
    if (!visible) return
    const box = dialog.current!
    box.showModal()
    return () => box.close()
  }, [visible])
  function shuffle() {
    if (!draft) return
    const next = { ...draft }
    if (draft.style !== 'classic') {
      const index = (draft[draft.style] + 1 + Math.floor(Math.random() * 2)) % decorations.length
      change({ ...draft, [draft.style]: index })
      return
    }
    for (const [key, , items] of choices) next[key] = Math.floor(Math.random() * items.length)
    if (choices.every(([key]) => next[key] === draft[key]))
      next.color = (next.color + 1) % colors.length
    change(next)
  }
  function close() {
    change(undefined)
    warn('')
  }
  return (
    <>
      <button
        type="button"
        aria-label="装扮奶蛙"
        title="装扮奶蛙"
        className={compact ? 'frog-open' : 'btn frog-open'}
        aria-haspopup="dialog"
        onClick={() => change(look)}
      >
        <Shirt size={17} />
        {!compact && '装扮奶蛙'}
      </button>
      {draft &&
        createPortal(
          <dialog
            className="frog-closet"
            aria-labelledby={title}
            ref={dialog}
            onCancel={close}
            onClick={(event) => {
              if (event.target === event.currentTarget) close()
            }}
          >
            <header>
              <h2 id={title}>装扮奶蛙</h2>
              <button type="button" aria-label="关闭装扮" onClick={close}>
                <X size={20} />
              </button>
            </header>
            <div className="frog-body">
              <section className="frog-preview">
                <FrogAvatar look={draft} size={154} animate={true} />
                <small>点点奶蛙，和它打个招呼</small>
                <button type="button" onClick={shuffle}>
                  <Dices size={17} />
                  随机搭配
                </button>
              </section>
              <section className="frog-options">
                <fieldset>
                  <legend>形象</legend>
                  <div className="frog-options-row">
                    {styles.map(([style, label]) => (
                      <button key={style} type="button" aria-pressed={draft.style === style}
                        onClick={() => change({ ...draft, style })}>{label}</button>
                    ))}
                  </div>
                </fieldset>
                {draft.style !== 'classic' ? (
                  <fieldset>
                    <legend>点缀</legend>
                    <div className="frog-options-row">
                      {decorations.map((label, index) => (
                        <button key={label} type="button" aria-pressed={decoration === index}
                          onClick={() => change({ ...draft, [draft.style]: index })}>{label}</button>
                      ))}
                    </div>
                  </fieldset>
                ) : choices.map(([key, label, items]) => (
                  <fieldset key={key}>
                    <legend>
                      {label}
                      {key === 'color' && <small>{items[draft[key]]}</small>}
                    </legend>
                    <div className={key === 'color' ? 'frog-swatches' : 'frog-options-row'}>
                      {items.map((item, index) => (
                        <button
                          type="button"
                          key={item}
                          title={item}
                          aria-label={item}
                          aria-pressed={draft[key] === index}
                          onClick={() => change({ ...draft, [key]: index })}
                        >
                          {key === 'color' ? (
                            <span style={{ background: colors[index] }}>
                              {draft.color === index && <Check size={17} />}
                            </span>
                          ) : (
                            item
                          )}
                        </button>
                      ))}
                    </div>
                  </fieldset>
                ))}
              </section>
            </div>
            {error && <p role="alert">{error}</p>}
            <footer>
              <button type="button" onClick={() => change(
                draft.style === 'classic' ? { ...draft, ...classic } : { ...draft, [draft.style]: 0 }
              )}>
                <RotateCcw size={15} />
                恢复默认
              </button>
              <button type="button" className="btn" onClick={close}>
                取消
              </button>
              <button
                type="button"
                className="btn primary"
                onClick={() => {
                  try {
                    save(draft)
                    close()
                  } catch {
                    warn('未能保存装扮，请检查浏览器存储空间后重试。')
                  }
                }}
              >
                保存装扮
              </button>
            </footer>
          </dialog>,
          document.querySelector('.app') ?? document.body,
        )}
    </>
  )
}
