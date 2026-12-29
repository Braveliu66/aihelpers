import type { Session } from './Session'
import { request } from './Transport'

interface CollectionStatus {
  state: string
  identityVerified?: boolean
  collecting?: string | null
  section?: string
  reason?: string
}

// 登录已完成。流程票据只在本次轮询中查询平台进度，不用于读取个人栏目或再次发起同步。
export async function trackSchoolCompletion(s: Session, ticket: string): Promise<void> {
  const owner = s.account
  if (!owner?.schoolLogin || !/^[0-9a-f]{64}$/.test(ticket)) return
  const revision = s.schoolRevision
  const current = (): boolean => s.account === owner && s.signedIn && !s.demo && s.school &&
    owner.authenticated && owner.expiresAt > Date.now() / 1000 && s.schoolRevision === revision
  const deadline = Date.now() + 300000
  let failures = 0
  // 先每两秒查询，20 秒后降至每五秒。即使手机时钟回拨也限制次数。
  for (let i = 0; i < 66 && current(); i++) {
    const remaining = deadline - Date.now()
    if (remaining <= 0) break
    await new Promise<void>((resolve) => setTimeout(resolve, Math.min(remaining, i < 10 ? 2000 : 5000)))
    if (!current()) return
    if (Date.now() >= deadline) break
    let status: CollectionStatus
    try {
      status = JSON.parse(await request('school/login', 'GET', '', ticket)) as CollectionStatus
      failures = 0
    } catch (e) {
      if ((e as Error).message !== 'Network unavailable' || ++failures >= 3) return
      continue
    }
    if (!current() || !status || status.section || status.identityVerified === false ||
      status.reason === 'identity_mismatch' || status.reason === 'identity_inactive') return
    if (status.state === 'working') continue
    if (status.identityVerified !== true) return
    if (status.state === 'portal' || (status.state === 'ready' && status.collecting)) continue
    if (status.state !== 'ready' && status.state !== 'schedule_failed') return
    break
  }
  if (current() && !failures) s.refreshSchedule(true)
}
