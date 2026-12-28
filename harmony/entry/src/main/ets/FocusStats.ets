import { FocusEntry, FocusRound, Allocation, focusRounds, unassigned } from './FocusLogic'
import { localDay, duration, shiftDay, monthCells } from './JournalData'

export function hhmm(t: number): string {
  const d = new Date(t)
  return String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0')
}

export function allocationTime(seconds: number): string {
  const rest = Math.floor(seconds) % 60
  return duration(seconds) + (seconds >= 60 && rest ? ' ' + rest + ' 秒' : '')
}

@Component
export struct FocusStats {
  @Prop @Watch('refresh') history: FocusEntry[] = []
  @Prop @Watch('refresh') today: string = localDay()
  @State selected: string = localDay()
  @State recent: string[] = []
  @State rounds: FocusRound[] = []
  @State streak: number = 0
  @State peak: number = 1
  private totals: Map<string, number> = new Map()
  remove: (r?: FocusRound) => void = () => {}
  edit: (r: FocusRound) => void = () => {}

  aboutToAppear(): void {
    this.refresh()
  }

  private seconds(day: string): number {
    return this.totals.get(day) ?? 0
  }

  private refresh(): void {
    this.totals.clear()
    for (const e of this.history) {
      const day = localDay(e.end)
      this.totals.set(day, this.seconds(day) + e.seconds)
    }
    this.rounds = focusRounds(this.history).reverse()
    this.recent = [6,5,4,3,2,1,0].map((i: number) => shiftDay(this.today, -i))
    this.peak = Math.max(1, ...this.recent.map((day: string) => this.seconds(day)))
    let cursor = this.totals.has(this.today) ? this.today : shiftDay(this.today, -1)
    let count = 0
    while (this.totals.has(cursor)) {
      count++
      cursor = shiftDay(cursor, -1)
    }
    this.streak = count
  }

  private items(): FocusRound[] {
    return this.rounds.filter((r: FocusRound) => localDay(r.end) === this.selected ||
      this.history.slice(r.first, r.last + 1).some((e: FocusEntry) => localDay(e.end) === this.selected))
  }

  private move(delta: number): void {
    const d = new Date(this.selected + 'T00:00:00Z')
    const n = Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + delta + 1, 0)
    const day = new Date(n).toISOString().slice(0, 8) +
      String(Math.min(d.getUTCDate(), new Date(n).getUTCDate())).padStart(2, '0')
    this.selected = day > this.today ? this.today : day
  }

  @Builder
  chart() {
    Column({ space: 10 }) {
      Text('累计专注    ·    连续 ' + this.streak + ' 天').fontColor($r('app.color.teal'))
      Text(duration(this.history.reduce((sum: number, e: FocusEntry) => sum + e.seconds, 0)))
        .fontSize(31).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Text('最近七天').fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
      Row() {
        ForEach(this.recent, (day: string) => {
          Column({ space: 5 }) {
            Text(this.seconds(day) ? Math.floor(this.seconds(day) / 60) + '分' : '–')
              .fontSize(11).fontColor($r('app.color.ink'))
            Row().width(18).height(4 + 65 * this.seconds(day) / this.peak).borderRadius(9)
              .backgroundColor($r('app.color.teal')).opacity(!this.seconds(day) ? 0.14 : day === this.selected ? 1 : 0.6)
              .animation({ duration: 300 })
            Text(day === this.today ? '今天' : String(Number(day.slice(8)))).fontSize(12)
              .fontColor(day === this.selected ? $r('app.color.teal') : $r('app.color.muted'))
          }.layoutWeight(1).onClick(() => this.selected = day)
            .accessibilityText(day + ' 专注' + duration(this.seconds(day)))
        }, (day: string) => day + '-' + this.seconds(day))
      }.width('100%').alignItems(VerticalAlign.Bottom)
    }.width('100%').alignItems(HorizontalAlign.Start).padding(18).backgroundColor($r('app.color.paper')).borderRadius(22)
  }

  @Builder
  calendar() {
    Column() {
      Row() {
        Button('上月').backgroundColor(Color.Transparent).fontColor($r('app.color.teal')).onClick(() => this.move(-1))
        Text(this.selected.slice(0, 4) + ' 年 ' + Number(this.selected.slice(5, 7)) + ' 月')
          .fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1).textAlign(TextAlign.Center)
        Button('下月').backgroundColor(Color.Transparent).fontColor($r('app.color.teal')).onClick(() => this.move(1))
          .enabled(this.selected.slice(0, 7) < this.today.slice(0, 7))
      }.width('100%')
      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(['一','二','三','四','五','六','日'], (title: string) => {
          Text(title).width('14.28%').height(26).fontSize(12).fontColor($r('app.color.muted')).textAlign(TextAlign.Center)
        })
        ForEach(monthCells(this.selected), (day: string) => {
          Stack() {
            Row().width('100%').height(36).borderRadius(10)
              .backgroundColor(this.seconds(day) ? $r('app.color.teal') : $r('app.color.canvas'))
              .opacity(this.seconds(day) ? 0.14 + 0.28 * Math.min(1, this.seconds(day) / 7200) : 1)
            Text(day ? String(Number(day.slice(8))) : '').fontSize(14).fontColor($r('app.color.ink'))
              .opacity(day > this.today ? 0.4 : 1).width('100%').height(36).textAlign(TextAlign.Center)
              .border({ width: this.selected === day ? 2 : 0, radius: 10, color: $r('app.color.teal') })
          }.width('14.28%').padding(2).opacity(day ? 1 : 0).enabled(!!day && day <= this.today)
            .onClick(() => this.selected = day).accessibilityText(day + ' 专注' + duration(this.seconds(day)))
        }, (day: string, i: number) => day + '-' + i + '-' + this.seconds(day))
      }
    }.padding(12).backgroundColor($r('app.color.paper')).borderRadius(22)
  }

  build() {
    Column({ space: 12 }) {
      this.chart()
      this.calendar()
      Text(Number(this.selected.slice(5,7)) + ' 月 ' + Number(this.selected.slice(8)) + ' 日    ·    ' +
        duration(this.seconds(this.selected)) + '    ·    ' +
        this.history.filter((e: FocusEntry) => e.complete && localDay(e.end) === this.selected).length + ' 个番茄')
        .fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      if (this.items().length === 0) {
        Text('这一天还没有专注记录').fontColor($r('app.color.muted')).padding(16)
      }
      ForEach(this.items(), (r: FocusRound) => {
        Row() {
          Column({ space: 6 }) {
            Text(hhmm(r.start) + ' — ' + hhmm(r.end) + (localDay(r.start) === localDay(r.end) ? '' : ' · 跨日'))
              .fontColor($r('app.color.ink'))
            Text('全程 ' + duration(r.seconds) + (r.complete ? ' · 已完成' : ' · 提前结束'))
              .fontSize(14).fontColor($r('app.color.muted'))
            Text('补记或纠正 · 未分配 ' + allocationTime(unassigned(r.seconds, r.allocation.map((a: Allocation) => a.minutes))))
              .fontSize(14).height(40).fontColor($r('app.color.teal')).onClick(() => this.edit(r))
          }.layoutWeight(1).alignItems(HorizontalAlign.Start)
          Button('删除').fontColor('#C44531').backgroundColor(Color.Transparent).onClick(() => this.remove(r))
        }.padding(14).backgroundColor($r('app.color.paper')).borderRadius(18).width('100%')
      })
      if (this.history.length) {
        Button('清空本人历史').fontColor('#C44531').backgroundColor(Color.Transparent).onClick(() => this.remove())
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
