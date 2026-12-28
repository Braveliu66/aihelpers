import { Session } from './Session'
import { GradeEntry, mayRead, records, scores } from './SchoolTrendsData'

@Extend(Text)
function scoreHint() {
  .fontSize(13).lineHeight(20).fontColor($r('app.color.muted'))
}

@Component
export struct ScoreDetails {
  @ObjectLink s: Session
  @Prop @Watch('refresh') raw: string = ''
  @Prop @Watch('refresh') hidden: boolean = true
  @State rows: GradeEntry[] = []
  @State terms: string[] = []
  @State term: string = ''
  @State query: string = ''
  @State examOnly: boolean = false
  @State expanded: number = -1
  @State limit: number = 20
  @State failed: boolean = false
  private owner: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    this.refresh()
  }

  allowed(): boolean {
    return this.s.signedIn && !this.s.demo && mayRead(this.owner, this.s.account?.username ?? '', this.hidden)
  }

  reset(): void {
    this.expanded = -1
    this.limit = 20
  }

  refresh(): void {
    this.reset()
    this.rows = []
    this.terms = []
    this.failed = false
    this.query = ''
    this.term = ''
    if (!this.allowed()) return
    try {
      this.rows = records(this.raw, 'scores')
      this.terms = Array.from(new Set([''].concat(this.rows.map((row: GradeEntry) => row.term))))
    } catch {
      this.failed = true
    }
  }

  @Builder
  list(items: GradeEntry[]) {
    Row() {
      Text('课程成绩  ' + items.length).fontSize(18).fontWeight(FontWeight.Bold)
        .fontColor($r('app.color.ink')).layoutWeight(1)
      Text('仅看考试课  ').scoreHint()
      Toggle({ type: ToggleType.Switch, isOn: this.examOnly }).selectedColor($r('app.color.teal'))
        .onChange((on: boolean) => { this.examOnly = on; this.reset() })
    }.width('100%')
    Scroll() {
      Row({ space: 6 }) {
        ForEach(this.terms, (term: string) => {
          Text(term || '全部学期').fontSize(14).padding({ left: 14, right: 14, top: 9, bottom: 9 })
            .borderRadius(20).fontColor(this.term === term ? Color.White : $r('app.color.teal'))
            .backgroundColor(this.term === term ? '#006D80' : $r('app.color.foam'))
            .onClick(() => { this.term = term; this.reset() })
        })
      }
    }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
    Search({ value: this.query, placeholder: '搜索课程名称' }).backgroundColor($r('app.color.paper'))
      .onChange((value: string) => { this.query = value; this.reset() })
    if (!items.length) {
      Text(this.rows.length ? '没有符合条件的课程' : '暂无已核实的成绩').scoreHint()
      if (this.rows.length) {
        Text('清除筛选').fontColor($r('app.color.teal')).height(40)
          .onClick(() => { this.examOnly = false; this.term = ''; this.query = ''; this.reset() })
      }
    } else {
      Column() {
        ForEach(items.slice(0, this.limit), (row: GradeEntry, i: number) => {
          Row({ space: 10 }) {
            Image($r('app.media.mint_book_open')).width(36).height(36).padding(9)
              .borderRadius(12).backgroundColor($r('app.color.foam'))
            Column({ space: 4 }) {
              Text(row.title).fontSize(16).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
              Text(row.note).scoreHint()
            }.alignItems(HorizontalAlign.Start).layoutWeight(1)
            Text(row.mark).fontSize(row.mark.length < 5 ? 23 : 16).fontWeight(FontWeight.Bold)
              .constraintSize({ maxWidth: '32%' }).fontColor($r('app.color.teal'))
            Image(this.expanded === i ? $r('app.media.mint_chevron_up') : $r('app.media.mint_chevron_down'))
              .width(16).height(16)
          }.width('100%').padding(14).onClick(() => this.expanded = this.expanded === i ? -1 : i)
          if (this.expanded === i) {
            Text(row.details).scoreHint().lineHeight(23).padding(14).width('92%')
              .borderRadius(14).backgroundColor($r('app.color.canvas')).margin({ bottom: 14 })
          }
          Divider().color($r('app.color.rule'))
        })
        if (items.length > this.limit) {
          Text('查看更多成绩').height(44).fontColor($r('app.color.teal')).onClick(() => this.limit += 20)
        }
      }.width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
    }
  }

  build() {
    Column({ space: 10 }) {
      if (!this.allowed()) {
        Text('已隐藏课程成绩和详情').scoreHint()
      } else if (this.failed) {
        Text('成绩记录无法解析，请重新读取').scoreHint()
      } else {
        this.list(scores(this.rows, this.term, this.query, this.examOnly))
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
