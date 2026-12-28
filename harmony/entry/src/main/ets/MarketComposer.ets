import { util } from '@kit.ArkTS'
import { Session } from './Session'
import { pickJpeg } from './BoardPhoto'
import { MarketThread, MarketItem, TradeActions, marketMeeting, marketTime } from './MarketData'

@Component
export struct MarketComposer {
  @ObjectLink s: Session
  me: string = ''
  row?: MarketThread
  currentRow?: () => MarketThread | undefined
  item?: MarketItem
  @Prop invitation: string = ''
  @State when: string = ''
  @State place: string = ''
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

  async submit(quick: string = ''): Promise<void> {
    const owner = this.s.account
    const row = this.currentRow ? this.currentRow() : this.row
    if (this.row && (!row || row.id !== this.target)) return
    if (!owner || !this.active || this.busy || !this.actions || (!this.photo && !quick && !this.text.trim())) return
    if (quick && (this.photo || this.retry || !row || row.ended)) return
    this.busy = true
    this.error = ''
    try {
      const result = await this.actions.send(this.photo ? '' : quick || this.text, util.generateRandomUUID(),
        row, this.item, this.photo)
      if (!this.active || owner !== this.s.account) return
      this.retry = false
      if (!this.photo && !quick) this.text = ''
      this.when = ''
      this.photo = ''
      if (!result.id) this.s.notify('已有对话，未重复发送申请')
      this.sent(result.thread)
    } catch {
      if (!this.active || owner !== this.s.account) return
      this.retry = !!this.actions.draft(this.target) || !!this.actions.image(this.target)
      if (quick && this.retry) {
        this.text = this.actions.draft(this.target)
        this.when = ''
      }
      this.error = this.retry ? '发送结果未确认，重试会复用原消息。' : '未能发送，请检查存储和联系权限后刷新。'
    } finally {
      if (this.active) this.busy = false
    }
  }

  pickDate(): void {
    this.getUIContext().showDatePickerDialog({
      selected: new Date(this.when.slice(0, 10) + 'T12:00:00'),
      onDateAccept: (date: Date) => {
        if (this.active && this.when) this.when = date.getFullYear() + '-' +
          String(date.getMonth() + 1).padStart(2, '0') + '-' + String(date.getDate()).padStart(2, '0') + this.when.slice(10)
      }
    })
  }

  pickTime(): void {
    this.getUIContext().showTimePickerDialog({
      selected: new Date(this.when.replace(' ', 'T') + ':00'), useMilitaryTime: true,
      onAccept: (time: TimePickerResult) => {
        if (this.active && this.when) this.when = this.when.slice(0, 11) +
          String(time.hour ?? 0).padStart(2, '0') + ':' + String(time.minute ?? 0).padStart(2, '0')
      }
    })
  }

  @Builder
  meeting() {
    if (this.when) {
      Text('北京时间 · 建议在公共区域见面').fontSize(14).fontColor($r('app.color.muted'))
      Row({ space: 6 }) {
        Button('日期　' + this.when.slice(0, 10)).fontSize(14).onClick(() => this.pickDate())
        Button('时间　' + this.when.slice(11)).fontSize(14).onClick(() => this.pickTime())
      }
      TextInput({ text: this.place, placeholder: '面交地点' }).maxLength(80)
        .onChange((value: string) => { this.place = value })
      Row({ space: 8 }) {
        Button('取消').onClick(() => { this.when = '' })
        Button('发送邀请').backgroundColor($r('app.color.teal')).onClick(() => {
          const value = marketMeeting(this.when, this.place, Date.now())
          if (value) this.submit('面交邀请 · ' + value)
          else this.s.notify('请选择未来时间并填写地点')
        })
      }
    } else {
      Row({ space: 6 }) {
        if (this.invitation) {
          Button('确认面交').fontSize(14).onClick(() => {
            if (marketMeeting(this.invitation.slice(0, 16), this.invitation.slice(19), Date.now())) {
              this.submit('确认面交 · ' + this.invitation)
            } else this.s.notify('邀请已过期，请重新约定')
          })
          Button('拒绝').fontSize(14).onClick(() => this.submit('这个安排不方便，暂不接受面交邀请。'))
        }
        Button(this.invitation ? '改约' : '约面交').fontSize(14).onClick(() => {
          this.when = marketTime(Date.now() + 3600000)
          this.place = ''
        })
      }
    }
  }

  build() {
    Column({ space: 8 }) {
      if (this.row && !this.row.ended && !this.retry && !this.photo) {
        Column({ space: 8 }) {
          this.meeting()
        }.width('100%').alignItems(HorizontalAlign.Start).enabled(!this.busy)
      }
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
      }.width('100%').enabled(!this.busy && !this.when)
      Text('发送记录加密保存在本机。').fontSize(12).fontColor($r('app.color.muted'))
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
