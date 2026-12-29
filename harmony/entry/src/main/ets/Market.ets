import { MarketPublish } from './MarketPublish'
import { ProfileAvatar } from './ProfileAvatar'
import { MarketTools } from './MarketTools'
import { Account } from './Account'
import { parseGoods } from './MarketData'
import { Session } from './Session'
import { RemotePhoto } from './RemotePhoto'
import { MarketComposer } from './MarketComposer'
import { MarketInbox } from './MarketInbox'
import { MarketBox, MarketFilter, MarketItem, MarketPerson, MarketThread, identity, marketFavorite, marketPrice,
  contactThread, marketScope, marketTime, readGoods, readMarket, scopes } from './MarketData'

const sorts = ['最新发布', '价格从低到高', '价格从高到低']
const periods = ['不限时间', '近 24 小时', '近 7 天', '近 30 天']

@Extend(Text)
function marketHint() {
  .fontSize(14).lineHeight(21).fontColor($r('app.color.muted'))
}

@Extend(Button)
function marketLink() {
  .fontSize(14).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
}

@Component
export struct Market {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State box: MarketBox | undefined = undefined
  @State scope: string = ''
  @State items: MarketItem[] = []
  @State saved: string[] = []
  @State filter: MarketFilter = new MarketFilter()
  @State draft: MarketFilter = new MarketFilter()
  @State limit: number = 12
  @State filtering: boolean = false
  @State asking: boolean = false
  @State profile: boolean = false
  @State sheet: boolean = false
  @State selected: MarketItem | undefined = undefined
  @State busy: boolean = false
  @State error: string = ''
  private version: number = 0
  private owner?: Account

  aboutToAppear(): void {
    this.owner = this.s.account
    this.load()
  }

  aboutToDisappear(): void {
    this.version++
    this.owner = undefined
    this.sheet = false
  }

  async load(enter: boolean = false, area: string = ''): Promise<void> {
    const owner = this.s.account
    if (!owner || this.owner !== owner || this.s.demo || this.busy) return
    const version = ++this.version
    this.error = ''
    this.busy = true
    this.sheet = false
    this.selected = undefined
    this.items = []
    this.saved = []
    this.limit = 12
    try {
      let box = this.box
      if (!area || !box) {
        this.box = undefined
        box = await readMarket(this.s, enter)
        if (!box || version !== this.version || this.s.account !== owner) return
        this.box = box
      }
      if (this.page === '交易消息') return
      const next = marketScope(box.me, area || this.scope)
      if (next !== this.scope) {
        this.filter = new MarketFilter()
        this.filtering = false
        this.scope = next
      }
      const saved = this.s.cache.preview('market/items?scope=' + next)
      if (saved) {
        try {
          this.items = parseGoods(saved)
          this.saved = this.items.filter((row: MarketItem) => row.favorite).map((row: MarketItem) => row.id)
        } catch { this.items = [] }
      }
      const items = await readGoods(this.s, next)
      if (version !== this.version || this.s.account !== owner) return
      this.items = items
      this.saved = items.filter((row: MarketItem) => row.favorite).map((row: MarketItem) => row.id)
    } catch (e) {
      if (version !== this.version || this.s.account !== owner) return
      this.items = []
      this.saved = []
      this.selected = undefined
      this.sheet = false
      this.error = (e as Error).message === 'HTTP 403' ?
        '本校集市权限已变化，请刷新。' : '暂时无法读取集市，请稍后重试。'
    } finally {
      if (version === this.version) this.busy = false
    }
  }

  async favorite(item: MarketItem): Promise<void> {
    const owner = this.s.account
    const version = this.version
    if (!owner || this.owner !== owner || this.s.demo || !this.box || item.seller.id === this.box.me.id || this.busy) return
    const add = !this.saved.includes(item.id)
    this.busy = true
    try {
      const fresh = await readGoods(this.s, this.scope)
      if (version !== this.version || owner !== this.s.account || !this.sheet) return
      if (!fresh.some((r: MarketItem) => r.id === item.id && r.seller.id === item.seller.id && r.favorite !== add)) {
        throw new Error('HTTP 409')
      }
      await marketFavorite(this.s, item.id, add)
      if (version !== this.version || owner !== this.s.account) return
      this.saved = add ? this.saved.concat([item.id]) : this.saved.filter((key: string) => key !== item.id)
      if (!add && this.scope === 'favorites') {
        this.sheet = false
        this.items = this.items.filter((row: MarketItem) => row.id !== item.id)
      }
      this.s.notify(add ? '已收藏' : '已取消收藏')
    } catch (e) {
      if (version !== this.version || owner !== this.s.account) return
      if (['HTTP 403', 'HTTP 404', 'HTTP 409'].includes((e as Error).message)) {
        this.sheet = false
        this.items = []
        this.error = '商品状态或权限已变化，请刷新。'
      } else {
        this.s.notify('收藏状态未确认，请刷新后重试')
      }
    } finally {
      if (version === this.version) this.busy = false
    }
  }

  @Builder
  choices(options: string[], selected: () => string, choose: (label: string) => void) {
    Scroll() {
      Row({ space: 6 }) {
        ForEach(options, (name: string) => {
          Button(name).fontSize(14).backgroundColor(selected() === name ? $r('app.color.teal') : $r('app.color.paper'))
            .fontColor(selected() === name ? Color.White : $r('app.color.ink')).onClick(() => {
              if (!this.filtering) this.limit = 12
              choose(name)
            })
        }, (name: string) => name)
      }
    }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).width('100%')
  }

  @Builder
  filters(me: MarketPerson) {
    this.choices(me.student ? Object.values(scopes) : ['威海同城', '我的收藏'], () => scopes[this.scope],
      (name: string) => {
        const scope = Object.keys(scopes).find((key: string) => scopes[key] === name)
        if (scope && scope !== this.scope) this.load(false, scope)
      })
    Row({ space: 8 }) {
      Search({ value: this.filter.term, placeholder: '搜闲置、描述或面交地点' }).height(42).layoutWeight(1)
        .backgroundColor($r('app.color.paper')).onChange((v: string) => { this.filter.term = v; this.limit = 12 })
      Button(this.filter.count() ? '筛选 · ' + this.filter.count() : '筛选').marketLink().onClick(() => {
        this.draft = this.filter.copy()
        this.filtering = true
      }).bindSheet(this.filtering, this.advanced(), {
        backgroundColor: $r('app.color.canvas'), onDisappear: () => { this.filtering = false }
      })
    }.width('100%')
    this.choices(['全部', '教材', '数码', '出行', '生活', '服饰', '运动', '娱乐', '其他'],
      () => this.filter.category || '全部', (name: string) => this.filter.category = name === '全部' ? '' : name)
  }

  @Builder
  advanced() {
    Scroll() {
      Column({ space: 12 }) {
        Text('筛选闲置').fontSize(20).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text('排序').marketHint()
        this.choices(sorts, () => sorts[this.draft.sort], (name: string) => this.draft.sort = sorts.indexOf(name))
        Row({ space: 8 }) {
          TextInput({ text: this.draft.min, placeholder: '最低价（元）' }).layoutWeight(1).maxLength(10)
            .type(InputType.NUMBER_DECIMAL).onChange((v: string) => { this.draft.min = v })
          TextInput({ text: this.draft.max, placeholder: '最高价（元）' }).layoutWeight(1).maxLength(10)
            .type(InputType.NUMBER_DECIMAL).onChange((v: string) => { this.draft.max = v })
        }.width('100%')
        if (!this.draft.valid()) {
          Text('请检查价格范围，金额最多保留两位小数。').marketHint().fontColor($r('app.color.amber'))
        }
        Text('成色').marketHint()
        this.choices(['全部成色', '全新', '几乎全新', '轻微使用', '明显使用', '需维修'],
          () => this.draft.condition || '全部成色', (name: string) => this.draft.condition = name === '全部成色' ? '' : name)
        Text('发布时间').marketHint()
        this.choices(periods, () => periods[this.draft.period], (name: string) => this.draft.period = periods.indexOf(name))
        this.choices(['全部学校'].concat(Array.from(new Set<string>(this.items.map((row: MarketItem) =>
          row.seller.school).filter((name: string) => !!name)))), () => this.draft.school || '全部学校',
          (name: string) => this.draft.school = name === '全部学校' ? '' : name)
        Row({ space: 8 }) {
          Button('取消').marketLink().onClick(() => { this.filtering = false })
          Button('清空条件').marketLink().onClick(() => {
            this.filter = new MarketFilter()
            this.limit = 12
            this.filtering = false
          })
          Button('应用').backgroundColor($r('app.color.teal')).layoutWeight(1).enabled(this.draft.valid()).onClick(() => {
            this.filter = this.draft.copy()
            this.limit = 12
            this.filtering = false
          })
        }.width('100%')
      }.alignItems(HorizontalAlign.Start).width('100%').padding({ top: 36, left: 18, right: 18, bottom: 42 })
    }
  }

  @Builder
  price(item: MarketItem, detail: boolean) {
    Row({ space: 5 }) {
      Text('¥' + marketPrice(item.price)).fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
        .fontSize(detail ? 24 : 17).layoutWeight(1)
      Text(item.reservedForMe ? '为我预留' : item.reserved ? '已预留' : detail ? '在售' : item.condition)
        .marketHint().fontSize(12)
    }.width('100%')
  }

  @Builder
  card(item: MarketItem) {
    Column({ space: 8 }) {
      if (item.photo && !this.busy) {
        RemotePhoto({ s: this.s, path: 'market/photo/' + item.id, photoHeight: 124 })
      } else {
        Stack() {
          Image($r('app.media.mint_shopping_bag')).width(34).height(34)
        }.width('100%').height(124).backgroundColor($r('app.color.foam')).borderRadius(14)
      }
      Text(item.title).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold).fontSize(16).lineHeight(23)
        .maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
      this.price(item, false)
      Text(identity(item.seller)).marketHint().fontSize(13).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
      Text(item.place).marketHint().fontSize(12).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
    }.width('48.7%').alignItems(HorizontalAlign.Start).padding(10).backgroundColor($r('app.color.paper'))
      .borderRadius(18).margin({ bottom: 10 }).enabled(!this.busy).onClick(() => { this.selected = item; this.sheet = true })
  }

  openTrade(thread: string): void {
    this.sheet = false
    this.s.open('交易消息', thread)
  }

  @Builder
  contactSeller(item: MarketItem, box: MarketBox, thread: MarketThread | undefined) {
    if (thread) {
      Button('查看对话').marketLink().onClick(() => this.openTrade(thread.id))
    } else if (item.reserved) {
      Text('商品已预留，暂不能申请联系。').marketHint()
    } else if (this.asking) {
      MarketComposer({ s: this.s, item: item, me: box.me.id, sent: (key: string) => this.openTrade(key) })
    } else {
      Button('我想要 · 联系卖家').marketLink().enabled(!this.busy).onClick(() => { this.asking = true })
    }
  }

  @Builder
  detail(item: MarketItem) {
    if (item.photo) {
      RemotePhoto({ s: this.s, path: 'market/photo/' + item.id })
    }
    this.price(item, true)
    Text(item.title).fontSize(22).fontWeight(FontWeight.Bold).lineHeight(30).fontColor($r('app.color.ink'))
    Text(item.category + ' · ' + item.condition + (item.scope === 'city' ? ' · 威海同城' : ' · 仅本校'))
      .marketHint().fontColor($r('app.color.teal'))
    if (item.description) {
      Text(item.description).fontSize(16).fontColor($r('app.color.ink')).lineHeight(25)
    }
    Text('面交 · ' + item.place).fontColor($r('app.color.ink'))
    Text(marketTime(item.createdAt) + ' 发布').marketHint()
    Divider().color($r('app.color.rule'))
    Row({space:8}) {
      ProfileAvatar({s:this.s,version:item.seller.byline?.avatarVersion ?? '',name:item.seller.name,side:32})
      Text(item.seller.name).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      if (item.seller.byline?.orgId) {
        Text(item.seller.byline?.orgVerified ? '认证组织' : '发布时已认证').marketHint()
      }
    }
    Text(identity(item.seller) + (item.seller.school ? ' · ' + item.seller.school : '')).marketHint()
    if (this.box && this.box.me.id !== item.seller.id) {
      MarketTools({ s: this.s, me: this.box.me.id, peer: item.seller, item: item, changed: () => this.load() })
      this.contactSeller(item, this.box, contactThread(this.box.threads, item))
      Button(this.saved.includes(item.id) ? '取消收藏' : '收藏').width('100%').height(46)
        .backgroundColor($r('app.color.teal')).enabled(!this.busy).onClick(() => this.favorite(item))
    } else if (this.box) {
      MarketTools({ s: this.s, me: this.box.me.id, item: item, changed: () => this.load() })
      Button('查看购买申请与聊天').marketLink().onClick(() => this.openTrade(''))
    }
  }

  @Builder
  details() {
    Scroll() {
      Column({ space: 12 }) {
        if (this.selected && this.s.account && this.s.account === this.owner) {
          this.detail(this.selected)
        }
      }.alignItems(HorizontalAlign.Start).width('100%').padding({ top: 36, left: 18, right: 18, bottom: 42 })
    }
  }

  @Builder
  goods(rows: MarketItem[]) {
    if (!this.filter.valid()) {
      Text('请检查价格范围，金额最多保留两位小数。').marketHint()
    } else if (!rows.length && !this.error) {
      Text(this.items.length ? '没有匹配的闲置' : '暂时没有闲置').marketHint()
    } else {
      Flex({ wrap: FlexWrap.Wrap, justifyContent: FlexAlign.SpaceBetween }) {
        ForEach(rows.slice(0, this.limit), (item: MarketItem) => {
          this.card(item)
        }, (item: MarketItem) => JSON.stringify(item))
      }.width('100%')
      if (rows.length > this.limit) {
        Button('查看更多').marketLink().onClick(() => { this.limit += 12 })
      }
    }
  }

  @Builder
  browse(box: MarketBox) {
    Row({ space: 8 }) {
      Button('我的集市').marketLink().onClick(() => { this.profile = !this.profile })
      Blank()
      Button('交易消息 · ' + box.threads.reduce((n: number, row: MarketThread) => n + row.unread, 0))
        .marketLink().onClick(() => this.s.open('交易消息'))
      Button('刷新').marketLink().enabled(!this.busy).onClick(() => this.load())
    }.width('100%')
    if (this.profile) {
      Column({ space: 8 }) {
        Text(box.me.name).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text(box.me.label + (box.me.school ? ' · ' + box.me.school : '')).marketHint()
        if (box.me.temporary) {
          Text('临时权限仅限集市，不含教务权限。').marketHint()
        } else if (!box.me.student) {
          Text('未关联本校身份，可浏览威海同城和我的收藏。').marketHint()
        } else {
          Text('身份来自教务关联').marketHint()
        }
        Row({ space: 6 }) {
          if (box.me.student) {
            Button('我的发布').marketLink().onClick(() => this.load(false, 'mine'))
          }
          Button('我的收藏').marketLink().onClick(() => this.load(false, 'favorites'))
          Button('屏蔽与黑名单').marketLink().onClick(() => this.openTrade('relations'))
        }
      }.width('100%').alignItems(HorizontalAlign.Start).padding(16).backgroundColor($r('app.color.paper')).borderRadius(18)
    }
    MarketPublish({ s: this.s, onChanged: () => this.load() })
    this.filters(box.me)
    if (!this.busy || this.items.length) {
      this.goods(this.filter.apply(this.items, Date.now()))
    }
  }

  build() {
    Column({ space: 12 }) {
      if (!this.s.account || this.s.demo || this.owner !== this.s.account) {
        Text('登录后查看闲置和交易消息。').marketHint()
        Button('账号登录').marketLink().onClick(() => this.s.open('账号登录'))
      } else if (this.box) {
        if (this.page === '交易消息') {
          Row() {
            Text('交易对话').marketHint().layoutWeight(1)
            Button('刷新').marketLink().onClick(() => this.load())
          }.width('100%')
          MarketInbox({ s: this.s, me: this.box.me.id, name: this.box.me.name, initial: this.param,
            threads: this.box.threads, restricted: this.box.restricted, relationsList: this.box.relations, schoolsReady: this.box.schoolsReady,
            reload: () => this.load() })
        } else {
          this.browse(this.box)
        }
      } else if (!this.busy && !this.error) {
        Text('首次进入时会创建集市档案，个人署名使用已通过审核的账号资料。').marketHint()
        Button('进入' + this.page).backgroundColor($r('app.color.teal')).onClick(() => this.load(true))
      }
      if (this.busy) {
        LoadingProgress().width(32).height(32).color($r('app.color.teal'))
      } else if (this.error) {
        Text(this.error).marketHint().fontColor($r('app.color.amber'))
        Button('重试').marketLink().onClick(() => this.load(true))
      }
    }.width('100%').bindSheet(this.sheet, this.details(), {
      backgroundColor: $r('app.color.paper'),
      onDisappear: () => { this.sheet = false; this.asking = false; this.selected = undefined }
    })
  }
}
