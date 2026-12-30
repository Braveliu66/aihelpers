import { http } from '@kit.NetworkKit'
import { endpoint } from './Gateway'

// 前台各页面共享一条 /live 长连接。只记录变化提示，实际内容仍需重新验权。
export class TeamLive {
  dirty: boolean = false
  connected: boolean = false
  private topics: Set<string> = new Set()
  private client?: http.HttpRequest
  private token: string = ''
  private now: number = 0
  private retryAt: number = 0
  private delay: number = 2

  consume(topic: string): boolean {
    return this.topics.delete(topic)
  }

  private signal(topic: string): void {
    if (topic === 'ready') this.connected = true
    if (topic === 'ready' || topic === 'teams') this.dirty = true
    if (topic === 'ready' || topic === 'tasks') this.topics.add('tasks')
    if (topic === 'ready' || topic === 'friendship') this.topics.add('friendship')
    if (topic === 'academic') this.topics.add('academic')
    if (['ready','teams','academic','notices','message-states','experience','market','market_message',
      'friendship','campus','daily'].includes(topic)) this.topics.add('inbox')
  }

  stop(): void {
    const old = this.client
    this.client = undefined
    this.token = ''
    this.connected = false
    this.topics.clear()
    this.dirty = false
    this.retryAt = 0
    this.delay = 2
    old?.destroy()
  }

  tick(token: string, now: number): void {
    if (this.token !== token) this.stop()
    this.now = now
    if (this.client || !token || now < this.retryAt) return
    this.token = token
    this.connect(token, now)
  }

  private async connect(token: string, start: number): Promise<void> {
    let status = 0
    const client = http.createHttp()
    this.client = client
    let stream = false
    let line = ''
    try {
      client.on('headersReceive', (raw: Object) => {
        const headers = raw as Record<string, string>
        const type = headers['content-type'] ?? headers['Content-Type'] ?? ''
        stream = typeof type === 'string' && type.split(';')[0].trim().toLowerCase() === 'text/event-stream'
      })
      // 服务只发送单行 ASCII 主题。保留半行，忽略心跳及超长行。
      client.on('dataReceive', (chunk: ArrayBuffer) => {
        if (!stream || this.client !== client) return
        const bytes = new Uint8Array(chunk)
        for (let i = 0; i < bytes.length; i++) {
          if (bytes[i] === 10) {
            if (line.startsWith('data:')) this.signal(line.slice(5).trim())
            line = ''
          } else if (line.length < 128) {
            line += String.fromCharCode(bytes[i])
          }
        }
      })
      const end = new Promise<void>((resolve) => client.on('dataEnd', () => resolve()))
      status = await client.requestInStream(endpoint + '/api/v1/live', {
        method: http.RequestMethod.GET, usingCache: false, maxRedirects: 0,
        connectTimeout: 5000, readTimeout: 105000,
        header: { 'Accept': 'text/event-stream', 'Authorization': 'Bearer ' + token }
      })
      if (status === 200) await end
    } catch {
      status = 0
    } finally {
      if (this.client === client) {
        this.connected = false
        this.client = undefined
        client.destroy()
        if (this.now - start >= 60) this.delay = 2
        const wait = status === 429 ? 60 : this.delay
        this.retryAt = [401,403,404].includes(status) ? Number.POSITIVE_INFINITY :
          this.now + wait + Math.random() * wait / 5
        this.delay = Math.min(60, wait * 2)
      }
    }
  }
}

export const appLive: TeamLive = new TeamLive()
