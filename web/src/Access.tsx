import { useEffect, useState, type ReactNode } from 'react'
import {
  ArrowRight,
  RefreshCw,
  BookOpenCheck,
  Cloud,
  ShieldCheck,
  ChevronLeft,
  Eye,
  EyeOff,
} from 'lucide-react'
import { Coast } from './Coast'
import { selectAccount } from './shared'
import { request, sessionKey, clearResponses, ApiError, type Identity } from './client'
import logo from '../../Android/app/src/main/res/drawable-nodpi/wenxiaodong.png'
import './student.css'
import { CampusCalendar } from './CampusCalendar'

type Stage = {
  state: string
  step?: string
  hint?: string
  reason?: string
  identityVerified?: boolean
  position?: number
}
const hosted = location.hostname === 'wenxiaodong.braveniu.top'
const session = () => sessionStorage.getItem(sessionKey)
const signOutEvent = new BroadcastChannel('wxd:sign-out')
export async function logout() {
  const id = session()
  if (!id) return
  let error = false
  try {
    await request('/auth/logout', { method: 'POST' })
  } catch {
    error = true
  }
  if (hosted && error) localStorage.setItem('wxd:logged-out', id)
  signOutEvent.postMessage(id)
  expire(error ? '已退出此页面，未能确认服务器会话是否撤销。' : '')
}
function expire(reason: string) {
  sessionStorage.removeItem(sessionKey)
  sessionStorage.removeItem('school-ticket')
  if (reason) sessionStorage.setItem('access-error', reason)
  clearResponses()
  const home = new URL(location.href)
  home.hash = ''
  home.search = ''
  history.replaceState(null, '', home)
  location.reload()
}
signOutEvent.onmessage = (e) => {
  if (e.data === session()) expire('该会话已在另一窗口退出。')
}
window.addEventListener('expired', () => expire('登录已过期，请重新登录。'), { once: true })
const steps: Record<string, string> = {
  queued: '正在排队',
  working: '正在连接教务系统',
  login: '正在进入统一认证',
  opening: '正在等待门户确认',
  portal: '门户登录成功',
  password: '请输入教务密码',
  choose: '选择验证方式',
  selected: '确认发送验证码',
  code: '输入短信验证码',
  failed: '教务认证未完成',
  schedule_failed: '门户登录成功',
  ready: '身份已核验',
}
const progress: Record<string, string> = {
  browser: '正在启动教务浏览器',
  homepage: '正在校区官网查找数据库 VPN',
  vpn: '正在打开统一认证页面',
  form: '正在检查校方登录表单',
  submitted: '正在等待校方验证结果',
}
const failures: Record<string, string> = {
  school_https_warning: '校方页面未能建立 HTTPS 连接，本次登录已停止。请勿重复提交密码。',
  school_tls_error: '校方安全连接或证书校验失败，本次登录已停止。',
  jwts_browser_error: '新教务页面加载失败。',
  jwts_login_link_missing: '已进入校园门户，但未找到新教务平台的统一认证入口。',
  jwts_tab_not_confirmed: '已进入校园门户，但新教务平台没有正常打开。',
  app_target_missing: '新教务平台入口暂不可用，请稍后重试。',
  no_visible_vpn: '未找到可用的数据库 VPN 入口，未提交密码。',
  login_controls_timeout: '校方登录表单暂不可用，未点击登录。',
  login_target_unavailable: '校方登录按钮不可用或被遮挡，未点击登录。',
  login_form_unavailable: '校方认证页没有显示可用的密码框。',
  login_unconfirmed: '校方尚未确认登录，已停止等待。系统不会自动重试。',
  browser_closed: '教务浏览器已关闭，本次登录已停止。',
  controls: '校方表单已变化，未点击登录。',
  portal_callback_404: '校方门户回跳失败，暂时无法完成登录。',
}
const refreshErrors: Record<string, string> = {
  jwts_browser_error: '新教务页面加载失败',
  jwts_connection_reset: '新教务连接被重置',
  jwts_connection_closed: '新教务连接提前关闭',
  jwts_connection_refused: '新教务拒绝连接',
  school_network_timeout: '连接学校超时',
  school_dns_error: '无法解析学校域名',
  school_proxy_error: '学校网络代理连接失败',
  school_tls_error: '校方安全连接或证书校验失败',
  school_https_warning: '校方页面未能建立 HTTPS 连接',
  jwts_login_link_missing: '新教务未显示统一认证入口',
  identity_mismatch: '学校返回的学号不一致',
  term_not_open: '部分学期尚未开放',
}

export function useSchoolRefresh(enabled: boolean) {
  const pending = '正在后台更新教务数据'
  const [message, show] = useState(enabled ? pending : '')
  useEffect(() => {
    if (!enabled) return
    let active = true,
      timer = 0,
      attempts = 0,
      hasWeek = false
    async function check() {
      try {
        const status = await request<Stage & { collecting?: string; warning?: string }>(
          '/school/login-progress'
        )
        if (!active) return
        const ready = status.state === 'ready'
        const done = ready && !status.collecting
        if (ready && (!hasWeek || done)) {
          hasWeek = true
          window.dispatchEvent(new Event('refresh-school'))
        }
        if (done || status.state === 'schedule_failed' || status.state === 'failed') {
          const reason = status.reason || status.warning
          show(reason ? refreshErrors[reason] || '部分教务数据更新失败' : done ? '' : '教务数据更新失败')
          return
        }
        if (status.state === 'unknown') return show('暂时无法确认更新结果')
        show(pending)
      } catch {
        if (!active) return
        show('暂时无法确认更新进度')
      }
      if (++attempts < 70) timer = window.setTimeout(check, attempts < 6 ? 2500 : 5000)
      else show('暂时无法确认更新结果')
    }
    timer = window.setTimeout(check, 1200)
    return () => {
      active = false
      clearTimeout(timer)
    }
  }, [enabled])
  return enabled ? message : ''
}

export function Access({ children }: { children: (user: Identity) => ReactNode }) {
  const [mode, choose] = useState<'教务登录' | '账号登录' | '注册'>('教务登录')
  const [preview,showPreview] = useState(false)
  const [user, set] = useState<Identity & { autoResume?: boolean }>()
  const [loading, busy] = useState(!!session())
  const [stage, step] = useState<Stage>()
  const [error, warn] = useState(sessionStorage.getItem('access-error') || '')
  const [online, status] = useState('正在检查学生公网入口')
  const [connected, connect] = useState(false)
  const [canResume, offerResume] = useState(false)
  const [consent, agree] = useState(false),
    [visible, reveal] = useState(false)
  const [refresh, retry] = useState(0)
  const school = mode === '教务登录'
  const state = stage?.state
  async function enter(local = false) {
    offerResume(false)
    try {
      const me = await request<Identity>(local ? '/me/local' : '/me')
      selectAccount(me.account)
      set(me)
    } catch (e) {
      if (!hosted && !local && e instanceof ApiError && [502, 503, 504, 521].includes(e.status)) offerResume(true)
      throw e
    }
  }
  async function submit(path: string, body: unknown) {
    if (loading || (!session() && !connected)) return
    warn('')
    busy(true)
    try {
      const res = await request<{ key?: string }>(path, { method: 'POST', body: JSON.stringify(body) })
      if (res.key) sessionStorage.setItem(sessionKey, res.key)
      if (path === '/school/login') {
        sessionStorage.setItem('school-ticket', '1')
        step({ state: 'working' })
      } else if (path === '/school/login/verify') {
        step({ state: 'working' })
      } else {
        sessionStorage.removeItem('school-ticket')
        if (path !== '/auth/school-session') step(undefined)
        await enter()
        step(undefined)
      }
    } catch (e) {
      warn(
        e instanceof ApiError && e.status === 401
          ? '账号或密码不正确'
          : e instanceof ApiError && e.status === 409
            ? '账号已存在或验证步骤已变化'
            : (e as Error).message
      )
    } finally {
      busy(false)
    }
  }
  useEffect(() => {
    sessionStorage.removeItem('access-error')
    if (session()) {
      if (sessionStorage.getItem('school-ticket')) {
        step({ state: 'working' })
        busy(false)
      } else {
        // 本机网关只对已核验且仍有效的会话返回账号。远端资料较慢时先恢复本机学习记录。
        const id = session()
        let pending = true
        if (!hosted) request<Identity>('/me/local').then(me => {
          if (!pending || session() !== id || !me.localOnly || !me.account) return
          selectAccount(me.account)
          set({ ...me, autoResume: true })
        }).catch(() => {})
        enter().then(() => { pending = false }).catch(e => {
          if (!(e instanceof ApiError && [0,502,503,504,521].includes(e.status))) {
            pending = false
            set(undefined)
          }
          warn(e.message)
        }).finally(() => busy(false))
        return () => { pending = false }
      }
    } else {
      let active = true
      request<{ ok: boolean; isolated: boolean; observeOnce?: boolean; resumeKey?: string }>('/health').then(
        async (x) => {
          if (!active) return
          if (x.ok && x.resumeKey && !session()) {
            if (x.resumeKey !== localStorage.getItem('wxd:logged-out')) {
              sessionStorage.setItem(sessionKey, x.resumeKey)
              busy(true)
              retry(n => n + 1)
              return
            }
            // A previous offline sign-out must not silently sign the browser back in.
            await fetch('/student/api/v1/auth/logout', {
              method: 'POST', redirect: 'error', signal: AbortSignal.timeout(18000),
              headers: { 'X-Student-Web': '1', 'X-Web-Session': x.resumeKey },
            }).catch(() => {})
            if (!active) return
          }
          connect(x.ok)
          status(
            x.ok
              ? x.isolated
                ? '隔离测试服务已连接'
                : x.observeOnce
                  ? '学生公网服务已连接 · 下次教务登录显示浏览器'
                  : '学生公网服务已连接'
              : '服务暂不可用'
          )
        },
        (e) => {
          if (active) {
            connect(false)
            status(e.message)
          }
        }
      )
      return () => {
        active = false
      }
    }
  }, [refresh])
  useEffect(() => {
    const id = session()
    if (!id || loading || !user?.localOnly || !user.autoResume) return
    let active = true
    function recheck() {
      if (session() !== id) return
      request<Identity>('/me').then(me => {
        if (!active || session() !== id) return
        if (me.account !== user?.account) return expire('账号已变更，请重新登录。')
        set(me)
      }).catch(e => {
        if (active && session() === id && e instanceof ApiError && [401,403].includes(e.status)) {
          set(undefined)
          warn(e.message)
        }
      })
    }
    window.addEventListener('online', recheck)
    window.addEventListener('refresh-web', recheck)
    return () => {
      active = false
      window.removeEventListener('online', recheck)
      window.removeEventListener('refresh-web', recheck)
    }
  }, [loading, user])
  useEffect(() => {
    if (
      user ||
      !stage ||
      loading ||
      error ||
      state === 'failed' ||
      (state === 'schedule_failed' && !stage.identityVerified)
    )
      return
    if (
      state === 'ready' ||
      (stage.identityVerified && (state === 'portal' || state === 'schedule_failed'))
    ) {
      void submit('/auth/school-session', {})
      return
    }
    if (['choose', 'selected', 'code', 'password'].includes(state!)) return
    let stop = false
    const timer = setTimeout(
      async () => {
        try {
          const next = await request<Stage>('/school/login')
          if (!stop) step(next)
        } catch (e) {
          if (!stop) warn((e as Error).message)
        }
      },
      state === 'queued' ? 3000 : 1200
    )
    return () => {
      stop = true
      clearTimeout(timer)
    }
  }, [user, stage, loading, error])
  if (user) return children(user)
  // 门户成功即进入首页。独立学号核对完成前不挂载任何个人数据组件。
  if (!error && (state === 'portal' || state === 'schedule_failed' || state === 'ready')) {
    const limited = state === 'schedule_failed' && !stage?.identityVerified
    return (
      <div className="app">
        <header className="top">
          <div className="brand">
            <img src={logo} alt="" />
            <b>问小懂</b>
          </div>
          <button className="ghost" disabled={loading} onClick={() => void logout()}>
            退出并返回登录
          </button>
        </header>
        <main className="page home">
          <section className="welcome">
            <Coast />
            <div>
              <h1>门户登录成功</h1>哈尔滨工业大学（威海）
            </div>
          </section>
          <div className="home-title">
            <h2>校园速览</h2>
          </div>
          {limited ? (
            <section className="card" role="alert">
              <b>{refreshErrors[stage?.reason || ''] || '暂时无法核对学号'}</b>
              <p>尚未核对本人学号，个人记录和校内资讯暂不可用。</p>
              <a className="btn" href="https://www.hitwh.edu.cn/" target="_blank" rel="noreferrer">
                浏览校区官网
              </a>
            </section>
          ) : (
            <p className="live-status" role="status">
              正在核对本人学号，随后读取服务器已保存的记录…
            </p>
          )}
        </main>
      </div>
    )
  }
  const waiting =
    !!state && !['password', 'code', 'choose', 'selected', 'failed', 'schedule_failed'].includes(state)
  const ordinary = !school
  if (preview && !session()) return <div className="app ac-guest" data-theme="跟随系统">
    <CampusCalendar exit={()=>showPreview(false)}/>
  </div>
  return (
    <div className="app access">
      <div className="login-card">
        <section className="login-art">
          <div className="brand">
            <img src={logo} alt="" />
            <b>问小懂</b>
          </div>
          <h1>
            校园事，随手查。
            <br />
            你的事，放在心上。
          </h1>
          <p>
            <BookOpenCheck size={19} /> 查课表、读资料、安排今天的学习
          </p>
          <Coast />
        </section>
        <section className="login-fields">
          <h2>
            {session() && !stage
              ? error
                ? '暂时无法连接'
                : '正在恢复会话'
              : stage
                ? '教务身份验证'
                : mode === '注册'
                  ? '创建问小懂账号'
                  : '欢迎回来'}
          </h2>
          {!session() && (
            <div className="tabs">
              {(['教务登录', '账号登录', '注册'] as const).map((x) => (
                <button
                  key={x}
                  disabled={loading}
                  className={x === mode ? 'active' : ''}
                  onClick={() => {
                    choose(x)
                    warn('')
                    reveal(false)
                  }}
                >
                  {x}
                </button>
              ))}
            </div>
          )}
          {hosted && (
            <p className="auth-step">
              公网版由 Cloudflare 解密网页请求，再经加密隧道转发至个人服务器。浏览器用 Cookie 保持登录最多 180 天。请仅在自己的设备上使用，退出后本地学习记录仍会保留。
            </p>
          )}
          {stage && (
            <p className="auth-step" role="status">
              {(state === 'login' && progress[stage.step || '']) || steps[state!] || '正在验证'}{' '}
              {stage.position ? ' · 第 ' + stage.position + ' 位' : ''} {stage.hint || ''}
            </p>
          )}
          {state === 'failed' && !error && (
            <p role="alert">{failures[stage?.reason || ''] || '本次教务验证已停止，请返回登录。'}</p>
          )}
          {(!session() || stage) && (
            <form
              method="post"
              key={mode + state}
              onSubmit={(e) => {
                e.preventDefault()
                const data = new FormData(e.currentTarget)
                const username = String(data.get('username') || '').trim()
                if (ordinary)
                  void submit(mode === '注册' ? '/auth/register' : '/auth/login', {
                    username,
                    password: data.get('password'),
                  })
                else if (!stage) {
                  const deviceKey = Array.from(crypto.getRandomValues(new Uint8Array(32)), (b) =>
                    b.toString(16).padStart(2, '0')
                  ).join('')
                  void submit('/school/login', { student: username, deviceKey })
                } else if (state === 'code')
                  void submit('/school/login/verify', { action: 'submit', code: data.get('code') })
                else if (state === 'password')
                  void submit('/school/login/verify', { action: 'password', password: data.get('password') })
                if (state === 'password' || ordinary) {
                  const field = e.currentTarget.elements.namedItem('password') as HTMLInputElement
                  field.value = ''
                }
              }}
            >
              {!stage && (
                <label>
                  {school ? '学号' : '用户名'}
                  <input
                    name="username"
                    required
                    minLength={school ? 4 : 3}
                    maxLength={32}
                    pattern={school ? '[0-9]+' : undefined}
                    autoComplete="username"
                    placeholder={school ? '请输入本人学号' : '3 至 32 位，支持字母、数字、下划线和短横线'}
                  />
                </label>
              )}
              {(ordinary || state === 'password') && (
                <label>
                  密码
                  <div className="password-field">
                    <input
                      type={visible ? 'text' : 'password'}
                      required
                      name="password"
                      minLength={ordinary ? 8 : 1}
                      maxLength={ordinary ? 128 : 256}
                      autoComplete={mode === '注册' ? 'new-password' : 'current-password'}
                      placeholder={school ? '教务密码' : '至少 8 位'}
                    />
                    <button type="button" title="显示或隐藏密码" onClick={() => reveal(!visible)}>
                      {visible ? <EyeOff size={17} /> : <Eye size={17} />}
                    </button>
                  </div>
                </label>
              )}
              {school && !stage && (
                <label className="consent">
                  <input type="checkbox" checked={consent} onChange={(e) => agree(e.target.checked)} />
                  我同意由问小懂个人服务器代办教务登录，处理本次凭据并保存同步的教务资料。AI 读取需另行授权。
                </label>
              )}
              {state === 'code' && (
                <label>
                  {stage?.reason === 'code_rejected' ? '验证码不正确，请重新输入' : '短信验证码'}
                  <input
                    name="code"
                    required
                    inputMode="numeric"
                    pattern="[0-9]{6}"
                    maxLength={6}
                    autoComplete="one-time-code"
                  />
                </label>
              )}
              {(!stage || state === 'password' || state === 'code') && (
                <button
                  type="submit"
                  className="btn primary continue"
                  disabled={loading || (!stage && (!connected || (school && !consent)))}
                >
                  {loading
                    ? '请稍候…'
                    : stage
                      ? state === 'password'
                        ? '提交密码并登录'
                        : '提交验证'
                      : mode === '注册'
                        ? '注册并登录'
                        : school
                          ? '进入教务认证'
                          : '登录'}{' '}
                  <ArrowRight size={17} />
                </button>
              )}
              {state === 'choose' &&
                ['sms', 'app'].map((action) => (
                  <button
                    className="btn"
                    type="button"
                    key={action}
                    disabled={loading}
                    onClick={() => submit('/school/login/verify', { action })}
                  >
                    {action === 'sms' ? '短信验证' : '哈工大 App 验证'}
                  </button>
                ))}
              {(state === 'selected' || (state === 'code' && stage?.reason === 'code_rejected')) && (
                <button
                  type="button"
                  className="btn"
                  disabled={loading}
                  onClick={() => submit('/school/login/verify', { action: 'send' })}
                >
                  {state === 'code' ? '重新发送' : '发送验证码'}
                </button>
              )}
            </form>
          )}
          {waiting && !error && <p className="muted">请保留此页面，等待学校响应。</p>}
          {error && <p role="alert">{error}</p>}
          {canResume && !loading && (
            <button
              className="btn primary"
              onClick={() => {
                busy(true)
                enter(true)
                  .catch((e) => warn(e.message))
                  .finally(() => busy(false))
              }}
            >
              仅打开本机学习记录
            </button>
          )}
          {session() && !loading && error && (
            <button
              className="btn"
              onClick={() => {
                warn('')
                busy(true)
                retry((n) => n + 1)
              }}
            >
              重新检查登录状态
            </button>
          )}
          {session() && !loading && (
            <button className="ghost" onClick={() => void logout()}>
              <ChevronLeft size={15} />
              退出并返回登录
            </button>
          )}
          {!session() && (
            <button
              className={'connection' + (connected ? '' : ' unavailable')}
              aria-live="polite"
              title="重新检查"
              onClick={() => {
                connect(false)
                status('连接中…')
                retry((n) => n + 1)
              }}
            >
              <Cloud size={15} />
              {online}
              <RefreshCw size={13} />
            </button>
          )}
          {!session() && !loading && <button className="ghost" onClick={()=>showPreview(true)}>访客预览活动日历</button>}
          <p className="privacy">
            <ShieldCheck size={14} /> 仅在自己的电脑使用，个人记录在浏览器中未加密，离开前请退出。
          </p>
        </section>
      </div>
    </div>
  )
}
