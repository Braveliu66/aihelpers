interface LocalAppearance {
  nickname: string
  avatar: string
}

export interface Appearance extends LocalAppearance {
  valid: boolean
}

function checkedAppearance(name: string, avatar: string): LocalAppearance {
  const nickname = name.trim()
  if (nickname.length > 20 || /[\x00-\x1f\x7f-\x9f\u2028-\u202e\u2066-\u2069]/.test(nickname)) {
    throw new Error('Nickname')
  }
  if (typeof avatar !== 'string' || avatar.length > 32768 ||
    (avatar && !/^data:image\/jpeg;base64,\/9j\/[A-Za-z0-9+/]+={0,2}$/.test(avatar))) {
    throw new Error('Avatar')
  }
  return { nickname: nickname, avatar: avatar }
}

export function encodeAppearance(name: string, avatar: string): string {
  return JSON.stringify(checkedAppearance(name, avatar))
}

export function restoreAppearance(raw: string): Appearance {
  if (!raw) return { nickname: '', avatar: '', valid: true }
  try {
    const data = JSON.parse(raw) as LocalAppearance
    const saved = checkedAppearance(data.nickname, data.avatar)
    return { nickname: saved.nickname, avatar: saved.avatar, valid: true }
  } catch {
    return { nickname: '', avatar: '', valid: false }
  }
}

interface Side {
  width: number
  height: number
}

interface Square {
  x: number
  y: number
  size: Side
}

export function avatarSquare(width: number, height: number): Square {
  const edge = Math.min(width, height)
  return { x: Math.floor((width - edge) / 2), y: Math.floor((height - edge) / 2), size: { width: edge, height: edge } }
}

interface VerificationGrant {
  authorized: boolean
  student?: string
  deviceKey?: string
}

export interface Verification {
  bound: boolean
  authorized: boolean
  pending: boolean
  verified: boolean
  gender?: string
}

export function verificationBody(allow: boolean, direct: boolean, student: string, key: string): string {
  const data: VerificationGrant = { authorized: allow }
  if (allow && direct) {
    if (!/^[0-9]{4,32}$/.test(student.trim()) || !/^[0-9a-f]{64}$/i.test(key)) throw new Error('Student')
    data.student = student.trim()
    data.deviceKey = key
  }
  return JSON.stringify(data)
}

export function parseVerification(raw: string): Verification {
  const status = JSON.parse(raw) as Verification
  if (typeof status.bound !== 'boolean' || typeof status.authorized !== 'boolean' ||
    typeof status.pending !== 'boolean' || typeof status.verified !== 'boolean') throw new Error('Verification')
  return status
}
