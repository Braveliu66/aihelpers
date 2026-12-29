import { CacheEntry } from './ContentCache'
import { util } from '@kit.ArkTS'
import { http } from '@kit.NetworkKit'
import { endpoint } from './Gateway'

export async function request(path: string, method: string = 'GET', body: string = '', token: string = '', check?: CacheEntry): Promise<string> {
  return await send(path, method, body, token, false, check) as string
}

interface PhotoPayload {
  jpeg: string
}

export async function getPhoto(path: string, token: string): Promise<ArrayBuffer> {
  if (!/^(market\/photo|experiences\/photos|shares\/photos|campus\/events\/photos)\/[a-f0-9-]{36}$/i.test(path)) {
    throw new Error('Invalid photo path')
  }
  let bytes: Uint8Array
  if (path.startsWith('campus/events/')) {
    bytes = new Uint8Array(await send(path, 'GET', '', token, true) as ArrayBuffer)
  } else {
    const raw = JSON.parse(await request(path, 'GET', '', token)) as PhotoPayload
    bytes = new util.Base64Helper().decodeSync(raw.jpeg)
  }
  if (bytes[0] !== 255 || bytes[1] !== 216 || bytes[2] !== 255) throw new Error('Invalid image')
  return bytes.buffer as ArrayBuffer
}

const fileLimit = 32 * 1024 * 1024

export async function libraryFile(id: string, token: string, base: number = 0, bytes?: ArrayBuffer): Promise<string | ArrayBuffer> {
  if (!token || !/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(id) ||
    (bytes && (!Number.isSafeInteger(base) || base < 1 || !bytes.byteLength || bytes.byteLength > fileLimit))) {
    throw new Error('Invalid file')
  }
  const path = 'library/items/' + id + '/file'
  if (bytes) return send(path + '?base=' + base,'PUT',bytes,token,false)
  const result = await send(path,'GET','',token,true)
  if (!(result instanceof ArrayBuffer) || !result.byteLength || result.byteLength > fileLimit) throw new Error('Invalid file')
  return result
}

async function send(path: string, method: string, body: string | ArrayBuffer, token: string, binary: boolean, check?: CacheEntry): Promise<string | ArrayBuffer> {
  if (!/^[a-zA-Z0-9_-]+(\/[a-zA-Z0-9_-]+)*(\?[^\s#]*)?$/.test(path) || !['GET', 'POST', 'PUT', 'DELETE'].includes(method)) {
    throw new Error('Unsupported request')
  }
  const file = path.startsWith('library/items/') && path.includes('/file')
  const headers: Record<string, string> = { 'Accept': binary ? (file ? 'application/octet-stream' : 'image/jpeg') : 'application/json' }
  if (token) headers['Authorization'] = 'Bearer ' + token
  if (check && check.tag && check.body) headers['If-None-Match'] = check.tag
  const options: http.HttpRequestOptions = {
    method: method === 'POST' ? http.RequestMethod.POST : method === 'PUT' ? http.RequestMethod.PUT :
      method === 'DELETE' ? http.RequestMethod.DELETE : http.RequestMethod.GET,
    header: headers, maxRedirects: 0, usingCache: false,
    expectDataType: binary ? http.HttpDataType.ARRAY_BUFFER : http.HttpDataType.STRING, connectTimeout: 5000, readTimeout: 10000
  }
  if (file) {
    options.readTimeout = 90000
    if (binary) options.maxLimit = fileLimit
  } else if (path.startsWith('library/changes') || path.startsWith('tasks/changes')) {
    options.maxLimit = 32 * 1024 * 1024
  }
  if (method !== 'GET' && (typeof body !== 'string' || body.length > 0)) {
    headers['Content-Type'] = typeof body === 'string' ? 'application/json' : 'application/octet-stream'
    options.extraData = body
  }
  const client = http.createHttp()
  let response: http.HttpResponse
  try {
    response = await client.request(endpoint + '/api/v1/' + path, options)
  } catch {
    throw new Error('Network unavailable')
  } finally {
    client.destroy()
  }
  if (response.responseCode === 304 && check && check.tag && check.body) return check.body
  if (check && response.header) {
    const fields = response.header as Record<string, string>
    const tag = fields['etag'] ?? fields['ETag'] ?? ''
    if (typeof tag === 'string' && /^(W\/)?"[^"\r\n]+"$/.test(tag)) check.received = tag
  }
  if (response.responseCode < 200 || response.responseCode >= 300) throw new Error('HTTP ' + response.responseCode)
  return response.result as string | ArrayBuffer
}

export async function probe(): Promise<boolean> {
  try {
    await request('me')
    return false
  } catch (e) {
    return (e as Error).message === 'HTTP 401'
  }
}
