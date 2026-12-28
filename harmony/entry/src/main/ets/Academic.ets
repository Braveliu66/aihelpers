import { Session, icon } from './Session'
import { Week, Lesson, Batch, SchoolRow, Card, parseWeeks, todayIndex, schoolDay, periods,
  checkedTime, cardsFor, roomCards } from './Timetable'

const sections: Record<string, string> = {
  '课程表': 'schedule/snapshot', '查成绩': 'scores', '考试安排': 'exams', '空闲教室': 'rooms',
  '教务个人数据': 'profile', '学分绩': 'gpa', '成绩排名': 'gpa', '学习进度': 'progress', '创新学分': 'innovation'
}
const days = ['一', '二', '三', '四', '五', '六', '日']
const exams = ['待考试', '时间待定', '已结束']

function setToday(s: Session, weeks: Week[]): void {
  const now = Date.now()
  const week = weeks[todayIndex(weeks, now)]
  s.school = true
  s.lessons = week ? week.lessons.filter((l: Lesson) => l.day === schoolDay(now))
    .map((l: Lesson) => l.name.replace(/\|/g, '｜') + '|第' + l.period + '节' + (l.place ? ' · ' + l.place : '')) : []
  s.scheduleReady = !!week
}

export async function loadToday(s: Session): Promise<void> {
  const owner = s.account
  if (!owner || !s.signedIn) return
  for (const delay of [0, 3000, 8000]) {
    if (delay) await new Promise<void>((resolve) => setTimeout(() => resolve(), delay))
    if (s.account !== owner || !s.signedIn) return
    try {
      const raw = await s.api('school/schedule/snapshot')
      if (s.account !== owner || !s.signedIn) return
      const weeks = parseWeeks(raw)
      setToday(s, weeks)
      if (s.scheduleReady || !owner.schoolLogin) return
    } catch (e) {
      if (s.account !== owner) return
      s.scheduleReady = false
      s.lessons = []
      if ((e as Error).message === 'HTTP 403') s.school = false
      return
    }
  }
}

@Extend(Text)
function schoolCaption() {
  .fontSize(13).fontColor($r('app.color.muted'))
}

@Component
export struct Academic {
  @ObjectLink s: Session
  page: string = ''
  @State busy: boolean = false
  @State error: string = ''
  @State section: string = ''
  @State checked: string = ''
  @State weeks: Week[] = []
  @State index: number = 0
  @State selected: number = schoolDay(Date.now())
  @State selectedPeriod: string = ''
  @State batch: Batch | undefined = undefined
  @State numbers: number[] = []
  @State items: Card[] = []
  @State summary: Card[] = []
  @State search: string = ''
  @State group: string = ''
  @State hidden: boolean = false
  @State examOnly: boolean = false
  @State limit: number = 20
  @State username: string = ''
  private requestId: number = 0

  aboutToAppear(): void {
    this.readData(sections[this.page])
  }

  aboutToDisappear(): void {
    this.requestId++
  }

  private async readData(section: string): Promise<void> {
    const owner = this.s.account
    if (!owner || !this.s.signedIn) return
    const id = ++this.requestId
    this.username = owner.username
    this.section = section
    this.busy = true
    this.error = ''
    this.group = section === 'exams' ? exams[0] : ''
    this.search = ''
    this.limit = 20
    this.checked = ''
    this.summary = []
    this.items = []
    this.weeks = []
    this.batch = undefined
    this.numbers = []
    this.index = 0
    this.selectedPeriod = ''
    try {
      const raw = await this.s.api('school/' + section)
      if (id !== this.requestId || this.s.account !== owner) return
      if (section === 'schedule/snapshot') {
        this.weeks = parseWeeks(raw)
        this.index = Math.max(0, todayIndex(this.weeks, Date.now()))
        setToday(this.s, this.weeks)
      } else if (section === 'rooms') {
        const data = JSON.parse(raw) as Batch | null
        if (data && data.rooms.length) {
          this.checked = checkedTime(data.checked_at)
          this.numbers = Array.from(new Set(data.rooms.map((r) => r.week))).sort((a: number, b: number) => a - b)
          this.batch = data
        }
      } else {
        const rows = JSON.parse(raw) as SchoolRow[]
        this.items = cardsFor(section, rows, Date.now())
        this.checked = rows.map((row: SchoolRow) => checkedTime(row.checkedAt)).sort().pop() ?? ''
        if (section === 'scores') {
          try {
            const gpa = await this.s.api('school/gpa')
            if (id !== this.requestId || this.s.account !== owner) return
            this.summary = cardsFor('gpa', JSON.parse(gpa) as SchoolRow[], Date.now())
          } catch (e) {
            if (['HTTP 401', 'HTTP 403'].includes((e as Error).message)) throw new Error((e as Error).message)
          }
        }
      }
    } catch (e) {
      if (id !== this.requestId || this.s.account !== owner) return
      const status = (e as Error).message
      this.error = status === 'HTTP 401' ? '登录已过期，请重新登录' :
        status === 'HTTP 403' ? '请先核验学校身份' : '读取失败，请稍后重试'
      if (status === 'HTTP 403' || section === 'schedule/snapshot') {
        this.s.lessons = []
        this.s.scheduleReady = false
        if (status === 'HTTP 403') this.s.school = false
      }
    } finally {
      if (id === this.requestId) this.busy = false
    }
  }

  private cell(period: string, day: number): Lesson[] {
    return this.weeks[this.index].lessons.filter((l: Lesson) => l.day === day && l.period === period)
  }

  private visible(): Card[] {
    if (this.section === 'schedule/snapshot') {
      const week = this.weeks[this.index]
      return week ? week.lessons.filter((l: Lesson) => l.day === this.selected &&
        (!this.selectedPeriod || this.selectedPeriod === l.period))
        .map((l: Lesson) => new Card(l.name, [l.teacher, l.place].filter((v: string) => !!v).join(' · '), l.period + '节')) : []
    }
    const items = this.batch ? roomCards(this.batch.rooms, this.numbers[this.index], this.selected) : this.items
    const q = this.search.trim().toLowerCase()
    return items.filter((c: Card) => (!this.group || c.group === this.group) && (!this.examOnly || c.exam) &&
      (!q || (c.title + ' ' + c.note).toLowerCase().includes(q)))
  }

  @Builder
  chip(title: string, active: boolean, action: () => void) {
    Text(title).fontSize(14).fontColor(active ? Color.White : $r('app.color.teal'))
      .padding({ left: 12, right: 12, top: 9, bottom: 9 }).borderRadius(18)
      .backgroundColor(active ? '#005E70' : $r('app.color.foam')).onClick(action)
  }

  @Builder
  switchWeek() {
    Row({ space: 8 }) {
      Column({ space: 4 }) {
        Text('第 ' + (this.batch ? this.numbers[this.index] : this.weeks[this.index].number) + ' 周')
          .fontSize(21).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text(this.batch ? this.batch.term : this.weeks[this.index].term).schoolCaption()
      }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      Button('‹').accessibilityText('上一周').enabled(this.index > 0).fontSize(23)
        .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => { this.index--; this.selectedPeriod = '' })
      Button('›').accessibilityText('下一周').fontSize(23)
        .enabled(this.index + 1 < (this.batch ? this.numbers.length : this.weeks.length))
        .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => { this.index++; this.selectedPeriod = '' })
    }.width('100%')
    Row() {
      if (!this.batch) {
        Text('节次').fontSize(11).fontColor($r('app.color.muted')).width(34)
      }
      ForEach(days, (label: string, i: number) => {
        Text('周' + label + (this.batch ? '' : '\n' + (this.weeks[this.index].dates[i] ?? '—')))
          .fontSize(12).textAlign(TextAlign.Center).height(42).layoutWeight(1).borderRadius(12)
          .fontColor(i === this.selected ? Color.White : $r('app.color.ink'))
          .backgroundColor(i === this.selected ? '#005E70' : Color.Transparent)
          .onClick(() => { this.selected = i; this.selectedPeriod = '' })
      })
    }.width('100%')
  }

  @Builder
  schedule() {
    this.switchWeek()
    if (todayIndex(this.weeks, Date.now()) < 0) {
      Text('当前课表未能核对今天的日期，请按周次查看。').schoolCaption()
    }
    Column({ space: 3 }) {
      ForEach(periods, (period: string, slot: number) => {
        Row({ space: 2 }) {
          Text(period).fontSize(11).width(32).fontColor($r('app.color.muted'))
          ForEach(days, (_label: string, i: number) => {
            Text(this.cell(period, i).map((l: Lesson) => l.name + '\n' + l.place).join('\n'))
              .fontSize(11).maxLines(5).textOverflow({ overflow: TextOverflow.Ellipsis })
              .textAlign(TextAlign.Center).padding(2).height(80).layoutWeight(1).borderRadius(9)
              .fontColor($r('app.color.ink')).backgroundColor(this.cell(period, i).length ?
                [$r('app.color.foam'), $r('app.color.lilac'), $r('app.color.warm')][(slot + i) % 3] :
                (this.selected === i ? $r('app.color.paper') : Color.Transparent))
              .onClick(() => { this.selected = i; this.selectedPeriod = period })
          })
        }.width('100%')
      })
    }.width('100%')
    Text('周' + days[this.selected] + (this.selectedPeriod ? ' · 第' + this.selectedPeriod + '节' : '') +
      '  ·  轻点周几查看全天').schoolCaption()
    Text('核实于 ' + this.weeks[this.index].checked).schoolCaption()
  }

  @Builder
  summaryPanel(data: Card) {
    Row({ space: 8 }) {
      ForEach(['学分绩', '成绩排名'], (title: string, i: number) => {
        Column({ space: 5 }) {
          Text(i ? '专业排名' : title).schoolCaption()
          Text(this.hidden ? '•••' : i ? data.group : data.value)
            .fontSize(25).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        }.alignItems(HorizontalAlign.Start).layoutWeight(1).onClick(() => this.s.open(title))
      })
    }.width('100%').padding(18).borderRadius(20).backgroundColor($r('app.color.paper'))
  }

  @Builder
  filters() {
    if (['scores', 'gpa', 'cet', 'profile'].includes(this.section)) {
      Row() {
        Text(this.section === 'scores' ? '成绩概览' : '仅供本人查看').fontColor($r('app.color.ink'))
          .fontSize(18).fontWeight(FontWeight.Bold).layoutWeight(1)
        this.chip(this.hidden ? '显示' : '隐藏', this.hidden, () => this.hidden = !this.hidden)
      }.width('100%')
    }
    if (this.section === 'scores') {
      ForEach(this.summary.filter((c: Card) => c.title === '累计'), (row: Card) => {
        this.summaryPanel(row)
      })
      Row({ space: 10 }) {
        this.chip('学分绩', false, () => this.s.open('学分绩'))
        this.chip('成绩排名', false, () => this.s.open('成绩排名'))
      }
      Row() {
        Text('课程成绩').fontColor($r('app.color.ink')).fontSize(18).fontWeight(FontWeight.Bold).layoutWeight(1)
        Text('仅看考试课  ').schoolCaption()
        Toggle({ type: ToggleType.Switch, isOn: this.examOnly }).onChange((on: boolean) => this.examOnly = on)
      }.width('100%')
    }
    if (this.section === 'scores' || this.section === 'exams') {
      Scroll() {
        Row({ space: 6 }) {
          ForEach(this.section === 'exams' ? exams : [''].concat(Array.from(new Set(this.items.map((c: Card) => c.group)))),
            (label: string) => {
              this.chip((label || '全部学期') + (this.section === 'exams' ?
                ' ' + this.items.filter((c: Card) => c.group === label).length : ''), this.group === label,
                () => { this.group = label; this.limit = 20 })
            })
        }
      }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
    }
    if (this.section === 'scores' || this.batch) {
      Search({ value: this.search, placeholder: this.batch ? '搜索教学楼或教室' : '搜索课程名称' })
        .backgroundColor($r('app.color.paper')).onChange((v: string) => this.search = v)
    }
    if (this.section === 'progress') {
      Text('仅供参考，毕业认定以学校审核为准。').schoolCaption()
    }
  }

  @Builder
  list(rows: Card[]) {
    if (!rows.length) {
      Text(this.batch ? '该时段暂无已核实的空闲教室' : this.weeks.length ? '所选时段未排课' :
        this.items.length ? '没有符合条件的记录' : '暂无已核实的' + this.page + '记录').schoolCaption().padding(16)
    } else {
      Column() {
        ForEach(rows.slice(0, this.limit), (row: Card) => {
          Row({ space: 10 }) {
            Image(icon(this.page)).width(36).height(36).padding(9).borderRadius(12).backgroundColor($r('app.color.foam'))
            Column({ space: 5 }) {
              Text(row.title).fontSize(16).fontColor($r('app.color.ink')).fontWeight(FontWeight.Medium)
              if (row.note) {
                Text(row.note).schoolCaption()
              }
            }.layoutWeight(1).alignItems(HorizontalAlign.Start)
            if (row.value) {
              Text(this.hidden ? '•••' : this.page === '成绩排名' ? row.group : row.value)
                .fontSize(this.section === 'scores' ? 21 : 15).fontWeight(FontWeight.Bold)
                .fontColor($r('app.color.teal')).constraintSize({ maxWidth: '45%' })
            }
          }.width('100%').padding(14)
          Divider().color($r('app.color.rule'))
        })
      }.borderRadius(20).backgroundColor($r('app.color.paper')).width('100%')
      if (rows.length > this.limit) {
        this.chip('查看更多', false, () => this.limit += 20)
      }
    }
  }

  build() {
    Column({ space: 12 }) {
      if (!this.s.signedIn || this.s.account?.username !== this.username) {
        Column({ space: 12 }) {
          Image(icon(this.page)).width(46).height(46).padding(10).backgroundColor($r('app.color.foam')).borderRadius(15)
          Text('登录后查看' + this.page).fontWeight(FontWeight.Bold).fontSize(19).fontColor($r('app.color.ink'))
          Text('请使用本人的教务账号，或已核验学校身份的问小懂账号。').schoolCaption()
          Button('教务处登录').width('100%').backgroundColor('#005E70').fontColor(Color.White)
            .onClick(() => this.s.open('教务处登录'))
          Button('账号登录').width('100%').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.s.open('账号登录'))
          this.chip('查看离线示例', false, () => {
            const page = this.page
            this.s.enterDemo()
            this.s.open(page)
          })
        }.padding(20).width('100%').borderRadius(22).backgroundColor($r('app.color.paper'))
      } else if (this.busy) {
        LoadingProgress().width(38).height(38).color($r('app.color.teal'))
      } else if (this.error) {
        Text(this.error).schoolCaption()
        this.chip('重试', true, () => this.readData(this.section))
        this.chip('学校身份', false, () => this.s.open('学校身份'))
      } else {
        if (this.weeks.length) {
          this.schedule()
        } else if (this.batch) {
          this.switchWeek()
          Text('仅列出地点明确的空闲大节，请按教学周核对日期。').schoolCaption()
        } else {
          this.filters()
        }
        this.list(this.visible())
        if (this.checked) {
          Text('最近核实于 ' + this.checked).schoolCaption()
        }
        this.chip('重新读取', false, () => this.readData(this.section))
        if (this.page === '教务个人数据') {
          this.chip(this.section === 'profile' ? '四六级成绩' : '个人资料', false,
            () => this.readData(this.section === 'profile' ? 'cet' : 'profile'))
          ForEach(['课程表', '查成绩', '考试安排', '空闲教室', '学分绩', '成绩排名', '学习进度', '创新学分'],
            (title: string) => {
              this.chip(title, false, () => this.s.open(title))
            })
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
