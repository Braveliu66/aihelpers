import { Session } from './Session'
import { syncTasks } from './TaskSync'
import { checkLocal, refreshInbox } from './InboxService'
import { appLive } from './TeamLive'

export class ForegroundSync {
  private s: Session
  private lastTasks: number = 0
  private lastInbox: number = 0
  private handshakeDeadline: number = 0
  private lastCheck: number = 0
  private editing: number = -1
  private checking: boolean = false

  constructor(s: Session) {
    this.s = s
  }

  reset(): void {
    clearTimeout(this.editing)
    this.lastTasks = 0
    this.lastInbox = 0
    this.handshakeDeadline = 0
    this.lastCheck = 0
    appLive.stop()
  }

  edited(): void {
    clearTimeout(this.editing)
    const owner = this.s.account
    this.editing = setTimeout(() => {
      if (owner && this.s.account === owner) syncTasks(this.s).catch(() => {})
    },250)
  }

  tick(now: number): void {
    const s = this.s
    if (!s.account || s.demo || !s.signedIn || s.account.expiresAt <= now) {
      appLive.stop()
      return
    }
    appLive.tick(s.account.token,now)
    if (appLive.consume('tasks') || now - this.lastTasks >= (appLive.connected ? 60 : 7)) {
      this.lastTasks = now
      syncTasks(s).catch(() => {})
    }
    if (appLive.consume('academic') && s.school) s.refreshSchedule(true)
    // 登录、回前台和握手共用一次补查。连不上事件流时也要尽快检查积压消息。
    if (!this.handshakeDeadline) this.handshakeDeadline = now + 3
    const due = this.lastInbox ? now - this.lastInbox >= (appLive.connected ? 900 : 60) : now >= this.handshakeDeadline
    if (!this.checking && (appLive.consume('inbox') || due)) {
      this.lastInbox = now
      this.checking = true
      refreshInbox(s,[],true).catch(() => {}).finally(() => { this.checking = false })
    }
    if (now - this.lastCheck >= 30) {
      this.lastCheck = now
      checkLocal(s)
    }
  }
}
