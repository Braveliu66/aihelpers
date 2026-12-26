import { createContext, useContext, useEffect, useRef, useState, type ReactNode, type PointerEvent } from 'react'
import { createPortal } from 'react-dom'
import { Maximize2, Minimize2, Minus, Plus } from 'lucide-react'
import { useLocal } from './shared'
import './home-placement.css'

export const personal = ['今日课表','个人日程','重要事情','奶蛙助手','今日待办','考试倒计时','快捷入口']
type Plan = { order: string[]; side: string[]; hidden: string[]; resized: string[] }
const Editing = createContext<{
  plan: Plan
  edit: boolean
  active: string
  over: string
  start: (e: PointerEvent<HTMLDivElement>, name: string) => void
  change: (plan: Plan) => void
} | null>(null)
export function useHomePlan() { return useContext(Editing)!.plan }

export function HomePlacement({ names, enabled, children }: { names: string[]; enabled: boolean; children: ReactNode }) {
  const [order, saveOrder] = useLocal('order',names)
  const [side, saveSide] = useLocal('home-side',personal)
  const [hidden, hide] = useLocal<string[]>('hidden',[])
  const [resized, resize] = useLocal<string[]>('home-resized',[])
  const [draft, edit] = useState<Plan>()
  const [active, select] = useState('')
  const [over, hover] = useState('')
  const [adding, add] = useState(false)
  const plan = draft ?? {order,side,hidden,resized}
  const stop = useRef<() => void>(() => {})
  function finish(save = false) {
    stop.current()
    if (save && draft) {
      saveOrder(draft.order)
      saveSide(draft.side)
      hide(draft.hidden)
      resize(draft.resized)
    }
    edit(undefined)
    add(false)
    select('')
  }
  useEffect(() => {
    if (!enabled) finish()
    return () => stop.current()
  }, [enabled])
  function start(e: PointerEvent<HTMLDivElement>, name: string) {
    if (!enabled || !e.isPrimary || e.button !== 0) return
    const tile = e.currentTarget
    const area = tile.parentElement!
    const origin = tile.getBoundingClientRect()
    const pane = tile.closest('main,.rail-body')
    const scrollStart = pane?.scrollTop || 0
    let frame = 0
    const x = e.clientX, y = e.clientY, id = e.pointerId
    let held = false, to = ''
    const hold = () => {
      if (!tile.isConnected) return
      held = true
      tile.setPointerCapture(id)
      select(name)
      edit(plan)
    }
    function move(p: globalThis.PointerEvent) {
      if (p.pointerId !== id) return
      const dx = p.clientX - x, dy = p.clientY - y
      if (!held) { if (Math.hypot(dx,dy) > 9) cleanup(); return }
      cancelAnimationFrame(frame)
      if (pane) {
        const box = pane.getBoundingClientRect()
        const amount = p.clientY < box.top+45 ? -9 : p.clientY > box.bottom-45 ? 9 : 0
        if (amount) frame = requestAnimationFrame(() => {
          const before = pane.scrollTop
          pane.scrollTop += amount
          if (before !== pane.scrollTop) move(p)
        })
      }
      const offset = (pane?.scrollTop || 0) - scrollStart
      let nearest = Infinity
      to = ''
      for (const c of area.children) {
        if (!(c instanceof HTMLElement) || !c.dataset.tile) continue
        const r = c === tile ? origin : c.getBoundingClientRect()
        const y = p.clientY + (c === tile ? offset : 0)
        const distance = Math.hypot(Math.max(0,r.left - p.clientX,p.clientX - r.right),
          Math.max(0,r.top - y,y - r.bottom))
        if (distance < nearest) { nearest = distance; to = c.dataset.tile }
      }
      if (to === name) to = ''
      hover(to)
      tile.style.translate = dx+'px '+(dy + offset)+'px'
      tile.classList.add('lifting')
    }
    function end(p: globalThis.PointerEvent) {
      if (p.pointerId !== id) return
      cleanup()
      if (!held || !to || p.type !== 'pointerup') return
      const group = personal.includes(name) ? 'side' : 'order'
      const next = [...plan[group]]
      const index = next.indexOf(to)
      if (index < 0 || !next.includes(name)) return
      next.splice(index,0,...next.splice(next.indexOf(name),1))
      edit({...plan,[group]:next})
    }
    function prevent(e: TouchEvent) { if (held && e.cancelable) e.preventDefault() }
    function cleanup() {
      clearTimeout(timer)
      cancelAnimationFrame(frame)
      window.removeEventListener('pointermove',move)
      window.removeEventListener('pointerup',end)
      window.removeEventListener('pointercancel',end)
      window.removeEventListener('touchmove',prevent)
      tile.style.translate = ''
      tile.classList.remove('lifting')
      hover('')
      stop.current = () => {}
    }
    stop.current()
    stop.current = cleanup
    const timer = window.setTimeout(hold,450)
    if (draft) { clearTimeout(timer); hold() }
    window.addEventListener('pointermove',move)
    window.addEventListener('pointerup',end)
    window.addEventListener('pointercancel',end)
    window.addEventListener('touchmove',prevent,{passive:false})
  }
  const removed = [...names,...personal].filter(n=>plan.hidden.includes(n))
  return <Editing.Provider value={{plan,edit:!!draft,active,over,start,change:edit}}>
    {children}
    {draft && createPortal(<div className="home-edit-bar" onKeyDown={e=>{if(e.key==='Escape') finish()}}>
      {adding && <div className="home-add-list">
        <strong>添加卡片</strong>
        {removed.map(n=><button className="btn" key={n} onClick={()=>{
          edit({...plan,hidden:plan.hidden.filter(x=>x!==n)})
          select(n)
          add(false)
        }}>{n}<Plus size={15}/></button>)}
        {!removed.length && <small>所有卡片都已添加</small>}
      </div>}
      <button className="ghost" onClick={()=>finish()}>取消</button>
      <button className="btn" onClick={()=>add(!adding)}><Plus size={15}/>添加卡片</button>
      <button className="btn primary" onClick={()=>finish(true)}>完成</button>
    </div>,document.querySelector('.app')!)}
  </Editing.Provider>
}

export function HomeTile({name,children}: { name: string; children: ReactNode }) {
  const {plan,edit,active,over,start,change} = useContext(Editing)!
  const side = personal.includes(name)
  const changed = plan.resized.includes(name)
  const small = side ? changed : !changed
  if (plan.hidden.includes(name)) return null
  return <div data-tile={name} style={{order:(side ? plan.side : plan.order).indexOf(name)}}
    className={['home-tile',edit?'arranging':'',active===name?'picked':'',over===name?'landing':'',changed?'resized':''].join(' ')}
    onPointerDown={e=>start(e,name)}
    onContextMenu={e=>{if (edit) e.preventDefault()}}
    onClickCapture={e=>{ if(edit && !(e.target as Element).closest('.tile-handle')) { e.preventDefault(); e.stopPropagation() } }}>
    <div className="tile-content" inert={edit}>{children}</div>
    {edit && <>
      <button className="tile-handle remove" aria-label={'移除'+name} onPointerDown={e=>e.stopPropagation()}
        onClick={()=>change({...plan,hidden:[...plan.hidden,name]})}><Minus size={16}/></button>
      <button className="tile-handle resize" aria-label={(small?'放大':'缩小')+name} onPointerDown={e=>e.stopPropagation()}
        onClick={()=>change({...plan,resized:changed ? plan.resized.filter(x=>x!==name):[...plan.resized,name]})}>
        {small?<Maximize2 size={15}/>:<Minimize2 size={15}/>}</button>
    </>}
  </div>
}
