import { useCallback, useEffect, useState } from 'react'
import { BrowseCache, moduleKey } from './browseCache'
import { type Host } from './shared'

export type LiveHost = Host & { live: true; username: string; query: string }
export type Identity = {
  username: string
  account: string
  schoolLogin?: boolean
  schoolRefresh?: boolean
  isolated?: boolean
  localOnly?: boolean
}
export class ApiError extends Error {
  constructor(
    public status: number,
    detail?: string
  ) {
    super(
      detail ||
        (
          {
            400: '请检查输入内容或筛选条件',
            401: '会话已失效，请重新登录',
            403: '当前账号没有此项权限，请核对学校身份',
            404: '内容不存在或已撤回',
            409: '内容已变化，请刷新后确认',
            413: '提交内容过大',
            429: '操作过于频繁，请稍后再试',
            521: '学生公网入口尚未开放，请稍后重试',
            502: '暂时无法连接学生公网服务，请检查网络与服务状态',
            503: '此项服务暂不可用',
            504: '请求超时，请稍后重试',
          } as Record<number, string>
        )[status] ||
        '请求未完成，请稍后再试'
    )
  }
}
export const sessionKey = 'wxd:session'
const pending = new Map<string, ReturnType<typeof send>>()
const cache = new BrowseCache()
// 仅允许显示同一标签页已核验并展示过的页面。图片、消息及授权仍须先联网。
function showable(path: string) {
  const route = path.split('?')[0]
  return /^\/school\/(schedule\/snapshot|exams|scores|gpa|profile|progress|rooms|cet|innovation|jobs)$/.test(route)
    || /^\/campus\/(articles(\/[^/]+)?|sources|job-options)$/.test(route)
    || /^\/ai-daily\/(latest|favorites)$/.test(route)
    || /^\/(experiences|shares(\/[^/]+)?|market\/items)$/.test(route)
}
function recent<T>(path: string) {
  if (!navigator.onLine || !showable(path)) return
  const entry = cache.get(path)
  if (entry?.displayed) return entry.data as T
}
let generation = 0
const revisions = new Map<string, number>()
let cacheSession: string | null = null
export function responseBytes() { return cache.bytes }
function session() {
  const sid = sessionStorage.getItem(sessionKey)
  if (cacheSession !== sid) {
    clearResponses()
    cacheSession = sid
  }
  return sid
}
function invalidate(path: string) {
  const module = moduleKey(path)
  revisions.set(module, (revisions.get(module) ?? 0) + 1)
  cache.purge(path)
  for (const key of pending.keys()) {
    if (moduleKey(key) === module) pending.delete(key)
  }
}
export function clearResponses() {
  generation++
  revisions.clear()
  cache.clear()
  pending.clear()
}
async function send(path: string, init: RequestInit, photo = false) {
  const sid = session()
  const epoch = generation
  const module = moduleKey(path)
  const revision = revisions.get(module)
  const current = () => epoch === generation && revisions.get(module) === revision
  const started = Date.now()
  const headers = new Headers(init.headers)
  headers.set('X-Student-Web', '1')
  if (sid) headers.set('X-Web-Session', sid)
  if (init.body) headers.set('Content-Type', 'application/json')
  const entry = sid && !init.method ? cache.get(path) : undefined
  const previous = entry?.tag ? entry : undefined
  const schedule = path === '/school/schedule/snapshot'
  const activities = path.split('?')[0] === '/campus/events'
  const versioned = schedule || activities
  if (previous && !versioned) headers.set('If-None-Match', previous.tag)
  const url = versioned && previous
    ? path + (path.includes('?') ? '&' : '?') + 'version=' + encodeURIComponent(previous.tag) : path
  const timeout = AbortSignal.timeout(18000)
  let res: Response
  try {
    res = await fetch('/student/api/v1' + url, {
      ...init,
      headers,
      cache: 'no-store',
      redirect: 'error',
      signal: init.signal ? AbortSignal.any([init.signal, timeout]) : timeout,
    })
  } catch {
    throw new ApiError(
      timeout.aborted ? 504 : 0,
      timeout.aborted ? undefined : '连接中断，请检查网络和本机服务'
    )
  }
  if (sid !== sessionStorage.getItem(sessionKey)) throw new ApiError(401)
  if (res.status === 304) {
    if (!previous || !current()) throw new ApiError(409)
    if (path === '/friendship/status') {
      const serverTime = Number(res.headers.get('x-youpu-time'))
      if (!Number.isSafeInteger(serverTime) || serverTime <= 0) throw new ApiError(502)
      return { ...(previous.data as object), serverTime }
    }
    return previous.data
  }
  if (!res.ok) {
    // A denied read (e.g. scores) must not cancel a concurrent, independently
    // authorized schedule response. Only writes invalidate in-flight module reads.
    if (res.status === 404) cache.purge(path)
    if (res.status === 403) {
      // 被动查询未开通的组队或交友目录可能被拒。清除对应模块，不影响独立核验的教务和资讯。
      if (path === '/teams?view=alerts' || path === '/teams?view=mine' ||
          path === '/friendship/status' || path === '/friendship/conversations') cache.purge(path)
      else cache.clear()
      // Retained home cards hold their own query state even after the cache is cleared.
      if (path.startsWith('/campus/') && sid && sid === sessionStorage.getItem(sessionKey))
        window.dispatchEvent(new Event('campus-access-denied'))
    }
    if (res.status === 401 && sid) {
      clearResponses()
      window.dispatchEvent(new Event('expired'))
    }
    throw new ApiError(res.status)
  }
  if (init.method && init.method !== 'GET') invalidate(path)
  if (res.status === 204) return undefined
  const data = photo && res.headers.get('content-type')?.startsWith('image/')
    ? await res.blob() : await res.json()
  if (sid !== sessionStorage.getItem(sessionKey)) throw new ApiError(401)
  if (path === '/school/profile/verification' && data?.bound !== true) {
    cache.purge('/school')
    invalidate('/campus/events')
  }
  // Only restore a page after the server verified the current viewer and this exact query.
  if ((schedule && data.weeks === null) || (activities && data.unchanged === true)) {
    if (!previous || !current() || previous.tag !== data.version) throw new ApiError(409)
    return previous.data
  }
  const tag = activities && typeof data?.version === 'string' ? data.version :
    schedule ? (/^[a-f0-9]{64}$/.test(data.version) ? data.version : null) : res.headers.get('etag')
  if (sid && !init.method && (tag || showable(path))) {
    if (!current()) throw new ApiError(409)
    // A streamed JSON response may omit Content-Length.
    const size = Number(res.headers.get('content-length')) ||
      (showable(path) || activities ? new TextEncoder().encode(JSON.stringify(data)).length : 0)
    cache.put(path, tag || '', data, size, started)
  }
  return data
}
export async function imageUrl(path: string) {
  const data = await sharedRead(path, true)
  const blob =
    data instanceof Blob
      ? data
      : new Blob([Uint8Array.from(atob(data.jpeg), (c) => c.charCodeAt(0))], { type: 'image/jpeg' })
  return URL.createObjectURL(blob)
}
export function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  if (init.method || init.signal) return send(path, init)
  return sharedRead(path, false) as Promise<T>
}
function sharedRead(path: string, photo: boolean) {
  session()
  const current = pending.get(path)
  if (current) return current
  const next = send(path, {}, photo).finally(() => {
    if (pending.get(path) === next) pending.delete(path)
  })
  pending.set(path, next)
  return next
}
export function useQuery<T>(path: string | null, keepCard = false) {
  const [attempt, bump] = useState(0)
  const sid = session()
  const epoch = generation
  const [state, update] = useState<{ path: string | null; data?: T; error?: string; checked?: number; epoch?: number }>({ path: null })
  const current = path && state.path === path && state.epoch === epoch ? state : undefined
  const view = path && sid && !current ? recent<T>(path) : undefined
  const reload = useCallback(() => bump((n) => n + 1), [])
  useEffect(() => {
    if (!path) {
      update({ path: null })
      return
    }
    let active = true
    const school = path.startsWith('/school/') && path !== '/school/profile/verification'
    const keep = school || keepCard || showable(path)
    update(prev => keep && prev.path === path && prev.epoch === epoch && prev.data !== undefined
      ? prev : { path: null })
    request<T>(path).then(
      (data) => {
        if (!active || epoch !== generation || sid !== cacheSession) return
        const entry = sid && showable(path) && cache.get(path)
        if (entry && entry.data === data) entry.displayed = true
        update({ path, epoch, data, checked: attempt })
      },
      (e) => {
        if (active) {
          const entry = cache.get(path)
          if (entry) entry.displayed = false
          update((prev) =>
            school &&
            prev.epoch === epoch &&
            prev.path === path &&
            prev.data !== undefined &&
            e instanceof ApiError &&
            [0, 502, 503, 504, 521].includes(e.status)
              ? prev
              : { path, epoch, error: e.message }
          )
        }
      }
    )
    if (path === '/school/profile/verification') window.addEventListener('campus-access-denied', reload)
    if (school) window.addEventListener('refresh-school', reload)
    window.addEventListener('refresh-web', reload)
    return () => {
      active = false
      if (path === '/school/profile/verification') window.removeEventListener('campus-access-denied', reload)
      if (school) window.removeEventListener('refresh-school', reload)
      window.removeEventListener('refresh-web', reload)
    }
  }, [path, sid, epoch, attempt, reload, keepCard])
  return {
    data: current ? current.data : view,
    loading: !!path && !current && view === undefined,
    error: current?.error || '',
    checked: current?.checked,
    preview: view !== undefined || (!!path && showable(path) && current?.data !== undefined && current.checked !== attempt),
    checking: !!path && !current?.error && current?.checked !== attempt,
    reload,
  }
}
