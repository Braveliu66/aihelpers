import { InboxRow, messageCategory, inboxTypes, showMessages } from './InboxModel'
import { TaskDoc } from './TaskData'

type KeyOf = (v:string) => string

export class InboxPrefs {
  enabled: string[] = ['ai','exam','grade','market','friend']
  exam: number[] = [10080,1440,120]
  course: number[] = [15]
  task: number[] = [30]
  night: boolean = false
  start: number = 1320
  end: number = 420
  inClass: boolean = false
  focus: boolean = true
  urgent: boolean = false
}

export class InboxBook {
  rows: InboxRow[] = []
  previous: number = 0
  known: string[] = []
  posted: string[] = []
  versions: Record<string,number> = {}
  initialized: boolean = false
  scores: string = ''
  schedule: string = ''
  daily: string = ''
  expiry: number = 0
}

export function parseLeads(raw:string): number[] | undefined {
  const parts = raw.replace(/，/g,',').split(',').map((v:string) => v.trim())
  if (parts.some((v:string) => !/^\d+$/.test(v) || Number(v) > 2147483647)) return undefined
  return Array.from(new Set(parts.map((v:string) => Number(v)))).sort((a:number,b:number) => b-a)
}

export function quietWindow(now:number,start:number,end:number): boolean {
  return start <= end ? now >= start && now < end : now >= start || now < end
}

export function isMuted(p:InboxPrefs,now:number,occupied:boolean,focus:boolean,important:boolean):boolean {
  if (important && p.urgent) return false
  const date = new Date(now)
  return (p.night && quietWindow(date.getHours()*60+date.getMinutes(),p.start,p.end)) ||
    (p.inClass && occupied) || (p.focus && focus)
}

export interface Alarm {
  key: string
  title: string
  type: string
  at: number
  end: number
  leads: number[]
}

export function taskAlarms(docs:TaskDoc[],prefs:InboxPrefs):Alarm[] {
  const items:Alarm[] = []
  for (const d of docs) {
    if (d.kind === 'folder' || d.done || d.removed || d.abandoned || d.paused || !d.deadline) continue
    const leads = d.alerts ?? Array.from(new Set(prefs.task.concat([0])))
    const at = Date.parse(d.deadline.length === 10 ? d.deadline+'T23:59:00' : d.deadline+':00')
    if (leads.length && Number.isFinite(at)) items.push({type:'task',key:'task:'+d.id+':'+at,title:d.title,at:at,end:0,leads:leads})
  }
  return items
}

export function reminder(type:string,id:string,title:string,body:string,time:number,digest:KeyOf,target:string=''): InboxRow {
  return {id:id,key:digest(type+'/'+id),type:type,title:title,body:body,created:time,admin:false,label:inboxTypes[type],
    read:false,receipt:false,favorite:false,local:true,target:target,important:type === 'exam'}
}

// 系统只接收提醒时间，同一分钟的多条消息共用一次提示。
export function alarmTimes(alarms:Alarm[],p:InboxPrefs,now:number,expires:number,focusUntil:number):number[] {
  const times = new Set<number>()
  const busy = alarms.filter((item:Alarm) => item.end > item.at)
  for (const a of alarms) {
    if (!p.enabled.includes(a.type)) continue
    for (const lead of a.leads) {
      const due = a.at-lead*60000
      if (!Number.isSafeInteger(due) || due <= now || due >= expires) continue
      const occupied = p.inClass && busy.some((item:Alarm) => due >= item.at && due < item.end)
      if (!isMuted(p,due,occupied,due < focusUntil,a.type === 'exam')) times.add(due)
    }
  }
  return Array.from(times).sort((a:number,b:number) => a-b)
}

export function checkAlarms(book:InboxBook,alarms:Alarm[],now:number,digest:KeyOf,scheduled:number[]=[]):Set<string> {
  const delegated = new Set<string>()
  const known = new Set(book.known)
  const posted = new Set(book.posted)
  const active: string[] = []
  const conflicts = new Set<string>()
  const nextPosted:string[] = []
  const busy = alarms.filter((item:Alarm) => item.end > item.at)
  for (const a of alarms) {
    const key = a.key
    const conflict = 'conflict:'+key
    if (a.type === 'task' && a.at > now && busy.some((item:Alarm) => a.at >= item.at && a.at < item.end)) {
      conflicts.add(conflict)
      nextPosted.push(conflict)
      if (!posted.has(conflict)) book.rows.push(reminder('task',conflict,'待办截止时间与课程或考试冲突',
        '「'+a.title+'」请预留完成时间，原计划未调整。',now,digest))
    }
    const last = known.has(key) ? book.previous : now
    const crossed = a.leads.filter((lead:number) => {
      const due = a.at-lead*60000
      return due > last && due <= now && (now < a.at || lead === 0 || scheduled.includes(due))
    })
    if (crossed.length) {
      const lead = Math.min(...crossed)
      const id = 'due:'+key+':'+lead
      if (scheduled.includes(a.at-lead*60000)) delegated.add(id)
      if (!posted.has(id)) {
        const title = a.type === 'exam' ? '考试提醒' : a.type === 'course' ? '即将上课' :
          now >= a.at ? '待办已到截止时间' : '待办即将截止'
        const stamp = new Date(a.at+(a.type === 'task' ? -new Date(a.at).getTimezoneOffset()*60000 : 28800000))
        book.rows.push(reminder(a.type,id,title,a.title+' · '+stamp.toISOString().slice(5,16).replace('T',' '),now,digest))
        posted.add(id)
      }
    }
    if (a.at > now || a.type === 'task') {
      active.push(key)
      for (const lead of a.leads) {
        const id = 'due:'+key+':'+lead
        if (posted.has(id)) nextPosted.push(id)
      }
    }
  }
  book.rows = book.rows.filter((m:InboxRow) => !m.id.startsWith('conflict:') || conflicts.has(m.id))
  book.previous = now
  book.known = active
  book.posted = nextPosted
  return delegated
}

export function actLocal(book:InboxBook,keys:string[],action:string):void {
  const ids = new Set(keys)
  if (action === 'delete') {
    book.rows = book.rows.filter((row:InboxRow) => !ids.has(row.key))
    return
  }
  for (const m of book.rows) {
    if (!ids.has(m.key)) continue
    if (action === 'favorite' || action === 'unfavorite') m.favorite = action === 'favorite'
    if (action === 'read' || action === 'mark') { m.read = true; m.deferred = false }
  }
}

export function visibleLocal(book:InboxBook,school:boolean,hidden:boolean,now:number):InboxRow[] {
  return showMessages(book.rows.filter((m:InboxRow) => {
    if (m.type === 'grade' && hidden) return false
    if (messageCategory(m.type) === '教务' || m.id.startsWith('article:') || m.id.startsWith('conflict:')) return school
    return true
  }),now)
}

export interface ArticleVersion { id: string; channel: string; revision: number }

export function articleSignals(book:InboxBook,items:ArticleVersion[],now:number,digest:KeyOf):void {
  const versions:Record<string,number> = {}
  const current = new Set<string>()
  for (const a of items) {
    if (!/^[0-9a-f-]{36}$/i.test(a.id) || !Number.isInteger(a.revision) || a.revision < 1 ||
      messageCategory(a.channel) !== '校园' || a.channel === 'event') continue
    versions[a.id] = a.revision
    const id = 'article:'+a.id+':'+a.revision
    current.add(id)
    if (!book.initialized || book.versions[a.id] >= a.revision) continue
    book.rows.push(reminder(a.channel,id,inboxTypes[a.channel],(book.versions[a.id] ? '内容更新' : '新增资讯')+'，点击查看详情',now,digest,a.id))
  }
  book.rows = book.rows.filter((m:InboxRow) => !m.id.startsWith('article:') || current.has(m.id))
  book.versions = versions
  book.initialized = true
}
