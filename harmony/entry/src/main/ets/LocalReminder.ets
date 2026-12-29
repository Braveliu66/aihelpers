import { reminderAgentManager } from '@kit.BackgroundTasksKit'
import { notificationManager } from '@kit.NotificationKit'
import { Session } from './Session'
import { Account } from './Account'

// API 26 起普通应用最多有 64 个有效代理提醒。回到前台和后台补查时滚动补齐。
const slotLimit = 64
const scheduledKey = 'messages.scheduled'
let pending:Promise<void> = Promise.resolve()
let generation = 0
let lastOwner:Account | undefined = undefined
let lastPlan = ''
let lastCheck = 0
let status = ''

export function reminderStatus():string { return status }

export function scheduledTimes(s:Session):number[] {
  const raw = s.readLocal(scheduledKey)
  return raw ? JSON.parse(raw) as number[] : []
}

function requestAt(at:number,expires:number):reminderAgentManager.ReminderRequestCalendar {
  const d = new Date(at)
  return {
    reminderType:reminderAgentManager.ReminderType.REMINDER_TYPE_CALENDAR,
    dateTime:{year:d.getFullYear(),month:d.getMonth()+1,day:d.getDate(),hour:d.getHours(),minute:d.getMinutes(),second:0},
    fixedTimeZone:reminderAgentManager.TimeZoneType.FIXED_TIME_ZONE,
    notificationId:at/60000,ringDuration:0,autoDeletedTime:Math.min(expires,at+86400000),
    title:'问小懂有日程提醒',content:'打开消息中心查看',expiredContent:'打开消息中心查看',
    wantAgent:{pkgName:'cn.youpu.wenxiaodong',abilityName:'EntryAbility',uri:'wenxiaodong://inbox'}
  }
}

// 全应用的代理提醒只在这里注册。先等在途请求结束，再撤销旧身份的提醒。
export function cancelLocalReminders():Promise<void> {
  generation++
  lastOwner = undefined
  status = ''
  pending = pending.then(async () => {
    try { await reminderAgentManager.cancelAllReminders() }
    catch { status = '系统提醒未能清除，请在系统设置中核对通知权限。' }
  })
  return pending
}

export function scheduleLocal(s:Session,times:number[],current:()=>boolean,force:boolean):Promise<void> {
  const owner = s.account
  if (!owner || !current()) return pending
  const plan = times.slice(0,slotLimit)
  const signature = plan.join(',')
  if (!force && lastOwner === owner && signature === lastPlan && Math.abs(Date.now()-lastCheck) < 300000) return pending
  const revision = ++generation
  lastOwner = undefined
  const active = ():boolean => revision === generation && current()
  pending = pending.then(async () => {
    if (!active()) return
    const registered = new Set<number>()
    const enabled = await notificationManager.isNotificationEnabled()
    if (!active()) return
    if (!enabled) {
      await reminderAgentManager.cancelAllReminders()
    } else {
      const existing = await reminderAgentManager.getAllValidReminders()
      for (const item of existing) {
        // 已触发但还在通知中心的卡片留给用户处理。
        const at = (item.reminderReq.notificationId ?? 0)*60000
        if (at <= Date.now()) continue
        if (plan.includes(at) && !registered.has(at)) registered.add(at)
        else if (active()) await reminderAgentManager.cancelReminder(item.reminderId)
        else return
      }
      for (const at of plan) {
        if (registered.has(at) || at <= Date.now()) continue
        if (!active()) return
        try {
          const id = await reminderAgentManager.publishReminder(requestAt(at,owner.expiresAt*1000))
          if (!active()) {
            await reminderAgentManager.cancelReminder(id)
            return
          }
          registered.add(at)
        } catch { break } // 设备未开放此能力或额度已满时，由前台和后台任务补查。
      }
    }
    if (!active()) return
    // 只对系统已接收的时间去重，进程重启后仍然补写应用内消息。
    const saved = JSON.stringify(Array.from(registered).sort((a:number,b:number) => a-b))
    if ((s.readLocal(scheduledKey) || '[]') !== saved && !s.saveLocal(scheduledKey,saved)) {
      if (active()) await reminderAgentManager.cancelAllReminders()
      throw new Error('Local write')
    }
    lastOwner = owner
    lastPlan = signature
    lastCheck = Date.now()
    status = !enabled || !plan.length ? '' : registered.size < plan.length ?
      '系统定时提醒受限，未安排的提醒会在后台检查或打开应用时补查。' :
      '已交给系统安排最近 '+registered.size+' 个提醒时间。'
  }).catch(() => { if (active()) status = '暂时无法核对系统定时提醒，稍后会再次检查。' })
  return pending
}
