import { memo, useState } from 'react'
import solo from '../../Android/app/src/main/res/drawable-nodpi/yellow_solo.png'
import duo from '../../Android/app/src/main/res/drawable-nodpi/yellow_duo.png'
import artwork from '../../contracts/avatar/frog.json'
import './frogAvatar.css'

export type FrogLook = {
  color: number; face: number; outfit: number; accessory: number
  style: 'solo' | 'duo' | 'classic'; solo: number; duo: number
}
export type Scene = 'idle' | 'advice' | 'focus' | 'reply' | 'thinking' | 'listen' | 'explain' | 'celebrate' | 'rest'
export function replyScene(question: string): Scene {
  if (/听我说|听我讲|想倾诉|别给建议|只想聊聊/.test(question)) return 'listen'
  if (/想休息|要休息|歇一会|晚安/.test(question)) return 'rest'
  if (/讲解|解释一下|怎么解|教教我|怎么做这道题/.test(question)) return 'explain'
  if (/^我(完成|做完)了/.test(question) && !/[吗？?]/.test(question)) return 'celebrate'
  return 'reply'
}
const star = 'M0,-19 Q3,-3 16,0 Q3,3 0,19 Q-3,3 -16,0 Q-3,-3 0,-19Z'
const heart = 'M0,14 C-34,-6 -10,-26 0,-11 C10,-26 34,-6 0,14Z'

function visible(name: string, look: FrogLook) {
  if (name === 'leftEye') return look.face !== 1
  if (name === 'rightEye') return look.face !== 1 && look.face !== 2
  if (/^face[0-3]$/.test(name)) return name === 'face' + look.face
  if (/^outfit[0-3]$/.test(name)) return name === 'outfit' + look.outfit
  if (/^accessory[1-4]$/.test(name)) return name === 'accessory' + look.accessory
  return true
}

// Keep the painted paths mounted across chat updates and gestures.
const FrogDrawing = memo(function FrogDrawing(look: FrogLook) {
  if (look.style !== 'classic') {
    const decoration = look[look.style]
    return (
      <svg className="frog-yellow" viewBox="0 0 240 240" aria-hidden="true" focusable="false">
        <g className="frog-gesture">
          <g className="frog-breath">
            <image href={look.style === 'duo' ? duo : solo} width={240} height={240} />
            {decoration > 0 && (
              <path transform="translate(48,19)" fill={decoration === 1 ? '#168b9b' : '#e55877'}
                d={decoration === 1 ? star : heart} />
            )}
          </g>
        </g>
      </svg>
    )
  }
  const [base, shade, light] = artwork.palettes[look.color] ?? artwork.palettes[0]
  const fills: Record<string, string> = { base, shade, light }
  const paint = ({ name, paths }: (typeof artwork.layers)[number]) => (
    <g key={name} data-part={name}>
      {paths.map(([color, d], index) => (
        <path key={index} fill={fills[color] ?? color} d={d} />
      ))}
    </g>
  )
  const layers = artwork.layers.filter(({ name }) => visible(name, look))
  const shadow = layers.findIndex(({ name }) => name === 'shadow')
  const moving = (parts: typeof layers) => parts.length > 0 && (
    <g className="frog-gesture">
      <g className="frog-breath">{parts.map(paint)}</g>
    </g>
  )
  return (
    <svg viewBox="0 0 240 240" aria-hidden="true" focusable="false">
      {shadow > 0 && moving(layers.slice(0, shadow))}
      {shadow >= 0 && paint(layers[shadow])}
      {moving(layers.slice(shadow + 1))}
    </svg>
  )
})

export function FrogAvatar({
  look,
  size = 100,
  animate = true,
  scene = 'idle',
}: {
  look: FrogLook
  size?: number
  animate?: boolean
  scene?: Scene
}) {
  const [gesture, setGesture] = useState(0)
  const style = { width: size, height: size }
  const drawing = (
    <>
      <FrogDrawing {...look} />
      {scene !== 'idle' && scene !== 'focus' && scene !== 'reply' && (
        <svg className="frog-signal" viewBox="0 0 240 240" fill="#126b80" aria-hidden="true">
          <g transform="translate(200,32)">
            {scene === 'advice' && <path d={star} />}
            {scene === 'thinking' && [-16, 0, 16].map(x => <circle key={x} cx={x} r="6" />)}
            {scene === 'listen' && <path d={heart} fill="#e55877" />}
            {scene === 'explain' && <path d="M-8,7 C-32,-22 32,-22 8,7Z M-7,11 H7 V16 H-7Z" />}
            {scene === 'rest' && <path d="M10,-15 A18,18 0 1,0 16,8 A15,15 0 0,1 10,-15Z" />}
            {scene === 'celebrate' && <g fill="#e79019">
              <path d={star} />
              <path transform="translate(-28,-11) scale(.6)" d={star} />
            </g>}
          </g>
        </svg>
      )}
    </>
  )
  if (!animate || scene === 'focus')
    return (
      <span className="frog-avatar" data-scene={scene} style={style} aria-hidden="true">
        {drawing}
      </span>
    )
  return (
    <button
      type="button"
      className="frog-avatar"
      data-gesture={gesture}
      data-scene={scene}
      style={style}
      aria-label="和奶蛙打招呼"
      title="点点奶蛙"
      onClick={() => setGesture((n) => (n % 3) + 1)}
    >
      {drawing}
    </button>
  )
}
