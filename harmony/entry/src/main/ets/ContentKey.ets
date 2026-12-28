import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { util } from '@kit.ArkTS'

export function messageKey(value: string): string {
  if (!canIUse('SystemCapability.Security.CryptoFramework.MessageDigest')) throw new Error('Digest unavailable')
  try {
    const md = cryptoFramework.createMd('SHA256')
    md.updateSync({ data: util.TextEncoder.create().encodeInto(value) })
    const bytes = md.digestSync().data
    let key = ''
    for (let i = 0; i < bytes.length; i++) key += bytes[i].toString(16).padStart(2, '0')
    return key
  } catch {
    throw new Error('Digest unavailable')
  }
}
