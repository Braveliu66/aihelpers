import { util } from '@kit.ArkTS'
import { image } from '@kit.ImageKit'
import { pickJpeg } from './BoardPhoto'
import { avatarSquare } from './ProfileData'

export async function pickAvatar(): Promise<string> {
  const selected = await pickJpeg(256 * 1024, 640)
  if (!selected) return ''
  const codec = new util.Base64Helper()
  const source = image.createImageSource(codec.decodeSync(selected).buffer as ArrayBuffer)
  try {
    const size = (await source.getImageInfo()).size
    const pixels = await source.createPixelMap({
      desiredRegion: avatarSquare(size.width, size.height),
      cropAndScaleStrategy: image.CropAndScaleStrategy.CROP_FIRST,
      desiredSize: { width: 128, height: 128 }
    })
    try {
      const packer = image.createImagePacker()
      try {
        const data = await packer.packToData(pixels, { format: 'image/jpeg', quality: 85 })
        const avatar = 'data:image/jpeg;base64,' + codec.encodeToStringSync(new Uint8Array(data))
        if (avatar.length > 32768) throw new Error('Avatar')
        return avatar
      } finally {
        await packer.release()
      }
    } finally {
      await pixels.release()
    }
  } finally {
    await source.release()
  }
}
