import { useState } from 'react'
import { BadgeCheck } from 'lucide-react'
import { request } from './client'
import { Avatar } from './TradeMessages'
import type { Conversation } from './FriendConversation'

const clock = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
})
export const friendDate = (ms: number) => clock.format(ms)
// 有教务身份时可能还没有交友卡。仅对本轮报名、往期匹配或未读会话检查目录。
export function hasFriendActivity(s: { eligible:boolean; paused:boolean; registered:boolean; resultRoundId:string|null; unread:number }) {
  return s.eligible && !s.paused && !!(s.registered || s.resultRoundId || s.unread)
}
export function FriendIdentity({ peer }: { peer: Conversation['peer'] }) {
  return <span className="friends-identity">
    <Avatar name={peer.nickname} version={peer.avatarVersion}/>
    <span><strong>{peer.nickname}</strong><small>
      {peer.gender === 'female' ? '女生' : peer.gender === 'male' ? '男生' : '性别待核实'}
      {peer.authenticated && <><BadgeCheck size={14}/>教务已认证</>}
    </small></span>
  </span>
}

// Private reads never use the browse cache. Do not retain a previous identity on failure.
export function friendGet<T>(path: string) {
  return request<T>('/friendship/' + path, { method: 'GET', cache: 'no-store' })
}
export function useFriendActions(refresh: () => void, lock: () => void) {
  const [busy, working] = useState(false)
  const [notice, tell] = useState('')
  async function act<T = unknown>(path: string, body?: object, done?: (data: T) => void, method = 'PUT') {
    if (busy) return
    working(true)
    tell('')
    try {
      const value = await request<T>('/friendship/' + path, { method, body: JSON.stringify(body) })
      done?.(value)
      refresh()
    } catch (e) {
      const err = e as { status?: number; message: string }
      if (err.status === 401 || err.status === 403 || err.status === 404) lock()
      else tell(err.message)
    } finally { working(false) }
  }
  function safety(peer: string, block: boolean, leave = () => {}) {
    if (block) {
      if (confirm('拉黑后将结束联系，双方无法继续聊天或再次匹配。确认拉黑？'))
        void act('blocks/' + peer, { blocked: true }, leave)
      return
    }
    const reason = prompt('填写举报原因。聊天记录不会自动提交。')?.trim()
    if (!reason) return
    const evidence = prompt('自愿提供的证据（可留空）。仅举报原因和此处填写的内容会提交给管理员。')
    if (evidence !== null) void act('reports', { peer, reason, evidence }, () => tell('举报已提交'), 'POST')
  }
  return { busy, notice, tell, act, safety }
}
