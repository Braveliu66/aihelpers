import { common, ConfigurationConstant } from '@kit.AbilityKit'
import { Session } from './Session'
import { sampleWeeks } from './TimetableView'
import { schoolDay } from './Timetable'
import { RoomCalendar, RoomWeek, RoomList, RoomEntry, floorLabel, period, slots, roomDescription,
  roomGrid, toggleRange } from './RoomBoardData'

const days = ['一', '二', '三', '四', '五', '六', '日']

@Component
export struct RoomBoard {
  @ObjectLink s: Session
  @Prop @Watch('reload') raw: string = ''
  @State calendar: RoomCalendar = new RoomCalendar('null', '', 0)
  @State week: RoomWeek = { number: 0, title: '', dates: [] }
  @State list: RoomList = new RoomList([], 0)
  @State day: number = schoolDay(Date.now())
  @State selected: number[] = []
  @State searching: boolean = false
  @State query: string = ''
  @State block: string = 'M楼'
  @State floor: number = 1
  @State matches: RoomEntry[] = []
  @State detail: RoomEntry | undefined = undefined
  @State widthVp: number = 320
  @State dark: boolean = false
  private preferredBlock: string = 'M楼'
  private preferredFloor: number = 1

  aboutToAppear(): void {
    const config = (this.getUIContext().getHostContext() as common.UIAbilityContext)?.config
    this.dark = config?.colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK
    this.reload()
  }

  reload(): void {
    this.detail = undefined
    this.calendar = new RoomCalendar(this.raw, this.s.demo ? '' : this.s.schoolCopy('school/schedule/snapshot'),
      Date.now(), this.s.demo ? sampleWeeks() : [])
    const weeks = this.calendar.weeks
    if (weeks.length) this.chooseWeek(weeks.find((w: RoomWeek) => w.number === this.week.number) ?? weeks[0])
  }

  chooseWeek(week: RoomWeek): void {
    this.detail = undefined
    this.week = week
    this.list = new RoomList(this.calendar.rooms, week.number)
    this.block = this.list.blocks.includes(this.preferredBlock) ? this.preferredBlock : this.list.blocks[0] ?? ''
    this.chooseFloor()
  }

  chooseFloor(): void {
    const levels = this.list.floors(this.block)
    this.floor = levels.includes(this.preferredFloor) ? this.preferredFloor : levels[0] ?? 0
    this.filter()
  }

  filter(): void {
    this.matches = roomGrid(this.list.rows, this.block, this.floor, this.query, this.selected, this.day)
  }

  primary(): string { return this.dark ? '#85CED1' : '#005E70' }
  mint(): string { return this.dark ? '#164650' : '#D9F4F5' }
  ink(): string { return this.dark ? '#E6F4F5' : '#0E2731' }
  muted(): string { return this.dark ? '#ACC7CC' : '#506D75' }
  surface(): string { return this.dark ? '#19333C' : '#FFFFFF' }

  @Builder
  weeksMenu() {
    Menu() {
      ForEach(this.calendar.weeks, (w: RoomWeek) => {
        MenuItem({ content: w.title + (w.dates.includes(this.calendar.today) ? ' · 本周' : '') })
          .contentFontColor(w.number === this.week.number ? this.primary() : this.ink())
          .onClick(() => this.chooseWeek(w))
      })
    }
  }

  @Builder
  header() {
    Row() {
      Row() {
        Text(this.week.title).fontSize(17).fontWeight(FontWeight.Bold).fontColor(this.ink())
        Image($r('app.media.mint_chevron_down')).width(17).height(17).fillColor(this.primary())
      }.padding({ left: 12 }).constraintSize({ minHeight: 48 }).accessibilityText('选择教学周 ' + this.week.title)
        .bindMenu(this.weeksMenu())
      Blank()
      Image(this.searching ? $r('app.media.mint_x') : $r('app.media.mint_search_neutral'))
        .width(40).height(40).padding(9.5).margin(4).backgroundColor(this.surface()).borderRadius(20)
        .fillColor(this.ink()).accessibilityText(this.searching ? '取消' : '搜索')
        .onClick(() => { this.searching = !this.searching; this.query = ''; this.filter() })
    }.width('100%')
    if (this.searching) {
      Row({ space: 7 }) {
        Image($r('app.media.mint_search_neutral')).width(17).height(17).fillColor(this.muted())
        TextInput({ text: this.query, placeholder: '全校搜索，如 M102 或明学楼' }).layoutWeight(1)
          .backgroundColor(Color.Transparent).padding(0).fontSize(14).fontColor(this.ink())
          .placeholderColor(this.muted()).caretColor(this.primary())
          .onChange((v: string) => { this.query = v; this.filter() })
        if (this.query) {
          Image($r('app.media.mint_x')).width(36).height(36).padding(9).accessibilityText('清空')
            .fillColor(this.muted()).onClick(() => { this.query = ''; this.filter() })
        }
      }.width('100%').constraintSize({ minHeight: 42 }).padding({ left: 12, right: 12 })
        .backgroundColor(this.dark ? '#0FE6F4F5' : '#0F0E2731').borderRadius(14)
    }
    Row() {
      ForEach(days, (label: string, i: number) => {
        Column() {
          Text(this.week.dates[i] === this.calendar.today ? '今天' : '周' + label)
            .fontWeight(this.day === i ? FontWeight.Bold : FontWeight.Normal).fontSize(14).lineHeight(24)
            .fontColor(this.day === i || this.week.dates[i] === this.calendar.today ? this.primary() : this.ink())
          if (this.week.dates[i]) {
            Text(this.week.dates[i]).fontSize(12).lineHeight(16)
              .fontColor(this.day === i || this.week.dates[i] === this.calendar.today ? this.primary() : this.ink())
          }
        }.layoutWeight(1).padding({ top: 7, bottom: 7 }).borderRadius(18)
          .backgroundColor(this.day === i ? this.mint() : this.surface())
          .onClick(() => { this.day = i; this.filter() })
      })
    }.width('100%').borderRadius(18).backgroundColor(this.surface())
  }

  active(group: string, item: string): boolean {
    if (group === '楼号') return item === this.block
    if (group === '楼层') return item === floorLabel(this.floor)
    return this.selected.includes(Number(item))
  }

  select(group: string, item: string): void {
    if (group === '楼号') {
      this.block = item
      this.preferredBlock = item
      this.preferredFloor = 1
      this.chooseFloor()
    } else if (group === '楼层') {
      this.preferredFloor = this.list.floors(this.block).find((n: number) => floorLabel(n) === item) ?? 0
      this.chooseFloor()
    } else {
      this.selected = toggleRange(this.selected, Number(item))
      this.filter()
    }
  }

  @Builder
  segment(group: string, text: string, fixed: boolean) {
    Text(text).layoutWeight(fixed ? 1 : 0).fontSize(15).textAlign(TextAlign.Center)
      .constraintSize({ minHeight: 44, minWidth: fixed ? 0 : Math.max(40, (this.widthVp - 62) / 6) })
      .padding({ left: 4, right: 4 }).fontColor(this.active(group, text) ? this.primary() : this.muted())
      .fontWeight(this.active(group, text) ? FontWeight.Bold : FontWeight.Normal)
      .backgroundColor(this.active(group, text) ? this.mint() : this.surface())
      .animation({ duration: 160 }).onClick(() => this.select(group, text))
      .accessibilityText(group === '节' ? '第' + text + '大节，' + period(Number(text)) : text)
  }

  options(label: string): string[] {
    return label === '楼号' ? this.list.blocks : this.list.floors(this.block).map(floorLabel)
  }

  fixed(label: string): boolean {
    const options = this.options(label)
    return options.length <= 5 && options.every((item: string) => item.length <= 3)
  }

  @Builder
  selector(label: string) {
    Row({ space: 1 }) {
      Text(label).width(55).height(44).fontSize(15).fontWeight(FontWeight.Medium).fontColor(this.ink())
        .textAlign(TextAlign.Center).backgroundColor(this.surface())
      if (this.fixed(label)) {
        ForEach(this.options(label), (item: string) => {
          this.segment(label, item, true)
        })
      } else {
        Scroll() {
          Row({ space: 1 }) {
            ForEach(this.options(label), (item: string) => {
              this.segment(label, item, false)
            })
          }
        }.layoutWeight(1).scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
      }
    }.width('100%').borderRadius(18).clip(true).backgroundColor(this.dark ? '#6638545B' : '#66D7E8EA')
  }

  @Builder
  stroke(x: number, y: number, u: number, v: number, color: string) {
    Line().width(18).height(18).startPoint([18 * x, 18 * y]).endPoint([18 * u, 18 * v])
      .stroke(color).strokeWidth(2.6).strokeLineCap(LineCapStyle.Round)
  }

  @Builder
  availability(known: boolean, free: boolean, legend: boolean) {
    Stack() {
      if (!known) {
        this.stroke(0.23, 0.5, 0.77, 0.5, this.dark ? '#91AEB4' : '#708991')
      } else if (free) {
        this.stroke(0.14, 0.53, 0.39, 0.77, this.primary())
        this.stroke(0.39, 0.77, 0.87, 0.24, this.primary())
      } else {
        this.stroke(0.23, 0.23, 0.77, 0.77, this.dark ? '#FFBFD9' : '#924663')
        this.stroke(0.23, 0.77, 0.77, 0.23, this.dark ? '#FFBFD9' : '#924663')
      }
    }.layoutWeight(legend ? 0 : 1).width(legend ? 22 : 0).constraintSize({ minHeight: legend ? 22 : 44 })
      .backgroundColor(!known ? (this.dark ? '#27434C' : '#E5F3F5') : free ? this.mint() :
        (this.dark ? '#4C2D3B' : '#FBE4EB')).borderRadius(legend ? 5 : 0)
  }

  @Builder
  grid() {
    Column({ space: 1 }) {
      Row({ space: 1 }) {
        Text(this.selected.length ? '清除筛选' : '教室 / 节').layoutWeight(2).height(44).fontSize(13)
          .textAlign(TextAlign.Center).fontColor(this.ink()).backgroundColor(this.surface())
          .onClick(() => { this.selected = []; this.filter() })
        ForEach(slots, (n: number) => {
          this.segment('节', n.toString(), true)
        })
      }.width('100%')
      ForEach(this.matches, (room: RoomEntry) => {
        Row({ space: 1 }) {
          Text(room.shortName + (room.ambiguous ? ' ＊' : '')).layoutWeight(2).constraintSize({ minHeight: 44 })
            .fontSize(room.shortName.length > 7 ? 12 : 15).lineHeight(18).padding(4)
            .textAlign(TextAlign.Center).fontColor(this.ink()).backgroundColor(this.surface())
          ForEach(slots, (n: number) => {
            this.availability(room.known[this.day], room.days[this.day].includes(n), false)
          })
        }.width('100%').alignItems(VerticalAlign.Center).onClick(() => this.detail = room)
          .accessibilityGroup(true).accessibilityText(room.name + ' ' + roomDescription(room, this.day))
      }, (room: RoomEntry, i: number) => this.day + ':' + i + ':' + JSON.stringify(room))
      if (!this.matches.length) {
        Text('没有符合条件的教室').width('100%').padding(16).fontColor(this.ink())
          .backgroundColor(this.surface()).textAlign(TextAlign.Center)
      }
    }.width('100%').borderRadius(18).clip(true).backgroundColor(this.dark ? '#5238545B' : '#52D7E8EA')
  }

  @Builder
  legend() {
    Column({ space: 6 }) {
      Row({ space: 8 }) {
        this.availability(true, true, true)
        Text('空闲').fontSize(14).fontColor(this.ink())
        this.availability(true, false, true)
        Text('占用').fontSize(14).fontColor(this.ink())
        Blank()
        Text('周' + days[this.day] + ' · ' + this.matches.length + ' 间').fontSize(13).fontColor(this.muted())
      }.width('100%')
      Text(!this.selected.length ? '每列为一个大节。点列号筛选连续空闲时段，点教室看整周。' :
        '已选第 ' + (this.selected[0] * 2 - 1) + '–' + this.selected[this.selected.length - 1] * 2 +
        ' 节，显示连续空闲的教室。').fontSize(12).lineHeight(16).fontColor(this.muted())
      Text('调课、考试可能临时占用，请以现场为准。').fontSize(12).lineHeight(16).fontColor(this.muted())
    }.alignItems(HorizontalAlign.Start).width('100%').padding(14).backgroundColor(this.surface()).borderRadius(18)
  }

  @Builder
  sheet() {
    Scroll() {
      Column({ space: 12 }) {
        if (this.detail) {
          Row() {
            Text(this.detail.name).fontColor(this.ink()).fontSize(22).fontWeight(FontWeight.Bold).layoutWeight(1)
            Image($r('app.media.mint_x')).width(48).height(48).padding(13).fillColor(this.muted())
              .accessibilityText('关闭').onClick(() => this.detail = undefined)
          }.width('100%')
          Text(this.detail.building + ' · 第' + this.week.number + '周空闲节次' +
            (this.detail.ambiguous ? ' · 同名场地' : '')).fontColor(this.muted())
          ForEach(days, (label: string, i: number) => {
            Row() {
              Text('周' + label + ' ' + (this.week.dates[i] ?? '')).width(100).fontWeight(FontWeight.Medium)
                .fontColor(i === this.day ? this.primary() : this.muted())
              Text(!this.detail?.known[i] ? '待核实' : this.detail?.days[i].map(period).join('  ') || '无空闲节次')
                .fontSize(14).lineHeight(20).fontColor(this.ink()).layoutWeight(1)
            }.width('100%').padding(12).borderRadius(18)
              .backgroundColor(i === this.day ? this.mint() : this.dark ? '#12262E' : '#F2FAFB')
          })
        }
      }.width('100%').alignItems(HorizontalAlign.Start).padding({ left: 20, right: 20, bottom: 32 })
    }
  }

  build() {
    Column({ space: 9 }) {
      if (this.calendar.error) {
        Text(this.calendar.error).fontColor(this.ink())
        if (this.s.account?.schoolLogin && !this.s.demo) {
          Text('点「刷新」查询平台。缺少本学期快照时，将使用本人的教务会话同步校区空教室。')
            .fontSize(14).lineHeight(21).fontColor(this.muted())
        }
      } else {
        this.header()
        if (!this.list.rows.length) {
          Text('所选周次暂无教室数据。').fontColor(this.ink())
        } else {
          if (!this.query.trim()) {
            this.selector('楼号')
            this.selector('楼层')
          }
          this.grid()
          this.legend()
        }
      }
      if (this.calendar.checked) {
        Text(this.calendar.checked).fontSize(12).lineHeight(16).fontColor(this.muted())
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
      .onAreaChange((oldArea: Area, area: Area) => this.widthVp = Number(area.width))
      .bindSheet(this.detail !== undefined, this.sheet(), {
        backgroundColor: this.surface(), onDisappear: () => { this.detail = undefined }
      })
  }
}
