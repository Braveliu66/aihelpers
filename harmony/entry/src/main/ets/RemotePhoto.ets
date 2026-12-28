import { image } from '@kit.ImageKit'
import { Session } from './Session'

@Component
export struct RemotePhoto {
  @ObjectLink s: Session
  @Prop @Watch('load') path: string = ''
  photoHeight: number = 220
  @State private pixels: image.PixelMap | undefined = undefined
  @State private failed: boolean = false
  @State private fit: boolean = false
  private version: number = 0

  aboutToAppear(): void {
    this.load()
  }

  aboutToDisappear(): void {
    this.version++
    this.pixels = undefined
  }

  private async load(): Promise<void> {
    const generation = ++this.version
    const owner = this.s.account
    this.failed = false
    this.pixels = undefined
    if (this.s.demo || !owner || !this.path) return
    try {
      const buffer = await this.s.photo(this.path)
      if (owner !== this.s.account || this.version !== generation) return
      const source = image.createImageSource(buffer)
      try {
        const info = await source.getImageInfo()
        const factor = Math.min(1, (this.photoHeight < 150 ? 360 : 1440) / Math.max(info.size.width, info.size.height))
        const pixels = await source.createPixelMap({ desiredSize: {
          width: Math.max(1, Math.round(info.size.width * factor)),
          height: Math.max(1, Math.round(info.size.height * factor))
        } })
        if (owner === this.s.account && this.version === generation) this.pixels = pixels
        else await pixels.release()
      } finally {
        await source.release()
      }
    } catch {
      if (owner === this.s.account && this.version === generation) this.failed = true
    }
  }

  build() {
    Stack() {
      if (this.pixels) {
        Image(this.pixels).width('100%').height(this.photoHeight).objectFit(this.fit ? ImageFit.Contain : ImageFit.Cover)
          .onClick(() => this.fit = !this.fit)
      } else if (this.failed) {
        Text('重试图片').fontSize(13).fontColor($r('app.color.teal')).padding(8).onClick(() => this.load())
      } else {
        LoadingProgress().width(24).height(24).color($r('app.color.teal'))
      }
    }.width('100%').height(this.photoHeight).backgroundColor($r('app.color.foam')).borderRadius(14).clip(true)
  }
}
