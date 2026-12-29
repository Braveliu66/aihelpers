import { endpoint } from './Gateway'
import { asset } from '@kit.AssetStoreKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { BusinessError } from '@kit.BasicServicesKit'
import { util } from '@kit.ArkTS'
import { request } from './Transport'

export class Account {
  gateway: string = endpoint
  username: string = ''
  token: string = ''
  refreshToken: string = ''
  expiresAt: number = 0
  schoolLogin: boolean = false
  authenticated: boolean = false
  profileVersion?: number
  deviceKey: string = ''
}

export function newDeviceKey(): string {
  if (canIUse('SystemCapability.Security.CryptoFramework.Rand')) {
    try {
      const bytes = cryptoFramework.createRandom().generateRandomSync(32).data
      let key = ''
      for (let i = 0; i < bytes.length; i++) key += bytes[i].toString(16).padStart(2, '0')
      return key
    } catch {
      throw new Error('storage')
    }
  }
  throw new Error('storage')
}

export function parseAccount(raw: string, key?: string): Account {
  const data = JSON.parse(raw) as Account
  if (key === undefined && data.gateway !== endpoint) throw new Error('Gateway changed')
  const account = new Account()
  account.username = data.username
  account.token = data.token
  account.refreshToken = data.refreshToken
  account.expiresAt = data.expiresAt
  account.schoolLogin = data.schoolLogin
  account.authenticated = data.authenticated === true
  if (account.authenticated && data.profileVersion !== undefined && Number.isSafeInteger(data.profileVersion) &&
    data.profileVersion >= 0) account.profileVersion = data.profileVersion
  account.deviceKey = key ?? data.deviceKey
  const secret = /^[0-9a-f]{64}$/
  if (typeof account.username !== 'string' || !account.username ||
    typeof account.token !== 'string' || !secret.test(account.token) ||
    typeof account.refreshToken !== 'string' || !secret.test(account.refreshToken) ||
    !Number.isSafeInteger(account.expiresAt) || typeof account.deviceKey !== 'string' ||
    account.schoolLogin !== (account.deviceKey !== '') || (account.schoolLogin && !secret.test(account.deviceKey))) {
    throw new Error('Invalid session')
  }
  return account
}

function alias(): asset.AssetMap {
  const data: asset.AssetMap = new Map()
  data.set(asset.Tag.ALIAS, util.TextEncoder.create().encodeInto('student.session.v1'))
  return data
}

export async function saveAccount(account: Account): Promise<void> {
  if (account.expiresAt <= Date.now() / 1000) throw new Error('HTTP 401')
  const data = alias()
  data.set(asset.Tag.SECRET, util.TextEncoder.create().encodeInto(JSON.stringify(account)))
  data.set(asset.Tag.ACCESSIBILITY, asset.Accessibility.DEVICE_UNLOCKED)
  data.set(asset.Tag.SYNC_TYPE, asset.SyncType.NEVER)
  data.set(asset.Tag.CONFLICT_RESOLUTION, asset.ConflictResolution.OVERWRITE)
  try {
    await asset.add(data)
  } catch {
    throw new Error('storage')
  }
}

async function forgetAccount(): Promise<void> {
  try {
    await asset.remove(alias())
  } catch (e) {
    if ((e as BusinessError).code !== asset.ErrorCode.NOT_FOUND) throw new Error('storage')
  }
}

export async function restoreAccount(clearExpired: boolean = true): Promise<Account | undefined> {
  const query = alias()
  query.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ALL)
  try {
    const items = await asset.query(query)
    if (!items.length) return undefined
    const bytes = items[0].get(asset.Tag.SECRET) as Uint8Array
    const account = parseAccount(util.TextDecoder.create().decodeToString(bytes))
    if (account.expiresAt > Date.now() / 1000) return account
    if (clearExpired) await forgetAccount()
    return undefined
  } catch (e) {
    if ((e as BusinessError).code === asset.ErrorCode.NOT_FOUND) return undefined
    if ((e as Error).message === 'Gateway changed') throw new Error('Gateway changed')
    throw new Error('Session unavailable')
  }
}

export async function revokeAccount(account: Account): Promise<void> {
  const body = account.schoolLogin ? JSON.stringify({ deviceKey: account.deviceKey }) : '{}'
  await request('auth/logout', 'POST', body, account.refreshToken)
}

async function rotate(account: Account): Promise<Account> {
  const body = JSON.stringify({ refreshToken: account.refreshToken })
  const next = parseAccount(await request('auth/refresh', 'POST', body), account.deviceKey)
  if (next.username !== account.username || next.expiresAt !== account.expiresAt) throw new Error('HTTP 401')
  try {
    await saveAccount(next)
    return next
  } catch {
    revokeAccount(next).catch(() => {})
    throw new Error('storage')
  }
}

// 续期凭证只能用一次。退出等待轮换结束，确保撤销最新凭证。
let rotating: Promise<Account> | undefined
let previous: string = ''

export async function refreshAccount(account: Account): Promise<Account> {
  if (account.expiresAt <= Date.now() / 1000) throw new Error('HTTP 401')
  if (rotating) {
    if (previous !== account.refreshToken) throw new Error('HTTP 401')
    return rotating
  }
  previous = account.refreshToken
  rotating = rotate(account)
  try {
    return await rotating
  } finally {
    rotating = undefined
    previous = ''
  }
}

export async function logoutAccount(account: Account): Promise<void> {
  let current = account
  if (rotating && previous === account.refreshToken) {
    try { current = await rotating } catch { /* 仍需清除本地会话 */ }
  }
  try {
    await forgetAccount()
  } finally {
    await revokeAccount(current)
  }
}
