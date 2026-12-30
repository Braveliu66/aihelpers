// Only the fixed student upstream is reachable from this gateway.
import { serveUpdate } from './android-updates.mjs'
import http from 'node:http'
import https from 'node:https'
import { randomBytes, createHash } from 'node:crypto'
import { readFileSync, writeFileSync } from 'node:fs'
import { resolve, extname } from 'node:path'
import { gzipSync } from 'node:zlib'

const port = Number(process.env.STUDENT_PORT || 18773)
const hosted = process.env.STUDENT_HOSTED === '1'
const host = hosted ? '0.0.0.0' : '127.0.0.1'
const authority = hosted ? 'wenxiaodong.braveniu.top' : host + ':' + port
const origin = (hosted ? 'https://' : 'http://') + authority
const upstream = hosted ? '/api/v1' : '/student/api/v1'
const test = process.env.STUDENT_TEST === '1'
const profile = process.env.STUDENT_PUBLIC_DIR || resolve(import.meta.dirname, '../.local/student-public')
const endpoint = hosted ? 'appa:18772' : readFileSync(resolve(profile, 'endpoint.txt'), 'utf8').trim()
if (!/^[a-z0-9-]+(?:\.[a-z0-9-]+)*:[1-9]\d{0,4}$/i.test(endpoint)) throw Error('学生入口地址格式不正确')
const { hostname, port: apiPort } = new URL('https://' + endpoint)
if (test && hostname !== '127.0.0.1') throw Error('隔离测试仅允许回环地址')
if (!test && ['localhost', '127.0.0.1'].includes(hostname)) throw Error('正式模式需要学生公网入口')
const cert = resolve(profile, 'ca.pem')
const agent = new https.Agent({ ca: readFileSync(cert), keepAlive: true, maxSockets: 12 })
// Long-lived event streams must not occupy the request pool.
const streamAgent = new https.Agent({ ca: readFileSync(cert) })
const sessions = new Map()
const persistent = hosted ? await import('./sessions.mjs') : null
const store = persistent?.openSessions('/home/node/sessions.sqlite')
function forget(id) {
  sessions.delete(id)
  store?.remove(id)
}
async function rotate(refreshToken) {
  const result = await remote('/auth/refresh', 'POST', null, Buffer.from(JSON.stringify({ refreshToken })))
  if (result.code === 401) return null
  if (result.code !== 200) throw Error('Refresh temporarily unavailable')
  return JSON.parse(result.body)
}
let observeDir = hosted || test ? undefined : process.env.STUDENT_OBSERVE_DIR
const newId = () => randomBytes(32).toString('hex')
const accountKey = (name) =>
  createHash('sha256')
    .update((test ? 'test:' : 'public:') + name)
    .digest('hex')
const auth = ['/auth/register', '/auth/login', '/auth/school-session']
const mime = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.png': 'image/png',
  '.svg': 'image/svg+xml',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
}
const assets = new Map()
function serveAsset(req, res) {
  const name = req.url.split('?')[0]
  const file = name === '/' ? 'index.html' : name.slice(1)
  if (file !== 'index.html' && !/^assets\/[\w.-]+$/.test(file)) return res.writeHead(404).end()
  const type = mime[extname(file)]
  if (!type) return res.writeHead(404).end()
  // 首页随构建更新，只有带版本的资源可以跨请求复用。
  if (file === 'index.html' || !assets.has(file)) {
    let bytes
    try {
      bytes = readFileSync(resolve(import.meta.dirname, 'student', file))
    } catch {
      return res.writeHead(404).end()
    }
    assets.set(file, {
      bytes,
      gzip: bytes.length > 1500 && type.startsWith('text/') ? gzipSync(bytes) : null,
    })
  }
  const item = assets.get(file)
  const zip = item.gzip && /\bgzip\b/.test(req.headers['accept-encoding'] || '')
  if (zip) res.setHeader('Content-Encoding', 'gzip')
  const body = zip ? item.gzip : item.bytes
  res
    .writeHead(200, {
      'Content-Type': type,
      'Content-Length': body.length,
      'Cache-Control': file === 'index.html' ? 'no-cache' : 'public,max-age=31536000,immutable',
      Vary: 'Accept-Encoding',
    })
    .end(body)
}
function remote(path, method, token, body, tag) {
  return new Promise((done, fail) => {
    const headers = { accept: 'application/json' }
    if (body?.length) {
      headers['Content-Type'] = 'application/json'
      headers['Content-Length'] = body.length
    }
    if (token) headers.Authorization = 'Bearer ' + token
    if (tag) headers['If-None-Match'] = tag
    const request = https.request(
      {
        hostname,
        port: apiPort || 443,
        path: upstream + path,
        method,
        agent,
        headers,
        signal: AbortSignal.timeout(16000),
      },
      (response) => {
        const chunks = []
        response.on('data', (b) => chunks.push(b))
        response.on('error', fail)
        response.on('end', () =>
          done({ code: response.statusCode, body: Buffer.concat(chunks), headers: response.headers })
        )
      }
    )
    request.on('error', fail)
    request.end(body)
  })
}
function revoke(id, s) {
  forget(id)
  return remote('/auth/logout', 'POST', s.token).catch(() => null)
}
setInterval(() => {
  store?.sweep()
  for (const [id, s] of sessions) {
    if (s.until <= Date.now()) void revoke(id, s)
    else if (s.lastSeen && s.lastSeen + 3600_000 < Date.now() && !s.renewing) sessions.delete(id)
  }
}, 60000).unref()

async function proxy(req, res) {
  const method = req.method
  const path = req.url.slice('/student/api/v1'.length)
  const route = path.split('?')[0]
  if (!/^\/[\w-]+(?:\/[\w-]+)*$/.test(route) || !['GET', 'PUT', 'POST', 'DELETE', 'PATCH'].includes(method))
    return res.writeHead(400).end()
  if (
    !(route === '/teams' && ['GET', 'POST'].includes(method)) &&
    !(method === 'GET' && /^\/avatars\/[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i.test(route)) &&
    ![
      'health',
      'auth',
      'me',
      'school',
      'notices',
      'message-states',
      'campus',
      'ai-daily',
      'market',
      'experiences',
      'shares',
      'friendship',
      'tasks',
      'live',
    ].includes(route.split('/')[1])
  )
    return res.writeHead(404).end()
  const reply = (code, obj) =>
    res.writeHead(code, { 'Content-Type': 'application/json' }).end(JSON.stringify(obj))
  const cookie = req.headers.cookie
  const browser = persistent?.cookieId(cookie)
  if (route === '/health' && method === 'GET') {
    const health = await remote('/health', 'GET')
    return reply(health.code === 404 ? 521 : health.code, {
      ok: health.code === 200 && JSON.parse(health.body).ok === true,
      isolated: test,
      ...(browser && store.read(cookie, browser) ? { resumeKey: browser } : {}),
      ...(observeDir ? { observeOnce: true } : {}),
    })
  }
  const login = method === 'POST' && auth.includes(route)
  const start = method === 'POST' && route === '/school/login'
  if (route.startsWith('/auth/') && !login && !(route === '/auth/logout' && method === 'POST'))
    return reply(404, {})
  if (
    route.startsWith('/school/') &&
    method !== 'GET' &&
    (test || !(start || (method === 'POST' && route === '/school/login/verify')))
  )
    return reply(403, {})
  const id = req.headers['x-web-session']
  const exchange = route === '/auth/school-session'
  const needsSession = !start && (!login || exchange)
  let active = needsSession ? sessions.get(id) : undefined
  if (hosted && needsSession && !active?.ticket) {
    // An old tab must never send its changes using a different browser login.
    if (!browser || browser !== id) return reply(401, {})
    if (!active) {
      active = store.read(cookie, id)
      if (active) sessions.set(id, active)
    }
    if (active) active.lastSeen = Date.now()
  }
  function expired() {
    if (id) forget(id)
    if (browser && browser === id) res.setHeader('Set-Cookie', persistent.clearCookie)
    return reply(401, {})
  }
  if (needsSession && (!active || active.until <= Date.now())) {
    if (active) void revoke(id, active)
    return expired()
  }
  if (active?.refreshToken && route !== '/auth/logout') {
    if (!await store.renew(cookie, id, active, rotate)) return expired()
  }
  if (
    active?.ticket &&
    !['/school/login', '/school/login/verify', '/auth/school-session', '/auth/logout'].includes(route)
  )
    return reply(403, {})
  if (exchange && !active?.ticket) return reply(403, {})
  // 登录票据只留在网关。后台状态过期或网络失败不能导致平台会话退出。
  if (route === '/school/login-progress' && method === 'GET') {
    if (!active.schoolLogin) return reply(403, {})
    if (!active.progressToken) return reply(200, active.progress || { state: 'unknown' })
    const result = await remote('/school/login', 'GET', active.progressToken)
    if (result.code === 401 || result.code === 403) {
      delete active.progressToken
      return reply(200, { state: 'unknown' })
    }
    if (result.code !== 200) return reply(502, {})
    const { state, collecting, warning, reason } = JSON.parse(result.body)
    if (state === 'schedule_failed' || state === 'failed' || (state === 'ready' && !collecting)) {
      delete active.progressToken
      active.progress = { state, warning, reason }
      return reply(200, active.progress)
    }
    return reply(200, { state, collecting })
  }
  // Local-only resume requires an unexpired gateway session with a previous successful /me.
  if (route === '/me/local' && method === 'GET') {
    if (hosted || !active.account) return reply(403, {})
    return reply(200, { account: active.account, username: '同学', localOnly: true })
  }
  if (route.split('/')[1] === 'live') {
    if (method !== 'GET' || path !== '/live' || !active?.account) return reply(403, {})
    const stream = https.get({
      hostname, port: apiPort || 443, path: upstream + '/live', agent: streamAgent,
      headers: { Accept: 'text/event-stream', Authorization: 'Bearer ' + active.token },
    }, upstream => {
      if (upstream.statusCode !== 200) {
        upstream.resume()
        return reply(upstream.statusCode || 502, {})
      }
      res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store' })
      upstream.on('data', chunk => {
        if (sessions.get(id) !== active || active.until < Date.now()) return res.end()
        if (!res.write(chunk)) upstream.pause()
      })
      res.on('drain', () => upstream.resume())
      upstream.on('end', () => res.end())
      upstream.on('error', () => res.destroy())
    })
    stream.on('error', () => res.headersSent ? res.destroy() : reply(502, {}))
    res.on('close', () => stream.destroy())
    return
  }
  if (route === '/auth/logout') {
    // Clear this browser login even if upstream logout is unavailable.
    if (browser && browser === id) res.setHeader('Set-Cookie', persistent.clearCookie)
    const response = await revoke(id, active)
    return reply(response?.code === 200 ? 200 : 502, {})
  }
  let length = 0
  const chunks = []
  for await (const buf of req) {
    length += buf.length
    if (length > 12 * 1024 * 1024) return reply(413, {})
    chunks.push(buf)
  }
  const payload = Buffer.concat(chunks)
  if (start && observeDir) {
    const { student, deviceKey } = JSON.parse(payload)
    if (!/^\d{4,32}$/.test(student) || !/^[a-f0-9]{64}$/.test(deviceKey)) return reply(400, {})
    // 与服务端 mobile_id 一致。只写本次配置编号，不落盘输入值或凭据。
    const profileId = createHash('sha256')
      .update('hitwh/mobile/' + student + '/' + deviceKey)
      .digest()
      .subarray(0, 16)
    writeFileSync(resolve(observeDir, 'observe-login.once'), profileId, { flag: 'wx' })
    observeDir = undefined
  }
  const result = await remote(path, method, active?.token, payload, req.headers['if-none-match'])
  const { code, body, headers } = result
  if (code === 401 && active) return expired()
  if (code >= 400) return reply(code, {})
  if (headers['x-youpu-time']) res.setHeader('X-Youpu-Time', headers['x-youpu-time'])
  if (code === 304) return res.writeHead(304, { etag: headers.etag }).end()
  if (code < 200 || code >= 300) return reply(502, {})
  if (login || start) {
    const authData = JSON.parse(body)
    const { token, username, schoolLogin } = authData
    if (!token || (!start && !username)) return reply(502, {})
    if (exchange) sessions.delete(id)
    if (hosted && !start) {
      const { key, cookie, session } = store.create(authData)
      if (browser) forget(browser)
      if (exchange && schoolLogin) session.progressToken = active.token
      sessions.set(key, { ...session, lastSeen: Date.now() })
      res.setHeader('Set-Cookie', cookie)
      return reply(200, { key })
    }
    const key = newId()
    sessions.set(key, {
      token,
      ticket: start,
      progressToken: exchange && schoolLogin ? active.token : undefined,
      schoolLogin,
      until: Date.now() + (start ? 15 * 60_000 : 12 * 3600_000),
    })
    return reply(200, { key })
  }
  if (route === '/me') {
    const { username } = JSON.parse(body)
    active.account = accountKey(username)
    return reply(200, {
      account: active.account,
      username: username.startsWith('hitwh:') ? '本校同学' : username,
      schoolLogin: active.schoolLogin,
      schoolRefresh: !!active.progressToken || !!active.progress,
      isolated: test,
    })
  }
  if (headers.etag) res.setHeader('ETag', headers.etag)
  res
    .writeHead(code, {
      'Content-Type': headers['content-type'] || 'application/json',
      'Content-Length': body.length,
    })
    .end(body)
}
const server = http.createServer(async (req, res) => {
  res.setHeader('Referrer-Policy', 'no-referrer')
  res.setHeader('X-Content-Type-Options', 'nosniff')
  res.setHeader('Cache-Control', 'no-store')
  res.setHeader(
    'Content-Security-Policy',
    "default-src 'self'; connect-src 'self' https://api.deepseek.com https://api.openai.com; base-uri 'none'; form-action 'self'; frame-ancestors 'none'; style-src 'self' 'unsafe-inline'; worker-src 'self' blob:; img-src 'self' blob: data:; font-src 'self' data:; object-src 'none'"
  )
  if (req.headers.host !== authority || (req.headers.origin && req.headers.origin !== origin))
    return res.writeHead(403).end()
  if (hosted && req.headers['x-forwarded-proto'] !== 'https') return res.writeHead(403).end()
  if (hosted && req.url.startsWith('/android/')) return serveUpdate(req, res)
  if (!req.url.startsWith('/student/api/v1/'))
    return req.method === 'GET' || req.method === 'HEAD' ? serveAsset(req, res) : res.writeHead(405).end()
  if (req.headers['x-student-web'] !== '1') return res.writeHead(403).end()
  try {
    await proxy(req, res)
  } catch (e) {
    if (!res.headersSent)
      res.writeHead(
        e.name === 'AbortError' ? 504 : e.code === 'ERR_SSL_TLSV13_ALERT_CERTIFICATE_REQUIRED' ? 521 : 502
      )
    res.end()
  }
})
server.listen(port, host, () => console.log('问小懂学生端 ' + origin + (test ? ' · 隔离测试' : '')))
