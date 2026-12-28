import { common, ConfigurationConstant } from '@kit.AbilityKit'
import { Session } from './Session'
import { timetable, periods as previewPeriods } from './Preview'
import { Week, Lesson, periods, schoolDay, todayIndex, schedulePage, weekLabel, lessonsAt,
  classRange, nextCourseSlot, courseTone } from './Timetable'

const days: string[] = ['一', '二', '三', '四', '五', '六', '日']
const highlight = '#006D80'

export function sampleWeeks(): Week[] {
  const now = Date.now()
  const monday = now + 8 * 3600000 - schoolDay(now) * 86400000
  const lessons: Lesson[] = []
  timetable.forEach((rows: string[], d: number) => {
    rows.forEach((row: string) => {
      const fields = row.split('|')
      const slot = previewPeriods.indexOf(fields[1].slice(0, 5))
      lessons.push({ name: fields[0], day: d, period: periods[slot],
        place: fields[1].split(' · ')[1], teacher: fields[2]?.split(' · ')[1] ?? '' })
    })
  })
  return [0, 1, 2].map((i: number): Week => {
    const dates = days.map((label: string, d: number) =>
      new Date(monday + ((i - 1) * 7 + d) * 86400000).toISOString().slice(5, 10).replace('-', '/'))
    return { term: '演示学期', number: i + 1, dates: dates, checked: new Date(now + 8 * 3600000).toISOString().slice(0, 10),
      lessons: i === 2 ? [] : lessons }
  })
}

@Extend(Text)
function gridNote() {
  .fontSize(12).fontColor($r('app.color.muted')).textAlign(TextAlign.Center)
}

@Component
export struct TimetableView {
  @ObjectLink s: Session
  onTimesChanged: () => void = () => {}
  @Prop @Watch('reload') weeks: Week[] = []
  @State page: number = 0
  @State current: number = -1
  @State today: number = -1
  @State next: number = -1
  @State times: string[] = []
  @State draft: string[] = []
  @State panel: string = ''
  @State selectedDay: number = 0
  @State selectedSlot: number = 0
  @State dark: boolean = false
  @State rowHeight: number = 86
  private term: string = ''
  private number: number = 0
  private timer: number = -1
  private owner: string = ''

  aboutToAppear(): void {
    const config = (this.getUIContext().getHostContext() as common.UIAbilityContext)?.config
    this.dark = config?.colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK
    this.rowHeight = Math.max(86, Math.ceil(82 * (config?.fontSizeScale ?? 1)))
    this.owner = this.s.account?.username ?? ''
    const raw = this.s.demo ? '08:00-09:45|10:00-11:45|14:00-15:45|16:00-17:45' : this.s.readLocal('class-times')
    const parts = raw.split('|')
    this.times = periods.map((p: string, i: number) => classRange(parts[i] ?? ''))
    this.go(schedulePage(this.weeks, Date.now(), this.term, this.number))
    this.tick()
  }

  aboutToDisappear(): void {
    clearTimeout(this.timer)
  }

  tick(): void {
    this.updateToday()
    this.timer = setTimeout(() => this.tick(), 60000 - Date.now() % 60000)
  }

  updateToday(): void {
    const now = Date.now()
    this.current = todayIndex(this.weeks, now)
    this.today = this.current < 0 ? -1 : schoolDay(now)
    this.next = this.current < 0 ? -1 : nextCourseSlot(this.weeks[this.current], this.times, now)
  }

  reload(): void {
    this.updateToday()
    this.go(schedulePage(this.weeks, Date.now(), this.term, this.number))
  }

  go(index: number): void {
    if (!this.weeks[index]) return
    this.page = index
    this.term = this.weeks[index].term
    this.number = this.weeks[index].number
    this.panel = ''
  }

  saveTimes(): void {
    if (!this.s.demo && (!this.owner || this.owner !== this.s.account?.username)) return
    const times = this.draft.map((v: string) => classRange(v))
    if (!this.s.demo && !this.s.saveLocal('class-times', times.join('|'))) return
    this.times = times
    this.updateToday()
    this.panel = ''
    if (!this.s.demo) this.onTimesChanged()
  }

  tint(lesson: Lesson, index: number, active: boolean = false): string {
    return active ? (index === 0 ? highlight : '#FFFFFF') : courseTone(lesson.name, this.dark)[index]
  }

  @Builder
  step(delta: number) {
    Image(delta < 0 ? $r('app.media.mint_chevron_left') : $r('app.media.mint_chevron_right'))
      .width(44).height(44).padding(13).accessibilityText(delta < 0 ? '上一周' : '下一周')
      .opacity(this.weeks[this.page + delta] ? 1 : 0.25).enabled(!!this.weeks[this.page + delta])
      .onClick(() => this.go(this.page + delta))
  }

  @Builder
  header() {
    Row() {
      Row({ space: 4 }) {
        Text('第 ' + this.weeks[this.page].number + ' 周').fontWeight(FontWeight.Bold)
          .fontSize(21).fontColor($r('app.color.ink'))
        Image($r('app.media.mint_chevron_down')).width(17).height(17)
        Text(weekLabel(this.weeks[this.page].dates)).gridNote().fontSize(13).layoutWeight(1)
      }.layoutWeight(1).constraintSize({ minHeight: 44 }).accessibilityText('选择教学周')
        .onClick(() => this.panel = '选择教学周')
      Row() {
        this.step(-1)
        this.step(1)
      }.borderRadius(22).backgroundColor($r('app.color.rule'))
    }.width('100%')
    Row() {
      Text('节次').gridNote().width(36)
      ForEach(days, (label: string, i: number) => {
        Column() {
          Text('周' + label).gridNote().fontColor(this.current === this.page && this.today === i ?
            $r('app.color.teal') : $r('app.color.muted'))
          if (this.weeks[this.page].dates.length === 7) {
            Text(String(Number(this.weeks[this.page].dates[i].slice(3)))).fontSize(15).fontWeight(FontWeight.Medium)
              .width(30).height(30).borderRadius(15).textAlign(TextAlign.Center)
              .fontColor(this.current === this.page && this.today === i ? Color.White : $r('app.color.ink'))
              .backgroundColor(this.current === this.page && this.today === i ? highlight : Color.Transparent)
          }
        }.layoutWeight(1)
      })
    }.width('100%')
  }

  @Builder
  cell(rows: Lesson[], d: number, slot: number, index: number) {
    Column() {
      if (rows.length > 0) {
        Column({ space: 4 }) {
          Text(rows[0].name).fontSize(13).lineHeight(16).fontWeight(FontWeight.Bold).constraintSize({ maxWidth: 31 })
            .fontColor(this.tint(rows[0], 1, index === this.current && d === this.today && slot === this.next))
            .textAlign(TextAlign.Center).maxLines(3).textOverflow({ overflow: TextOverflow.Ellipsis })
          if (rows.length > 1 || rows[0].place) {
            Text(rows.length > 1 ? '共' + rows.length + '门' : rows[0].place).fontSize(10).lineHeight(12)
              .fontColor(this.tint(rows[0], 1, index === this.current && d === this.today && slot === this.next))
              .maxLines(2).textAlign(TextAlign.Center).textOverflow({ overflow: TextOverflow.Ellipsis })
          }
        }.width('100%').height('100%').borderRadius(10).padding({ left: 1, right: 1 }).justifyContent(FlexAlign.Center)
          .backgroundColor(this.tint(rows[0], 0, index === this.current && d === this.today && slot === this.next))
          .onClick(() => {
            this.selectedDay = d
            this.selectedSlot = slot
            this.panel = '课程详情'
          })
      }
    }.layoutWeight(1).height('100%').margin({ left: 1.5, right: 1.5 }).padding({ top: 2, bottom: 2 })
      .backgroundColor(index === this.current && this.today === d ? $r('app.color.foam') : Color.Transparent)
  }

  @Builder
  grid(week: Week, index: number) {
    Stack() {
      Column() {
        ForEach(periods, (p: string, slot: number) => {
          Divider().color($r('app.color.rule')).strokeWidth(1)
          Row() {
            Column() {
              Text(String(slot + 1)).fontWeight(FontWeight.Bold).fontSize(14).fontColor($r('app.color.ink'))
              Text(this.times[slot] ? this.times[slot].replace('-', '\n') : p.replace('-', '–') + '节')
                .gridNote().fontSize(10).lineHeight(15)
            }.width(36)
            ForEach(days, (label: string, d: number) => {
              this.cell(lessonsAt(week, d, slot), d, slot, index)
            })
          }.width('100%').height(this.rowHeight - 1)
        })
      }.width('100%')
      if (!week.lessons.length) {
        Text('本周无课程安排').fontColor($r('app.color.teal')).padding(16).borderRadius(16)
          .backgroundColor($r('app.color.foam'))
      }
    }.width('100%').height('100%')
  }

  @Builder
  picker() {
    Text('选择教学周').fontSize(21).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
    Text(this.weeks[this.page].term + ' · 威海').gridNote().fontSize(14)
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(this.weeks, (week: Week, i: number) => {
        Column() {
          Column({ space: 4 }) {
            Text('第' + week.number + '周').fontWeight(FontWeight.Bold).fontSize(16)
              .fontColor(i === this.page ? Color.White : $r('app.color.ink'))
            if (week.dates.length === 7) {
              Text(week.dates[0] + ' – ' + week.dates[6]).gridNote().fontSize(11)
                .fontColor(i === this.page ? Color.White : $r('app.color.muted'))
            }
          }.padding({ top: 10, bottom: 10 }).width('100%').borderRadius(14)
            .backgroundColor(i === this.page ? highlight : $r('app.color.rule'))
            .onClick(() => this.go(i))
        }.width('33.33%').padding(4)
      })
    }.width('100%')
  }

  @Builder
  info(icon: Resource, text: string) {
    Row({ space: 12 }) {
      Image(icon).width(20).height(20)
      Text(text).fontSize(16).fontColor($r('app.color.ink')).layoutWeight(1)
    }.width('100%')
  }

  @Builder
  details(week: Week) {
    Text((week.dates[this.selectedDay] ?? '') + ' 周' + days[this.selectedDay])
      .fontSize(21).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    Text('第' + periods[this.selectedSlot].replace('-', '–') + '节' +
      (this.times[this.selectedSlot] ? ' · ' + this.times[this.selectedSlot].replace('-', '–') : ''))
      .gridNote().fontSize(15)
    ForEach(lessonsAt(week, this.selectedDay, this.selectedSlot), (lesson: Lesson) => {
      Text(lesson.name).width('100%').padding(16).borderRadius(16).fontSize(21).fontWeight(FontWeight.Bold)
        .fontColor(this.tint(lesson, 1)).backgroundColor(this.tint(lesson, 0))
      this.info($r('app.media.mint_map_pin'), lesson.place.trim() || '地点未提供')
      this.info($r('app.media.mint_user_round'), lesson.teacher.trim() || '教师未提供')
    })
  }

  @Builder
  editTimes() {
    Text('设置上课时间').fontSize(21).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    Text('按校区作息填写北京时间，如 08:00-09:35。当天课程的时间都填好后，课表会突出显示当前或下一节课。' +
      (this.s.demo ? '演示设置仅本次有效。' : '仅保存在本机。')).fontSize(14).fontColor($r('app.color.muted'))
    ForEach(periods, (p: string, i: number) => {
      Row({ space: 8 }) {
        Text('第 ' + p.replace('-', '–') + ' 节').width(85).fontSize(15).fontColor($r('app.color.ink'))
        TextInput({ text: this.draft[i], placeholder: '未设置' }).layoutWeight(1).maxLength(16)
          .showError(this.draft[i]?.trim() && !classRange(this.draft[i]) ? '请核对时间和先后顺序' : '')
          .onChange((value: string) => { this.draft[i] = value })
      }.width('100%')
    })
    Button('保存上课时间').width('100%').backgroundColor(highlight).fontColor(Color.White)
      .enabled(this.draft.every((v: string) => !v.trim() || !!classRange(v))).onClick(() => this.saveTimes())
  }

  @Builder
  sheet() {
    Scroll() {
      Column({ space: 14 }) {
        if (this.panel === '选择教学周') {
          this.picker()
        } else if (this.panel === '课程详情') {
          this.details(this.weeks[this.page])
        } else if (this.panel === '设置上课时间') {
          this.editTimes()
        }
      }.width('100%').alignItems(HorizontalAlign.Start).padding({ left: 20, right: 20, top: 12, bottom: 28 })
    }.width('100%')
  }

  build() {
    Column({ space: 6 }) {
      if (this.weeks[this.page]) {
        if (this.page !== Math.max(0, this.current) || this.current < 0) {
          Row() {
            Text(this.current < 0 ? '无法确认本周，请核对教学周和日期' : '').gridNote().layoutWeight(1)
            if (this.page !== Math.max(0, this.current)) {
              Text(this.current < 0 ? '回默认周' : '回本周').fontSize(14).fontColor($r('app.color.teal'))
                .height(36).onClick(() => this.go(Math.max(0, this.current)))
            }
          }.width('100%')
        }
        this.header()
        Swiper() {
          ForEach(this.weeks, (week: Week, index: number) => {
            Stack() {
              if (Math.abs(this.page - index) <= 1) {
                this.grid(week, index)
              }
            }.height('100%').width('100%')
          })
        }.width('100%').height(this.rowHeight * 6).loop(false).indicator(false).index(this.page)
          .onChange((i: number) => this.go(i))
        Row() {
          Text('共 ' + this.weeks[this.page].lessons.length + ' 次课 · ' +
            (this.s.demo ? '离线示例' : '教务核实 ' + this.weeks[this.page].checked.slice(5)))
            .gridNote().textAlign(TextAlign.Start).layoutWeight(1)
          Text('设置上课时间').fontSize(13).fontColor($r('app.color.teal')).height(42)
            .onClick(() => { this.draft = this.times.slice(); this.panel = '设置上课时间' })
        }.width('100%')
      }
    }.width('100%').bindSheet(this.panel !== '', this.sheet(), {
      backgroundColor: $r('app.color.paper'), onDisappear: () => { this.panel = '' }
    })
  }
}
