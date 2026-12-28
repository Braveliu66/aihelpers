import { Session } from './Session'
import { GradeTrend } from './SchoolTrendsChart'
import { GradeEntry, GradePoint, chart, gradeSummary, gradeTerm, mayRead, records, scores } from './SchoolTrendsData'

@Extend(Text)
function scoreHint() {
  .fontSize(13).lineHeight(20).fontColor($r('app.color.muted'))
}

@Component
export struct ScoreDetails {
  @ObjectLink s: Session
  @Prop @Watch('refresh') raw: string = ''
  @Prop @Watch('refresh') hidden: boolean = true
  @Prop @Watch('refreshGpa') gpa: string = ''
  @State summary: GradeEntry = new GradeEntry()
  @State rank: boolean = false
  @State points: GradePoint[] = []
  @State ranks: GradePoint[] = []
  @State picking: boolean = false
  private revision: number = 0
  private semesters: GradeEntry[] = []
  private cumulative: GradeEntry[] = []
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
    this.revision = this.s.schoolRevision
    this.owner = this.s.account?.username ?? ''
    this.refresh()
  }

  allowed(): boolean {
    return this.s.signedIn && !this.s.demo && this.revision === this.s.schoolRevision &&
      mayRead(this.owner, this.s.account?.username ?? '', this.hidden)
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
    this.picking = false
    if (this.allowed()) {
      try {
        this.rows = records(this.raw, 'scores')
        this.terms = Array.from(new Set([''].concat(this.rows.map((row: GradeEntry) => row.term))))
        this.term = this.terms[1] ?? ''
      } catch {
        this.failed = true
      }
    }
    this.refreshGpa()
  }

  refreshGpa(): void {
    this.semesters = []
    this.cumulative = []
    this.points = []
    this.ranks = []
    this.summary = new GradeEntry()
    if (!this.allowed()) return
    try {
      this.semesters = records(this.gpa, 'semester')
      this.cumulative = records(this.gpa, 'cumulative')
    } catch {
      return
    }
    this.points = chart(this.semesters, false)
    this.ranks = chart(this.semesters, true)
    this.summary = gradeSummary(this.semesters, this.cumulative, this.term)
  }

  chooseTerm(target: string): void {
    this.picking = false
    const term = this.terms.find((t: string) => gradeTerm(t) === gradeTerm(target))
    if (term === undefined || this.term === term || !this.allowed()) return
    this.term = term
    this.summary = gradeSummary(this.semesters, this.cumulative, term)
    this.reset()
  }

  @Builder
  picker() {
    Column({ space: 8 }) {
      Text('选择学期').fontSize(19).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Scroll() {
        Column() {
          ForEach(this.terms, (term: string) => {
            Row() {
              Text(term || '全部学期').fontSize(16).layoutWeight(1).fontColor($r('app.color.ink'))
              if (term === this.term) {
                Image($r('app.media.mint_check')).width(18).height(18)
              }
            }.width('100%').padding(14).borderRadius(14).onClick(() => this.chooseTerm(term))
              .backgroundColor(this.term === term ? $r('app.color.foam') : $r('app.color.paper'))
          })
        }
      }.layoutWeight(1)
    }.padding(16).width('100%').height('100%')
  }

  @Builder
  metric(label: string, value: string, change: string, rank: boolean) {
    Column({ space: 4 }) {
      Row({ space: 5 }) {
        if (this.rank === rank) {
          Image($r('app.media.mint_chart_spline')).width(17).height(17).fillColor($r('app.color.teal'))
        }
        Text((this.term ? '' : '累计') + label).scoreHint().fontWeight(FontWeight.Medium)
          .fontColor(this.rank === rank ? $r('app.color.teal') : $r('app.color.muted'))
      }
      Row({ space: 4 }) {
        Text(this.hidden ? '•••' : value.split(' / ')[0] || '—').fontColor($r('app.color.ink'))
          .fontSize(value.split(' / ')[0].length >= (rank ? 3 : 6) ? 29 : 38).fontWeight(FontWeight.Bold).lineHeight(45)
        if (rank && value && !this.hidden) {
          Text('/ ' + value.split(' / ')[1]).scoreHint().margin({ bottom: 4 })
        }
      }.alignItems(VerticalAlign.Bottom)
      if (change && !this.hidden) {
        Row({ space: 4 }) {
          Text('较上学期').scoreHint().fontSize(12)
          Text(change).fontSize(12).fontColor(change.startsWith('↓') ? $r('app.color.amber') : $r('app.color.teal'))
        }
      }
    }.layoutWeight(1).alignItems(HorizontalAlign.Start).enabled(!this.hidden).onClick(() => this.rank = rank)
  }

  @Builder
  overview() {
    Row() {
      Text('成绩概览').fontSize(19).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
      if (!this.hidden) {
        Row({ space: 4 }) {
          Text(this.term || '全部学期').fontColor($r('app.color.teal')).fontSize(14)
          Image($r('app.media.mint_chevron_down')).width(16).height(16)
        }.height(40).onClick(() => this.picking = true).accessibilityText('选择学期')
          .bindSheet(this.picking, this.picker(), { backgroundColor: $r('app.color.paper'),
            height: SheetSize.MEDIUM, onDisappear: () => { this.picking = false } })
      }
    }.width('100%')
    Column({ space: 16 }) {
      Row({ space: 14 }) {
        this.metric('学分绩', this.summary.mark, this.summary.markChange, false)
        Divider().vertical(true).height(68).color($r('app.color.rule'))
        this.metric('专业排名', this.summary.rank, this.summary.rankChange, true)
      }.width('100%').alignItems(VerticalAlign.Top)
      if (this.hidden) {
        Text('成绩与排名已隐藏，点击显示').fontColor($r('app.color.teal')).height(40)
          .onClick(() => this.s.setGradesHidden(false))
      } else if ((this.rank ? this.ranks : this.points).length) {
        GradeTrend({ points: this.rank ? this.ranks : this.points, rank: this.rank, selected: this.term,
          choose: (term: string) => this.chooseTerm(term) })
      } else {
        Text('暂无分学期' + (this.rank ? '排名' : '学分绩') + '，查看学分绩记录').fontColor($r('app.color.teal'))
          .height(40).onClick(() => this.s.open('学分绩与排名'))
      }
    }.width('100%').padding(16).borderRadius(22).backgroundColor($r('app.color.paper'))
  }

  @Builder
  list(items: GradeEntry[]) {
    Row() {
      Text('课程成绩  ' + items.length).fontSize(19).fontWeight(FontWeight.Bold)
        .fontColor($r('app.color.ink')).layoutWeight(1)
      Text('仅看考试课  ').scoreHint()
      Toggle({ type: ToggleType.Switch, isOn: this.examOnly }).selectedColor($r('app.color.teal'))
        .onChange((on: boolean) => { this.examOnly = on; this.reset() })
    }.width('100%')
    Search({ value: this.query, placeholder: '搜索课程名称' }).backgroundColor($r('app.color.paper'))
      .onChange((value: string) => { this.query = value; this.reset() })
    if (!items.length) {
      Text(this.rows.length ? '没有符合条件的课程' : '暂无已核实的成绩').scoreHint()
      if (this.rows.length) {
        Text('清除筛选').fontColor($r('app.color.teal')).height(40)
          .onClick(() => { this.examOnly = false; this.query = ''; this.reset() })
      }
    } else {
      Column() {
        ForEach(items.slice(0, this.limit), (row: GradeEntry, i: number) => {
          Row({ space: 10 }) {
            Image($r('app.media.mint_book_open')).width(36).height(36).padding(9)
              .borderRadius(12).backgroundColor($r('app.color.foam'))
            Column({ space: 4 }) {
              Text(row.title).fontSize(16).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
              Text(this.term ? row.courseNote : row.note).scoreHint()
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
      if (this.hidden || this.allowed()) {
        this.overview()
      }
      if (!this.allowed()) {
        Text('已隐藏课程成绩和详情').scoreHint()
      } else if (this.failed) {
        Text('成绩记录无法解析，请重新读取').scoreHint()
      } else {
        this.list(scores(this.rows, this.term, this.query, this.examOnly))
        Row({ space: 18 }) {
          ForEach(['学分绩与排名', '四六级成绩', '学习进度'], (page: string) => {
            Text(page === '四六级成绩' ? '四六级' : page).fontColor($r('app.color.teal')).fontSize(14)
              .height(44).onClick(() => this.s.open(page))
          })
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
