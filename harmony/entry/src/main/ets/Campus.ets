import { Session } from './Session'
import { Article, Fact, channels, tabs, articlePath, detailPath, readFeed, readDetail, sourceHint } from './Feed'

@Extend(Text)
function newsHint() {
  .fontSize(14).lineHeight(20).fontColor($r('app.color.muted'))
}

@Component
export struct Campus {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State query: string = ''
  @State channel: string = ''
  @State active: boolean = true
  @State items: Article[] = []
  @State cursor: string = ''
  @State loading: boolean = false
  @State issue: string = ''
  @State warning: string = ''
  private search: string = ''
  private sequence: number = 0

  aboutToAppear(): void {
    this.load()
  }

  aboutToDisappear(): void {
    this.sequence++
  }

  async load(more: boolean = false): Promise<void> {
    if (this.s.demo || !this.s.signedIn) return
    const owner = this.s.account
    const seq = ++this.sequence
    const jobs = this.page === '校招信息'
    const detail = this.page === '资讯正文'
    this.loading = true
    this.issue = ''
    this.warning = ''
    if (!more) {
      this.cursor = ''
      this.items = []
      this.search = this.query
    }
    try {
      const path = detail ? detailPath(this.param) : articlePath(jobs, this.channel, this.search, this.active, this.cursor)
      const saved = more ? '' : this.s.cache.preview(path)
      if (saved) {
        try {
          this.items = detail ? [readDetail(saved, this.param)] : readFeed(saved, []).items
        } catch { this.items = [] }
      }
      const raw = await this.s.api(path)
      if (this.s.account !== owner || this.sequence !== seq || this.s.demo || !this.s.signedIn) return
      if (detail) {
        this.items = [readDetail(raw, this.param)]
      } else {
        const result = readFeed(raw, more ? this.items : [])
        this.items = result.items
        this.cursor = result.nextCursor
        if (!this.items.length) {
          try {
            const sources = await this.s.api('campus/sources')
            if (this.sequence === seq) this.warning = sourceHint(sources, jobs, this.channel)
          } catch (error) {
            if (this.sequence === seq) this.warning = '暂时无法核对栏目状态'
          }
        }
      }
    } catch (error) {
      if (this.sequence !== seq || this.s.account !== owner) return
      const message = (error as Error).message
      if (!more || message === 'HTTP 401' || message === 'HTTP 403' || message === 'HTTP 404') {
        this.items = []
        this.cursor = ''
      }
      this.issue = message || 'Unavailable'
    } finally {
      if (this.sequence === seq) this.loading = false
    }
  }

  @Builder
  filters() {
    Search({ value: this.query, placeholder: this.page === '校招信息' ? '搜索企业、岗位或专业' : '搜索标题或发布单位' })
      .width('100%').height(46).backgroundColor($r('app.color.paper')).maxLength(128).searchButton('搜索')
      .onChange((text: string) => {
        this.query = text
        if (!text && this.search) this.load()
      }).onSubmit(() => this.load())
    Scroll() {
      Row({ space: 6 }) {
        ForEach(tabs(this.page === '校招信息'), (value: string) => {
          Button(channels[value]).fontSize(14).height(36).padding({ left: 12, right: 12 })
            .backgroundColor(this.channel === value ? '#005E70' : $r('app.color.paper'))
            .fontColor(this.channel === value ? Color.White : $r('app.color.ink'))
            .onClick(() => {
              this.channel = value
              this.load()
            })
        }, (value: string) => value)
      }
    }.width('100%').scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).align(Alignment.Start)
    Row() {
      if (this.page === '校招信息') {
        Checkbox().select(this.active).selectedColor('#005E70').onChange((active: boolean) => {
          if (this.active !== active) {
            this.active = active
            this.load()
          }
        })
        Text('仅看有效').newsHint()
      } else {
        Text('本学期 · 最新发布').newsHint()
      }
      Blank()
      Button('刷新').fontSize(14).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .enabled(!this.loading).onClick(() => this.load())
    }.width('100%')
  }

  @Builder
  article(item: Article) {
    Column({ space: 9 }) {
      Row({ space: 8 }) {
        Text(item.category).fontSize(12).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .padding({ left: 9, right: 9, top: 4, bottom: 4 }).borderRadius(12)
        Blank()
        Text(item.status).newsHint().fontSize(13)
        Text(this.page === '资讯正文' ? item.date : item.date.slice(5)).newsHint().fontSize(13)
      }.width('100%')
      Text(item.title).fontSize(this.page === '资讯正文' ? 23 : 17).lineHeight(this.page === '资讯正文' ? 33 : 25)
        .fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      if (item.publisher && item.publisher !== item.title) {
        Text(item.publisher).newsHint()
      }
      if (this.page === '资讯正文') {
        if (item.facts.length) {
          Column({ space: 10 }) {
            ForEach(item.facts, (fact: Fact) => {
              Row({ space: 8 }) {
                Text(fact.title).newsHint().width(76)
                Text(fact.value).fontColor($r('app.color.ink')).fontSize(15).lineHeight(23).layoutWeight(1)
              }.alignItems(VerticalAlign.Top).width('100%')
            })
          }.padding(13).width('100%').backgroundColor($r('app.color.canvas')).borderRadius(14)
        }
        if (item.body) {
          Divider().color($r('app.color.rule'))
          Text(item.body).fontColor($r('app.color.ink')).fontSize(16).lineHeight(27)
        } else if (!item.facts.length) {
          Text('本条信息暂无公开正文').newsHint()
        }
      } else if (item.preview) {
        Text(item.preview).newsHint().maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(16).backgroundColor($r('app.color.paper')).borderRadius(20)
      .onClick(() => {
        if (this.page !== '资讯正文') this.s.open('资讯正文', item.id)
      })
  }

  @Builder
  action(label: string, run: () => void) {
    Button(label).fontSize(15).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal')).onClick(run)
  }

  build() {
    Column({ space: 12 }) {
      if (this.s.demo || !this.s.signedIn || this.issue === 'HTTP 401' || this.issue === 'HTTP 403') {
        Text(this.issue === 'HTTP 401' ? '登录已失效，请重新登录' : '仅限已核实教务身份的本校学生查看').newsHint()
        this.action('教务处登录', () => this.s.open('教务处登录'))
        if (!this.s.signedIn || this.issue === 'HTTP 401') {
          this.action('账号登录', () => this.s.open('账号登录'))
        }
      } else {
        if (this.page !== '资讯正文') {
          this.filters()
        }
        ForEach(this.items, (item: Article) => {
          Column() {
            this.article(item)
          }.width('100%').enabled(!this.loading)
        }, (item: Article) => item.id + ':' + item.revision)
        if (this.loading) {
          LoadingProgress().width(32).height(32).color($r('app.color.teal'))
        } else if (this.issue) {
          Text(this.issue === 'HTTP 404' ? '该信息已下线或不可见' :
            this.issue === 'HTTP 400' ? '请检查搜索条件' : '暂时无法读取，请稍后重试').newsHint()
          this.action('重试', () => this.load(!!this.cursor))
        } else if (this.cursor) {
          this.action('加载更多', () => this.load(true))
        } else if (this.warning) {
          Text(this.warning).newsHint()
        } else if (!this.items.length) {
          Text(this.page === '校招信息' && this.active ? '暂无符合条件的机会，可关闭「仅看有效」查看往期信息' :
            '暂无符合条件的信息').newsHint()
        }
      }
    }.width('100%')
  }
}
