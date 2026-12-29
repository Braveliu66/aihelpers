import { notificationManager } from '@kit.NotificationKit'
import { wantAgent } from '@kit.AbilityKit'
import { Session } from './Session'
import { Account } from './Account'
import { InboxBook, InboxPrefs, Alarm, taskAlarms, checkAlarms, alarmTimes, isMuted, reminder, visibleLocal, ArticleVersion, articleSignals, actLocal } from './InboxRules'
import { scheduleLocal, scheduledTimes, cancelLocalReminders } from './LocalReminder'
import { InboxRow, InboxSnapshot, InboxSources, Change, showMessages, syncInbox, delivery, messageCategory } from './InboxModel'
import { messageKey } from './ContentKey'
import { parseWeeks, todayIndex, classTimes } from './Timetable'
import { examEntries } from './ExamBoardData'
import { DailyReader } from './DailyData'
import { Clock, remaining } from './FocusLogic'

const localKey = 'messages.local'
const remoteKey = 'messages.notices'
const settingsKey = 'messages.options'
const notificationId = 706

interface Articles { items: ArticleVersion[] }

function schoolAlarms(s:Session,p:InboxPrefs,now:number):Alarm[] {
  if (!s.school) return []
  const items:Alarm[] = []
  const snapshot = s.schoolCopy('school/schedule/snapshot')
  const times = s.readLocal('class-times')
  if (snapshot && times) {
    const weeks = parseWeeks(snapshot)
    const index = todayIndex(weeks,now)
    if (index >= 0) {
      const monday = now+28800000-((new Date(now+28800000).getUTCDay()+6)%7)*86400000
      const keys = new Map<string,string>()
      for (const week of weeks.slice(Math.max(0,index-1))) {
        const start = monday+(week.number-weeks[index].number)*7*86400000
        if (week.dates.length !== 7) continue
        const days = week.dates.map((v:string,i:number) => new Date(start+i*86400000).toISOString().slice(0,10))
        if (!days.every((d:string,i:number) => d.slice(5).replace('-','/') === week.dates[i])) continue
        for (const l of week.lessons) {
          const range = classTimes(times,l.period)
          if (!range) continue
          const day = days[l.day]
          const at = Date.parse(day+'T'+range.slice(0,5)+':00+08:00')
          const end = Date.parse(day+'T'+range.slice(-5)+':00+08:00')
          const name = l.name+l.place
          const key = keys.get(name) ?? messageKey(name)
          keys.set(name,key)
          items.push({type:'course',key:'course:'+at+':'+key,at:at,end:end,title:l.name,leads:p.course})
        }
      }
    }
  }
  const exams = s.schoolCopy('school/exams')
  if (exams) {
    for (const e of examEntries(exams,true)) {
      if (!e.pending && Number.isFinite(e.start)) {
        items.push({type:'exam',key:'exam:'+e.start+':'+messageKey(e.title),at:e.start,end:e.end,title:e.title,leads:p.exam})
      }
    }
  }
  return items
}

function changedRecords(s:Session,book:InboxBook,now:number):void {
  const owner = s.account
  if (owner && owner.expiresAt*1000 > now && owner.expiresAt*1000-now <= 7*86400000 && book.expiry !== owner.expiresAt) {
    book.expiry = owner.expiresAt
    book.rows.push(reminder('account','expiry:'+owner.expiresAt,'登录即将到期','请在七天内重新登录，以便继续接收消息。',now,messageKey))
  }
  if (!s.school) return
  const schedule = s.cache.changeTime('school/schedule/snapshot')
  if (schedule && book.schedule !== String(schedule)) {
    book.schedule = String(schedule)
    book.rows.push(reminder('course','course:'+schedule,'课程安排有变化','上课时间、节次或教室有调整，请核对最新课表。',schedule,messageKey))
  }
  const scores = s.gradesHidden ? 0 : s.cache.changeTime('school/scores')
  if (scores && book.scores !== String(scores)) {
    book.scores = String(scores)
    book.rows.push(reminder('grade','grade:'+scores,'成绩有更新','点开查看本人课程成绩。',scores,messageKey))
  }
}

export function readOptions(s:Session):InboxPrefs {
  const raw = s.readLocal(settingsKey)
  if (!raw) return new InboxPrefs()
  const p = JSON.parse(raw) as InboxPrefs
  if (![p.enabled,p.course,p.task,p.exam].every((v:string[] | number[]) => Array.isArray(v))) throw new Error('Options')
  return p
}

export function saveOptions(s:Session,p:InboxPrefs):boolean {
  return s.saveLocal(settingsKey,JSON.stringify(p))
}

function readBook(s:Session):InboxBook {
  const raw = s.readLocal(localKey)
  return raw ? JSON.parse(raw) as InboxBook : new InboxBook()
}

function personal(row:InboxRow):boolean {
  return messageCategory(row.type) === '教务' || row.id.startsWith('article:') || row.id.startsWith('conflict:')
}

let teamEpoch = 0

export function forgetTeamAlerts(s:Session, room:string = ''):void {
  teamEpoch++
  if (!valid(s,s.account)) return
  try {
    const saved = remote(s)
    const keep = saved.rows.filter((m:InboxRow) => m.type !== 'teams' || !!room && m.target !== room)
    if (keep.length === saved.rows.length) return
    saved.rows = keep
    if (!s.saveLocal(remoteKey,JSON.stringify(saved))) confirmedOwner = undefined
    recount(s)
  } catch {
    confirmedOwner = undefined
    s.inboxEpoch++
    s.inboxUnread = 0
  }
}

export function forgetSchoolInbox(s:Session):Promise<void> {
  const cleared = cancelLocalReminders()
  teamEpoch++
  try {
    const data = remote(s)
    data.rows = data.rows.filter((m:InboxRow) => m.admin)
    data.pendingMarket = []
    if (!s.saveLocal(remoteKey,JSON.stringify(data))) confirmedOwner = undefined
  } catch { confirmedOwner = undefined }
  try {
    const book = readBook(s)
    book.rows = book.rows.filter((m:InboxRow) => !personal(m))
    book.known = book.known.filter((id:string) => id.startsWith('task:'))
    book.posted = book.posted.filter((id:string) => id.startsWith('due:task:'))
    book.scores = ''
    book.schedule = ''
    book.initialized = false
    book.versions = {}
    if (!s.saveLocal(localKey,JSON.stringify(book))) s.notify('未能清理本机教务消息')
  } catch { s.saveLocal(localKey,'') }
  try { recount(s) } catch { s.inboxUnread = 0; s.inboxEpoch++ }
  // 缓存正在撤销，重排时不能再读取课表或考试。
  if (valid(s,s.account)) {
    try {
      const p = readOptions(s)
      const now = Date.now()
      return schedule(s,taskAlarms(s.taskDocs,p),p,now,focusEnd(s,now),true)
    } catch { return cleared }
  }
  return cleared
}

function valid(s:Session,owner:Account | undefined):boolean {
  return !!owner && owner === s.account && s.signedIn && !s.demo && owner.expiresAt*1000 > Date.now() &&
    (!s.runAllowed || s.runAllowed())
}

let foreground = true
let session:Session | undefined = undefined
let pendingOpen = false
let confirmedOwner:Account | undefined = undefined
let notificationEpoch = 0

export function tapNotice():void {
  pendingOpen = true
  openPending()
}

function openPending():void {
  const s = session
  if (!pendingOpen || !s || !foreground) return
  pendingOpen = false
  if (valid(s,s.account)) s.open('消息中心')
}

export function setInboxForeground(active:boolean):void {
  foreground = active
  if (active) {
    openPending()
    if (session) checkLocal(session,true)
  }
}

let notificationsDone:Promise<void> = Promise.resolve()

function publish(s:Session,owner:Account | undefined,rows:InboxRow[]):void {
  if (!rows.length || !valid(s,owner)) return
  notificationsDone = Promise.all([notificationsDone,postNotice(s,owner,rows)]).then(() => {})
}

async function postNotice(s:Session,owner:Account | undefined,rows:InboxRow[]):Promise<void> {
  const epoch = notificationEpoch
  try {
    if (!await notificationManager.isNotificationEnabled()) return
    const token = await wantAgent.getWantAgent({
      wants:[{bundleName:'cn.youpu.wenxiaodong',abilityName:'EntryAbility',action:'wenxiaodong.INBOX'}],
      operationType:wantAgent.OperationType.START_ABILITY,requestCode:notificationId,
      wantAgentFlags:[wantAgent.WantAgentFlags.UPDATE_PRESENT_FLAG]
    })
    if (!valid(s,owner) || epoch !== notificationEpoch) return
    await notificationManager.publish({id:notificationId,wantAgent:token,
      content:{notificationContentType:notificationManager.ContentType.NOTIFICATION_CONTENT_BASIC_TEXT,
        normal:{title:rows.length === 1 ? '问小懂有新消息' : '问小懂有 '+rows.length+' 条新消息',text:'打开问小懂查看'}}})
  } catch { /* The durable inbox remains available if system notifications are off. */ }
}

export function attachInbox(s:Session):void {
  if (session || !valid(s,s.account)) cancelLocalReminders()
  session = s
  confirmedOwner = undefined
  notificationEpoch++
  notificationManager.cancel(notificationId).catch(() => {})
  s.inboxUnread = 0
  s.inboxEpoch++
  if (valid(s,s.account)) {
    checkLocal(s,true)
    openPending()
  } else pendingOpen = false
}

function focusEnd(s:Session,now:number):number {
  const raw = s.readLocal('focusTimer')
  if (!raw) return 0
  const clock = JSON.parse(raw) as Clock
  return clock.status === 'run' && clock.phase === 0 ? now+remaining(clock,now) : 0
}

function remote(s:Session):InboxSnapshot {
  const raw = s.readLocal(remoteKey)
  if (raw) return JSON.parse(raw) as InboxSnapshot
  return {rows:[],targeting:false}
}

export function inboxRows(s:Session,includeRemote:boolean):InboxRow[] {
  if (!valid(s,s.account)) return []
  const now = Date.now()
  const list = visibleLocal(readBook(s),s.school,s.gradesHidden,now)
  return showMessages(includeRemote && s.account === confirmedOwner ? list.concat(remote(s).rows) : list,now)
}

function recount(s:Session):void {
  s.inboxUnread = inboxRows(s,true).filter((m:InboxRow) => !m.read).length
  s.inboxEpoch++
}

function record(s:Session,book:InboxBook,p:InboxPrefs,previous:InboxRow[],occupied:boolean,now:number,before:string,
  focusUntil:number=focusEnd(s,now),delegated:Set<string> = new Set<string>()):void {
  book.rows = showMessages(book.rows,now)
  const prior = new Set(previous.map((r:InboxRow) => r.key))
  const fresh:InboxRow[] = []
  for (const row of visibleLocal(book,s.school,s.gradesHidden,now)) {
    if (prior.has(row.key) && !row.deferred) continue
    row.deferred = false
    if (row.read || !p.enabled.includes(row.type) || delegated.has(row.id)) continue
    if (isMuted(p,now,occupied,focusUntil>now,!!row.important)) row.deferred = true
    else fresh.push(row)
  }
  const updated = JSON.stringify(book)
  if (updated === before) return
  if (!s.saveLocal(localKey,updated)) throw new Error('Local write')
  recount(s)
  publish(s,s.account,fresh)
}

function schedule(s:Session,alarms:Alarm[],p:InboxPrefs,now:number,focused:number,force:boolean):Promise<void> {
  const owner = s.account
  if (!owner || !s.remindersAvailable) return Promise.resolve()
  const times = alarmTimes(alarms,p,now,owner.expiresAt*1000,focused)
  return scheduleLocal(s,times,() => valid(s,owner),force)
}

export async function checkLocal(s:Session,force:boolean=false):Promise<void> {
  if ((!foreground && !force) || !valid(s,s.account)) return
  let planned:Promise<void> = Promise.resolve()
  try {
    const now = Date.now()
    const opts = readOptions(s)
    const school = schoolAlarms(s,opts,now)
    const focusUntil = focusEnd(s,now)
    if (!s.remindersAvailable) return
    const alarms = school.concat(taskAlarms(s.taskDocs,opts))
    // 即使消息簿暂时不可写，仍应撤掉已完成待办的系统提醒。
    planned = schedule(s,alarms,opts,now,focusUntil,force)
    const book = readBook(s)
    const before = JSON.stringify(book)
    const prior = book.rows.slice()
    const occupied = school.some((a:Alarm) => now >= a.at && now < a.end)
    changedRecords(s,book,now)
    const delegated = alarms.length || book.known.length || book.posted.length ?
      checkAlarms(book,alarms,now,messageKey,scheduledTimes(s)) : new Set<string>()
    record(s,book,opts,prior,occupied,now,before,focusUntil,delegated)
    if (confirmedOwner === s.account) {
      const saved = remote(s)
      const recent = saved.rows.filter((m:InboxRow) => !!m.deferred && !m.read && opts.enabled.includes(m.type))
      if (recent.length && !isMuted(opts,now,occupied,focusUntil>now,false)) {
        recent.forEach((m:InboxRow) => m.deferred = false)
        if (s.saveLocal(remoteKey,JSON.stringify(saved))) publish(s,s.account,recent)
      }
    }
  } catch { /* A failed read must never replace existing inbox rows. */ }
  finally { await Promise.all([planned,notificationsDone]) }
}

export async function checkBackgroundInbox(s:Session):Promise<void> {
  const owner = s.account
  if (!valid(s,owner)) return
  const planned = checkLocal(s,true)
  try { await refreshInbox(s,[],true) }
  finally { await Promise.all([planned,notificationsDone]) }
}

export function localAction(s:Session,rows:InboxRow[],action:string):boolean {
  const keys = rows.filter((r:InboxRow) => !!r.local).map((r:InboxRow) => r.key)
  if (!keys.length) return true
  if (!valid(s,s.account)) return false
  try {
    const book = readBook(s)
    actLocal(book,keys,action)
    if (!s.saveLocal(localKey,JSON.stringify(book))) return false
    recount(s)
    return true
  } catch { return false }
}

async function extras(s:Session,owner:Account):Promise<void> {
  const revision = s.schoolRevision
  let versions:ArticleVersion[] | undefined = undefined
  let issue:DailyReader | undefined = undefined
  if (s.school) {
    try {
      versions = (JSON.parse(await s.api('campus/article-versions?activeOnly=true')) as Articles).items
    } catch (err) {
      if ((err as Error).message === 'HTTP 403') versions = []
    }
  }
  if (!valid(s,owner)) return
  try { issue = JSON.parse(await s.api('ai-daily/subscription')) as DailyReader } catch { /* Retry on refresh. */ }
  if (!valid(s,owner)) return
  const now = Date.now()
  const prefs = readOptions(s)
  const book = readBook(s)
  const before = JSON.stringify(book)
  const prior = book.rows.slice()
  if (Array.isArray(versions) && revision === s.schoolRevision && s.school) articleSignals(book,versions,now,messageKey)
  if (issue?.subscribed && issue.ready && issue.date && issue.date > (issue.readDate ?? '') && issue.date > book.daily) {
    book.daily = issue.date
    book.rows.push(reminder('daily','daily:'+issue.date,'AI 日报已更新',issue.date+' · 点击查看本期日报',now,messageKey))
  }
  record(s,book,prefs,prior,schoolAlarms(s,prefs,now).some((a:Alarm) => now >= a.at && now < a.end),now,before)
}

let queue:Promise<void> = Promise.resolve()

export function refreshInbox(s:Session,requests:Change[]=[],full:boolean=false):Promise<boolean> {
  const owner = s.account
  const current = ():boolean => valid(s,owner)
  const send = (path:string,method:string,body:string):Promise<string> => s.api(path,method,body)
  const next = queue.then(async ():Promise<boolean> => {
    if (!owner || !current()) throw new Error('Session changed')
    const revision = teamEpoch
    const school = s.schoolRevision
    const old = remote(s)
    const sources:InboxSources = {
      experience:s.readLocal('experience.opened') === '1',market:s.readLocal('market.opened') === '1',
      friendship:s.readLocal('friendship.opened') === '1',pendingMarket:old.pendingMarket ?? [],friendCursor:old.friendCursor ?? 0
    }
    const state = await syncInbox(requests,send,current,messageKey,old.rows,sources)
    if (school !== s.schoolRevision) {
      state.rows = state.rows.filter((m:InboxRow) => m.admin)
      state.pendingMarket = []
    }
    if (revision !== teamEpoch) state.rows = state.rows.filter((m:InboxRow) => m.type !== 'teams')
    if (!current()) throw new Error('Session changed')
    const now = Date.now()
    const opts = readOptions(s)
    const known = new Map<string,InboxRow>()
    old.rows.forEach((m:InboxRow) => known.set(m.key,m))
    state.rows = showMessages(state.rows,now)
    const fresh:InboxRow[] = []
    const occupied = schoolAlarms(s,opts,now).some((a:Alarm) => now >= a.at && now < a.end)
    const silent = isMuted(opts,now,occupied,focusEnd(s,now)>now,false)
    for (const m of state.rows) {
      const prior = known.get(m.key)
      if (m.read || !opts.enabled.includes(m.type) || (prior && !prior.deferred)) continue
      if (silent) m.deferred = true
      else fresh.push(m)
    }
    const saved = ():boolean => {
      if (!s.saveLocal(remoteKey,JSON.stringify(state))) return false
      confirmedOwner = owner
      recount(s)
      publish(s,owner,fresh)
      return true
    }
    if (!await delivery(state.rows,saved,send,current)) throw new Error('Local write')
    if (full && current()) await extras(s,owner)
    if (!current()) throw new Error('Session changed')
    return state.targeting
  })
  queue = next.then(() => {}).catch((err:Error) => {
    if (!owner || owner !== s.account || !['HTTP 401','HTTP 403','Local write'].includes(err.message)) return
    confirmedOwner = undefined
    notificationEpoch++
    notificationManager.cancel(notificationId).catch(() => {})
    if (err.message !== 'Local write') s.saveLocal(remoteKey,'')
    recount(s)
  })
  return next
}
