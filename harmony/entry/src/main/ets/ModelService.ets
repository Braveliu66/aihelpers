import { asset } from '@kit.AssetStoreKit'
import { BusinessError } from '@kit.BasicServicesKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { util } from '@kit.ArkTS'
import { http } from '@kit.NetworkKit'
import { Account } from './Account'
import { ModelCredential, ModelInfo, ModelAnswer, ModelStream, ModelExtras, ModelCall, ModelTool, ModelMessage, credential, modelInfo, chatBody, parseAnswer } from './ModelData'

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
  private abort?: () => void
  started: boolean = false

  cancel(): void {
    this.abort?.()
    this.abort = undefined
    this.client?.destroy()
    this.client = undefined
  }

  private check(status: number): void {
    if (status >= 300 && status < 400) throw new Error('Redirect')
    if (status === 401 || status === 403) throw new Error('Access')
    if (status === 402 || status === 429) throw new Error('Limit')
    if (status < 200 || status >= 300) throw new Error('Network')
  }

  private async stream(client: http.HttpRequest, saved: ModelCredential, options: http.HttpRequestOptions,
    show: (value: string) => void): Promise<ModelAnswer> {
    const decoder = util.TextDecoder.create()
    const stream = new ModelStream()
    let received = 0
    // Both events and response code are needed. A closed connection alone is not a complete answer.
    const end = new Promise<void>((resolve, reject) => {
      this.abort = () => reject(new Error('Cancelled'))
      client.on('dataReceive', (bytes: ArrayBuffer) => {
        if (!this.client) return
        try {
          received += bytes.byteLength
          if (received > 2 * 1024 * 1024) throw new Error('Response')
          stream.add(decoder.decodeToString(new Uint8Array(bytes), {stream:true}), saved.key, show)
        } catch {
          reject(new Error('Response'))
        }
      })
      client.on('dataEnd', () => resolve())
    })
    try {
      const status = client.requestInStream(saved.info.endpoint, options).then((code: number) => this.check(code))
      await Promise.all([end, status])
    } catch (e) {
      if ((e as BusinessError).code === 2300047) throw new Error('Redirect')
      throw new Error((e as Error).message)
    }
    try {
      stream.add(decoder.decodeToString(new Uint8Array(0)) + '\n\n', saved.key, show)
      return stream.finish()
    } catch {
      throw new Error('Response')
    }
  }

  async send(saved: ModelCredential, question: string, turns: string[] = [], show?: (value: string) => void,
    context: string = '', extra: ModelExtras = {}): Promise<ModelAnswer> {
    const info = saved.info
    const body = chatBody(info, question, turns, !!show, context, extra)
    if (this.started || body.includes(saved.key) || extra.additions?.some((m: ModelMessage) =>
      typeof m.content === 'string' && m.content.includes(saved.key)) || turns.concat([context, question]).some((v: string) =>
      v.includes(saved.key))) throw new Error('Question')
    const options: http.HttpRequestOptions = {
      method: http.RequestMethod.POST, maxRedirects: 0, usingCache: false, connectTimeout: 15000,
      readTimeout: 90000, expectDataType: http.HttpDataType.STRING, maxLimit: 2 * 1024 * 1024,
      header: { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + saved.key }, extraData: body
    }
    const client = http.createHttp()
    this.client = client
    this.started = true
    try {
      let result: ModelAnswer
      if (show) {
        result = await this.stream(client, saved, options, show)
      } else {
        const response = await client.request(info.endpoint, options)
        this.check(response.responseCode)
        result = parseAnswer(response.result as string)
      }
      if (result.text.includes(saved.key) || result.calls?.some((call:ModelCall) =>
        call.id.includes(saved.key) || call.function.arguments.includes(saved.key) ||
        !extra.tools?.some((tool:ModelTool) => tool.function.name === call.function.name))) throw new Error('Response')
      return result
    } catch (e) {
      if (['Access', 'Limit', 'Response', 'Redirect'].includes((e as Error).message)) throw new Error((e as Error).message)
      throw new Error((e as BusinessError).code === 2300047 ? 'Redirect' : 'Network')
    } finally {
      this.abort = undefined
      this.cancel()
    }
  }
}
