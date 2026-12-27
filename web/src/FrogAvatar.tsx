import { memo, useState } from 'react'
import artwork from '../../contracts/avatar/frog.json'
import './frogAvatar.css'

export type FrogLook = { color: number; face: number; outfit: number; accessory: number }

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
}: {
  look: FrogLook
  size?: number
  animate?: boolean
}) {
  const [gesture, setGesture] = useState(0)
  const style = { width: size, height: size }
  const drawing = <FrogDrawing {...look} />
  if (!animate)
    return (
      <span className="frog-avatar" style={style} aria-hidden="true">
        {drawing}
      </span>
    )
  return (
    <button
      type="button"
      className="frog-avatar"
      data-gesture={gesture}
      style={style}
      aria-label="和奶蛙打招呼"
      title="点点奶蛙"
      onClick={() => setGesture((n) => (n % 3) + 1)}
    >
      {drawing}
    </button>
  )
}
