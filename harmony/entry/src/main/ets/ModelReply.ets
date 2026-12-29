import { pasteboard } from '@kit.BasicServicesKit'
import { image } from '@kit.ImageKit'
import { ReplyBlock, replyBlocks, imageDomain } from './ModelReplyData'
import { ModelPicture } from './ModelPicture'
import { Session } from './Session'

@Component
struct ModelIllustration {
  @ObjectLink s: Session
  url:string = ''
  caption:string = ''
  private request: ModelPicture = new ModelPicture()
  private visible:boolean = false
  @State confirm:boolean = false
  @State loading:boolean = false
  @State failed:boolean = false
  @State large:boolean = false
  @State pixels:image.PixelMap | undefined = undefined

  aboutToAppear():void {
    this.visible = true
  }

  aboutToDisappear():void {
    this.visible = false
    this.request.cancel()
    this.pixels = undefined
  }

  private async load():Promise<void> {
    if (this.loading || !this.confirm) return
    const owner = this.s.account
    const revision = this.s.modelRevision
    const active = ():boolean => this.visible && !!owner && owner === this.s.account && this.s.signedIn &&
      owner.expiresAt * 1000 > Date.now() && revision === this.s.modelRevision
    this.confirm = false
    this.loading = true
    try {
      const pixels = await this.request.load(this.url,active)
      if (active()) this.pixels = pixels
      else await pixels.release()
    } catch {
      if (active()) this.failed = true
    } finally {
      this.loading = false
    }
  }

  build() {
    Column({space:6}) {
      if (this.caption) {
        Text(this.caption).fontSize(14).fontColor($r('app.color.ink'))
      }
      Text(imageDomain(this.url)).fontSize(13).fontColor($r('app.color.muted'))
      if (this.pixels) {
        Image(this.pixels).width('100%').height(this.large ? 410 : 180).objectFit(ImageFit.Contain)
          .borderRadius(10).onClick(() => this.large = !this.large)
      } else if (this.confirm) {
        Text('外部网站会收到此网址和你的 IP 地址。请检查网址中是否包含私人信息。')
          .fontColor($r('app.color.ink')).fontSize(14).lineHeight(21)
        Text(this.url).fontSize(13).wordBreak(WordBreak.BREAK_ALL).fontColor($r('app.color.muted'))
        Flex({wrap:FlexWrap.Wrap}) {
          Button('取消').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal')).fontSize(14)
            .onClick(() => this.confirm = false)
          Button('仅加载一次').backgroundColor('#005E70').fontColor(Color.White).fontSize(14).onClick(() => this.load())
        }
      } else {
        Button(this.loading ? '加载中…' : this.failed ? '加载失败，重试' : '查看外部图片').fontSize(14)
          .fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .enabled(!this.loading).onClick(() => this.confirm = true)
      }
    }.width('100%').padding(10).borderRadius(12).backgroundColor($r('app.color.paper')).alignItems(HorizontalAlign.Start)
  }
}

@Component
export struct ModelReply {
  @ObjectLink s: Session
  @Prop value:string = ''
  @Prop complete:boolean = true

  private async copyCode(value:string):Promise<void> {
    try {
      const data = pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN,value)
      const property = data.getProperty()
      property.shareOption = pasteboard.ShareOption.LOCALDEVICE
      data.setProperty(property)
      await pasteboard.getSystemPasteboard().setData(data)
      this.s.notify('代码已复制到本机')
    } catch {
      this.s.notify('无法复制，请长按选择正文')
    }
  }

  @Builder
  private paragraph(value:string,heading:boolean) {
    Text() {
      ForEach(value.length > 4000 ? [value] : value.split(/(\*\*[^*]+\*\*|`[^`]+`)/g),(part:string) => {
        if (part.startsWith('**') && part.endsWith('**') && part.length > 4) {
          Span(part.slice(2,-2)).fontWeight(FontWeight.Bold)
        } else if (part.startsWith('`') && part.endsWith('`') && part.length > 2) {
          Span(part.slice(1,-1)).fontFamily('monospace').fontColor($r('app.color.teal'))
        } else {
          Span(part)
        }
      })
    }.width('100%').fontSize(heading ? 18 : 16).lineHeight(heading ? 28 : 24)
      .fontWeight(heading ? FontWeight.Bold : FontWeight.Normal)
      .fontColor($r('app.color.ink')).copyOption(CopyOptions.LocalDevice)
  }

  @Builder
  private grid(block:ReplyBlock) {
    Scroll() {
      Column() {
        ForEach(block.table,(row:string[],i:number) => {
          Row() {
            ForEach(row,(value:string) => {
              Text(value).width(118).fontSize(14).lineHeight(21).padding(7)
                .fontWeight(i ? FontWeight.Normal : FontWeight.Bold).fontColor($r('app.color.ink'))
                .copyOption(CopyOptions.LocalDevice)
            })
          }.alignItems(VerticalAlign.Top).backgroundColor(i ? $r('app.color.paper') : $r('app.color.foam'))
            .border({width:{bottom:1},color:$r('app.color.rule')})
        })
      }
    }.scrollable(ScrollDirection.Horizontal).width('100%').align(Alignment.Start)
  }

  build() {
    Column({space:8}) {
      ForEach(replyBlocks(this.value),(block:ReplyBlock) => {
        if (block.kind === 'image') {
          if (this.complete) {
            ModelIllustration({s:this.s,url:block.url,caption:block.value})
          } else {
            Text('配图 · ' + imageDomain(block.url)).fontSize(14).fontColor($r('app.color.muted'))
          }
        } else if (block.kind === 'table') {
          this.grid(block)
        } else if (block.kind === 'code') {
          Column({space:6}) {
            Row() {
              Text(block.language || '代码').fontSize(13).fontColor($r('app.color.muted')).layoutWeight(1)
              Button('复制代码').height(30).fontSize(13).fontColor($r('app.color.teal'))
                .backgroundColor($r('app.color.foam')).onClick(() => this.copyCode(block.value))
            }
            Text(block.value).width('100%').fontFamily('monospace').fontSize(14).lineHeight(21)
              .copyOption(CopyOptions.LocalDevice).fontColor($r('app.color.ink'))
          }.padding(10).backgroundColor($r('app.color.paper')).borderRadius(10)
        } else if (block.kind === 'flow') {
          ForEach(block.value.split('\n'),(step:string,i:number) => {
            if (i > 0) {
              Text('↓').width('100%').textAlign(TextAlign.Center).fontColor($r('app.color.teal'))
            }
            Text(step).width('100%').fontSize(15).padding(10).textAlign(TextAlign.Center)
              .backgroundColor($r('app.color.foam')).borderRadius(10).fontColor($r('app.color.teal'))
          })
        } else {
          this.paragraph(block.value,block.kind === 'heading')
        }
      })
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
