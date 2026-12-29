import { workScheduler } from '@kit.BackgroundTasksKit'
import { relationalStore } from '@kit.ArkData'
import { util } from '@kit.ArkTS'
import { Account } from './Account'

export const inboxWork: workScheduler.WorkInfo = {
  workId: 706, bundleName: 'cn.youpu.wenxiaodong', abilityName: 'MessageWorker',
  networkType: workScheduler.NetworkType.NETWORK_TYPE_ANY,
  isRepeat: true, repeatCycleTime: 20 * 60 * 1000, isPersisted: true
}

let visible = true
let owner: Account | undefined
let planner: relationalStore.RdbStore | undefined
let registration = 0

// 任务由系统在独立进程启动。只在本机加密库里标记当前可运行的后台会话。
function identity(account: Account): string {
  return JSON.stringify([account.username,account.expiresAt,account.gateway]) + '/'
}

export function appVisible(active: boolean): void {
  visible = active
  if (!planner) return
  const key = !visible && owner ? identity(owner) + util.generateRandomUUID() : ''
  try {
    planner.executeSync('INSERT OR REPLACE INTO local_data(owner,name,body) VALUES(?,?,?)',['system','inbox.worker',key])
  } catch {
    try { workScheduler.stopWork(inboxWork,true) } catch { /* 尚未注册 */ }
  }
}

export async function watchInbox(store: relationalStore.RdbStore, account?: Account): Promise<boolean> {
  const version = ++registration
  owner = account
  planner = store
  appVisible(visible)
  try {
    const jobs = await workScheduler.obtainAllWorks()
    if (version !== registration) return false
    const current = jobs.find((w: workScheduler.WorkInfo) => w.workId === inboxWork.workId)
    if (current && !account) workScheduler.stopWork(current,true)
    if (!current && account) workScheduler.startWork(inboxWork)
    if (!account) return false
    const active = current ? jobs : await workScheduler.obtainAllWorks()
    return version === registration && active.some((w: workScheduler.WorkInfo) => w.workId === inboxWork.workId)
  } catch {
    return false
  }
}

function workerKey(store: relationalStore.RdbStore): string {
  try {
    const row = store.querySqlSync('SELECT body FROM local_data WHERE owner=? AND name=?',['system','inbox.worker'])
    try { return row.goToNextRow() ? row.getString(0) : '' } finally { row.close() }
  } catch { return '' }
}

export function workerAccess(store: relationalStore.RdbStore, account: Account): () => boolean {
  const start = workerKey(store)
  const prefix = identity(account)
  return (): boolean => start.startsWith(prefix) && account.expiresAt * 1000 > Date.now() && start === workerKey(store)
}
