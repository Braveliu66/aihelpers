import { asset } from '@kit.AssetStoreKit'
import { BusinessError } from '@kit.BasicServicesKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { util } from '@kit.ArkTS'
import { http } from '@kit.NetworkKit'
import { Account } from './Account'
import { ModelCredential, ModelInfo, ModelAnswer, credential, modelInfo, chatBody, parseAnswer } from './ModelData'

async function alias(owner: Account): Promise<asset.AssetMap> {
  const hash = cryptoFramework.createMd('SHA256')
  const scope = JSON.stringify(['model.v1', owner.gateway, owner.username])
  await hash.update({ data: util.TextEncoder.create().encodeInto(scope) })
  const data: asset.AssetMap = new Map()
  data.set(asset.Tag.ALIAS, (await hash.digest()).data)
  return data
}

export async function loadModel(owner: Account): Promise<ModelCredential | undefined> {
  const query = await alias(owner)
  query.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ALL)
  try {
    const rows = await asset.query(query)
    if (!rows.length) return undefined
    const bytes = rows[0].get(asset.Tag.SECRET) as Uint8Array
    const saved = JSON.parse(util.TextDecoder.create().decodeToString(bytes)) as ModelCredential
    const info = saved.info
    return credential(modelInfo(info.endpoint, info.model, info.input, info.output), saved.key)
  } catch (e) {
    if ((e as BusinessError).code === asset.ErrorCode.NOT_FOUND) return undefined
    throw new Error('Storage')
  }
}

export async function saveModel(owner: Account, info: ModelInfo, key: string): Promise<void> {
  const value = credential(info, key, key ? undefined : await loadModel(owner))
  const data = await alias(owner)
  data.set(asset.Tag.SECRET, util.TextEncoder.create().encodeInto(JSON.stringify(value)))
  data.set(asset.Tag.ACCESSIBILITY, asset.Accessibility.DEVICE_UNLOCKED)
  data.set(asset.Tag.SYNC_TYPE, asset.SyncType.NEVER)
  data.set(asset.Tag.CONFLICT_RESOLUTION, asset.ConflictResolution.OVERWRITE)
  try {
    await asset.add(data)
  } catch {
    throw new Error('Storage')
  }
}

export async function removeModel(owner: Account): Promise<void> {
  try {
    await asset.remove(await alias(owner))
  } catch (e) {
    if ((e as BusinessError).code !== asset.ErrorCode.NOT_FOUND) throw new Error('Storage')
  }
}

export class ModelRequest {
  private client: http.HttpRequest | undefined = undefined
  started: boolean = false

  cancel(): void {
    this.client?.destroy()
    this.client = undefined
  }

  async send(saved: ModelCredential, question: string): Promise<ModelAnswer> {
    const info = saved.info
    const body = chatBody(info, question)
    if (this.started || body.includes(saved.key)) throw new Error('Question')
    const options: http.HttpRequestOptions = {
      method: http.RequestMethod.POST, maxRedirects: 0, usingCache: false, connectTimeout: 15000,
      readTimeout: 90000, expectDataType: http.HttpDataType.STRING, maxLimit: 2 * 1024 * 1024,
      header: { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + saved.key }, extraData: body
    }
    const client = http.createHttp()
    this.client = client
    this.started = true
    let response: http.HttpResponse
    try {
      response = await client.request(info.endpoint, options)
    } catch (e) {
      throw new Error((e as BusinessError).code === 2300047 ? 'Redirect' : 'Network')
    } finally {
      this.cancel()
    }
    const status = response.responseCode
    if (status >= 300 && status < 400) throw new Error('Redirect')
    if (status === 401 || status === 403) throw new Error('Access')
    if (status === 402 || status === 429) throw new Error('Limit')
    if (status < 200 || status >= 300) throw new Error('Network')
    try {
      const result = parseAnswer(response.result as string)
      if (result.text.includes(saved.key)) throw new Error('Response')
      return result
    } catch {
      throw new Error('Response')
    }
  }
}
