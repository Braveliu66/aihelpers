import { common } from '@kit.AbilityKit'
import { util } from '@kit.ArkTS'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { fileIo as fs, picker } from '@kit.CoreFileKit'
import { Session } from './Session'
import { TaskAttachment } from './TaskData'

export const taskChunk = 512*1024
export const taskMaxFile = 32*1024*1024

export function taskBytes(bytes:number):string {
  if (bytes < 1024) return bytes + ' B'
  return bytes < 1024*1024 ? (bytes/1024).toFixed(1)+' KiB' : (bytes/1024/1024).toFixed(1)+' MiB'
}

async function taskDigest(bytes:Uint8Array):Promise<string> {
  try {
    if (canIUse('SystemCapability.Security.CryptoFramework.MessageDigest')) {
      const hash = cryptoFramework.createMd('SHA256')
      if (bytes.length) await hash.update({data:bytes})
      const digest = (await hash.digest()).data
      let value = ''
      for (let i=0;i<digest.length;i++) value += digest[i].toString(16).padStart(2,'0')
      return value
    }
  } catch {
    throw new Error('task digest')
  }
  throw new Error('task digest')
}

function prefix(file:TaskAttachment):string {
  return 'task.bytes.'+file.hash+'.'
}

export function saveTaskFile(s:Session,file:TaskAttachment,bytes:Uint8Array):void {
  const key = prefix(file)
  const codec = new util.Base64Helper()
  for (let i=0;i<bytes.length;i+=taskChunk) {
    if (!s.saveLocal(key+i,codec.encodeToStringSync(bytes.slice(i,i+taskChunk)))) throw new Error('task storage')
  }
  if (!s.saveLocal(key+'ready',String(bytes.length))) throw new Error('task storage')
}

export async function loadTaskFile(s:Session,file:TaskAttachment,active:()=>boolean):Promise<Uint8Array | undefined> {
  if (!active()) throw new Error('Session changed')
  const key = prefix(file)
  if (s.readRequired(key+'ready') !== String(file.size)) return undefined
  const bytes = new Uint8Array(file.size)
  const codec = new util.Base64Helper()
  for (let i=0;i<file.size;i+=taskChunk) {
    const encoded = s.readRequired(key+i)
    let part:Uint8Array
    try { part = codec.decodeSync(encoded) } catch { throw new Error('task checksum') }
    if (part.length !== Math.min(taskChunk,file.size-i)) throw new Error('task checksum')
    bytes.set(part,i)
  }
  await verifyTaskFile(file,bytes,active)
  return bytes
}

export async function verifyTaskFile(file:TaskAttachment,bytes:Uint8Array,active:()=>boolean):Promise<void> {
  if (bytes.length !== file.size || await taskDigest(bytes) !== file.hash) throw new Error('task checksum')
  if (!active()) throw new Error('Session changed')
}

export async function pickTaskFile(context:common.UIAbilityContext,s:Session,active:()=>boolean):Promise<TaskAttachment | undefined> {
  let src:fs.File | undefined
  try {
    const selected = await new picker.DocumentViewPicker(context).select({maxSelectNumber:1})
    if (!selected.length || !active()) return undefined
    src = await fs.open(selected[0],fs.OpenMode.READ_ONLY)
    const size = (await fs.stat(src.fd)).size
    if (size > taskMaxFile) throw new Error('HTTP 413')
    const bytes = new Uint8Array(size)
    const buffer = new ArrayBuffer(taskChunk)
    let offset = 0
    while (offset < size) {
      if (!active()) return undefined
      const count = await fs.read(src.fd,buffer,{length:Math.min(taskChunk,size-offset)})
      if (!count) throw new Error('task file')
      bytes.set(new Uint8Array(buffer,0,count),offset)
      offset += count
    }
    if (await fs.read(src.fd,buffer)) throw new Error('task file')
    const hash = await taskDigest(bytes)
    if (!active()) return undefined
    const file: TaskAttachment = {hash:hash,name:src.name,size:size}
    try { saveTaskFile(s,file,bytes) } catch {
      s.dropTaskBytes(hash)
      throw new Error('task storage')
    }
    return file
  } catch (e) {
    const reason = (e as Error).message
    throw new Error(['task storage','task digest','HTTP 413'].includes(reason) ? reason : 'task file')
  } finally {
    if (src) {
      try { await fs.close(src) } catch { throw new Error('task file') }
    }
  }
}

export async function exportTaskFile(context:common.UIAbilityContext,file:TaskAttachment,bytes:Uint8Array,
  active:()=>boolean):Promise<boolean> {
  if (!active()) return false
  const name = file.name.replace(/[\\/\x00-\x1F]/g,'_').slice(0,200) || '附件'
  let dest:fs.File | undefined
  try {
    const targets = await new picker.DocumentViewPicker(context).save({newFileNames:[name]})
    if (!targets.length || !active()) return false
    dest = await fs.open(targets[0],fs.OpenMode.WRITE_ONLY | fs.OpenMode.TRUNC)
    let offset = 0
    while (offset < bytes.length) {
      if (!active()) return false
      const count = await fs.write(dest.fd,bytes.slice(offset,offset+taskChunk).buffer)
      if (!count) throw new Error('task file')
      offset += count
    }
    return true
  } catch {
    throw new Error('task file')
  } finally {
    if (dest) {
      try { await fs.close(dest) } catch { throw new Error('task file') }
    }
  }
}
