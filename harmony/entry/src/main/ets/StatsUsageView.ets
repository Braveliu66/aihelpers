import { Session } from './Session'
import { DateRange, localDay } from './JournalData'
import { Report, StatPoint, StatRing } from './StatsData'
import { StatsChart, StatsHeadline, StatsRanking, StatsRing } from './StatsChart'
import { usage, usageReport } from './StatsUsage'

@Extend(Text)
function usageHint() {
  .fontSize(13).lineHeight(20).fontColor($r('app.color.muted'))
}

@Component
export struct StatsUsageView {
  @ObjectLink s: Session
  @Prop @Watch('refresh') range: DateRange
  @State private recording: boolean = false
  @State private failed: boolean = false
  @State private since: string = ''
  @State private report: Report = new Report()
  @State private feature: string = ''
  private timer: number = -1
  private owner: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    this.refresh()
  }

  aboutToDisappear(): void {
    clearInterval(this.timer)
  }

  private valid(): boolean {
    return this.s.signedIn && !this.s.demo && this.owner === this.s.account?.username && usage.matches(this.owner)
  }

  private refresh(): void {
    clearInterval(this.timer)
    if (!this.valid()) return
    this.recording = usage.enabled
    this.since = usage.since
    this.report = usageReport(this.range, this.since, usage.read(this.range))
    this.failed = usage.failed
    if (!this.report.ranking.some((p: StatPoint) => p.label === this.feature)) {
      this.feature = this.report.ranking[0]?.label ?? ''
    }
    if (this.recording && this.range.last === localDay()) this.timer = setInterval(() => this.refresh(), 60000)
  }

  private confirm(): void {
    this.getUIContext().showAlertDialog({
      title: '清除使用记录？',
      message: '将停止记录并移除当前账号在这台设备上的全部使用统计。专注和其他学习记录会保留。',
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '确认清除', action: () => {
        if (!this.valid()) return
        usage.clear()
        this.refresh()
      } }
    })
  }

  private ring(): StatRing {
    const total = this.report.ranking.reduce((n: number, p: StatPoint) => n + p.value, 0)
    const selected = this.report.ranking.find((p: StatPoint) => p.label === this.feature) || this.report.ranking[0]
    return new StatRing(selected.label, selected.detail, selected.value / total)
  }

  @Styles
  card() {
    .width('100%').padding(16).borderRadius(22).backgroundColor($r('app.color.paper'))
  }

  @Builder
  settings() {
    Column({ space: 10 }) {
      Text('本机使用统计').fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Text('只汇总问小懂在前台获得焦点的时间、打开次数和各功能访问次数。按账号保存在这台设备上，不记录页面内容，不上传，不读取其他 App。').usageHint()
      Row() {
        Text(this.recording ? '正在记录' : '记录已关闭').fontColor($r('app.color.ink')).layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: this.recording }).onChange((value: boolean) => {
          if (!this.valid()) return
          usage.enable(value)
          this.refresh()
        })
      }.width('100%')
      if (this.since) {
        Text('自 ' + this.since + ' 起 · 暂停后保留历史，暂停期间不补记').usageHint()
        Text('关闭并清除本机使用记录').fontColor($r('app.color.teal')).height(36).onClick(() => this.confirm())
      }
      if (this.failed) {
        Text('本机使用记录读写失败，数据可能不完整。').usageHint()
      }
    }.card().alignItems(HorizontalAlign.Start)
  }

  @Builder
  share() {
    Column({ space: 10 }) {
      Text('功能时长占比').fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      StatsRing({ ring: this.ring() })
      Scroll() {
        Row({ space: 4 }) {
          ForEach(this.report.ranking, (p: StatPoint) => {
            Text(p.label).fontSize(14).padding(10).borderRadius(20)
              .backgroundColor(this.feature === p.label ? $r('app.color.foam') : Color.Transparent)
              .fontColor(this.feature === p.label ? $r('app.color.teal') : $r('app.color.muted'))
              .onClick(() => this.feature = p.label)
          })
        }
      }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).width('100%')
    }.card().alignItems(HorizontalAlign.Start)
  }

  build() {
    Column({ space: 12 }) {
      if (!this.valid()) {
        Text(this.s.signedIn && !this.s.demo ? '本机使用记录暂不可用。' : '访客和预览模式不记录使用情况，登录后可自行开启。').usageHint()
      } else {
        this.settings()
        if (this.since && this.range.last < this.since) {
          Text('该时间段尚未开启记录。').usageHint()
        } else if (this.report.title) {
          StatsHeadline({ report: this.report })
          if (this.range.first < this.since) {
            Text('仅统计 ' + this.since + ' 至 ' + this.range.last + '，日均按这段时间的自然日计算。').usageHint()
          }
          if (!this.report.charts.length) {
            Text('该时段没有使用记录。').usageHint()
          } else {
            StatsChart({ chart: this.report.charts[0] })
            if (this.report.ranking[0].value > 0) {
              this.share()
            }
            StatsRanking({ title: '使用时长', points: this.report.ranking })
            StatsRanking({ title: '访问频次', points: this.report.timeline })
            StatsChart({ chart: this.report.charts[1] })
          }
        }
      }
    }.width('100%')
  }
}
