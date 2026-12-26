import { useCallback, useEffect, useState } from 'react'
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
const pending = new Map<string, Promise<unknown>>()
const cache = new Map<string, { tag: string; data: unknown; size: number }>()
export function clearResponses() {
  cache.clear()
  pending.clear()
}
async function send(path: string, init: RequestInit, photo = false) {
  const sid = sessionStorage.getItem(sessionKey)
  const headers = new Headers(init.headers)
  headers.set('X-Student-Web', '1')
  if (sid) headers.set('X-Web-Session', sid)
  if (init.body) headers.set('Content-Type', 'application/json')
  const previous = !photo && !init.method ? cache.get(path) : undefined
  if (previous) headers.set('If-None-Match', previous.tag)
  const timeout = AbortSignal.timeout(18000)
  let res: Response
  try {
    res = await fetch('/student/api/v1' + path, {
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
  if (res.status === 304 && previous) return previous.data
  if (!res.ok) {
    cache.delete(path)
    if (res.status === 401 && sid) {
      clearResponses()
      window.dispatchEvent(new Event('expired'))
    }
    throw new ApiError(res.status)
  }
  if (res.status === 204) return undefined
  if (photo && res.headers.get('content-type')?.startsWith('image/')) return res.blob()
  const data = await res.json()
  const tag = res.headers.get('etag')
  if (tag && !photo && !init.method) {
    const size = Number(res.headers.get('content-length') || 0)
    if (size > 0 && size <= 512000) {
      cache.delete(path)
      let total = size
      for (const item of cache.values()) total += item.size
      for (const [key, item] of cache) {
        if (total <= 3000000 && cache.size < 32) break
        cache.delete(key)
        total -= item.size
      }
      cache.set(path, { tag, data, size })
    }
  }
  return data
}
export async function imageUrl(path: string) {
  const data = await send(path, {}, true)
  const blob =
    data instanceof Blob
      ? data
      : new Blob([Uint8Array.from(atob(data.jpeg), (c) => c.charCodeAt(0))], { type: 'image/jpeg' })
  return URL.createObjectURL(blob)
}
export function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  if (init.method || init.signal) return send(path, init)
  const current = pending.get(path)
  if (current) return current as Promise<T>
  const next = send(path, init).finally(() => {
    if (pending.get(path) === next) pending.delete(path)
  })
  pending.set(path, next)
  return next
}
export function useQuery<T>(path: string | null) {
  const [attempt, bump] = useState(0)
  const [state, update] = useState<{ path: string | null; data?: T; error?: string }>({ path: null })
  const reload = useCallback(() => bump((n) => n + 1), [])
  useEffect(() => {
    if (!path) {
      update({ path: null })
      return
    }
    let active = true
    const school = path.startsWith('/school/') && path !== '/school/profile/verification'
    update((prev) => (school && prev.path === path ? prev : { path: null }))
    request<T>(path).then(
      (data) => {
        if (active) update({ path, data })
      },
      (e) => {
        if (active)
          update((prev) =>
            school &&
            prev.path === path &&
            prev.data !== undefined &&
            e instanceof ApiError &&
            [0, 502, 503, 504, 521].includes(e.status)
              ? prev
              : { path, error: e.message }
          )
      }
    )
    if (school) window.addEventListener('refresh-school', reload)
    window.addEventListener('refresh-web', reload)
    return () => {
      active = false
      if (school) window.removeEventListener('refresh-school', reload)
      window.removeEventListener('refresh-web', reload)
    }
  }, [path, attempt, reload])
  return {
    data: path && path === state.path ? state.data : undefined,
    loading: !!path && path !== state.path,
    error: path === state.path ? state.error || '' : '',
    reload,
  }
}
