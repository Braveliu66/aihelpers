import { common } from '@kit.AbilityKit'
import { Session } from './Session'
import { usage } from './StatsUsage'
import { CampusFilters } from './CampusFilters'
import { Article, Fact, Conditions, Seen, Version, VersionList, SourceInfo, beijingDay, channels, tabs, articlePath,
  detailPath, versionsPath, readFeed, readDetail, readSources, warnings, deadlineLabel, seenKey, mergeSeen,
  isRead, feedMessage } from './Feed'

@Extend(Text)
function newsHint() {
  .fontSize(14).lineHeight(20).fontColor($r('app.color.muted'))
}

@Extend(Button)
function newsAction() {
  .fontSize(14).height(38).padding({ left: 10, right: 10 })
  .fontColor($r('app.color.teal')).backgroundColor(Color.Transparent)
}

@Component
export struct Campus {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State query: string = ''
  @State searching: boolean = false
  @State channel: string = ''
  @State order: string[] = []
  @State active: boolean = true
  @State panel: string = ''
  @State filter: Conditions = new Conditions()
  @State items: Article[] = []
  @State cursor: string = ''
  @State loading: boolean = false
  @State refreshing: boolean = false
  @State issue: string = ''
  @State statusError: string = ''
  @State sources: SourceInfo = new SourceInfo()
  @State term: string = ''
  @State seen: Seen = new Seen()
  @State marking: boolean = false
  @State now: number = Date.now()
  private list: Scroller = new Scroller()
  private sequence: number = 0
  private statusSequence: number = 0
  private clock: number = -1
  private closed: boolean = false

  jobs(): boolean {
    return this.page === '校招信息'
  }

  detail(): boolean {
    return this.page === '资讯正文'
  }

  orderKey(): string {
    return this.s.account?.schoolLogin ? 'feed.school.tabs' : 'feed.account.tabs'
  }

  aboutToAppear(): void {
    if (!this.s.account || this.s.demo) return
    this.order = tabs(this.jobs(), this.jobs() ? this.s.readLocal(this.orderKey()) : '')
    this.channel = this.order.includes(this.param) ? this.param : ''
    this.reload()
  }

  shown(): void {
    usage.page(this.page)
    if (!this.s.account || this.s.demo) return
    this.tick()
    if (!this.detail() && this.term) this.updateSeen([])
    clearInterval(this.clock)
    this.clock = setInterval(() => this.tick(), 60000)
  }

  tick(): void {
    const time = Date.now()
    if (beijingDay(time) !== beijingDay(this.now)) {
      if (this.detail()) this.s.nav.pop()
      else this.reload()
    }
    this.now = time
  }

  aboutToDisappear(): void {
    this.closed = true
    this.sequence++
    this.statusSequence++
    clearInterval(this.clock)
  }

  updateSeen(entries: Version[]): boolean {
    if (this.closed || !this.s.account || this.s.demo || !this.term) return false
    const key = seenKey(this.s.account.schoolLogin)
    try {
      const raw = this.s.readLocal(key)
      const updated = mergeSeen(raw, this.term, entries)
      if ((entries.length || raw) && JSON.stringify(updated) !== raw && !this.s.saveLocal(key, JSON.stringify(updated))) return false
      this.seen = updated
      return true
    } catch {
      this.s.notify('未能保存已读状态')
      return false
    }
  }

  async markAll(): Promise<void> {
    const owner = this.s.account
    const term = this.term
    if (!owner || this.s.demo || !term || this.marking || this.loading) return
    this.marking = true
    try {
      const path = versionsPath(this.jobs(), this.channel, this.query, this.active, this.filter)
      const data = JSON.parse(await this.s.api(path)) as VersionList
      if (!this.closed && this.s.account === owner && term === this.term && this.updateSeen(data.items)) {
        this.s.notify('已标记 ' + data.items.length + ' 条')
      }
    } catch (error) {
      if (!this.closed && this.s.account === owner) this.s.notify(feedMessage((error as Error).message))
    } finally {
      if (!this.closed) this.marking = false
    }
  }

  async status(): Promise<void> {
    const owner = this.s.account
    if (!owner || this.s.demo) return
    const seq = ++this.statusSequence
    const path = 'campus/sources'
    this.statusError = ''
    this.term = ''
    try {
      const saved = this.s.cache.preview(path)
      if (saved) this.sources = readSources(saved)
    } catch { this.sources = new SourceInfo() }
    try {
      const raw = await this.s.api(path)
      if (this.statusSequence !== seq || this.s.account !== owner) return
      this.sources = readSources(raw)
      this.term = this.sources.term
      if (!this.detail()) this.updateSeen([])
      else if (!this.loading && this.items.length) this.updateSeen(this.items)
    } catch (error) {
      if (this.statusSequence !== seq || this.s.account !== owner) return
      this.sources = new SourceInfo()
      this.statusError = feedMessage((error as Error).message)
    }
  }

  reload(): void {
    this.status()
    this.load()
  }

  changeFilter(): void {
    this.list.scrollToIndex(0)
    this.items = []
    this.load()
  }

  async load(more: boolean = false): Promise<void> {
    const owner = this.s.account
    if (!owner || this.s.demo || this.closed || (more && (this.loading || !this.cursor))) return
    const seq = ++this.sequence
    const previous: Article[] = more ? this.items : []
    this.loading = true
    this.issue = ''
    if (!more) this.cursor = ''
    try {
      const path = this.detail() ? detailPath(this.param) :
        articlePath(this.jobs(), this.channel, this.query, this.active, this.cursor, this.filter)
      if (!this.items.length || more) {
        try {
          const saved = this.s.cache.preview(path)
          if (saved) this.items = this.detail() ? [readDetail(saved, this.param)] : readFeed(saved, previous).items
        } catch { this.items = previous }
      }
      if (this.query.trim()) {
        await new Promise<void>((resolve) => setTimeout(resolve, 300))
        if (seq !== this.sequence || owner !== this.s.account) return
      }
      const raw = await this.s.api(path)
      if (this.s.account !== owner || this.sequence !== seq || this.s.demo || !this.s.signedIn) return
      if (this.detail()) {
        this.items = [readDetail(raw, this.param)]
        this.updateSeen(this.items)
      } else {
        const result = readFeed(raw, previous, this.items)
        this.items = result.items
        this.cursor = this.cursor === result.nextCursor ? '' : result.nextCursor
      }
    } catch (error) {
      if (this.sequence !== seq || this.s.account !== owner) return
      this.issue = (error as Error).message || 'Unavailable'
      if (['HTTP 401', 'HTTP 403', 'HTTP 404'].includes(this.issue)) {
        this.items = []
        this.cursor = ''
      } else this.items = previous
    } finally {
      if (this.sequence === seq) {
        this.loading = false
        this.refreshing = false
      }
    }
  }

  visible(): Article[] {
    if (!this.jobs() || !this.active) return this.items
    return this.items.filter((item: Article) => !item.until || Date.parse(item.until) > this.now)
  }

  warning(): string {
    return warnings(this.sources, this.order, this.channel)
  }

  async openLink(link: string): Promise<void> {
    const item = this.items[0]
    if (!link || !this.detail() || this.loading || !item || (item.link !== link && item.meetingUrl !== link)) return
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      await context.openLink(link)
    } catch {
      this.s.notify('无法打开链接')
    }
  }

  @Builder
  sheet() {
    CampusFilters({ s: this.s, jobs: this.jobs(), current: this.filter, order: this.panel === '排序' ? this.order : [],
      apply: (value: Conditions) => {
        this.filter = value
        this.panel = ''
        this.changeFilter()
      },
      save: (order: string[]) => {
        if (this.s.saveLocal(this.orderKey(), order.join(','))) {
          this.order = order
          this.panel = ''
        }
      }
    })
  }

  @Builder
  header() {
    Row() {
      Image($r('app.media.mint_chevron_left')).width(44).height(44).padding(10).accessibilityText('返回')
        .onClick(() => this.s.nav.pop())
      Text(this.detail() ? this.items[0]?.category ?? '信息详情' : this.page).fontColor($r('app.color.ink'))
        .layoutWeight(1).fontSize(19).fontWeight(FontWeight.Bold)
      if (this.detail()) {
        if (!this.loading && this.items[0]?.link && (this.items[0].channel === 'notice' || this.items[0].paragraphs.length)) {
          Button('查看原文').newsAction().onClick(() => this.openLink(this.items[0].link))
        }
      } else if (!this.denied()) {
        Image(this.searching ? $r('app.media.mint_x') : $r('app.media.mint_search'))
          .width(44).height(44).padding(11).accessibilityText(this.searching ? '关闭搜索' : '搜索')
          .onClick(() => {
            this.searching = !this.searching
            if (!this.searching && this.query) {
              this.query = ''
              this.changeFilter()
            }
          })
        Row() {
          Image($r('app.media.mint_sliders_horizontal')).width(44).height(44).padding(11)
          if (this.filter.count()) {
            Text(String(this.filter.count())).fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
          }
        }.accessibilityText('筛选信息').onClick(() => this.panel = '筛选')
      }
    }.width('100%').height(56).padding({ left: 6, right: 12 })
  }

  @Builder
  filters() {
    if (this.searching) {
      Search({ value: this.query, placeholder: this.jobs() ? '搜索企业、岗位或专业' : '搜索标题或发布单位' })
        .width('100%').height(44).backgroundColor($r('app.color.paper')).maxLength(128)
        .onChange((text: string) => {
          this.query = text
          this.changeFilter()
        }).margin({ bottom: 8 })
    }
    Scroll() {
      Row({ space: 5 }) {
        ForEach(this.order, (value: string) => {
          Button(channels[value]).fontSize(14).height(36).padding({ left: 12, right: 12 })
            .backgroundColor(this.channel === value ? $r('app.color.teal') : Color.Transparent)
            .fontColor(this.channel === value ? Color.White : $r('app.color.ink'))
            .onClick(() => {
              if (this.channel === value) return
              this.channel = value
              this.changeFilter()
            })
        }, (value: string) => value)
      }.padding(5)
    }.width('100%').scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).align(Alignment.Start)
      .backgroundColor($r('app.color.paper')).borderRadius(24)
    Row() {
      if (this.jobs()) {
        Checkbox().select(this.active).selectedColor($r('app.color.teal')).onChange((active: boolean) => {
          if (this.active !== active) {
            this.active = active
            this.changeFilter()
          }
        })
        Text('仅看有效').newsHint().onClick(() => {
          this.active = !this.active
          this.changeFilter()
        })
      } else {
        Text('本学期 · 最新发布').newsHint().fontSize(13)
      }
      Blank()
      if (this.jobs()) {
        Button('栏目排序').newsAction().onClick(() => this.panel = '排序')
      }
      Button('全部已读').newsAction().enabled(!!this.term && !this.loading && !this.marking && !!this.items.length)
        .onClick(() => this.markAll())
    }.width('100%').height(46)
  }

  @Builder
  card(item: Article, read: boolean, label: string) {
    Column({ space: 7 }) {
      Row({ space: 6 }) {
        if (!read) {
          Circle().width(7).height(7).fill($r('app.color.teal'))
        }
        Text(item.category).fontSize(12).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .padding({ left: 9, right: 9, top: 3, bottom: 3 }).borderRadius(12)
        Blank()
        if (label) {
          Text(label).fontColor(label.startsWith('已') ? $r('app.color.muted') : '#B3261E').fontSize(13)
        }
        Text(item.date.slice(5)).newsHint().fontSize(13)
      }.width('100%')
      Text(item.title).fontSize(17).lineHeight(25).maxLines(3).textOverflow({ overflow: TextOverflow.Ellipsis })
        .fontWeight(read ? FontWeight.Normal : FontWeight.Medium).fontColor(read ? $r('app.color.muted') : $r('app.color.ink'))
      if (item.publisher && item.publisher !== item.title) {
        Text(item.publisher).newsHint().maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
      }
      if (item.preview) {
        Text(item.preview).newsHint().maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(16).backgroundColor($r('app.color.paper')).borderRadius(18)
      .onClick(() => this.s.open('资讯正文', item.id))
  }

  @Builder
  article(item: Article, label: string) {
    Scroll() {
      Column({ space: 14 }) {
        Text(item.title).fontSize(23).lineHeight(33).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text(item.attribution).newsHint()
        if (label) {
          Text(label).fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
        }
        if (item.channel !== 'notice' && item.facts.length) {
          Column({ space: 12 }) {
            ForEach(item.facts, (fact: Fact) => {
              Row({ space: 8 }) {
                Text(fact.title).newsHint().width(86)
                Text(fact.value).fontColor($r('app.color.ink')).fontSize(15).lineHeight(23).layoutWeight(1)
              }.alignItems(VerticalAlign.Top).width('100%')
            })
          }.padding(16).width('100%').backgroundColor($r('app.color.canvas')).borderRadius(18)
        }
        if (!this.loading && item.meetingUrl) {
          Button('打开线上参会入口').newsAction().width('100%').border({ width: 1, color: $r('app.color.rule') })
            .onClick(() => this.openLink(item.meetingUrl))
        }
        if (item.paragraphs.length) {
          Divider().color($r('app.color.rule'))
          ForEach(item.paragraphs, (line: string) => {
            Text(line).fontColor($r('app.color.ink')).fontSize(17).lineHeight(29).copyOption(CopyOptions.InApp)
          }, (line: string, index: number) => index + ':' + line)
        } else if (item.channel === 'notice') {
          Text('暂无可显示的正文，请查看原文。').newsHint()
        } else if (item.body) {
          Text('内容摘要').fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
          Text(item.body).lineHeight(26).fontColor($r('app.color.ink'))
        }
        if (!this.loading && item.link) {
          Button() {
            Row({ space: 8 }) {
              Text('查看原文及附件').fontColor($r('app.color.teal'))
              Image($r('app.media.mint_arrow_up_right')).width(17).height(17)
            }
          }.width('100%').backgroundColor($r('app.color.foam')).onClick(() => this.openLink(item.link))
        }
      }.width('100%').alignItems(HorizontalAlign.Start).padding({ left: 18, right: 18, top: 16, bottom: 40 })
    }.layoutWeight(1).width('100%').align(Alignment.Top)
  }

  @Builder
  feedback(message: string, retry: () => void) {
    Column() {
      Text(message).newsHint()
      Button('重试').newsAction().onClick(retry)
    }.width('100%').padding(20)
  }

  @Builder
  results() {
    Refresh({ refreshing: $$this.refreshing }) {
      List({ space: 10, scroller: this.list }) {
        if (this.statusError) {
          ListItem() { this.feedback(this.statusError, () => this.reload()) }
        }
        if (this.warning()) {
          ListItem() { Text(this.warning()).newsHint().fontSize(13) }
        }
        ForEach(this.visible(), (item: Article) => {
          ListItem() {
            this.card(item, isRead(this.seen, item.id, item.revision), deadlineLabel(item.until, item.channel === 'fair', this.now))
          }
        }, (item: Article) => JSON.stringify(item) + isRead(this.seen, item.id, item.revision) +
          deadlineLabel(item.until, item.channel === 'fair', this.now))
        ListItem() {
          Column() {
            if (this.issue) {
              this.feedback(feedMessage(this.issue), () => this.load(!!this.cursor))
            } else if (this.loading) {
              LoadingProgress().width(30).height(30).color($r('app.color.teal'))
            } else if (this.cursor) {
              Button('加载更多').newsAction().onClick(() => this.load(true))
                .onVisibleAreaChange([0], (visible: boolean) => { if (visible) this.load(true) })
            } else if (this.visible().length) {
              Text('已显示全部结果').newsHint()
            } else if (!this.statusError && !this.warning()) {
              Text(this.sources.states[this.channel] === 'empty' ? '这个栏目暂时没有发布内容' :
                this.jobs() && this.active ? '暂无符合条件的机会，可关闭「仅看有效」查看往期信息' :
                  '暂无符合条件的信息').newsHint()
            }
          }.width('100%').padding({ top: 16, bottom: 32 })
        }
      }.width('100%').height('100%')
    }.layoutWeight(1).width('100%').onRefreshing(() => this.reload())
  }

  denied(): boolean {
    return this.s.demo || !this.s.signedIn || this.issue === 'HTTP 401' || this.issue === 'HTTP 403'
  }

  build() {
    NavDestination() {
      Column() {
        this.header()
        if (this.denied()) {
          Text(feedMessage(this.issue === 'HTTP 403' ? this.issue : 'HTTP 401')).newsHint()
          Button('教务处登录').newsAction().onClick(() => this.s.open('教务处登录'))
          if (!this.s.signedIn || this.issue === 'HTTP 401') {
            Button('账号登录').newsAction().onClick(() => this.s.open('账号登录'))
          }
          Button('重试').newsAction().onClick(() => this.reload())
        } else if (this.detail()) {
          if (this.items.length) {
            ForEach(this.items, (item: Article) => {
              this.article(item, deadlineLabel(item.until, item.channel === 'fair', this.now))
            }, (item: Article) => JSON.stringify(item) + deadlineLabel(item.until, item.channel === 'fair', this.now))
          } else if (this.issue) {
            this.feedback(feedMessage(this.issue), () => this.reload())
          } else {
            LoadingProgress().width(32).height(32).color($r('app.color.teal'))
          }
        } else {
          Column() {
            this.filters()
            this.results()
          }.width('100%').layoutWeight(1).padding({ left: 14, right: 14 })
        }
      }.width('100%').constraintSize({ maxWidth: 640 }).height('100%')
        .bindSheet(!!this.panel, this.sheet(), { backgroundColor: $r('app.color.paper'), onDisappear: () => this.panel = '' })
    }.onShown(() => this.shown()).onHidden(() => clearInterval(this.clock)).hideTitleBar(true)
      .backgroundColor(this.detail() ? $r('app.color.paper') : $r('app.color.canvas'))
  }
}
