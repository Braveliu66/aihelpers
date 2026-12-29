import { createCipheriv, createDecipheriv, createHash, randomBytes } from 'node:crypto'
import { DatabaseSync } from 'node:sqlite'

const day = 86400000
const lifetime = 180 * day
const attributes = '; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age='
export const clearCookie = '__Host-wxd=' + attributes + '0'
const secret = cookie => /(?:^|;\s*)__Host-wxd=([a-f0-9]{64})(?:;|$)/.exec(cookie)?.[1]
export function cookieId(cookie) {
  const value = secret(cookie)
  return value && createHash('sha256').update(value).digest('hex')
}

// The browser holds the random key. Neither the tab identifier nor a database copy
// suffices to recover a bearer token. School verification tickets stay in memory.
function seal(cookie, data) {
  const iv = randomBytes(12)
  const cipher = createCipheriv('aes-256-gcm', Buffer.from(secret(cookie), 'hex'), iv)
  const body = cipher.update(JSON.stringify(data))
  return Buffer.concat([iv, body, cipher.final(), cipher.getAuthTag()])
}
function open(cookie, data) {
  const cipher = createDecipheriv('aes-256-gcm', Buffer.from(secret(cookie), 'hex'), data.subarray(0,12))
  cipher.setAuthTag(data.subarray(-16))
  return JSON.parse(Buffer.concat([cipher.update(data.subarray(12,-16)), cipher.final()]))
}

export function openSessions(file, now = Date.now) {
  const db = new DatabaseSync(file)
  db.exec('CREATE TABLE IF NOT EXISTS sessions(id TEXT PRIMARY KEY, deadline INTEGER NOT NULL, data BLOB NOT NULL)')
  const insert = db.prepare('INSERT INTO sessions VALUES (?,?,?)')
  const update = db.prepare('UPDATE sessions SET data=? WHERE id=? AND deadline>?')
  const get = db.prepare('SELECT data FROM sessions WHERE id=? AND deadline>?')
  const drop = db.prepare('DELETE FROM sessions WHERE id=?')
  const sweep = db.prepare('DELETE FROM sessions WHERE deadline<=?')
  function credentials({ token, refreshToken, schoolLogin }, until) {
    if (!token || !refreshToken) throw Error('Incomplete login response')
    return { token, refreshToken, schoolLogin, until, renewAt: now() + 80 * day }
  }
  return {
    create(auth) {
      const cookie = '__Host-wxd=' + randomBytes(32).toString('hex') + attributes + lifetime / 1000
      const key = cookieId(cookie)
      const session = credentials(auth, now() + lifetime)
      insert.run(key, session.until, seal(cookie, session))
      return { key, cookie, session }
    },
    read(cookie, key) {
      if (!key || key !== cookieId(cookie)) return
      const row = get.get(key, now())
      if (row) return open(cookie, row.data)
    },
    async renew(cookie, key, session, rotate) {
      if (session.renewAt > now()) return true
      // Concurrent tabs share one rotation. Never replay the browser's operation.
      session.renewing ??= (async () => {
        const auth = await rotate(session.refreshToken)
        if (!auth) return false
        const next = credentials(auth, session.until)
        if (!update.run(seal(cookie, next), key, now()).changes) return false
        Object.assign(session, next)
        return true
      })().finally(() => { delete session.renewing })
      return session.renewing
    },
    remove: key => drop.run(key),
    sweep: () => sweep.run(now()),
    close: () => db.close(),
  }
}
