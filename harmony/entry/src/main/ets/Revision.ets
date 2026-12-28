import { Session } from './Session'
import { SchoolBookings, schoolBookings } from './RevisionSchool'
import { JournalCalendar } from './JournalCalendar'
import { localDay } from './JournalData'
import { Availability, Exam, Slot, Trial, datePlus, importSlots, readTime, taskText, timeText,
  trial, validExam, validWindow } from './RevisionData'

@Extend(Text)
function revisionHint() {
  .fontSize(13).fontColor($r('app.color.muted'))
}

@Component
export struct Revision {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State private window: Availability = new Availability(localDay())
  @State private exams: Exam[] = []
  @State private draft: Exam = new Exam('', '', 0)
  @State private index: number = -1
  @State private mode: string = ''
  @State private picking: boolean = false
  @State private result: Trial = new Trial()
  @State private useExams: boolean = false
  @State private useCourses: boolean = false
  @State private bookings: SchoolBookings = new SchoolBookings()
  private owner: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    try {
      this.exams = JSON.parse(this.s.readLocal('revisionExams') || '[]') as Exam[]
      const saved = this.s.readLocal('revisionWindow')
      const hour = new Date().getHours()
      if (saved) this.window = JSON.parse(saved) as Availability
      else if (hour >= 14 && hour < 21) this.window.start = timeText((hour + 1) * 60)
      if (this.window.first < localDay()) this.window.first = localDay()
      if (this.window.first === localDay() && readTime(this.window.start) + this.window.daily <= this.minute()) {
        this.window.first = datePlus(localDay(), 1)
      }
    } catch {
      this.mode = '读取失败'
    }
  }

  private minute(): number {
    const now = new Date()
    return now.getHours() * 60 + now.getMinutes() + (now.getSeconds() || now.getMilliseconds() ? 1 : 0)
  }

  private current(): boolean {
    return !this.s.demo && this.owner === (this.s.account?.username ?? '')
  }

  private edit(index: number): void {
    this.index = index
    this.picking = false
    const old = this.exams[index]
    this.draft = old ? new Exam(old.name, old.exam, old.minutes) : new Exam('', '', 0)
    this.mode = '编辑'
  }

  private saveExam(remove: boolean): void {
    if (!this.current()) return
    const exams = this.exams.slice()
    const item = new Exam(this.draft.name, this.draft.exam, this.draft.minutes)
    if (remove) exams.splice(this.index, 1)
    else {
      if (!validExam(item, localDay())) return
      if (exams.some((e: Exam, i: number) => i !== this.index && e.name === item.name && e.exam === item.exam)) {
        this.s.notify('该场考试已录入，请编辑已有科目')
        return
      }
      if (this.index < 0) exams.push(item)
      else exams[this.index] = item
    }
    if (!this.s.saveLocal('revisionExams', JSON.stringify(exams))) return
    this.exams = exams
    this.mode = ''
    this.picking = false
  }

  private ready(): boolean {
    return this.exams.length > 0 && this.exams.every((e: Exam) => validExam(e, localDay())) &&
      validWindow(this.window, localDay(), this.minute())
  }

  private readSchool(): SchoolBookings {
    if (!this.current() || !this.owner || !this.s.signedIn) return new SchoolBookings()
    return schoolBookings(this.s, this.useExams, this.useCourses, this.window, Date.now())
  }

  private preview(confirm: boolean): void {
    if (!this.current() || !this.ready()) {
      this.mode = ''
      this.s.notify('请重新核对考试日期和可用时间')
      return
    }
    if (!confirm && !this.s.saveLocal('revisionWindow', JSON.stringify(this.window))) return
    const rows = this.s.rows('待办清单')
    const school = this.readSchool()
    const proposal = trial(this.window, this.exams, rows, localDay(), this.minute(), school.busy)
    if (!confirm || JSON.stringify(proposal) !== JSON.stringify(this.result) ||
      JSON.stringify(school) !== JSON.stringify(this.bookings)) {
      this.bookings = school
      this.result = proposal
      this.mode = '预览'
      if (confirm) this.s.notify('时间、课考或待办有变，已重新试排，请再次确认')
      return
    }
    const n = importSlots(proposal.slots, rows, (row: string) => this.s.addTask(row))
    this.mode = ''
    this.s.notify('已添加 ' + n + ' 项待办' + (n === proposal.slots.length ? '' : '，未添加的时段可重新试排'))
  }

  @Styles
  card() {
    .width('100%').padding(16).borderRadius(21).backgroundColor($r('app.color.paper'))
  }

  @Builder
  action(label: string, run: () => void) {
    Text(label).fontSize(14).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal'))
      .constraintSize({ minHeight: 40 }).onClick(run)
  }

  @Builder
  primary(label: string, run: () => void, enabled: () => boolean) {
    Button(label).width('100%').height(46).fontSize(16).fontColor($r('app.color.paper'))
      .backgroundColor($r('app.color.teal')).enabled(enabled()).onClick(run)
  }

  @Builder
  editor() {
    Column({ space: 10 }) {
      Row() {
        Text(this.index < 0 ? '添加考试' : '编辑考试').fontWeight(FontWeight.Bold).fontSize(17)
          .fontColor($r('app.color.ink')).layoutWeight(1)
        this.action('取消', () => {
          this.mode = ''
          this.picking = false
        })
      }.width('100%')
      TextInput({ text: this.draft.name, placeholder: '科目名称' }).maxLength(70)
        .onChange((v: string) => this.draft.name = v)
      Text('考试日期  ' + (this.draft.exam || '选择日期')).height(42).fontColor($r('app.color.teal'))
        .onClick(() => this.picking = !this.picking)
      if (this.picking) {
        JournalCalendar({ selected: this.draft.exam > localDay() ? this.draft.exam : datePlus(localDay(), 1),
          first: datePlus(localDay(), 1), last: '9999-12-31', pick: (day: string) => {
            this.draft.exam = day
            this.picking = false
          } })
      }
      Text('预计复习总量（分钟）').revisionHint()
      TextInput({ text: this.draft.minutes ? String(this.draft.minutes) : '', placeholder: '1 – 10080' })
        .type(InputType.Number).maxLength(5).onChange((v: string) => this.draft.minutes = Number(v))
      Text('仅安排考试日前的时段。已导入的同科目、同场考试时长会抵扣总量。').revisionHint()
      this.primary('确认保存', () => this.saveExam(false), () => validExam(this.draft, localDay()))
      if (this.index >= 0) {
        this.action('移除考试，保留已添加的待办', () => this.saveExam(true))
      }
    }.card().alignItems(HorizontalAlign.Start)
  }

  @Builder
  schoolOptions() {
    Column({ space: 8 }) {
      Text('避开课考').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Text('仅在本页使用本机已有记录，不联网。试排和确认时都会重新核对。').revisionHint()
      Row({ space: 8 }) {
        Text('考试安排').fontColor($r('app.color.ink')).layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: this.useExams }).selectedColor($r('app.color.teal'))
          .onChange((on: boolean) => {
            this.useExams = on
            this.bookings = this.readSchool()
          })
      }.width('100%')
      if (this.useExams) {
        Text(this.bookings.exams.length ? '点选考试可带入科目和日期，填写复习总量后保存。' :
          '本机暂无明天起可选的考试。').revisionHint()
        ForEach(this.bookings.exams, (exam: Exam) => {
          this.action(exam.name + ' · ' + exam.exam, () => {
            const i = this.exams.findIndex((e: Exam) => e.name === exam.name && e.exam === exam.exam)
            this.edit(i)
            if (i < 0) this.draft = new Exam(exam.name, exam.exam, 0)
          })
        })
      }
      Row({ space: 8 }) {
        Text('课程表').fontColor($r('app.color.ink')).layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: this.useCourses }).selectedColor($r('app.color.teal'))
          .onChange((on: boolean) => {
            this.useCourses = on
            this.bookings = this.readSchool()
          })
      }.width('100%')
      if (this.useCourses) {
        Text('只避开日期已核实、已在课程表设置上课时间的课程。').revisionHint()
      }
      ForEach(this.bookings.notes, (note: string) => {
        Text(note).revisionHint().fontColor($r('app.color.amber'))
      })
    }.card().alignItems(HorizontalAlign.Start)
  }

  @Builder
  availability() {
    Column({ space: 10 }) {
      Text('可用时间').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Text('从  ' + this.window.first + '  开始').fontColor($r('app.color.teal')).height(38)
        .onClick(() => this.picking = !this.picking)
      if (this.picking) {
        JournalCalendar({ selected: this.window.first, first: localDay(), last: datePlus(localDay(), 27),
          pick: (day: string) => {
            this.window.first = day
            this.picking = false
          } })
      }
      Row({ space: 8 }) {
        ForEach([1, 3, 7, 14], (days: number) => {
          Text(days === 1 ? '仅当天' : days + ' 天').fontSize(14).textAlign(TextAlign.Center).layoutWeight(1)
            .fontColor($r('app.color.teal')).height(38).borderRadius(12)
            .backgroundColor(this.window.days === days ? $r('app.color.foam') : $r('app.color.canvas'))
            .onClick(() => this.window.days = days)
        })
      }.width('100%')
      Row({ space: 8 }) {
        Column({ space: 5 }) {
          Text('每天开始时间').revisionHint()
          TextInput({ text: this.window.start, placeholder: '14:00' }).maxLength(5)
            .onChange((v: string) => this.window.start = v)
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        Column({ space: 5 }) {
          Text('每天可用分钟（含间隔）').revisionHint()
          TextInput({ text: this.window.daily ? String(this.window.daily) : '' }).type(InputType.Number)
            .maxLength(4).onChange((v: string) => this.window.daily = Number(v))
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      }.width('100%')
      if (!validWindow(this.window, localDay(), this.minute())) {
        Text('请选择未来四周内尚未结束的日间时段，开始时间格式为 14:00，结束不跨日。').revisionHint()
      } else {
        Text('每天 ' + this.window.start + ' – ' + timeText(readTime(this.window.start) + this.window.daily)).revisionHint()
      }
      Row({ space: 6 }) {
        Toggle({ type: ToggleType.Switch, isOn: this.window.split }).selectedColor($r('app.color.teal'))
          .onChange((on: boolean) => this.window.split = on)
        Text('允许分段').fontSize(14).fontColor($r('app.color.ink')).layoutWeight(1)
        Text('间隔 ' + this.window.rest + ' 分钟').height(40).fontSize(14).fontColor($r('app.color.teal'))
          .onClick(() => this.window.rest = this.window.rest === 15 ? 0 : this.window.rest === 0 ? 10 : 15)
      }.width('100%')
      Text('按手机本地时间试排，避开已导入的复习待办。未开启或时间待定的安排请自行核对。').revisionHint()
    }.card().alignItems(HorizontalAlign.Start)
  }

  @Builder
  proposal() {
    Column({ space: 10 }) {
      Text('可添加 ' + this.result.slots.length + ' 项 · 未排入 ' +
        this.result.missing.reduce((n: number, e: Exam) => n + e.minutes, 0) + ' 分钟')
        .fontWeight(FontWeight.Bold).fontSize(17).fontColor($r('app.color.ink'))
      if (this.useExams || this.useCourses) {
        Text('已核对试排日期内的 ' + this.bookings.busy.length + ' 条课考时段。').revisionHint()
        ForEach(this.bookings.notes, (note: string) => {
          Text(note).revisionHint().fontColor($r('app.color.amber'))
        })
      }
      if (this.result.covered) {
        Text('已有试排待办抵扣 ' + this.result.covered + ' 分钟').revisionHint()
      }
      ForEach(this.result.slots, (slot: Slot) => {
        Text(slot.name + '复习 · ' + (slot.end - slot.start) + ' 分钟').fontColor($r('app.color.ink'))
        Text(slot.date + '  ' + timeText(slot.start) + ' – ' + timeText(slot.end)).revisionHint()
        Divider().color($r('app.color.rule'))
      }, (slot: Slot) => taskText(slot))
      ForEach(this.result.missing, (e: Exam) => {
        Text(e.name + ' · 考前可用时段不足，还缺 ' + e.minutes + ' 分钟。').revisionHint()
      })
      Text('确认后将每个时段添加为一条本机待办，不会修改已有待办。').revisionHint()
      if (this.result.slots.length) {
        this.primary('确认添加到待办', () => this.preview(true), () => true)
      }
      this.action('返回调整', () => this.mode = '')
    }.card().alignItems(HorizontalAlign.Start)
  }

  build() {
    Column({ space: 12 }) {
      if (!this.current()) {
        Text('账号已切换，请重新打开复习试排。').revisionHint()
      } else if (this.mode === '读取失败') {
        Text('暂时读不到本机试排记录，请稍后重试。').revisionHint()
      } else if (this.mode === '编辑') {
        this.editor()
      } else if (this.mode === '预览') {
        this.proposal()
      } else {
        Column({ space: 6 }) {
          Row() {
            Text('近期考试 · ' + this.exams.length + ' 场').fontWeight(FontWeight.Bold).fontSize(17)
              .fontColor($r('app.color.ink')).layoutWeight(1)
            this.action('添加考试', () => this.edit(-1))
          }.width('100%')
          if (!this.exams.length) {
            Text('手动录入科目、考试日期和复习总量，先安排临近的考试。').revisionHint()
          }
          ForEach(this.exams, (e: Exam, i: number) => {
            Row() {
              Column({ space: 4 }) {
                Text(e.name).fontColor($r('app.color.ink')).fontWeight(FontWeight.Medium)
                Text(e.exam + ' · ' + e.minutes + ' 分钟' + (e.exam <= localDay() ? ' · 请更新或移除' : '')).revisionHint()
              }.alignItems(HorizontalAlign.Start).layoutWeight(1)
              this.action('编辑', () => this.edit(i))
            }.width('100%').padding({ top: 6, bottom: 6 })
          }, (e: Exam, i: number) => JSON.stringify(e) + i.toString())
        }.card().alignItems(HorizontalAlign.Start)
        if (this.owner && this.s.signedIn) {
          this.schoolOptions()
        }
        this.availability()
        this.primary('试排 · 不修改待办', () => this.preview(false), () => this.ready())
        this.action('查看待办清单', () => this.s.open('待办清单'))
      }
    }.width('100%')
  }
}
