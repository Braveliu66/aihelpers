import { Account } from './Account'
import { PublisherChoice } from './Publisher'
import { Session } from './Session'
import { pickJpeg } from './BoardPhoto'
import { MarketItem, MarketThread, marketPrice, marketTime } from './MarketData'
import { canDisclose, categories, conditions, ListingDraft, SellerSession, sellerThreads } from './MarketPublishData'
import { RemotePhoto } from './RemotePhoto'

@Extend(Button)
function sellerLink() {
  .fontSize(14).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
}

@Extend(Text)
function sellerNote() {
  .fontSize(14).lineHeight(22).fontColor($r('app.color.muted'))
}

@Component
export struct MarketPublish {
  @ObjectLink s: Session
  onChanged: () => void = () => {}
  private owner: Account | undefined = undefined
  private desk: SellerSession | undefined = undefined
  @State panel: string = ''
  @State ready: boolean = false
  @State sheet: boolean = false
  @State busy: boolean = false
  @State error: string = ''
  @State draft: ListingDraft = new ListingDraft()
  @State name: string = ''
  @State gender: string = ''
  @State show: boolean = false
  @State expanded: string = ''
  @State removal: string = ''
  @State limit: number = 10

  aboutToAppear(): void {
    this.owner = this.s.account
  }

  aboutToDisappear(): void {
    this.owner = undefined
    this.dismiss()
  }

  dismiss(): void {
    this.ready = false
    this.desk?.close()
    this.desk = undefined
    this.busy = false
    this.sheet = false
    this.panel = ''
    this.draft = new ListingDraft()
    this.name = ''
    this.gender = ''
    this.show = false
    this.error = ''
    this.expanded = ''
    this.removal = ''
    this.limit = 10
  }

  async open(panel: string): Promise<void> {
    if (!this.owner || this.owner !== this.s.account || this.s.demo || this.busy) return
    this.ready = false
    this.desk?.close()
    const desk = new SellerSession(this.s)
    this.desk = desk
    this.sheet = true
    this.busy = true
    this.panel = panel
    this.error = ''
    this.expanded = ''
    this.removal = ''
    this.limit = 10
    try {
      await desk.load(panel === '我的商品')
      if (!desk.active() || !desk.me) return
      this.ready = true
      this.name = desk.me.name
      this.gender = canDisclose(desk.me) ? desk.me.gender : ''
      this.show = !!this.gender && desk.me.showGender === true
      if (panel !== '编辑资料' && !desk.me.student) this.error = '发布和管理商品需要本校集市权限。'
    } catch (e) {
      if (desk.active()) this.error = (e as Error).message === 'HTTP 403' ?
        '请先核对本校集市权限。' : '暂时无法读取集市资料，请重新打开。'
    } finally {
      if (desk.active()) this.busy = false
    }
  }

  async choosePhoto(): Promise<void> {
    const desk = this.desk
    if (!desk?.active() || this.busy) return
    this.busy = true
    try {
      const photo = await pickJpeg()
      if (photo && desk.active()) this.draft.photo = photo
    } catch {
      if (desk.active()) this.s.notify('照片处理失败，请重新选择')
    } finally {
      if (desk.active()) this.busy = false
    }
  }

  async save(op: string, item?: MarketItem, buyer?: MarketThread): Promise<void> {
    const desk = this.desk
    if (!desk?.active() || this.busy || this.error || !this.sheet) return
    this.busy = true
    try {
      if (op === 'publish') await desk.publish(this.draft)
      else if (op === 'profile') await desk.profile(this.show)
      else if (item) await desk.manage(op, item, buyer, this.removal === op && this.expanded === item.id)
      else return
      if (this.owner !== this.s.account || !this.owner) return
      this.s.notify(op === 'publish' ? '发布成功，可在我的商品查看' : op === 'profile' ? '集市资料已保存' :
        op === 'sold' ? '已标记售出' : op === 'withdraw' ? '已下架' : op === 'reserve' ? '已为对方预留' : '已取消预留')
      this.dismiss()
      this.onChanged()
    } catch (e) {
      if (!desk.active()) return
      const message = (e as Error).message
      if (message === 'Invalid listing') {
        this.s.notify(this.draft.issue())
      } else if (['HTTP 403', 'HTTP 404', 'HTTP 409'].includes(message)) {
        this.error = '商品、身份或权限已变化，请刷新后再操作。'
      } else {
        this.error = desk.submitted ? '提交结果未确认，请先核对最新记录，避免重复提交。' : '暂时无法核对最新资料，请稍后重试。'
      }
    } finally {
      if (desk.active()) this.busy = false
    }
  }

  @Builder
  choices(options: string[], value: () => string, select: (v: string) => void) {
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(options, (label: string) => {
        Button(label).margin({ right: 6, bottom: 6 }).fontSize(14)
          .backgroundColor(value() === label ? $r('app.color.teal') : $r('app.color.foam'))
          .fontColor(value() === label ? Color.White : $r('app.color.teal')).onClick(() => select(label))
      }, (label: string) => label)
    }.width('100%')
  }

  @Builder
  form() {
    if (this.draft.photo) {
      Image('data:image/jpeg;base64,' + this.draft.photo).width('100%').height(190).objectFit(ImageFit.Contain)
        .accessibilityText('商品照片预览')
    }
    Row({ space: 10 }) {
      Button(this.draft.photo ? '更换照片' : '添加商品照片').sellerLink().onClick(() => this.choosePhoto())
      if (this.draft.photo) {
        Button('移除照片').sellerLink().onClick(() => { this.draft.photo = '' })
      }
    }
    TextInput({ text: this.draft.title, placeholder: '商品标题' }).maxLength(60)
      .onChange((v: string) => { this.draft.title = v })
    Text('商品分类').sellerNote()
    this.choices(categories, () => this.draft.category, (v: string) => { this.draft.category = v })
    Text('成色').sellerNote()
    this.choices(conditions, () => this.draft.condition, (v: string) => { this.draft.condition = v })
    TextInput({ text: this.draft.price, placeholder: '价格（元）' }).type(InputType.NUMBER_DECIMAL).maxLength(10)
      .onChange((v: string) => { this.draft.price = v })
    TextArea({ text: this.draft.description, placeholder: '使用情况、配件与瑕疵（选填）' }).maxLines(5).maxLength(1000)
      .onChange((v: string) => { this.draft.description = v })
    TextInput({ text: this.draft.place, placeholder: '面交区域，建议选择公共场所' }).maxLength(80)
      .onChange((v: string) => { this.draft.place = v })
    PublisherChoice({ s:this.s, selected:this.draft.orgId, change:(id:string) => this.draft.orgId = id })
    Text(this.draft.orgId ? '使用组织署名，不展示个人性别' :
      this.name + (this.show ? ' · 公开性别 ' + this.gender : '')).fontColor($r('app.color.ink'))
    Row({ space: 8 }) {
      Text(this.draft.city ? '威海同城，校外用户也能联系' : '仅本校可见').sellerNote().layoutWeight(1)
      Toggle({ type: ToggleType.Switch, isOn: this.draft.city }).selectedColor($r('app.color.teal'))
        .onChange((v: boolean) => { this.draft.city = v })
    }.width('100%')
    Text(this.draft.issue() || '发布后无法修改内容，请核对照片、价格及可见范围。').sellerNote()
    Button('确认发布').backgroundColor($r('app.color.teal')).width('100%')
      .enabled(!this.draft.issue()).onClick(() => this.save('publish'))
  }

  @Builder
  profile() {
    Text('当前署名 · ' + this.name).sellerNote()
    Button('前往账号资料修改昵称和头像').sellerLink().onClick(() => { this.dismiss(); this.s.open('账号资料') })
    if (this.gender) {
      Row({ space: 8 }) {
        Text('在集市公开性别 · ' + this.gender).sellerNote().layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: this.show }).selectedColor($r('app.color.teal'))
          .onChange((v: boolean) => { this.show = v })
      }.width('100%')
      Button('保存性别展示设置').backgroundColor($r('app.color.teal')).width('100%')
        .onClick(() => this.save('profile'))
    }
  }

  @Builder
  operations(item: MarketItem, buyers: MarketThread[]) {
    if (this.removal) {
      Text('商品和图片将永久删除，未接受的申请会关闭，已接受的聊天保留。此操作无法撤销。')
        .sellerNote().fontColor($r('app.color.amber'))
      Row({ space: 10 }) {
        Button('返回').sellerLink().onClick(() => { this.removal = '' })
        Button(this.removal === 'sold' ? '确认标记售出' : '确认下架').backgroundColor($r('app.color.amber'))
          .onClick(() => this.save(this.removal, item))
      }
    } else {
      if (item.photo) {
        RemotePhoto({ s: this.s, path: 'market/photo/' + item.id, photoHeight: 160 })
      }
      Text(item.category + ' · ' + item.condition + ' · ' + item.place).sellerNote()
      if (item.description) {
        Text(item.description).sellerNote()
      }
      if (item.reserved) {
        Button('取消预留').sellerLink().onClick(() => this.save('release', item))
      } else if (buyers.length) {
        Text('预留后将暂停接收新的联系申请。').sellerNote()
        ForEach(buyers, (buyer: MarketThread) => {
          Row({ space: 8 }) {
            Text(buyer.peer.name).sellerNote().layoutWeight(1)
            Button('为对方预留').sellerLink().onClick(() => this.save('reserve', item, buyer))
          }.width('100%')
        }, (buyer: MarketThread) => buyer.id)
      } else {
        Text('接受买家的联系申请后，可在这里为对方预留。').sellerNote()
      }
      Row({ space: 8 }) {
        Button('标记售出').sellerLink().onClick(() => { this.removal = 'sold' })
        Button('下架').sellerLink().onClick(() => { this.removal = 'withdraw' })
      }
    }
  }

  @Builder
  mine(desk: SellerSession) {
    if (!desk.items.length) {
      Text('暂无在售商品。').sellerNote()
    }
    ForEach(desk.items.slice(0, this.limit), (item: MarketItem) => {
      Column({ space: 8 }) {
        Row({ space: 6 }) {
          Text(item.title).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold).layoutWeight(1)
          Button(this.expanded === item.id ? '收起' : '管理').sellerLink().onClick(() => {
            this.expanded = this.expanded === item.id ? '' : item.id
            this.removal = ''
          })
        }.width('100%')
        Text('¥' + marketPrice(item.price) + (item.reserved ? ' · 已预留' : ' · 在售') +
          (item.scope === 'city' ? ' · 威海同城' : ' · 仅本校')).sellerNote().fontColor($r('app.color.teal'))
        Text(marketTime(item.createdAt) + ' 发布').sellerNote()
        if (this.expanded === item.id) {
          this.operations(item, sellerThreads(desk.threads, item.id))
        }
      }.width('100%').padding(12).backgroundColor($r('app.color.canvas')).borderRadius(16).alignItems(HorizontalAlign.Start)
    }, (item: MarketItem) => item.id)
    if (desk.items.length > this.limit) {
      Button('查看更多').sellerLink().onClick(() => { this.limit += 10 })
    }
  }

  @Builder
  contents() {
    Scroll() {
      Column({ space: 12 }) {
        Text(this.panel).fontSize(20).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        if (this.busy) {
          LoadingProgress().width(32).height(32).color($r('app.color.teal'))
        }
        if (this.error) {
          Text(this.error).sellerNote()
          Button(this.panel === '编辑资料' ? '核对集市资料' : '核对我的商品').sellerLink()
            .onClick(() => this.open(this.panel === '编辑资料' ? '编辑资料' : '我的商品'))
        } else if (this.ready && this.desk?.active()) {
          Column({ space: 12 }) {
            if (this.panel === '发布闲置') {
              this.form()
            } else if (this.panel === '编辑资料') {
              this.profile()
            } else if (this.desk) {
              this.mine(this.desk)
            }
          }.enabled(!this.busy).width('100%').alignItems(HorizontalAlign.Start)
        }
        Button('关闭').sellerLink().enabled(!this.busy).onClick(() => { this.sheet = false })
      }.width('100%').alignItems(HorizontalAlign.Start).padding({ top: 32, bottom: 42, left: 18, right: 18 })
    }
  }

  build() {
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(['发布闲置', '我的商品', '编辑资料'], (label: string) => {
          Button(label).sellerLink().margin({ right: 6, bottom: 4 }).onClick(() => {
            this.open(label)
          })
      })
    }.width('100%').bindSheet(this.sheet, this.contents(), {
      backgroundColor: $r('app.color.paper'), onDisappear: () => this.dismiss()
    })
  }
}
