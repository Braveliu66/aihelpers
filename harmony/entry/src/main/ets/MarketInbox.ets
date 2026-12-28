import { Session } from './Session'
import { MarketComposer } from './MarketComposer'
import { MarketTools } from './MarketTools'
import { RemotePhoto } from './RemotePhoto'
import { MarketItem, marketPrice, marketInvitation, marketFavorite } from './MarketData'
import { TradeActions, tradeHistory, combineMessages, readMarket, MarketThread, MarketMessage, MarketRelation, marketGroups, marketHeading, marketTime,
  pendingPage, matchesTab, identity } from './MarketData'

@Extend(Text)
function tradeHint() {
  .fontColor($r('app.color.muted')).fontSize(14).lineHeight(21)
}

@Component
export struct MarketInbox {
  @ObjectLink s: Session
  me: string = ''
  name: string = ''
  reload: () => void = () => {}
  initial: string = ''
  @State goods: MarketItem | undefined = undefined
  @Prop threads: MarketThread[] = []
  @Prop restricted: MarketThread[] = []
  @Prop relationsList: MarketRelation[] = []
  @Prop schoolsReady: boolean = false
  @State zoom: string = ''
  @State tab: number = 0
  @State expanded: string = ''
  @State requests: boolean = false
  @State folded: boolean = false
  @State relations: boolean = false
  @State sheet: boolean = false
  @State selected: MarketThread | undefined = undefined
  @State incoming: MarketMessage[] = []
  @State messages: MarketMessage[] = []
  @State busy: boolean = false
  @State after: string = ''
  @State error: string = ''
  private version: number = 0

  aboutToAppear(): void {
    this.selectTab(0)
    this.relations = this.initial === 'relations'
    const row = this.threads.find((r: MarketThread) => r.id === this.initial)
    if (row) this.preview(row, '')
  }

  selectTab(tab: number): void {
    this.tab = tab
    const active = marketGroups(this.threads, tab).find((rows: MarketThread[]) =>
      rows.some((row: MarketThread) => !row.folded))
    this.expanded = active ? active[0].item : ''
    this.folded = false
  }

  async detail(row: MarketThread, favorite: boolean = false): Promise<void> {
    const owner = this.s.account
    if (!owner || this.busy || this.s.demo || !this.sheet || row.ended) return
    const version = ++this.version
    this.busy = true
    try {
      const actions = new TradeActions(this.s, this.me, () => version === this.version && this.sheet)
      const goods = await actions.item(row)
      if (owner !== this.s.account || version !== this.version) return
      if (favorite && !row.selling && goods.favorite === this.goods?.favorite) {
        await marketFavorite(this.s, goods.id, !goods.favorite)
        if (owner !== this.s.account || version !== this.version) return
        goods.favorite = !goods.favorite
      }
      this.goods = goods
    } catch {
      if (owner !== this.s.account || version !== this.version) return
      this.goods = undefined
      this.s.notify(favorite ? '收藏状态未确认，请重新查看。' : '商品已移除、当前不可见或暂时无法加载。')
    } finally {
      if (version === this.version) this.busy = false
    }
  }

  async update(row: MarketThread, op: string = ''): Promise<void> {
    const owner = this.s.account
    if (!owner || this.busy || this.s.demo || !this.sheet) return
    const version = ++this.version
    this.busy = true
    let refresh: MarketThread | undefined = undefined
    try {
      const actions = new TradeActions(this.s, this.me, () => version === this.version)
      if (op === 'ack') await actions.receive(row, this.incoming)
      else if (op) await actions.act(op, row)
      if (version !== this.version || owner !== this.s.account) return
      const box = await readMarket(this.s, false)
      if (version !== this.version || owner !== this.s.account) return
      if (!box || box.me.id !== this.me) throw new Error('Unavailable')
      this.threads = box.threads
      this.restricted = box.restricted
      this.relationsList = box.relations
      this.schoolsReady = box.schoolsReady
      if (op !== 'finish' && op !== 'ignore') refresh = box.threads.find((r: MarketThread) => r.id === row.id)
      if (!refresh) this.clearPreview()
    } catch {
      if (version !== this.version || owner !== this.s.account) return
      this.incoming = []
      this.messages = []
      this.after = ''
      this.error = '请刷新确认最新对话和联系权限。'
    } finally {
      if (version === this.version) this.busy = false
    }
    if (refresh) this.preview(refresh, '')
  }

  aboutToDisappear(): void {
    this.clearPreview()
  }

  clearPreview(): void {
    this.version++
    this.goods = undefined
    this.sheet = false
    this.incoming = []
    this.messages = []
    this.selected = undefined
    this.zoom = ''
    this.after = ''
    this.error = ''
    this.busy = false
  }

  async preview(row: MarketThread, cursor: string): Promise<void> {
    const owner = this.s.account
    if (!owner || this.busy || this.s.demo) return
    const version = ++this.version
    this.busy = true
    this.error = ''
    this.goods = undefined
    this.selected = row
    this.sheet = true
    try {
      const page = await pendingPage(this.s, row, cursor, () => version === this.version && this.sheet, this.me)
      if (version !== this.version || owner !== this.s.account) return
      this.incoming = page.messages
      this.messages = combineMessages(cursor ? this.messages : tradeHistory(this.s, this.me, row.id), page.messages)
      this.after = page.messages.length && (page.more || page.messages.length === 100) ?
        page.messages[page.messages.length - 1].id : ''
      if (page.partial) this.error = '部分消息暂时无法获取。'
    } catch {
      if (version !== this.version || owner !== this.s.account) return
      this.incoming = []
      this.messages = []
      this.after = ''
      this.error = '暂时无法查阅，请返回后刷新。'
    } finally {
      if (version === this.version) this.busy = false
    }
  }

  @Builder
  listing(row: MarketThread) {
    if (row.ended || !row.title) {
      Text(row.ended === 'sold' ? '商品已售出' : row.ended ? '商品已下架' : '商品暂不可见').tradeHint()
    } else {
      Row({ space: 10 }) {
        if (row.photo) {
          RemotePhoto({ s: this.s, path: 'market/photo/' + row.item, photoHeight: 54 }).width(54)
        }
        Column({ space: 4 }) {
          Text(row.title).fontWeight(FontWeight.Bold).maxLines(1).fontColor($r('app.color.ink'))
          Text('¥' + marketPrice(row.price) + ' · ' +
            (row.reservedHere ? '已为本次交易预留' : row.reserved ? '已预留' : '在售')).tradeHint()
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        Button(this.goods ? '收起' : '详情').fontSize(14).onClick(() => {
          if (this.goods) this.goods = undefined
          else this.detail(row)
        })
      }.width('100%')
      if (this.goods) {
        if (this.goods.photo) {
          RemotePhoto({ s: this.s, path: 'market/photo/' + row.item })
        }
        Text(this.goods.category + ' · ' + this.goods.condition +
          (this.goods.scope === 'city' ? ' · 威海同城' : ' · 仅本校')).tradeHint()
        if (this.goods.description) {
          Text(this.goods.description).fontColor($r('app.color.ink')).lineHeight(24)
        }
        Text('面交 · ' + this.goods.place).tradeHint()
        Text(marketTime(this.goods.createdAt) + ' 发布').tradeHint()
        Text(this.goods.seller.name + ' · ' + identity(this.goods.seller) + ' ' + this.goods.seller.school).tradeHint()
        if (!row.selling) {
          Button(this.goods.favorite ? '取消收藏' : '收藏').onClick(() => this.detail(row, true))
        }
      }
      if (row.selling && row.state === 'accepted') {
        MarketTools({ s: this.s, me: this.me, row: row, changed: () => this.update(row) })
      }
    }
    if (!row.selling && this.goods) {
      MarketTools({ s: this.s, me: this.me, peer: row.peer, row: row, item: this.goods, changed: this.reload })
    } else {
      MarketTools({ s: this.s, me: this.me, peer: row.peer, row: row, changed: this.reload })
    }
  }

  @Builder
  controls(row: MarketThread) {
    Row({ space: 8 }) {
      Button('刷新对话').fontSize(14).onClick(() => this.update(row))
      if (row.unread && row.lastId) {
        Button('标记已读').fontSize(14).onClick(() => this.update(row, 'read'))
      }
      if (row.state === 'accepted' && !row.folded && row.lastId) {
        Button('结束聊天').fontSize(14).onClick(() => this.update(row, 'finish'))
      }
    }.enabled(!this.busy)
    if (this.incoming.length) {
      Button('本批 ' + this.incoming.length + ' 条保存到本机并确认收妥').enabled(!this.busy)
        .onClick(() => this.update(row, 'ack'))
      Text('收妥后中转件会清除，其他设备将无法再领取。').tradeHint()
    }
    if (!this.error) {
      if (row.state === 'accepted') {
        ForEach([row], (current: MarketThread) => {
          MarketComposer({ s: this.s, me: this.me, row: current, currentRow: () => this.selected,
            sent: () => { if (this.selected) this.update(this.selected) },
            invitation: marketInvitation(this.selected ?? current, this.messages[this.messages.length - 1], Date.now()) })
            .enabled(!this.busy)
        }, (current: MarketThread) => current.id + current.ended)
      } else if (row.selling) {
        Row({ space: 10 }) {
          Button('忽略申请').onClick(() => this.update(row, 'ignore'))
          Button('接受并聊天').backgroundColor($r('app.color.teal')).onClick(() => this.update(row, 'accept'))
        }.enabled(!this.busy)
      } else {
        Text('联系申请已发送，等待卖家接受。').tradeHint()
      }
    }
  }

  @Builder
  avatar(name: string, mine: boolean) {
    Text(Array.from(name.trim())[0] || (mine ? '我' : '对')).fontSize(15).fontWeight(FontWeight.Bold)
      .fontColor(mine ? Color.White : $r('app.color.teal')).width(34).height(34).borderRadius(17)
      .backgroundColor(mine ? $r('app.color.teal') : $r('app.color.foam')).textAlign(TextAlign.Center)
  }

  @Builder
  bubble(message: MarketMessage) {
    Row({ space: 8 }) {
      if (!message.mine) {
        this.avatar(this.selected?.peer.name ?? '', false)
      }
      if (message.photo) {
        Image('data:image/jpeg;base64,' + message.photo).width(this.zoom === message.id ? '80%' : 168)
          .height(this.zoom === message.id ? 440 : 168).objectFit(ImageFit.Contain)
          .borderRadius(12).accessibilityText('交易消息图片')
          .onClick(() => { this.zoom = this.zoom === message.id ? '' : message.id })
      } else {
        Text(message.text).fontSize(16).lineHeight(23).fontColor($r('app.color.ink'))
          .constraintSize({ maxWidth: '80%' }).padding({ left: 13, right: 13, top: 10, bottom: 10 })
          .backgroundColor(message.mine ? $r('app.color.foam') : $r('app.color.canvas'))
          .borderRadius({ topLeft: message.mine ? 16 : 4, topRight: message.mine ? 4 : 16, bottomLeft: 16, bottomRight: 16 })
      }
      if (message.mine) {
        this.avatar(this.name, true)
      }
    }.width('100%').alignItems(VerticalAlign.Top).justifyContent(message.mine ? FlexAlign.End : FlexAlign.Start)
  }

  @Builder
  previewPanel() {
    Scroll() {
      Column({ space: 12 }) {
        Text(this.selected?.peer.name ?? '').fontColor($r('app.color.ink')).fontSize(20).fontWeight(FontWeight.Bold)
        Text(this.selected?.blocked || this.selected?.mode !== 'normal' ? '联系受限，仅显示本机已保存的聊天。' :
          '显示本机记录和近 72 小时仍待接收的消息。请勿提前转账。').tradeHint()
        if (this.selected && !this.error && !this.selected.blocked && this.selected.mode === 'normal') {
          Text(identity(this.selected.peer)).tradeHint()
          ForEach([this.selected], (row: MarketThread) => {
            Column({ space: 8 }) {
              this.listing(row)
            }.width('100%').alignItems(HorizontalAlign.Start).enabled(!this.busy)
          }, (row: MarketThread) => JSON.stringify(row))
        }
        ForEach(this.messages, (message: MarketMessage, index: number) => {
          if (index === 0 || message.at - this.messages[index - 1].at >= 300000) {
            Text(marketTime(message.at)).tradeHint().fontSize(12).textAlign(TextAlign.Center).width('100%')
          }
          this.bubble(message)
        }, (message: MarketMessage) => message.id)
        if (this.error) {
          Text(this.error).tradeHint()
        }
        if (this.busy) {
          LoadingProgress().width(30).height(30).color($r('app.color.teal'))
        } else if (this.after) {
          Button('下一页').backgroundColor($r('app.color.teal')).onClick(() => {
            if (this.selected) this.preview(this.selected, this.after)
          })
        } else if (!this.messages.length && !this.error) {
          Text('当前没有待接收消息，已收妥的记录请在原设备查看。').tradeHint()
        }
        if (this.selected && !this.selected.blocked && this.selected.mode === 'normal') {
          this.controls(this.selected)
        }
      }.padding({ top: 32, bottom: 42, left: 18, right: 18 }).width('100%').alignItems(HorizontalAlign.Start)
    }
  }

  @Builder
  contact(row: MarketThread) {
    Row({ space: 8 }) {
      this.avatar(row.peer.name, false)
      Column({ space: 4 }) {
        Text(row.peer.name).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
        Text(identity(row.peer)).tradeHint()
      }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      Column({ space: 4 }) {
        Text(marketTime(row.lastAt).slice(5)).tradeHint().fontSize(12)
        Text(row.unread ? row.unread + ' 条未读' : '查看对话').tradeHint().fontColor($r('app.color.teal'))
      }.alignItems(HorizontalAlign.End)
      Image($r('app.media.mint_chevron_right')).width(15).height(15)
    }.width('100%').padding({ top: 6, bottom: 6 }).onClick(() => this.preview(row, ''))
  }

  @Builder
  group(rows: MarketThread[]) {
    Column({ space: 10 }) {
      Row({ space: 8 }) {
        if (rows[0].photo && !rows[0].ended) {
          RemotePhoto({ s: this.s, path: 'market/photo/' + rows[0].item, photoHeight: 48 }).width(48)
        }
        Column({ space: 5 }) {
          Text(marketHeading(rows[0])).fontSize(17).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
          Text((rows[0].selling ? '我卖的' : '我买的') + ' · ' + rows.length + ' 人 · ' +
            rows.reduce((count: number, r: MarketThread) => count + r.unread, 0) + ' 未读').tradeHint()
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        Text(this.expanded === rows[0].item ? '收起' : '展开').tradeHint().fontColor($r('app.color.teal'))
      }.width('100%').onClick(() => { this.expanded = this.expanded === rows[0].item ? '' : rows[0].item })
      if (this.expanded === rows[0].item) {
        ForEach(rows, (row: MarketThread) => {
          Divider().color($r('app.color.rule'))
          this.contact(row)
        }, (row: MarketThread) => row.id)
      }
    }.width('100%').padding(16).borderRadius(18).backgroundColor($r('app.color.paper'))
  }

  @Builder
  groups(active: MarketThread[][], ended: MarketThread[][], pending: MarketThread[]) {
    if (pending.length) {
      Column({ space: 8 }) {
        Text('联系申请 · ' + pending.length + (this.requests ? '   收起' : '   展开')).fontColor($r('app.color.teal'))
          .width('100%').onClick(() => { this.requests = !this.requests })
        if (this.requests) {
          ForEach(pending, (row: MarketThread) => {
            Divider().color($r('app.color.rule'))
            Text((row.selling ? '待处理' : '等待卖家接受') + ' · ' + marketHeading(row)).tradeHint()
            this.contact(row)
          }, (row: MarketThread) => JSON.stringify(row))
        }
      }.alignItems(HorizontalAlign.Start).width('100%').padding(16).borderRadius(18).backgroundColor($r('app.color.paper'))
    }
    ForEach(active, (rows: MarketThread[]) => {
      this.group(rows)
    }, (rows: MarketThread[]) => this.tab + JSON.stringify(rows))
    if (ended.length) {
      Button('已结束聊天 · ' + ended.length + ' 件').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => { this.folded = !this.folded })
      if (this.folded) {
        ForEach(ended, (rows: MarketThread[]) => {
          this.group(rows)
        }, (rows: MarketThread[]) => this.tab + JSON.stringify(rows))
      }
    } else if (!active.length && !pending.length) {
      Text(this.tab === 3 ? '没有未读消息' : '暂无相关对话').tradeHint()
    }
  }

  @Builder
  conversations(groups: MarketThread[][]) {
    this.groups(groups.filter((rows: MarketThread[]) => rows.some((row: MarketThread) => !row.folded)),
      groups.filter((rows: MarketThread[]) => rows.every((row: MarketThread) => row.folded)),
      this.threads.filter((row: MarketThread) => row.state === 'pending' && matchesTab(row, this.tab)))
  }

  build() {
    Column({ space: 12 }) {
      if (!this.schoolsReady) {
        Text('部分消息服务暂不可用，请稍后刷新。').tradeHint()
      }
      Scroll() {
        Row({ space: 6 }) {
          ForEach(['全部', '我买的', '我卖的', '未读'], (label: string, i: number) => {
            Button(label).fontSize(14).fontColor(this.tab === i ? Color.White : $r('app.color.teal'))
              .backgroundColor(this.tab === i ? $r('app.color.teal') : $r('app.color.paper')).onClick(() => {
                this.selectTab(i)
              })
          })
        }
      }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
      this.conversations(marketGroups(this.threads, this.tab))
      if (this.relationsList.length || this.restricted.length || this.relations) {
        Button('屏蔽与黑名单').fontSize(14).fontColor($r('app.color.teal')).backgroundColor(Color.Transparent)
          .onClick(() => { this.relations = !this.relations })
        if (this.relations) {
          if (!this.relationsList.length && !this.restricted.length) {
            Text('还没有设置联系限制').tradeHint()
          }
          ForEach(this.relationsList, (rule: MarketRelation) => {
            Text(rule.peer.name + (rule.mode === 'block' ? ' · 黑名单' : ' · 已屏蔽')).tradeHint()
            MarketTools({ s: this.s, me: this.me, peer: rule.peer, mode: rule.mode, changed: this.reload })
          }, (rule: MarketRelation) => rule.peer.id + rule.mode)
          ForEach(this.restricted, (row: MarketThread) => {
            Button(row.peer.name + ' · 查看本机记录').fontSize(14).onClick(() => {
              try {
                this.messages = tradeHistory(this.s, this.me, row.id)
                this.selected = row
                this.sheet = true
              } catch {
                this.s.notify('暂时无法读取本机记录。')
              }
            })
          }, (row: MarketThread) => row.id)
        }
      }
    }.width('100%').bindSheet(this.sheet, this.previewPanel(), {
      backgroundColor: $r('app.color.paper'), onDisappear: () => this.clearPreview()
    })
  }
}
