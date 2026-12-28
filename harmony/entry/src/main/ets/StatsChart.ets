import { Report, StatChart, StatPoint, StatRing } from './StatsData'
import { weekIndex } from './JournalData'

@Extend(Text)
function chartHint() {
  .fontSize(13).fontColor($r('app.color.muted'))
}

@Component
export struct StatsRing {
  @Prop ring: StatRing

  build() {
    Row({ space: 16 }) {
      if (this.ring.ratio >= 0) {
        Stack() {
          Progress({ value: Math.min(100, this.ring.ratio * 100), total: 100, type: ProgressType.Ring })
            .width(78).height(78).color($r('app.color.teal')).backgroundColor($r('app.color.rule')).style({ strokeWidth: 8 })
          Text(Math.round(this.ring.ratio * 100) + '%').fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
        }
      }
      Column({ space: 6 }) {
        Text(this.ring.title).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
        Text(this.ring.detail).chartHint()
      }.alignItems(HorizontalAlign.Start).layoutWeight(1)
    }.width('100%')
  }
}

@Component
export struct StatsChart {
  @Prop @Watch('reset') chart: StatChart
  @State private points: StatPoint[] = []
  @State private first: number = 0
  @State private selected: number = 0
  @State private expanded: boolean = false
  @State private viewport: number = 280
  private scroll: Scroller = new Scroller()
  private peak: number = 1
  private low: number = 0
  private shift: number = 0
  private compact: boolean = false

  aboutToAppear(): void {
    this.reset()
  }

  private reset(): void {
    const count = this.chart.points.length
    this.page(count > 366 ? Math.floor((count - 1) / 364) * 364 : 0)
  }

  private page(start: number): void {
    this.first = start
    const data = this.chart.points
    const points = data.length > 366 ? data.slice(start, start + 364) : data
    let index = 0
    this.peak = 1
    this.low = this.chart.kind === 'line' || this.chart.kind === 'rank' ? Infinity : 0
    points.forEach((point: StatPoint, i: number) => {
      if (point.value + point.secondary > 0) index = i
      this.peak = Math.max(this.peak, point.value + point.secondary)
      this.low = Math.min(this.low, point.value)
    })
    this.shift = this.chart.kind === 'heat' && points.length && /^\d{4}-/.test(points[0].label) ? weekIndex(points[0].label) : 0
    this.compact = points.length + this.shift <= 42
    this.points = points
    this.selected = index
    this.expanded = false
  }

  private columns(): number {
    return this.chart.kind === 'heat' ? (this.compact ? 7 : Math.ceil((this.points.length + this.shift) / 7)) : this.points.length
  }

  private unit(): number {
    const fit = this.viewport / Math.max(1, this.columns())
    return this.chart.kind === 'heat' ? Math.max(16, Math.min(44, fit)) : Math.max(36, fit)
  }

  private col(i: number): number {
    return this.chart.kind !== 'heat' ? i : this.compact ? (i + this.shift) % 7 : Math.floor((i + this.shift) / 7)
  }

  private chartHeight(): number {
    return this.chart.kind !== 'heat' ? 162 : this.unit() * (this.compact ? Math.ceil((this.points.length + this.shift) / 7) : 7)
  }

  private y(i: number): number {
    const ratio = this.peak === this.low ? 0.5 : (this.points[i].value - this.low) / (this.peak - this.low)
    return 128 - 118 * (this.chart.kind === 'rank' ? 1 - ratio : ratio)
  }

  private select(i: number): void {
    this.selected = i
    this.expanded = false
    this.center()
  }

  private center(): void {
    this.scroll.scrollTo({ xOffset: Math.max(0, (this.col(this.selected) + 0.5) * this.unit() - this.viewport / 2), yOffset: 0 })
  }

  private short(label: string): string {
    return /^\d{4}-\d\d-\d\d$/.test(label) ? label.slice(-2) : label.split(' ').pop()?.slice(-5) || label
  }

  @Builder
  plot(p: StatPoint, i: number) {
    if (this.chart.kind === 'heat') {
      Row().width(this.unit() - 2).height(this.unit() - 2).borderRadius(4)
        .backgroundColor(p.value > 0 ? $r('app.color.teal') : $r('app.color.rule'))
        .opacity(p.value > 0 ? 0.26 + 0.74 * Math.sqrt(p.value / this.peak) : 1)
        .border({ width: this.selected === i ? 2 : 0, color: $r('app.color.ink') })
        .position({ x: this.col(i) * this.unit() + 1,
          y: (this.compact ? Math.floor((i + this.shift) / 7) : (i + this.shift) % 7) * this.unit() + 1 })
        .accessibilityText(p.label + ' ' + p.detail).onClick(() => this.select(i))
    } else {
      if (this.chart.kind === 'bar') {
        Stack({ alignContent: Alignment.Bottom }) {
          Row().height((p.value + p.secondary) * 118 / this.peak).width('100%').borderRadius(5).backgroundColor($r('app.color.foam'))
          Row().height(p.value * 118 / this.peak).width('100%').borderRadius(5).backgroundColor($r('app.color.teal'))
            .opacity(this.selected === i ? 1 : 0.64)
        }.width(22).height(128).position({ x: (i + 0.5) * this.unit() - 11, y: 0 })
      } else {
        if (i > 0) {
          Line().startPoint([0, this.y(i - 1)]).endPoint([this.unit(), this.y(i)])
            .width(this.unit()).height(138).strokeWidth(3).stroke($r('app.color.teal'))
            .position({ x: (i - 0.5) * this.unit(), y: 0 })
        }
        Circle().width(10).height(10).strokeWidth(2).stroke($r('app.color.teal'))
          .fill(this.selected === i ? $r('app.color.teal') : $r('app.color.paper'))
          .position({ x: (i + 0.5) * this.unit() - 5, y: this.y(i) - 5 })
      }
      Text(this.short(p.label)).fontSize(11).minFontSize(8).maxFontSize(11).maxLines(1)
        .fontColor(this.selected === i ? $r('app.color.teal') : $r('app.color.muted'))
        .fontWeight(this.selected === i ? FontWeight.Bold : FontWeight.Normal)
        .textAlign(TextAlign.Center).width(this.unit()).height(162).padding({ top: 134 })
        .position({ x: i * this.unit(), y: 0 }).accessibilityText(p.label + ' ' + p.detail).onClick(() => this.select(i))
    }
  }

  @Builder
  detail(point: StatPoint) {
    Row() {
      Image($r('app.media.mint_chevron_left')).height(42).width(42).padding(12).accessibilityText('上一项')
        .enabled(this.selected > 0).opacity(this.selected > 0 ? 1 : 0.3).onClick(() => this.select(this.selected - 1))
      Column({ space: 4 }) {
        Text(point.label).chartHint()
        Text(point.detail).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      }.layoutWeight(1).alignItems(HorizontalAlign.Start).padding({ top: 8, bottom: 8 })
      Image($r('app.media.mint_chevron_right')).height(42).width(42).padding(12).accessibilityText('下一项')
        .enabled(this.selected < this.points.length - 1).opacity(this.selected < this.points.length - 1 ? 1 : 0.3)
        .onClick(() => this.select(this.selected + 1))
    }.width('100%').backgroundColor($r('app.color.foam')).borderRadius(16)
    ForEach(point.notes.slice(0, this.expanded ? point.notes.length : 3), (note: string) => {
      Text(note).chartHint()
    }, (note: string, i: number) => i + note)
    if (point.notes.length > 3) {
      Text(this.expanded ? '收起' : '查看全部 ' + point.notes.length + ' 条').fontColor($r('app.color.teal'))
        .onClick(() => this.expanded = !this.expanded)
    }
  }

  build() {
    Column({ space: 10 }) {
      Text(this.chart.title).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      if (!this.points.length) {
        Text('所选范围内暂无记录').chartHint()
      } else {
        if (this.chart.points.length > 366) {
          Row() {
            Button('更早').enabled(this.first > 0).onClick(() => this.page(this.first - 364))
            Text(this.points[0].label + ' – ' + this.points[this.points.length - 1].label).chartHint().layoutWeight(1)
              .textAlign(TextAlign.Center)
            Button('更晚').enabled(this.first + 364 < this.chart.points.length).onClick(() => this.page(this.first + 364))
          }.width('100%')
        }
        if (this.chart.legend) {
          Text(this.compact ? this.chart.legend.replace('每列一周', '每行一周') : this.chart.legend).chartHint()
        }
        Scroll(this.scroll) {
          Stack({ alignContent: Alignment.TopStart }) {
            if (this.chart.kind !== 'heat') {
              ForEach([10, 49, 88, 128], (y: number) => {
                Divider().color($r('app.color.rule')).position({ x: 0, y: y })
              })
            }
            ForEach(this.points, (p: StatPoint, i: number) => {
              this.plot(p, i)
            }, (p: StatPoint, i: number) => this.first + ':' + i + ':' + p.label + ':' + p.value)
          }.width(this.columns() * this.unit()).height(this.chartHeight())
        }.scrollable(ScrollDirection.Horizontal).width('100%').scrollBar(BarState.Off)
          .onAreaChange((_: Area, area: Area) => { this.viewport = Number(area.width); this.center() })
        this.detail(this.points[this.selected])
      }
    }.width('100%').alignItems(HorizontalAlign.Start).backgroundColor($r('app.color.paper')).padding(16).borderRadius(22)
  }
}

@Component
export struct StatsHeadline {
  @Prop report: Report
  build() {
    Column({ space: 6 }) {
      Text(this.report.title).fontSize(15).fontColor($r('app.color.teal')).fontWeight(FontWeight.Medium)
      Text(this.report.value).fontSize(33).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
      Text(this.report.hint).chartHint()
      Divider().color($r('app.color.rule')).margin({ top: 8, bottom: 8 })
      Row({ space: 8 }) {
        ForEach(this.report.items, (item: string) => {
          Column({ space: 4 }) {
            Text(item.split('|')[1]).fontWeight(FontWeight.Bold).fontSize(16).fontColor($r('app.color.ink'))
            Text(item.split('|')[0]).chartHint()
          }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        })
      }.width('100%')
    }.width('100%').padding(18).borderRadius(22).backgroundColor($r('app.color.paper')).alignItems(HorizontalAlign.Start)
  }
}

@Component
export struct StatsRanking {
  @Prop title: string
  @Prop points: StatPoint[]
  @State private expanded: boolean = false

  build() {
    Column({ space: 8 }) {
      Text(this.title).fontSize(16).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      if (!this.points.length) {
        Text('所选范围内暂无记录').chartHint()
      }
      ForEach(this.points.slice(0, this.expanded ? this.points.length : 6), (p: StatPoint) => {
        Row() {
          Text(p.label).fontColor($r('app.color.ink')).layoutWeight(1)
          Text(p.detail).fontColor($r('app.color.teal'))
        }.width('100%')
        Progress({ value: p.value, total: Math.max(1, this.points[0].value), type: ProgressType.Linear })
          .color($r('app.color.teal')).width('100%')
      })
      if (this.points.length > 6) {
        Text(this.expanded ? '收起' : '查看全部').fontColor($r('app.color.teal')).onClick(() => this.expanded = !this.expanded)
      }
    }.width('100%').padding(16).borderRadius(22).backgroundColor($r('app.color.paper')).alignItems(HorizontalAlign.Start)
  }
}
