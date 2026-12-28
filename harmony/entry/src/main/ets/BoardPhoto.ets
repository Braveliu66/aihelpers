import { util } from '@kit.ArkTS'
import { fileIo as fs } from '@kit.CoreFileKit'
import { photoAccessHelper } from '@kit.MediaLibraryKit'
import { image } from '@kit.ImageKit'

export async function pickJpeg(limit: number = 512 * 1024, edge: number = 1440): Promise<string> {
  const picker = new photoAccessHelper.PhotoViewPicker()
  const options = new photoAccessHelper.PhotoSelectOptions()
  options.MIMEType = photoAccessHelper.PhotoViewMIMETypes.IMAGE_TYPE
  options.maxSelectNumber = 1
  const selected = await picker.select(options)
  if (!selected.photoUris.length) return ''
  const file = await fs.open(selected.photoUris[0], fs.OpenMode.READ_ONLY)
  try {
    const source = image.createImageSource(file.fd)
    const packer = image.createImagePacker()
    try {
      const size = (await source.getImageInfo()).size
      for (let bound = edge; bound >= 128; bound = Math.floor(bound / 2)) {
        const scale = Math.min(1, bound / Math.max(size.width, size.height))
        const pixels = await source.createPixelMap({ desiredSize: {
          width: Math.max(1, Math.round(size.width * scale)), height: Math.max(1, Math.round(size.height * scale))
        } })
        try {
          const jpeg = await packer.packToData(pixels, { format: 'image/jpeg', quality: 84 })
          if (jpeg.byteLength <= limit) return new util.Base64Helper().encodeToStringSync(new Uint8Array(jpeg))
        } finally {
          await pixels.release()
        }
      }
      throw new Error('Photo too large')
    } finally {
      await packer.release()
      await source.release()
    }
  } finally {
    await fs.close(file)
  }
}
