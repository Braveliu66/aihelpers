import { useEffect, useRef, useState } from 'react'
import { ApiError, request, type LiveHost } from './client'
import { subscribeTeams } from './teamLive'
import { mergePosts } from './teamRules'
import { chinaMinute } from './calendarRules'

export type Author = { nickname: string; avatarVersion?: string; orgId?: string; orgVerified?: boolean }
export type Post = {
  seq: number; name: string; body: string; own: boolean; created: number; nonce: string
  byline?: Author; isInitiator?: boolean; reply?: number; recalled?: boolean
}
export type TeamInfo = {
  kind: string; fields: string[]; title: string; custom: string; note: string
  start: number; end: number; deadline: number; capacity: number
}
export type Team = TeamInfo & {
  id: string; colleges: string[]; count: number; captain?: string; byline?: Author; finish: number
  joined: boolean; leader: boolean; closed: boolean; offered: boolean; muted: boolean
  unread: number; waiting: number; draft?: TeamInfo; pending?: boolean; noteAdmin?: string
  requested?: string; confirmed?: boolean; historyVersion?: string
  members?: (Author & { id: string; leader?: boolean; confirmed?: boolean })[]
  requests?: (Author & { id: string; college?: string; grade?: string; role?: string; note?: string; experience?: string })[]
}
export type TeamPage = {
  me: string; college?: string; grade?: string; items?: Team[]; more?: boolean
  organizations?: Record<string, string>; colleges?: string[]; templates?: Record<string, string[][]>
  mine?: { waiting: number; unread: number }; requests?: { id: string; room: string; title: string; state: string; reason?: string }[]
  team?: Team; pin?: Post; posts?: Post[]
}
export type View = 'board' | 'chat' | 'members' | 'requests'
type Outcome = { id: string; pending?: boolean }
export const when = (seconds: number) => chinaMinute(seconds * 1000).replace('T', ' ')
export const now = () => Math.floor(Date.now() / 1000)
export const go = (host: LiveHost, id = '') => host.go('校园生活', '临时组队', id)

// Authenticated team content never enters the seven-day browsing cache.
export function readTeam(query: string, signal?: AbortSignal) {
  return request<TeamPage>('/teams?' + query, { method: 'GET', signal })
}
export const postTeam = (body: object) =>
  request<Outcome>('/teams', { method: 'POST', body: JSON.stringify(body) })

export function useTeamPage(host: LiveHost, query: string, history = false) {
  const [result, publish] = useState<{ query: string; data?: TeamPage; error?: string }>()
  const [busy, lock] = useState(false)
  const [loading, show] = useState(false)
  const load = useRef((_before?: number) => {})
  const running = useRef(false)
  const lifetime = useRef(0)
  useEffect(() => {
    const epoch = ++lifetime.current
    let controller: AbortController | undefined
    let pending = false, delay = 0
    let last: TeamPage | undefined
    function clear() {
      controller?.abort()
      controller = undefined
      pending = false
      last = undefined
      publish(undefined)
      show(false)
    }
    async function refresh(before?: number) {
      if (document.hidden || lifetime.current !== epoch) return
      if (controller) { pending = true; return }
      const request = controller = new AbortController()
      const signal = request.signal
      show(true)
      try {
        const end = last?.posts?.at(-1)?.seq
        const version = last?.team?.historyVersion
        const incremental = history && !!version && !!end && !before
        const suffix = before ? '&before=' + before : incremental ? '&after=' + (end - 1) : ''
        let next = await readTeam(query + suffix, signal)
        if (signal.aborted) return
        if (history && suffix) {
          if (!version || next.team?.historyVersion !== version || next.me !== last?.me || !next.team?.joined ||
              (incremental && next.posts?.[0]?.seq !== end)) {
            // Revocation, rejoin and retraction must all invalidate previously loaded pages.
            next = await readTeam(query, signal)
          } else {
            const rows = next.posts || []
            next.posts = mergePosts(last?.posts || [], rows)
            if (incremental) {
              if (next.more && rows.length > 1) pending = true
              next.more = last?.more
            }
          }
        }
        if (!signal.aborted) {
          last = next
          publish({ query, data: next })
        }
      } catch (e) {
        if (signal.aborted) return
        last = undefined
        const status = e instanceof ApiError ? e.status : 0
        const message = status === 403 ? '请核对教务登录或绑定状态，当前无法访问组队。'
          : status === 404 ? query.includes('id=') ? '队伍已不可见或已清理。' : '临时组队暂未开放。'
          : (e as Error).message
        publish({ query, error: message })
      } finally {
        if (controller === request) {
          controller = undefined
          show(false)
          if (pending) { pending = false; void refresh() }
        }
      }
    }
    load.current = refresh
    const resume = () => document.hidden ? clear() : void refresh()
    const unsub = subscribeTeams(() => {
      clearTimeout(delay)
      delay = window.setTimeout(() => void refresh(), 220)
    })
    document.addEventListener('visibilitychange', resume)
    const timer = window.setInterval(() => void refresh(), 15000)
    void refresh()
    return () => {
      ++lifetime.current
      controller?.abort()
      clearTimeout(delay)
      clearInterval(timer)
      unsub()
      document.removeEventListener('visibilitychange', resume)
    }
  }, [host.account, query, history])
  const data = result?.query === query ? result.data : undefined
  const error = result?.query === query ? result.error : undefined
  async function act(body: object, done?: (result: Outcome) => void) {
    if (running.current || !data || document.hidden) return
    const epoch = lifetime.current
    running.current = true
    lock(true)
    try {
      const saved = await postTeam(body)
      if (epoch !== lifetime.current) return
      done?.(saved)
    } catch (e) {
      if (epoch !== lifetime.current) return
      const status = e instanceof ApiError ? e.status : 0
      if ([401,403,404].includes(status)) publish({ query, error: '权限已变化，请重新核验。' })
      host.toast(status && status < 500 ? (e as Error).message : '提交结果未知，请核对后再操作。')
    } finally {
      running.current = false
      lock(false)
      if (epoch === lifetime.current) load.current()
    }
  }
  return { data, busy, error, loading, reload: (before?: number) => load.current(before), act }
}
