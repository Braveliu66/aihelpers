import { Account } from './Account'
import { Session } from './Session'
import { MarketItem, MarketPerson, MarketThread, TradeActions } from './MarketData'
import { SellerSession } from './MarketPublishData'

@Extend(Button)
function tradeLink() {
  .fontSize(14).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
}

const labels: Record<string, string> = {
  'mute': '屏蔽用户', 'block': '拉黑', 'report': '举报用户', 'reportItem': '举报商品',
  'release': '取消预留', 'reserve': '为对方预留', 'sold': '标记售出', 'withdraw': '下架'
}

@Component
export struct MarketTools {
  @ObjectLink s: Session
  me: string = ''
  peer?: MarketPerson
  item?: MarketItem
  row?: MarketThread
  mode: string = 'normal'
  changed: () => void = () => {}
  @State op: string = ''
  @State reason: string = ''
  @State busy: boolean = false
  @State more: boolean = false
  private owner?: Account
  private desk?: SellerSession

  aboutToAppear(): void {
    this.owner = this.s.account
  }

  aboutToDisappear(): void {
    this.owner = undefined
    this.desk?.close()
  }

  async apply(): Promise<void> {
    if (!this.owner || this.owner !== this.s.account || this.busy || this.s.demo || !this.op) return
    this.busy = true
    try {
      const actions = new TradeActions(this.s, this.me, () => !!this.owner)
      if (this.peer) {
        await actions.moderate(this.op, this.peer, this.mode, this.reason, this.item, this.row)
      } else {
        const goods = this.item ?? (this.row ? await actions.item(this.row) : undefined)
        if (!goods || this.owner !== this.s.account || goods.seller.id !== this.me ||
          (this.row && goods.reserved !== this.row.reserved)) throw new Error('Changed listing')
        const desk = new SellerSession(this.s)
        this.desk = desk
        await desk.load()
        await desk.manage(this.op, goods, this.row, true)
      }
      if (this.owner !== this.s.account || !this.owner) return
      if (this.op.startsWith('report')) {
        this.s.notify('举报已提交')
        this.op = ''
        this.more = false
      } else {
        this.s.notify('已' + this.label(this.op))
        this.op = ''
        this.more = false
        this.changed()
      }
    } catch {
      if (this.owner && this.owner === this.s.account) this.s.notify('操作结果未确认，请刷新后核对。')
    } finally {
      if (this.owner) this.busy = false
    }
  }

  label(op: string): string {
    return op === 'normal' ? this.mode === 'block' ? '解除拉黑' : '解除屏蔽' : labels[op]
  }

  @Builder
  choice(op: string) {
    Button(this.label(op)).tradeLink().margin({ right: 6, bottom: 6 }).onClick(() => {
      this.op = op
      this.reason = ''
    })
  }

  @Builder
  confirm() {
    Text(this.label(this.op) + ' · ' + (this.peer?.name ?? this.item?.title ?? this.row?.title ?? ''))
      .fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    if (this.op.startsWith('report')) {
      TextArea({ text: this.reason, placeholder: '举报原因，最多 300 字' }).maxLines(4).maxLength(300)
        .onChange((value: string) => { this.reason = value })
    } else {
      Text(this.op === 'mute' ? '隐藏对方的商品和联系申请。消息静默接收，不提醒、不计未读，对方不会收到屏蔽提示。' :
        this.op === 'block' ? '双方将无法发送新消息或联系申请，已收到的聊天保留。' :
        this.op === 'normal' ? '不补发之前的消息提醒。对方设置的联系限制仍然有效。' :
        this.op === 'reserve' ? '为 ' + this.row?.peer.name + ' 预留后会暂停新的联系申请。' :
        this.op === 'release' ? '取消预留后，其他买家可申请联系。' : '商品和图片将删除，聊天保留。此操作无法撤销。')
        .fontSize(14).lineHeight(22).fontColor($r('app.color.muted'))
    }
    Row({ space: 8 }) {
      Button('取消').tradeLink().onClick(() => { this.op = '' })
      Button(this.op.startsWith('report') ? '提交' : '确认').backgroundColor($r('app.color.teal'))
        .enabled(!this.op.startsWith('report') || !!this.reason.trim()).onClick(() => this.apply())
    }
  }

  build() {
    Column({ space: 8 }) {
      if (this.op) {
        this.confirm()
      } else if (this.peer) {
        Flex({ wrap: FlexWrap.Wrap }) {
          if (this.item) {
            this.choice('reportItem')
          }
          Button(this.more ? '收起' : '更多 ···').tradeLink().margin({ right: 6, bottom: 6 })
            .onClick(() => { this.more = !this.more })
          if (this.more) {
            if (this.mode === 'normal') {
              this.choice('mute')
            } else {
              this.choice('normal')
            }
            if (this.mode !== 'block') {
              this.choice('block')
            }
            this.choice('report')
          }
        }.width('100%')
      } else {
        Flex({ wrap: FlexWrap.Wrap }) {
          if (this.item?.reserved || this.row?.reserved) {
            this.choice('release')
          } else if (this.row) {
            this.choice('reserve')
          }
          this.choice('sold')
          this.choice('withdraw')
        }.width('100%')
      }
    }.width('100%').alignItems(HorizontalAlign.Start).enabled(!this.busy)
  }
}
