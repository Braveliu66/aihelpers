import { connection, http } from '@kit.NetworkKit'
import { image } from '@kit.ImageKit'
import { imageDomain, publicAddress } from './ModelReplyData'

export class ModelPicture {
  private client?: http.HttpRequest

  cancel():void {
    this.client?.destroy()
    this.client = undefined
  }

  async load(url:string, active:()=>boolean):Promise<image.PixelMap> {
    const host = imageDomain(url)
    if (!host || !active()) throw new Error('Image')
    const addresses = await connection.getAddressesByName(host)
    if (!addresses.length || !addresses.every((v:connection.NetAddress) => publicAddress(v.address)) ||
      !active()) throw new Error('Image')
    const limit = 4 * 1024 * 1024
    const request = http.createHttp()
    this.client = request
    try {
      const reply = await request.request(url,{method:http.RequestMethod.GET,maxRedirects:0,usingCache:false,
        usingProxy:false,connectTimeout:6000,readTimeout:8000,maxLimit:limit,expectDataType:http.HttpDataType.ARRAY_BUFFER})
      const bytes = reply.result as ArrayBuffer
      if (!active() || reply.responseCode !== 200 || !bytes?.byteLength || bytes.byteLength > limit) throw new Error('Image')
      const source = image.createImageSource(bytes)
      try {
        const info = await source.getImageInfo()
        const size = info.size
        if (!active() || !['image/jpeg','image/png','image/gif','image/webp'].includes(info.mimeType) ||
          size.width < 1 || size.height < 1 || Math.max(size.width,size.height) > 8192) throw new Error('Image')
        const scale = Math.min(1,1600/Math.max(size.width,size.height))
        return await source.createPixelMap({desiredSize:{width:Math.max(1,Math.round(scale*size.width)),
          height:Math.max(1,Math.round(scale*size.height))}})
      } finally {
        await source.release()
      }
    } finally {
      this.cancel()
    }
  }
}
