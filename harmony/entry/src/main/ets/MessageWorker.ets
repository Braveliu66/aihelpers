import { WorkSchedulerExtensionAbility, workScheduler } from '@kit.BackgroundTasksKit'
import { relationalStore } from '@kit.ArkData'
import { inboxWork, workerAccess } from './BackgroundInbox'
import { restoreAccount } from './Account'
import { Session } from './Session'
import { checkBackgroundInbox } from './InboxService'

export default class MessageWorker extends WorkSchedulerExtensionAbility {
  private revision: number = 0

  onWorkStart(work: workScheduler.WorkInfo): void {
    if (work.workId !== inboxWork.workId) return
    const version = ++this.revision
    this.receive(version).catch(() => {
      // 设备锁定、网络不可用或凭证需续期时，交给下次调度或前台恢复。
    }).finally(() => {
      if (version === this.revision) {
        try { workScheduler.stopWork(work,false) } catch { /* 已被系统停止 */ }
      }
    })
  }

  onWorkStop(work: workScheduler.WorkInfo): void {
    if (work.workId === inboxWork.workId) this.revision++
  }

  private async receive(version: number): Promise<void> {
    const account = await restoreAccount(false)
    if (!account || version !== this.revision) return
    let store: relationalStore.RdbStore
    try {
      store = await relationalStore.getRdbStore(this.context,
        {name:'planner.db',encrypt:true,securityLevel:relationalStore.SecurityLevel.S3})
    } catch { return }
    try {
      const valid = workerAccess(store,account)
      const active = (): boolean => version === this.revision && valid()
      if (!active()) return
      const s = new Session()
      s.runAllowed = active
      s.attachStore(store)
      s.accept(account)
      if (!active() || !s.tasksReady()) return
      await checkBackgroundInbox(s)
      if (active()) s.saveLocal('messages.workerLast',String(Date.now()))
    } finally {
      try { await store.close() } catch { /* 扩展进程退出时释放资源 */ }
    }
  }
}
