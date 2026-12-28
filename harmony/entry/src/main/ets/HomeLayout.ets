export const homeLibrary = ['今日课程','重要事情','待办清单','考试倒计时','目标与规划','番茄专注','学习统计',
  '每日复盘','奶蛙','AI 日报','消息中心','校园订阅','快捷入口']

export function homeName(name:string):string {
  if (name === '今日课程') return '今日课表'
  if (name === '待办清单') return '接下来'
  return name === '奶蛙' ? '奶蛙助手' : name
}

export function homeTarget(name:string):string {
  switch (name) {
    case '今日课程': return '课程表'
    case '考试倒计时': return '考试安排'
    case '奶蛙': return '聊一聊'
    case '学习统计': return '数据统计'
    case '校园订阅':
    case '消息中心': return '消息通知'
    default: return name
  }
}

export interface HomePlan { order:string[]; small:string[]; links:string[] }

export function decodeLayout(raw:string,options:string[]):HomePlan {
  const plan = JSON.parse(raw) as HomePlan
  if (!Array.isArray(plan.order) || !Array.isArray(plan.small) || !Array.isArray(plan.links)) throw new Error('layout')
  const links = Array.from(new Set(plan.links.filter((k:string) => options.includes(k)))).slice(0,4)
  const order = Array.from(new Set(plan.order.filter((k:string) => homeLibrary.includes(k) && (k !== '快捷入口' || links.length > 0))))
  return {order:order,small:order.filter((k:string) => plan.small.includes(k)),links:links}
}

// 仅日期核实且全天无课时临时替换，不改写用户保存的顺序或宽度。
export function dayOff(order:string[],small:string[],count:number,advice:boolean):HomePlan {
  const course = order.indexOf('今日课程')
  if (course < 0 || count !== 0) return {order:order,small:small,links:[]}
  const next = ['重要事情',advice ? '奶蛙' : '', '待办清单'].find((k:string) => order.includes(k)) ?? ''
  const list = order.filter((k:string) => k !== '今日课程')
  const widths = small.filter((k:string) => k !== '今日课程')
  if (order.indexOf(next) <= course) return {order:list,small:widths,links:[]}
  list.splice(list.indexOf(next),1)
  list.splice(course,0,next)
  const compact = widths.filter((k:string) => k !== next)
  if (small.includes('今日课程')) compact.push(next)
  return {order:list,small:compact,links:[]}
}

export function splitHome(width:number,scale:number):boolean {
  return width >= 300 && scale < 1.35
}

export function displayRows(order:string[],small:string[],split:boolean,pairEmpty:boolean):string[][] {
  if (!split) return order.map((k:string) => [k])
  const pair = pairEmpty ? order.filter((k:string) => k === '待办清单' || k === '目标与规划') : []
  const rows:string[][] = []
  let gap = -1
  for (const k of order) {
    if (pair.length === 2 && pair.includes(k)) {
      if (k === pair[0]) rows.push(pair)
    } else if (!small.includes(k)) rows.push([k])
    else if (gap < 0) { gap = rows.length; rows.push([k]) }
    else { rows[gap].push(k); gap = -1 }
  }
  return rows
}

export function flattenHome(rows:string[][]):string[] {
  return rows.reduce((all:string[],row:string[]) => all.concat(row),new Array<string>())
}

export function dropHome(order:string[],small:string[],from:string,to:string):string[] {
  if (from === to || !order.includes(from) || !order.includes(to)) return order
  const rows = displayRows(order,small,true,false)
  if (!small.includes(from) || !small.includes(to)) {
    const src = rows.findIndex((row:string[]) => row.includes(from))
    const dst = rows.findIndex((row:string[]) => row.includes(to))
    rows.splice(dst,0,rows.splice(src,1)[0])
    return flattenHome(rows)
  }
  const list = flattenHome(rows)
  list.splice(list.indexOf(to),0,list.splice(list.indexOf(from),1)[0])
  return flattenHome(displayRows(list,small,true,false))
}

export interface CardRect { x:number; y:number; w:number; h:number }

export function nearestCard(order:string[],bounds:Record<string,CardRect>,x:number,y:number):string {
  let best = Infinity
  let target = ''
  for (const id of order) {
    const box = bounds[id]
    if (!box) continue
    const dx = Math.max(0,box.x-x,x-box.x-box.w)
    const dy = Math.max(0,box.y-y,y-box.y-box.h)
    const distance = dx*dx+dy*dy
    if (distance < best) { best = distance; target = id }
  }
  return target
}

interface CourseFocus { row:string; badge:string }

export function courseFocus(lessons:string[],minutes:number):CourseFocus {
  let row = ''
  let first = Infinity
  for (const value of lessons) {
    const range = (value.split('|')[1] ?? '').match(/^(\d{1,2}):(\d\d)\s*[–—-]\s*(\d{1,2}):(\d\d)/)
    if (!range) return {row:lessons[0],badge:'今日课表'}
    const start = Number(range[1])*60+Number(range[2])
    const end = Number(range[3])*60+Number(range[4])
    if (minutes < end && start < first) { first = start; row = value }
  }
  return {row:row,badge:!row ? '今日课表' : minutes >= first ? '正在上课' : '下一节课'}
}
export interface Highlight {
  key:string
  title:string
  subtitle:string
  page:string
  param:string
  due:number
  changed:number
}

export function visibleHighlights(items:Highlight[],hidden:string[],school:boolean,gradesHidden:boolean,now:number):Highlight[] {
  const seen = new Set(hidden)
  return items.filter((item:Highlight) => {
    if (seen.has(item.key) || (item.due > 0 && item.due <= now)) return false
    if (item.page !== '资讯正文' && (!school || (gradesHidden && item.page === '查成绩'))) return false
    seen.add(item.key)
    return true
  })
}

export function hiddenKeys(keys:string[],id:string,hide:boolean):string[] {
  const rest = keys.filter((k:string) => k !== id)
  return hide ? rest.concat([id]) : rest
}
export function homeRowsForDay(order:string[],small:string[],split:boolean,empty:boolean,count:number,advice:boolean,manual:boolean):string[][] {
  const plan = dayOff(order,small,count,advice)
  // 无课日可以换首卡，但用户指定过的宽度始终跟随原卡。
  return displayRows(plan.order,manual ? small : plan.small,split,empty && !manual)
}

export type DropZone = 'move' | 'left' | 'right' | 'before' | 'after'

export function homeDropZone(box:CardRect,x:number,y:number,split:boolean):DropZone {
  if (y < box.y+box.h*0.22) return 'before'
  if (y > box.y+box.h*0.78) return 'after'
  if (split && x < box.x+box.w/3) return 'left'
  if (split && x > box.x+box.w*2/3) return 'right'
  return 'move'
}

export interface Placement { order:string[]; small:string[] }

export function placeHome(order:string[],small:string[],from:string,to:string,zone:DropZone):Placement {
  const detach = zone === 'before' || zone === 'after'
  if (!order.includes(from) || !order.includes(to) || (from === to && (!detach || !small.includes(from)))) {
    return {order:order,small:small}
  }
  if (zone === 'move') return {order:dropHome(order,small,from,to),small:small}
  const pair = zone === 'left' || zone === 'right'
  const rows = displayRows(order,small,true,false)
  const next:string[][] = []
  for (const row of rows) {
    const rest = row.filter((k:string) => k !== from && (!pair || k !== to))
    if (row.includes(to)) {
      if (pair) {
        next.push(zone === 'left' ? [from,to] : [to,from])
      } else if (zone === 'before') next.push([from])
    }
    if (rest.length) next.push(rest)
    if (row.includes(to) && zone === 'after') next.push([from])
  }
  // 直接放置时锁定新组合。被拆开的旧搭档回到整行，避免抢走刚放下的卡片。
  return {order:flattenHome(next),small:flattenHome(next.filter((r:string[]) => r.length === 2))}
}
