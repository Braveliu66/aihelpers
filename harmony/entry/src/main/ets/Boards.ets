import { Session } from './Session'
import { RemotePhoto } from './RemotePhoto'
import { BoardFilter, BoardPost, Comment, boardPage, detailPost, postPath } from './BoardData'

@Extend(Text)
function boardHint() {
  .fontSize(13).lineHeight(20).fontColor($r('app.color.muted'))
}

@Extend(Text)
function boardTitle() {
  .fontSize(17).lineHeight(24).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
}

@Component
export struct Boards {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State form: BoardFilter = new BoardFilter()
  @State items: BoardPost[] = []
  @State more: boolean = false
  @State loading: boolean = false
  @State issue: string = ''
  @State expanded: boolean = false
  private detail: boolean = false
  private experience: boolean = false
  private generation: number = 0
  private pageOffset: number = 0
  private applied: string = ''

  aboutToAppear(): void {
    this.detail = this.page === '好物详情' || this.page === '经验详情'
    this.experience = this.page === '经验分享' || this.page === '经验详情'
    this.form = new BoardFilter(this.experience ? '看经验' : '好物')
    this.load()
  }

  aboutToDisappear(): void {
    this.generation++
  }

  async load(append: boolean = false): Promise<void> {
    const owner = this.s.account
    if (!owner || this.s.demo || !this.s.signedIn) return
    const seq = ++this.generation
    this.issue = ''
    this.loading = true
    if (!append) {
      this.items = []
      this.pageOffset = 0
      this.more = false
    }
    try {
      if (!append) {
        this.applied = this.detail ? postPath(this.experience, this.param) : this.form.path(0)
        this.expanded = false
      }
      const path = append ? this.applied.replace('offset=0', 'offset=' + this.pageOffset) : this.applied
      const raw = await this.s.api(path)
      if (owner !== this.s.account || this.generation !== seq || this.s.demo) return
      if (this.detail) {
        this.items = [detailPost(raw, this.experience, this.param)]
      } else {
        const result = boardPage(raw, this.experience, this.items, this.pageOffset)
        this.items = result.items
        this.more = result.more
        this.pageOffset = result.offset
      }
    } catch (error) {
      if (owner !== this.s.account || this.generation !== seq) return
      this.issue = (error as Error).message || 'Unavailable'
      if (this.issue === 'HTTP 401' || this.issue === 'HTTP 403' || this.issue === 'HTTP 404') {
        this.items = []
        this.more = false
      }
    } finally {
      if (seq === this.generation) this.loading = false
    }
  }

  selected(group: string, name: string): boolean {
    switch (group) {
      case 'tabs': return name === (this.form.mine ? '我的' : this.form.tab)
      case 'mine': return this.form.mine === name
      case 'scope': return this.form.scope === name
      case 'order': return this.form.order === name
      case 'period': return this.form.period === name
      case 'price': return this.form.price === name
      case 'status': return this.form.status === name
      default: return this.form.categories.includes(name)
    }
  }

  pick(group: string, name: string): void {
    switch (group) {
      case 'tabs':
        this.form = new BoardFilter(name === '我的' ? this.form.tab : name)
        if (name === '我的') this.form.mine = this.experience ? '我的发帖与审核' : '我的分享'
        this.load()
        break
      case 'mine': this.form.mine = name; this.load(); break
      case 'scope': this.form.scope = name; break
      case 'order': this.form.order = name; break
      case 'period': this.form.period = name; break
      case 'price': this.form.price = name; break
      case 'status': this.form.status = name; break
      default:
        this.form.categories = this.form.categories.includes(name) ?
          this.form.categories.filter((v: string) => v !== name) : this.experience ? this.form.categories.concat([name]) : [name]
    }
  }

  @Styles
  panel() {
    .width('100%').padding(15).backgroundColor($r('app.color.paper')).borderRadius(20)
  }

  @Builder
  choices(group: string, values: string[]) {
    Scroll() {
      Row({ space: 7 }) {
        ForEach(values, (name: string) => {
          Button(name).fontSize(14).height(36).padding({ left: 14, right: 14 })
            .backgroundColor(this.selected(group, name) ? '#005E70' : $r('app.color.paper'))
            .fontColor(this.selected(group, name) ? Color.White : $r('app.color.ink'))
            .onClick(() => this.pick(group, name))
        }, (name: string) => group + name)
      }
    }.width('100%').align(Alignment.Start).scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
  }

  @Builder
  filters() {
    this.choices('tabs', this.experience ? ['看经验', '求助', '我的'] : ['好物', '美食', '我的'])
    if (this.form.mine) {
      this.choices('mine', this.experience ? ['我的发帖与审核', '我的回答', '我的收藏'] : ['我的分享', '我的收藏', '我的点赞'])
    } else {
      Row({ space: 8 }) {
        Search({ value: this.form.query, placeholder: this.experience ? '搜索标题或正文' : '搜索名称、位置或推荐理由' })
          .height(44).layoutWeight(1).backgroundColor($r('app.color.paper')).maxLength(this.experience ? 128 : 80)
          .onChange((text: string) => this.form.query = text).onSubmit(() => this.load()).searchButton('搜索')
        Image($r('app.media.mint_sliders_horizontal')).width(42).height(42).padding(10).borderRadius(21)
          .backgroundColor(this.expanded ? $r('app.color.foam') : $r('app.color.paper'))
          .accessibilityText('筛选与排序').onClick(() => this.expanded = !this.expanded)
      }.width('100%')
      if (this.expanded) {
        Text(this.experience ? '分类 · 可多选' : '分类').boardHint().width('100%')
        this.choices('categories', this.form.options())
        if (this.experience) {
          this.choices('scope', ['全部范围', '全校帖', '学院帖'])
          if (this.form.tab === '求助') {
            this.choices('status', ['全部状态', '待解决', '已解决'])
          } else {
            this.choices('order', ['最新分享', '最多点赞', '最多收藏'])
          }
        } else {
          this.choices('order', ['最新分享', '最多点赞', '最多收藏', '价格从低到高', '价格从高到低'])
          this.choices('period', ['全部时间', '最近一个月', '最近三个月', '最近一年'])
          if (this.form.tab === '美食') {
            this.choices('price', ['不限价格类型', '单品价', '人均价'])
          }
          Row({ space: 8 }) {
            TextInput({ text: this.form.low, placeholder: '最低价（元）' }).layoutWeight(1).type(InputType.NUMBER_DECIMAL)
              .backgroundColor($r('app.color.paper')).onChange((v: string) => this.form.low = v)
            TextInput({ text: this.form.high, placeholder: '最高价（元）' }).layoutWeight(1).type(InputType.NUMBER_DECIMAL)
              .backgroundColor($r('app.color.paper')).onChange((v: string) => this.form.high = v)
          }.width('100%')
          Row() {
            Checkbox().select(this.form.tried).onChange((on: boolean) => this.form.tried = on)
            Text('只看亲测').boardHint()
          }.width('100%')
        }
        Row({ space: 8 }) {
          Button('重置').layoutWeight(1).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => { this.form = new BoardFilter(this.form.tab); this.load() })
          Button('应用筛选').layoutWeight(1.4).backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.load())
        }.width('100%')
      }
    }
  }

  @Builder
  author(post: BoardPost) {
    Row({ space: 6 }) {
      Text(post.author.charAt(0)).boardHint().fontColor($r('app.color.teal')).width(24).height(24)
        .textAlign(TextAlign.Center).backgroundColor($r('app.color.foam')).borderRadius(12)
      Text(post.author).boardHint().layoutWeight(1).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
      if (this.detail || this.experience) {
        Text(post.date).boardHint().fontSize(12)
      }
    }.width('100%')
  }

  @Builder
  listCard(post: BoardPost) {
    Column({ space: 7 }) {
      if (!this.experience && post.photos.length) {
        RemotePhoto({ s: this.s, path: post.photos[0], photoHeight: 142 }).hitTestBehavior(HitTestMode.None)
      }
      Text(post.label).boardHint().fontColor($r('app.color.teal'))
      Text(post.title).boardTitle().maxLines(this.experience ? 3 : 2).textOverflow({ overflow: TextOverflow.Ellipsis })
      if (this.experience) {
        Text(post.body).boardHint().fontSize(15).lineHeight(22).maxLines(3).textOverflow({ overflow: TextOverflow.Ellipsis })
      } else {
        Text(post.price).boardTitle().fontColor($r('app.color.amber'))
      }
      this.author(post)
      Text(post.stats).boardHint().fontSize(12)
    }.panel().padding(this.experience ? 15 : 10).alignItems(HorizontalAlign.Start)
      .width(this.experience ? '100%' : '48.5%').margin({ bottom: 12 })
      .onClick(() => this.s.open(this.experience ? '经验详情' : '好物详情', (post.draft ? 'draft:' : '') + post.id))
  }

  @Builder
  article(post: BoardPost) {
    Column({ space: 12 }) {
      this.author(post)
      Text(post.title).boardTitle().fontSize(22).lineHeight(30)
      Text(post.label).boardHint().fontColor($r('app.color.teal'))
      if (post.reason) {
        Text('退回原因 · ' + post.reason).boardHint().fontColor($r('app.color.amber'))
      }
      if (post.price) {
        Text(post.price).boardTitle().fontColor($r('app.color.amber'))
      }
      if (post.place) {
        Text(post.place).boardHint()
      }
      if (post.body) {
        Text(post.body).fontColor($r('app.color.ink')).fontSize(16).lineHeight(26)
      }
      ForEach(post.photos, (path: string) => {
        RemotePhoto({ s: this.s, path: path })
      }, (path: string) => path)
      if (post.link) {
        Text(post.link).boardHint().fontColor($r('app.color.teal')).copyOption(CopyOptions.LocalDevice)
      }
      if (post.publicVersion) {
        Button('查看已公开版本').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.s.open('经验详情', post.id))
      }
      Text(post.stats).boardHint()
    }.panel().alignItems(HorizontalAlign.Start)
    if (!post.draft) {
      Column({ space: 11 }) {
        Text((post.help ? '回答与追问' : '评论') + ' · ' + post.comments.length).boardTitle()
        ForEach(post.comments, (reply: Comment) => {
          Divider().color($r('app.color.rule'))
          Text(reply.author + (reply.replyTo ? '  回复  ' + reply.replyTo : '') + (reply.accepted ? ' · 已采纳' : ''))
            .fontSize(15).fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
          Text(reply.body).fontColor($r('app.color.ink')).fontSize(15).lineHeight(23)
          Text(reply.date).boardHint().fontSize(12)
        })
        if (!post.comments.length) {
          Text('暂无讨论').boardHint()
        }
      }.panel().alignItems(HorizontalAlign.Start)
    }
  }

  build() {
    Column({ space: 12 }) {
      if (!this.s.signedIn || this.s.demo || this.issue === 'HTTP 401' || this.issue === 'HTTP 403') {
        Text(this.issue === 'HTTP 403' ? '当前账号没有该板块的访问权限' : '登录后可查看本校分享').boardHint()
        Button('教务处登录').backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.s.open('教务处登录'))
        Button('账号登录').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.s.open('账号登录'))
      } else {
        if (!this.detail) {
          this.filters()
          Row() {
            Text(this.form.mine || this.form.tab).boardTitle().layoutWeight(1)
            Button('刷新').height(34).fontSize(14).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
              .enabled(!this.loading).onClick(() => this.load())
          }.width('100%')
        }
        if (this.detail && this.items.length) {
          this.article(this.items[0])
        } else if (this.items.length) {
          Flex({ wrap: FlexWrap.Wrap, justifyContent: FlexAlign.SpaceBetween }) {
            ForEach(this.items, (post: BoardPost) => {
              this.listCard(post)
            }, (post: BoardPost) => post.id)
          }.width('100%')
        }
        if (this.loading) {
          LoadingProgress().width(32).height(32).color($r('app.color.teal'))
        } else if (this.issue) {
          Text(this.issue === 'Price' ? '价格最多 7 位整数、2 位小数，最低价不得超过最高价' :
            this.issue === 'HTTP 404' ? '帖子已下线或不可见' : this.issue === 'HTTP 400' ? '请检查筛选条件' : '暂时无法读取，请稍后重试')
            .boardHint()
          if (this.issue !== 'Price') {
            Button('重试').onClick(() => this.load(this.more))
          }
        } else if (this.more) {
          Button('加载更多').fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam')).onClick(() => this.load(true))
        } else if (!this.items.length) {
          Text('暂无匹配的帖子').boardHint().padding(16)
        }
      }
    }.width('100%')
  }
}
