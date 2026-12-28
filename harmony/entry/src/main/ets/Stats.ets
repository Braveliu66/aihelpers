import { Session } from './Session'
import { Activity, DateRange, JournalBook, Summary, daysInRange, duration, focusRecords, localDay,
  moodLabels, period, readBook, shiftDay, summarize } from './JournalData'
import { JournalCalendar } from './JournalCalendar'
import { Goal, parseGoals } from './GoalData'

@Extend(Text)
function statsHint() {
  .fontSize(13).fontColor($r('app.color.muted'))
}

@Component
export struct Stats {
  @ObjectLink s: Session
  @State private tab: string = '总览'
  @State private mode: string = '周'
  @State private range: DateRange = period('周', localDay(), localDay())
  @State private stats: Summary = new Summary()
  @State private picking: string = ''
  @State private start: string = ''
  @State private error: boolean = false
  @State private roots: Goal[] = []

  aboutToAppear(): void {
    this.refresh(this.mode, this.range)
  }

  private refresh(mode: string, range: DateRange): void {
    this.mode = mode
    this.range = range
    this.picking = ''
    try {
      const reviews = this.tab === '总览' || this.tab === '复盘' ? readBook(this.s.readLocal('journal')) : new JournalBook()
      const focus = this.tab === '总览' || this.tab === '专注' ? focusRecords(this.s.readLocal('focusHistory')) : []
      const finished = this.tab === '总览' || this.tab === '待办与目标' ?
        this.s.done.map((row: string) => this.s.finishedAt(row)) : []
      this.roots = this.tab === '总览' || this.tab === '待办与目标' ?
        parseGoals(this.s.readLocal('goals')).filter((g: Goal) => !g.parent) : []
      this.stats = summarize(range, reviews, focus, finished)
      this.error = false
    } catch {
      this.error = true
    }
  }

  private step(next: boolean): void {
    const day = shiftDay(next ? this.range.last : this.range.first, next ? 1 : -1)
    if (this.mode !== '自定义') {
      this.refresh(this.mode, period(this.mode, day, localDay()))
      return
    }
    const n = daysInRange(this.range)
    const end = shiftDay(day, n - 1)
    this.refresh(this.mode, next ? new DateRange(day, end > localDay() ? localDay() : end) :
      new DateRange(shiftDay(day, 1 - n), day))
  }

  @Styles
  card() {
    .width('100%').padding(16).borderRadius(21).backgroundColor($r('app.color.paper'))
  }

  @Builder
  tabs(names: string[], top: boolean) {
    Row() {
      ForEach(names, (name: string) => {
        Text(name).layoutWeight(name.length >= 3 ? 1.6 : 1).fontSize(14).fontWeight(FontWeight.Medium)
          .textAlign(TextAlign.Center).constraintSize({ minHeight: 38 }).borderRadius(17)
          .fontColor((top ? this.tab : this.mode) === name ? $r('app.color.teal') : $r('app.color.muted'))
          .backgroundColor((top ? this.tab : this.mode) === name ? $r('app.color.paper') : Color.Transparent)
          .onClick(() => {
            if (top) {
              this.tab = name
              this.refresh(this.mode, this.range)
            } else if (name === '自定义') this.picking = '起始日期'
            else this.refresh(name, period(name, this.range.last, localDay()))
          })
      })
    }.width('100%').padding(4).backgroundColor($r('app.color.rule')).borderRadius(21)
  }

  @Builder
  headline(title: string, value: () => string, previous: () => string, subtitle: () => string) {
    Column({ space: 8 }) {
      Text(title).fontSize(16).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
      Text(value()).fontSize(28).fontWeight(FontWeight.Bold).fontColor($r('app.color.teal'))
      Text('前 ' + daysInRange(this.range) + ' 天 · ' + previous()).statsHint()
      Divider().color($r('app.color.rule'))
      Text(subtitle()).fontSize(14).fontColor($r('app.color.ink'))
    }.card().alignItems(HorizontalAlign.Start)
  }

  @Builder
  trend() {
    Column({ space: 10 }) {
      Text(this.tab === '复盘' ? '心情趋势' : this.tab === '专注' ? '每日专注' :
        this.tab === '待办与目标' ? '按完成时间' : '学习日历').fontSize(16).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      if (this.tab === '复盘') {
        Text('只显示已填写的心情，不补齐缺失日期').statsHint()
      }
      ForEach(this.tab === '复盘' ? this.stats.moods : this.stats.days, (row: Activity) => {
        Row({ space: 8 }) {
          Text(row.day).statsHint()
          if (this.tab === '总览') {
            Text(duration(row.seconds) + ' · 完成 ' + row.done + ' 项' + (row.review ? ' · 已复盘' : ''))
              .statsHint().layoutWeight(1).textAlign(TextAlign.End)
          } else {
            Progress({ value: this.tab === '复盘' ? row.mood : this.tab === '专注' ? row.seconds : row.done,
              total: this.tab === '复盘' ? 5 : this.tab === '专注' ? Math.max(1, this.stats.seconds) : Math.max(1, this.stats.done),
              type: ProgressType.Linear }).color($r('app.color.teal')).layoutWeight(1)
            Text(this.tab === '复盘' ? moodLabels[row.mood - 1] : this.tab === '专注' ? duration(row.seconds) : row.done + ' 项')
              .statsHint()
          }
        }.width('100%')
      }, (row: Activity) => this.tab + JSON.stringify(row))
    }.card().alignItems(HorizontalAlign.Start)
  }

  build() {
    Column({ space: 12 }) {
      this.tabs(['总览', '专注', '待办与目标', '复盘'], true)
      this.tabs(['日', '周', '月', '年', '自定义'], false)
      Row() {
        Image($r('app.media.mint_chevron_left')).width(38).height(38).padding(10)
          .accessibilityText('上一段').onClick(() => this.step(false))
        Text(this.range.first === this.range.last ? this.range.first : this.range.first + ' – ' + this.range.last)
          .fontSize(14).fontColor($r('app.color.ink')).layoutWeight(1).textAlign(TextAlign.Center)
          .onClick(() => this.picking = '起始日期')
        Image($r('app.media.mint_chevron_right')).width(38).height(38).padding(10)
          .accessibilityText('下一段').enabled(this.range.last < localDay()).opacity(this.range.last < localDay() ? 1 : 0.3)
          .onClick(() => this.step(true))
        if (this.range.last < localDay()) {
          Text('今天').fontColor($r('app.color.teal')).fontSize(14).height(38).onClick(() => {
            const mode = this.mode === '自定义' ? '周' : this.mode
            this.refresh(mode, period(mode, localDay(), localDay()))
          })
        }
      }.width('100%')
      if (this.picking) {
        Column({ space: 6 }) {
          Text(this.picking).fontColor($r('app.color.ink'))
          if (this.picking === '起始日期') {
            JournalCalendar({ selected: this.range.first, pick: (day: string) => {
              this.start = day
              this.picking = '结束日期'
            } })
          } else {
            JournalCalendar({ selected: this.range.last > this.start ? this.range.last : this.start,
              first: this.start, pick: (day: string) => this.refresh('自定义', new DateRange(this.start, day)) })
          }
          Text('取消').fontColor($r('app.color.teal')).height(40).onClick(() => this.picking = '')
        }.card()
      } else if (this.error) {
        Text('暂时读不到本机记录，请稍后重试。').statsHint()
      } else {
        if (this.tab === '总览') {
          this.headline('累计专注', () => duration(this.stats.seconds), () => duration(this.stats.previousSeconds),
            () => '完成待办 ' + this.stats.done + ' 项 · 复盘 ' + this.stats.reviews + ' 天 · 活跃 ' + this.stats.active + ' 天')
        } else if (this.tab === '复盘') {
          this.headline('完成复盘', () => this.stats.reviews + ' 天', () => this.stats.previousReviews + ' 天',
            () => '最长连续 ' + this.stats.streak + ' 天 · 记录覆盖率 ' + Math.floor(this.stats.reviews * 100 / daysInRange(this.range)) + '%')
        } else if (this.tab === '专注') {
          this.headline('有效专注', () => duration(this.stats.seconds), () => duration(this.stats.previousSeconds),
            () => '完整番茄 ' + this.stats.count + ' 个 · 最长连续 ' + this.stats.focusStreak + ' 天')
        } else {
          this.headline('实际完成', () => this.stats.done + ' 项', () => this.stats.previousDone + ' 项',
            () => '当前清单 · 已完成 ' + this.s.done.length + ' / ' + this.s.rows('待办清单').length + ' 项')
          Text('按实际完成时间统计，缺少时间的旧记录只计入当前清单。').statsHint()
        }
        if (!this.stats.days.length) {
          Text('这段时间还没有活动记录。').statsHint()
        } else if (this.tab !== '复盘' || this.stats.moods.length > 0) {
          this.trend()
        }
        if (this.roots.length || this.tab === '待办与目标') {
          Column({ space: 6 }) {
            Text('当前目标').fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
            if (this.roots.length) {
              Text('已完成 ' + this.roots.filter((g: Goal) => g.status === '已完成').length +
                ' / ' + this.roots.length + ' 个 · 仅统计顶层目标').statsHint()
              Progress({ value: this.roots.filter((g: Goal) => g.status === '已完成').length,
                total: this.roots.length, type: ProgressType.Linear }).width('100%').color($r('app.color.teal'))
            } else {
              Text('在「目标与规划」里建立第一个目标。').statsHint()
            }
          }.card().alignItems(HorizontalAlign.Start).onClick(() => this.s.open('目标与规划'))
        }
      }
    }.width('100%')
  }
}
