import { GradeTrend } from './SchoolTrendsChart'
import { Session } from './Session'
import { GradeEntry, GradePoint, chart, mayRead, records } from './SchoolTrendsData'

const groups: string[] = ['cumulative', 'history', 'semester', 'year', 'courses']
const titles: string[] = ['累计', '累计历史', '分学期', '分学年', '课程明细']

@Extend(Text)
function trendCaption() {
  .fontSize(13).fontColor($r('app.color.muted')).lineHeight(20)
}

@Component
export struct SchoolTrends {
  @ObjectLink s: Session
  @Prop @Watch('refresh') raw: string = ''
  @Prop @Watch('refresh') hidden: boolean = true
  rankFirst: boolean = false
  @State group: string = 'cumulative'
  @State rows: GradeEntry[] = []
  @State points: GradePoint[] = []
  @State ranks: GradePoint[] = []
  @State selected: string = ''
  private revision: number = 0
  @State limit: number = 20
  @State failed: boolean = false
  private owner: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    this.revision = this.s.schoolRevision
    this.refresh()
  }

  allowed(): boolean {
    return this.s.signedIn && !this.s.demo && this.revision === this.s.schoolRevision &&
      mayRead(this.owner, this.s.account?.username ?? '', this.hidden)
  }

  refresh(): void {
    this.limit = 20
    this.rows = []
    this.points = []
    this.ranks = []
    this.selected = ''
    this.failed = false
    if (!this.allowed()) return
    try {
      this.rows = records(this.raw, this.group)
      if (this.group === 'semester') {
        this.points = chart(this.rows, false)
        this.ranks = chart(this.rows, true)
        this.selected = this.rows[0]?.term ?? ''
      }
    } catch {
      this.failed = true
    }
  }

  @Builder
  choice(label: string, selected: boolean, run: () => void) {
    Text(label).fontWeight(FontWeight.Medium).fontSize(14).borderRadius(20)
      .fontColor(selected ? Color.White : $r('app.color.teal'))
      .backgroundColor(selected ? '#006D80' : $r('app.color.foam'))
      .padding({ left: 14, right: 14, top: 9, bottom: 9 }).onClick(run)
  }

  @Builder
  trend(rank: boolean, values: GradePoint[]) {
    Text(rank ? '专业排名 · 越高越靠前' : '平均学分绩').trendCaption()
    if (values.length) {
      GradeTrend({ points: values, rank: rank, selected: this.selected,
        choose: (term: string) => { this.selected = term } })
    } else {
      Text(rank ? '暂无已核实的学期排名' : '暂无已核实的学期学分绩').trendCaption()
    }
  }

  @Builder
  graph() {
    Column({ space: 8 }) {
      Text('学期趋势').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      if (this.rankFirst) {
        this.trend(true, this.ranks)
        this.trend(false, this.points)
      } else {
        this.trend(false, this.points)
        this.trend(true, this.ranks)
      }
      Text(this.rows[this.rows.length - 1].term + ' → ' + this.rows[0].term +
        '，缺失学期不补零。参评人数变化时排名不连线。').trendCaption()
    }.width('100%').alignItems(HorizontalAlign.Start).padding(16).borderRadius(22).backgroundColor($r('app.color.paper'))
  }

  @Builder
  record(row: GradeEntry) {
    Column({ space: 7 }) {
      Text(row.title || (this.group === 'cumulative' ? '累计学分绩' : '未提供'))
        .fontSize(16).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
      if (row.note) {
        Text(row.note).trendCaption()
      }
      Row({ space: 8 }) {
        if (this.group !== 'courses') {
          Column({ space: 4 }) {
            Text(this.rankFirst ? '专业排名' : '学分绩').trendCaption()
            Text((this.rankFirst ? row.rank : row.mark) || '未提供').fontSize(21)
              .fontWeight(FontWeight.Bold).fontColor($r('app.color.teal'))
          }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        }
        Column({ space: 4 }) {
          Text(this.group === 'courses' ? '课程成绩' : this.rankFirst ? '学分绩' : '专业排名').trendCaption()
          Text((this.group === 'courses' || this.rankFirst ? row.mark : row.rank) || '未提供')
            .fontSize(19).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      }.width('100%')
      if (row.details) {
        Divider().color($r('app.color.rule'))
        Text(row.details).trendCaption().lineHeight(23)
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(16).borderRadius(22)
      .backgroundColor(this.group === 'semester' && row.term === this.selected ? $r('app.color.foam') : $r('app.color.paper'))
  }

  build() {
    Column({ space: 10 }) {
      if (!this.allowed()) {
        Text(this.group === 'history' ? '已隐藏累计学分绩与排名' : '已隐藏学分绩与排名').trendCaption()
      } else {
        Scroll() {
          Row({ space: 6 }) {
            ForEach(groups, (group: string, i: number) => {
              this.choice(titles[i], this.group === group, () => { this.group = group; this.refresh() })
            })
          }
        }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
        if (this.failed || !this.rows.length) {
          Text(this.failed ? '学分绩记录无法解析，请重新读取' :
            this.group === 'history' ? '暂无已核实的累计历史' : '暂无该范围的学分绩记录').trendCaption()
        } else {
          if (this.group === 'semester' && this.rows.length > 1) {
            this.graph()
          } else if (this.group === 'history') {
            Text(this.rows.length === 1 ? '仅有一次累计记录，尚无法比较变化。' : '按核实时间倒序展示累计值的变化。分学期排名请查看「分学期」。').trendCaption()
          }
          ForEach(this.rows.slice(0, this.limit), (row: GradeEntry) => {
            this.record(row)
          })
          if (this.rows.length > this.limit) {
            this.choice('查看更多', false, () => this.limit += 20)
          }
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
