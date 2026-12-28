import { SchoolTrends } from './SchoolTrends'
import { ScoreDetails } from './ScoreDetails'
import { TimetableView } from './TimetableView'
import { Session, icon } from './Session'
import { Week, Lesson, Batch, SchoolRow, Card, parseWeeks, todayIndex, schoolDay, classTimes,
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
  const times = s.readLocal('class-times')
  s.school = true
  s.lessons = week ? week.lessons.filter((l: Lesson) => l.day === schoolDay(now))
    .map((l: Lesson) => l.name.replace(/\|/g, '｜') + '|' + (classTimes(times, l.period) || '第' + l.period + '节') + (l.place ? ' · ' + l.place : '')) : []
  s.scheduleReady = !!week
}

export async function loadToday(s: Session): Promise<void> {
  const owner = s.account
  if (!owner || !s.signedIn) return
  const epoch = s.schoolRevision
  const copy = s.schoolCopy('school/schedule/snapshot')
  if (copy) {
    try {
      setToday(s, parseWeeks(copy))
      s.offlineSchedule = true
    } catch { /* Try the platform snapshot. */ }
  }
  for (const delay of [0, 3000, 8000]) {
    if (delay) await new Promise<void>((resolve) => setTimeout(() => resolve(), delay))
    if (s.account !== owner || !s.signedIn || epoch !== s.schoolRevision) return
    try {
      const raw = await s.api('school/schedule/snapshot')
      if (s.account !== owner || !s.signedIn || epoch !== s.schoolRevision) return
      const weeks = parseWeeks(raw)
      setToday(s, weeks)
      s.offlineSchedule = false
      if (s.scheduleReady || !owner.schoolLogin) return
    } catch (e) {
      if (s.account !== owner || epoch !== s.schoolRevision) return
      if (['HTTP 401', 'HTTP 403'].includes((e as Error).message)) {
        s.school = false
        s.lessons = []
        s.scheduleReady = false
      } else if (s.scheduleReady) s.offlineSchedule = true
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
  @State notice: string = ''
  @State revision: number = 0
  @State batch: Batch | undefined = undefined
  @State numbers: number[] = []
  @State items: Card[] = []
  @State summary: Card[] = []
  @State search: string = ''
  @State group: string = ''
  @State profileHidden: boolean = false
  @State gpaRaw: string = ''
  @State scoresRaw: string = ''
  @State limit: number = 20
  @State username: string = ''
  private requestId: number = 0

  aboutToAppear(): void {
    this.readData(sections[this.page])
  }

  aboutToDisappear(): void {
    this.requestId++
  }

  private applyData(section: string, raw: string, offline: boolean): void {
    if (section === 'schedule/snapshot') {
      const weeks = parseWeeks(raw)
      if (this.weeks.length && !weeks.length) return
      this.weeks = weeks
      setToday(this.s, weeks)
      this.s.offlineSchedule = offline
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
      if (section === 'gpa') this.gpaRaw = raw
      if (section === 'scores') this.scoresRaw = raw
      this.checked = rows.map((row: SchoolRow) => checkedTime(row.checkedAt)).sort().pop() ?? ''
    }
  }

  private async readData(section: string, force: boolean = false): Promise<void> {
    const owner = this.s.account
    if (!owner || !this.s.signedIn) return
    const id = ++this.requestId
    this.username = owner.username
    this.revision = this.s.schoolRevision
    this.section = section
    this.busy = true
    this.error = ''
    this.notice = ''
    this.group = section === 'exams' ? exams[0] : ''
    this.search = ''
    this.limit = 20
    this.checked = ''
    this.summary = []
    this.items = []
    this.gpaRaw = ''
    this.scoresRaw = ''
    this.weeks = []
    this.batch = undefined
    this.numbers = []
    this.index = 0
    const path = 'school/' + section
    const saved = this.s.schoolCopy(path)
    const current = (): boolean => id === this.requestId && this.s.account === owner &&
      this.s.schoolRevision === this.revision
    if (saved) {
      try {
        this.applyData(section, saved, true)
        this.busy = false
        this.notice = '本机副本 · 正在核对更新'
        if (section === 'scores') {
          const gpa = this.s.schoolCopy('school/gpa')
          if (gpa) this.summary = cardsFor('gpa', JSON.parse(gpa) as SchoolRow[], Date.now())
        }
      } catch { /* A corrupt copy must not block a new download. */ }
    }
    try {
      if (!force && !this.busy && section !== 'schedule/snapshot' && this.s.cache.currentDay(path) &&
        (section !== 'scores' || this.s.cache.currentDay('school/gpa'))) {
        this.notice = '本机副本 · 今日已读取'
        return
      }
      const raw = await this.s.api(path)
      if (!current()) return
      if (raw !== saved || this.busy) this.applyData(section, raw, false)
      if (section === 'schedule/snapshot') this.s.offlineSchedule = false
      this.notice = ''
      this.busy = false
      if (section === 'scores') {
        try {
          const gpa = await this.s.api('school/gpa')
          if (current()) this.summary = cardsFor('gpa', JSON.parse(gpa) as SchoolRow[], Date.now())
        } catch {
          if (current()) this.notice = '学分绩暂未更新'
        }
      }
    } catch (e) {
      if (!current()) return
      const status = (e as Error).message
      if (!this.busy && status !== 'HTTP 401' && status !== 'HTTP 403') {
        this.notice = '未能核对更新 · 正在显示本机副本'
      } else {
        this.error = status === 'HTTP 401' ? '登录已过期，请重新登录' :
          status === 'HTTP 403' ? '请先核验学校身份' : '读取失败，请稍后重试'
      }
    } finally {
      if (id === this.requestId) this.busy = false
    }
  }

  private visible(): Card[] {
    const items = this.batch ? roomCards(this.batch.rooms, this.numbers[this.index], this.selected) : this.items
    const q = this.search.trim().toLowerCase()
    return items.filter((c: Card) => (!this.group || c.group === this.group) &&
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
        Text('第 ' + (this.numbers[this.index]) + ' 周')
          .fontSize(21).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text(this.batch?.term ?? '').schoolCaption()
      }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      Button('‹').accessibilityText('上一周').enabled(this.index > 0).fontSize(23)
        .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => { this.index-- })
      Button('›').accessibilityText('下一周').fontSize(23)
        .enabled(this.index + 1 < this.numbers.length)
        .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => { this.index++ })
    }.width('100%')
    Row() {
      ForEach(days, (label: string, i: number) => {
        Text('周' + label)
          .fontSize(12).textAlign(TextAlign.Center).height(42).layoutWeight(1).borderRadius(12)
          .fontColor(i === this.selected ? Color.White : $r('app.color.ink'))
          .backgroundColor(i === this.selected ? '#005E70' : Color.Transparent)
          .onClick(() => { this.selected = i })
      })
    }.width('100%')
  }

  @Builder
  summaryPanel(data: Card) {
    Row({ space: 8 }) {
      ForEach(['学分绩', '成绩排名'], (title: string, i: number) => {
        Column({ space: 5 }) {
          Text(i ? '专业排名' : title).schoolCaption()
          Text((this.section === 'profile' ? this.profileHidden : this.s.gradesHidden) ? '•••' : i ? data.group : data.value)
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
        this.chip((this.section === 'profile' ? this.profileHidden : this.s.gradesHidden) ? '显示' : '隐藏', this.section === 'profile' ? this.profileHidden : this.s.gradesHidden, () => {
          if (this.section === 'profile') this.profileHidden = !this.profileHidden
          else this.s.setGradesHidden(!this.s.gradesHidden)
        })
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
    }
    if (this.section === 'exams') {
      Scroll() {
        Row({ space: 6 }) {
          ForEach(exams, (label: string) => {
              this.chip((label || '全部学期') + (this.section === 'exams' ?
                ' ' + this.items.filter((c: Card) => c.group === label).length : ''), this.group === label,
                () => { this.group = label; this.limit = 20 })
            })
        }
      }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
    }
    if (this.batch) {
      Search({ value: this.search, placeholder: '搜索教学楼或教室' })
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
              Text((this.section === 'profile' ? this.profileHidden : this.section === 'cet' && this.s.gradesHidden) ? '•••' : row.value)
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
      } else if (this.revision !== this.s.schoolRevision) {
        Text('本机教务副本已清除，请重新读取或核验学校身份。').schoolCaption()
        this.chip('重新读取', true, () => this.readData(this.section, true))
        this.chip('学校身份', false, () => this.s.open('学校身份'))
      } else if (this.busy) {
        LoadingProgress().width(38).height(38).color($r('app.color.teal'))
      } else if (this.error) {
        Text(this.error).schoolCaption()
        this.chip('重试', true, () => this.readData(this.section, true))
        this.chip('学校身份', false, () => this.s.open('学校身份'))
      } else {
        if (this.notice) {
          Text(this.notice).schoolCaption()
        }
        if (this.weeks.length) {
          TimetableView({ s: this.s, weeks: this.weeks, onTimesChanged: () => setToday(this.s, this.weeks) })
        } else if (this.batch) {
          this.switchWeek()
          Text('仅列出地点明确的空闲大节，请按教学周核对日期。').schoolCaption()
        } else {
          this.filters()
        }
        if (this.section === 'scores' && this.scoresRaw) {
          ScoreDetails({ s: this.s, raw: this.scoresRaw, hidden: this.s.gradesHidden })
        } else if (this.section === 'gpa' && this.gpaRaw) {
          SchoolTrends({ s: this.s, raw: this.gpaRaw, hidden: this.s.gradesHidden, rankFirst: this.page === '成绩排名' })
        } else if (!this.weeks.length) {
          this.list(this.visible())
        }
        if (this.checked) {
          Text('最近核实于 ' + this.checked).schoolCaption()
        }
        this.chip('重新读取', false, () => this.readData(this.section, true))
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
