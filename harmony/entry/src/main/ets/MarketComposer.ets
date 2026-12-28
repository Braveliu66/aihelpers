import { util } from '@kit.ArkTS'
import { Session } from './Session'
import { pickJpeg } from './BoardPhoto'
import { MarketThread, MarketItem, TradeActions } from './MarketData'

@Component
export struct MarketComposer {
  @ObjectLink s: Session
  me: string = ''
  row?: MarketThread
  item?: MarketItem
  sent: (thread: string) => void = () => {}
  @State text: string = ''
  @State photo: string = ''
  @State busy: boolean = false
  @State retry: boolean = false
  @State error: string = ''
  private actions?: TradeActions
  private target: string = ''
  private active: boolean = false

  aboutToAppear(): void {
    this.active = true
    this.target = this.row?.id ?? this.item?.id ?? ''
    this.actions = new TradeActions(this.s, this.me, () => this.active)
    try {
      this.text = this.actions.draft(this.target)
      this.photo = this.actions.image(this.target)
      this.retry = !!this.text || !!this.photo
      if (this.item && !this.retry) this.text = '你好，这件闲置还在吗？'
    } catch {
      this.error = '本机记录暂不可用'
      this.actions = undefined
    }
  }

  aboutToDisappear(): void {
    this.active = false
  }

  async choose(): Promise<void> {
    if (this.busy || this.retry || !this.row) return
    const owner = this.s.account
    this.busy = true
    try {
      const photo = await pickJpeg()
      if (this.active && owner === this.s.account) this.photo = photo
    } catch {
      if (this.active && owner === this.s.account) this.error = '图片处理失败，请重新选择'
    } finally {
      if (this.active) this.busy = false
    }
  }

  async submit(): Promise<void> {
    const owner = this.s.account
    if (!owner || !this.active || this.busy || !this.actions || (!this.photo && !this.text.trim())) return
    this.busy = true
    this.error = ''
    try {
      const result = await this.actions.send(this.photo ? '' : this.text, util.generateRandomUUID(),
        this.row, this.item, this.photo)
      if (!this.active || owner !== this.s.account) return
      this.retry = false
      if (!this.photo) this.text = ''
      this.photo = ''
      if (!result.id) this.s.notify('已有对话，未重复发送申请')
      this.sent(result.thread)
    } catch {
      if (!this.active || owner !== this.s.account) return
      this.retry = !!this.actions.draft(this.target) || !!this.actions.image(this.target)
      this.error = this.retry ? '发送结果未确认，重试会复用原消息。' : '未能发送，请检查存储和联系权限后刷新。'
    } finally {
      if (this.active) this.busy = false
    }
  }

  build() {
    Column({ space: 8 }) {
      if (this.item) {
        Text('申请联系卖家 · 对方接受后即可聊天。请勿提前转账。').fontColor($r('app.color.ink'))
      }
      if (this.photo) {
        Text('发送给 ' + this.row?.peer.name).fontColor($r('app.color.ink'))
        Image('data:image/jpeg;base64,' + this.photo).width('100%').height(200).objectFit(ImageFit.Contain)
      } else {
        TextArea({ text: this.text, placeholder: this.item ? '给卖家的留言' : '发消息' }).maxLength(1000).maxLines(4)
          .enabled(!this.busy && !this.retry).onChange((v: string) => { this.text = v })
      }
      if (this.error || this.retry) {
        Text(this.error || '有一条发送结果未确认的消息。').fontSize(14).fontColor($r('app.color.amber'))
      }
      Row({ space: 8 }) {
        if (this.retry) {
          Button('放弃重试').onClick(() => {
            if (this.actions?.discard(this.target)) {
              this.retry = false
              this.text = ''
              this.photo = ''
              this.error = ''
            }
          })
        } else if (this.row) {
          Button(this.photo ? '取消图片' : '图片').onClick(() => {
            if (this.photo) this.photo = ''
            else this.choose()
          })
          if (!this.photo && !this.row.ended && !this.text) {
            Button(this.row.selling ? '询问时间' : '询价').onClick(() => {
              this.text = this.row?.selling ? '今天方便面交吗？' : '价格可以优惠吗？'
            })
          }
        }
        Blank()
        Button(this.retry ? '重试原消息' : this.item ? '发送申请' : this.photo ? '发送图片' : '发送')
          .backgroundColor($r('app.color.teal')).enabled(!!this.photo || !!this.text.trim()).onClick(() => this.submit())
      }.width('100%').enabled(!this.busy)
      Text('发送记录加密保存在本机。').fontSize(12).fontColor($r('app.color.muted'))
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
