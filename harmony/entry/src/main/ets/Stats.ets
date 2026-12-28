import { Session } from './Session'
import { Activity, DateRange, JournalBook, daysInRange, duration, focusRecords, localDay,
  moodLabels, period, readBook, summarize } from './JournalData'
import { JournalCalendar } from './JournalCalendar'
import { Goal, parseGoals } from './GoalData'
import { TaskFinish } from './TaskData'
import { Clock, FocusEntry, focusRounds } from './FocusLogic'
import { parseWeeks } from './Timetable'
import { Report, StatChart, StatPoint, StatRing, courseStats, gradeStats, moveRange, studySeries, taskPlans } from './StatsData'
import { splitHours } from './StatsUsage'
import { StatsUsageView } from './StatsUsageView'
import { StatsChart, StatsRing, StatsHeadline, StatsRanking } from './StatsChart'

@Extend(Text)
function statsHint() {
  .fontSize(13).fontColor($r('app.color.muted'))
}

@Extend(Text)
function statsTitle() {
  .fontSize(16).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
}

@Component
export struct Stats {
  @ObjectLink s: Session
  @State private tab: string = '总览'
  @State private mode: string = '周'
  @State private term: string = '全部学期'
  @State private range: DateRange = period('周', localDay(), localDay())
  @State private report: Report = new Report()
  @State private picking: string = ''
  @State private start: string = ''
  @State private error: boolean = false
  @State private roots: Goal[] = []
  private owner: string = ''
  private revision: number = 0

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    this.refresh(this.mode, this.range)
  }

  private school(): boolean {
    return this.tab === '课业' || this.tab === '成绩'
  }

  private allowed(): boolean {
    return !!this.owner && this.s.signedIn && !!this.s.school && !this.s.demo &&
      this.owner === this.s.account?.username && this.s.schoolRevision === this.revision
  }

  private refresh(mode: string, range: DateRange): void {
    this.mode = mode
    this.range = range
    this.picking = ''
    this.error = false
    this.roots = []
    this.revision = this.s.schoolRevision
    this.report = new Report()
    try {
      if (this.school()) {
        if (!this.allowed()) return
        if (this.tab === '成绩') {
          if (this.s.gradesHidden) return
          this.report = gradeStats(this.s.schoolCopy('school/scores'), this.s.schoolCopy('school/gpa'),
            this.s.schoolCopy('school/progress'), this.term)
        } else {
          const snapshot = this.s.schoolCopy('school/schedule/snapshot')
          this.report = courseStats(snapshot ? parseWeeks(snapshot) : [], this.s.schoolCopy('school/exams'), this.term)
        }
      } else if (this.tab !== '使用情况') {
        this.report = this.learning(range)
      }
    } catch {
      this.error = true
    }
  }

  private learning(range: DateRange): Report {
    const out = new Report()
    const all = this.tab === '总览'
    const tasks = this.tab === '待办与目标'
    const reviews = all || this.tab === '复盘' ? readBook(this.s.readLocal('journal')) : new JournalBook()
    const focus: FocusEntry[] = all || this.tab === '专注' ? focusRecords(this.s.readLocal('focusHistory')) as FocusEntry[] : []
    const finished: TaskFinish[] = all || tasks ? this.s.taskFinishes() : []
    this.roots = all || tasks ? parseGoals(this.s.readLocal('goals')).filter((g: Goal) => !g.parent) : []
    const stats = summarize(range, reviews, focus, finished.map((row: TaskFinish) => row.at))
    const days = daysInRange(range)
    const series = studySeries(range, stats)
    const previous = '前 ' + days + ' 天 · '
    out.hint = previous + duration(stats.previousSeconds)
    out.value = duration(stats.seconds)
    if (all) {
      out.title = '累计专注'
      out.items = ['完成待办|' + stats.done + ' 项', '复盘|' + stats.reviews + ' 天', '活跃|' + stats.active + ' 天']
      out.charts.push(new StatChart('专注趋势', series.focus, 'line'))
      out.charts.push(new StatChart('学习日历', series.calendar, 'heat', '每列一周，周一至周日 · 颜色越深，参与的学习类型越多'))
    } else if (tasks) {
      const plan = taskPlans(this.s.taskDocs, range, Date.now())
      out.title = '实际完成'
      out.value = stats.done + ' 项'
      out.hint = previous + stats.previousDone + ' 项'
      out.items = ['计划|' + plan.total + ' 项', '计划已完成|' + plan.finished + ' 项', '逾期未完|' + plan.overdue + ' 项']
      if (plan.total) out.rings.push(new StatRing(plan.finished + ' / ' + plan.total + ' 项',
        '按计划日归属，包含之后补完的事项', plan.finished / plan.total))
      if (days <= 62) {
        for (const item of finished) {
          if (item.at <= 0) continue
          const date = localDay(item.at)
          const point = series.done.find((p: StatPoint) => p.label === date)
          if (point) point.notes.push(item.title)
        }
      }
      out.charts.push(new StatChart('计划执行', plan.points, 'bar', '主色为已完成，浅色为未完成'))
      out.charts.push(new StatChart('按完成时间', series.done, 'line'))
    } else if (this.tab === '复盘') {
      out.title = '完成复盘'
      out.value = stats.reviews + ' 天'
      out.hint = previous + stats.previousReviews + ' 天'
      out.items = ['最长连续|' + stats.streak + ' 天', '记录覆盖率|' + Math.floor(stats.reviews * 100 / days) + '%']
      out.charts.push(new StatChart('复盘日历', series.calendar.map((p: StatPoint) =>
        new StatPoint(p.label, p.value, p.notes[0])), 'heat', '每列一周，周一至周日 · 着色表示已记录'))
      out.charts.push(new StatChart('心情趋势', stats.moods.filter((row: Activity) => row.mood <= 5)
        .map((row: Activity) => new StatPoint(row.day, row.mood, moodLabels[row.mood - 1])),
        'line', '只显示已填写的心情，不补齐缺失日期'))
    } else {
      out.title = '有效专注'
      const hours: number[] = new Array<number>(24).fill(0)
      let attempts = 0
      let approximate = false
      for (const round of focusRounds(focus)) {
        const parts = focus.slice(round.first, round.last + 1).filter((item: FocusEntry) =>
          item.seconds > 0 && localDay(item.end) >= range.first && localDay(item.end) <= range.last)
        if (!parts.length) continue
        attempts++
        if (focus[round.first].start !== undefined && round.end - round.start === Math.round(round.seconds * 1000)) {
          for (const hour of splitHours('', round.start, round.end - round.start, 0, 0)) {
            if (hour.day >= range.first && hour.day <= range.last) hours[hour.hour] += hour.ms / 1000
          }
        } else {
          approximate = true
          for (const part of parts) hours[new Date(part.end).getHours()] += part.seconds
        }
      }
      out.items = ['完整番茄|' + stats.count + ' 个', '最长连续|' + stats.focusStreak + ' 天',
        '平均每次|' + (attempts ? duration(stats.seconds / attempts) : '—')]
      const raw = this.s.readLocal('focusTimer')
      const goal = raw ? (JSON.parse(raw) as Clock).goal : new Clock().goal
      if (goal > 0) {
        const hits = stats.days.filter((row: Activity) => row.count >= goal).length
        out.rings.push(new StatRing(hits + ' / ' + days + ' 天', '按当前每日 ' + goal + ' 个完整番茄的目标计算', hits / days))
      }
      out.charts.push(new StatChart('每日专注', series.focus))
      out.charts.push(new StatChart('专注时段', hours.map((n: number, i: number) =>
        new StatPoint('时段 ' + String(i).padStart(2, '0') + ':00', n, duration(n))), 'bar',
        approximate ? '按本地小时累加。暂停过或缺少起始时间的记录按当日结束小时归类。' : '按本地小时累加，不计暂停与休息'))
      const year = period('年', range.last, '9999-12-31')
      const annual = summarize(year, new JournalBook(), focus, [])
      const seconds = new Map<string, number>()
      for (const row of annual.days) seconds.set(row.day, row.seconds)
      const heat = studySeries(year, annual).calendar.map((p: StatPoint) =>
        new StatPoint(p.label, seconds.get(p.label) || 0, duration(seconds.get(p.label) || 0)))
      out.charts.push(new StatChart(range.last.slice(0, 4) + ' 年专注热力图', heat, 'heat', '每列一周，周一至周日 · 颜色越深，专注越久'))
    }
    return out
  }

  private step(next: boolean): void {
    this.refresh(this.mode, moveRange(this.mode, this.range, next, localDay()))
  }

  private goals(): StatRing {
    const n = this.roots.filter((g: Goal) => g.status === '已完成').length
    return new StatRing('已完成 ' + n + ' / ' + this.roots.length + ' 个', '仅统计顶层目标', n / this.roots.length)
  }

  @Styles
  card() {
    .width('100%').padding(16).borderRadius(22).backgroundColor($r('app.color.paper'))
  }

  @Builder
  chips(names: string[], top: boolean) {
    Scroll() {
      Row({ space: 4 }) {
        ForEach(names, (name: string) => {
          Text(name).fontSize(14).padding({ top: 9, bottom: 9, left: 14, right: 14 }).borderRadius(24)
            .fontWeight((top ? this.tab : this.term) === name ? FontWeight.Bold : FontWeight.Normal)
            .fontColor((top ? this.tab : this.term) === name ? $r('app.color.teal') : $r('app.color.muted'))
            .backgroundColor((top ? this.tab : this.term) === name ? $r('app.color.foam') : Color.Transparent)
            .onClick(() => {
              if (top) this.tab = name
              this.term = top ? '全部学期' : name
              this.refresh(this.mode, this.range)
            })
        })
      }
    }.scrollable(ScrollDirection.Horizontal).width('100%').align(Alignment.Start).scrollBar(BarState.Off)
  }

  @Builder
  controls() {
    Row() {
      ForEach(['日', '周', '月', '年', '自定义'], (name: string) => {
        Text(name).layoutWeight(name === '自定义' ? 1.6 : 1).fontSize(14).height(36).borderRadius(10)
          .textAlign(TextAlign.Center).fontColor(this.mode === name ? $r('app.color.teal') : $r('app.color.muted'))
          .backgroundColor(this.mode === name ? $r('app.color.paper') : Color.Transparent)
          .onClick(() => {
            if (name === '自定义') this.picking = '起始日期'
            else this.refresh(name, period(name, this.range.last, localDay()))
          })
      })
    }.width('100%').padding(3).borderRadius(13).backgroundColor($r('app.color.rule'))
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
    }
  }

  @Builder
  content() {
    if (this.report.terms.length > 1) {
      this.chips(this.report.terms, false)
    }
    StatsHeadline({ report: this.report })
    if (this.tab === '总览' && this.report.items[2] === '活跃|0 天') {
      Text('还没有活动记录。完成一项待办、专注或复盘后即可查看趋势。').statsHint()
    }
    if (!this.school() && this.report.rings.length) {
      Column({ space: 10 }) {
        Text(this.tab === '专注' ? '达标天数' : '计划完成率').statsTitle()
        StatsRing({ ring: this.report.rings[0] })
      }.card().alignItems(HorizontalAlign.Start)
    }
    ForEach(this.report.charts, (chart: StatChart) => {
      StatsChart({ chart: chart })
      if (chart.title === '每周课业负荷') {
        StatsRanking({ title: '课程分布', points: this.report.ranking })
      }
    })
    if (this.tab === '成绩') {
      if (this.report.items[1] === '成绩记录|0 条') {
        Text('暂无成绩，请在「查成绩」核对已同步的学期。').statsHint()
      }
      Column({ space: 10 }) {
        Text('培养计划 · 总学分进度').statsTitle()
        if (!this.report.rings.length) {
          Text('暂无学习进度记录，请在教务个人数据中同步。').statsHint()
        }
        ForEach(this.report.rings, (ring: StatRing) => {
          StatsRing({ ring: ring })
        })
      }.card().alignItems(HorizontalAlign.Start)
    } else if (this.tab === '课业') {
      Column({ space: 10 }) {
        Text('考试时间轴').statsTitle()
        if (!this.report.timeline.length) {
          Text('暂无考试记录，请在「考试安排」核对同步状态。').statsHint()
        }
        ForEach(this.report.timeline, (exam: StatPoint) => {
          Text(exam.label).statsTitle()
          Text(exam.detail).statsHint()
        })
      }.card().alignItems(HorizontalAlign.Start)
    } else if (this.roots.length || this.tab === '待办与目标') {
      Column({ space: 10 }) {
        Text(this.tab === '总览' ? '当前目标' : '目标状态 · 当前').statsTitle()
        if (this.roots.length) {
          StatsRing({ ring: this.goals() })
          if (this.tab === '待办与目标') {
            ForEach(this.roots, (g: Goal) => {
              Text(g.status + ' · ' + g.title).statsHint()
            })
          }
        } else {
          Text('在「目标与规划」里建立第一个目标。').statsHint()
        }
      }.card().alignItems(HorizontalAlign.Start).onClick(() => this.s.open('目标与规划'))
    }
  }

  build() {
    Column({ space: 12 }) {
      this.chips(['总览', '专注', '待办与目标', '复盘', '课业', '成绩', '使用情况'], true)
      if (!this.school()) {
        this.controls()
      }
      if (this.school() && !this.allowed()) {
        Column({ space: 10 }) {
          Text('个人教务').statsTitle()
          Text('请使用教务账号登录，同步后即可查看自己的课业统计。').statsHint()
        }.card().alignItems(HorizontalAlign.Start)
      } else if (!this.picking) {
        if (this.tab === '成绩') {
          Row() {
            Text('隐藏成绩与排名').fontColor($r('app.color.ink')).layoutWeight(1)
            Toggle({ type: ToggleType.Switch, isOn: this.s.gradesHidden }).onChange((hidden: boolean) => {
              this.s.setGradesHidden(hidden)
              this.refresh(this.mode, this.range)
            })
          }.width('100%')
        }
        if (this.tab === '成绩' && this.s.gradesHidden) {
          Text('成绩、学分绩和排名趋势已隐藏。').statsHint()
        } else if (this.error) {
          Text('暂时读不到本机记录，请稍后重试。').statsHint()
        } else if (this.tab === '使用情况') {
          StatsUsageView({ s: this.s, range: this.range })
        } else if (this.report.title) {
          this.content()
        }
      }
    }.width('100%')
  }
}
