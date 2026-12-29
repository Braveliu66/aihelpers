import { common, ConfigurationConstant } from '@kit.AbilityKit'
import { SchoolTrends } from './SchoolTrends'
import { ScoreDetails } from './ScoreDetails'
import { TimetableView } from './TimetableView'
import { RoomBoard } from './RoomBoard'
import { sampleRooms, roomSnapshotNeedsSync } from './RoomBoardData'
import { ExamBoard } from './ExamBoard'
import { sampleExams } from './ExamBoardData'
import { StudyProgress } from './StudyProgress'
import { InnovationBoard } from './InnovationBoard'
import { Session, icon } from './Session'
import { Week, Lesson, parseWeeks, todayIndex, schoolDay, classTimes, periods } from './Timetable'
import { Verification } from './SignIn'
import { sections, schoolError, SchoolJob, schoolInfo, syncTitles, taskLabel, cetRows,
  profileFields, SchoolField, syncSection, SyncState } from './AcademicData'

const hubPages = ['课程表','查成绩','考试安排','空闲教室','学分绩与排名','学习进度','四六级成绩','创新学分','个人信息']
const hubImages: Resource[] = [$r('app.media.mint_calendar_days'), $r('app.media.mint_chart_spline'),
  $r('app.media.mint_book_open_check'), $r('app.media.mint_map_pin'), $r('app.media.mint_chart_spline'),
  $r('app.media.mint_graduation_cap'), $r('app.media.mint_book_open'), $r('app.media.mint_graduation_cap'),
  $r('app.media.mint_user_round')]
const tilesLight = ['#D9F4F5','#DFEEFE','#EDE7FC','#FFEED6','#FBE4EB','#E8F2D9']
const tilesDark = ['#164650','#223952','#35304E','#453622','#4C2D3B','#303D24']
const colorsLight = [0x005E70,0x315B89,0x60518F,0x83531D,0x924663,0x4B6925]
const colorsDark = [0x85CED1,0xB4D7FD,0xD3C6FC,0xF7D29E,0xFFBFD9,0xD3ECAA]

function tint(rgb: number): ColorFilter {
  return new ColorFilter([0,0,0,0,(rgb >> 16)/255,0,0,0,0,((rgb >> 8)&255)/255,
    0,0,0,0,(rgb&255)/255,0,0,0,1,0])
}

function setToday(s: Session, weeks: Week[]): void {
  const now = Date.now()
  const week = weeks[todayIndex(weeks, now)]
  const times = s.readLocal('class-times')
  s.school = true
  s.weekNumber = week?.number ?? 0
  s.lessons = week ? week.lessons.filter((l: Lesson) => l.day === schoolDay(now))
    .sort((a:Lesson,b:Lesson) => periods.indexOf(a.period)-periods.indexOf(b.period))
    .map((l: Lesson) => l.name.replace(/\|/g, '｜') + '|' + (classTimes(times, l.period) || '第' + l.period + '节') + (l.place ? ' · ' + l.place : '')) : []
  s.scheduleReady = !!week
}

export async function loadToday(s: Session, completed:boolean = false): Promise<void> {
  const owner = s.account
  if (!owner || !s.signedIn) return
  const epoch = s.schoolRevision
  const update = s.schoolUpdate
  const current = ():boolean => s.account === owner && s.signedIn && epoch === s.schoolRevision && update === s.schoolUpdate
  const copy = s.schoolCopy('school/schedule/snapshot')
  if (copy) {
    try {
      setToday(s, parseWeeks(copy))
      s.offlineSchedule = true
    } catch { /* Try the platform snapshot. */ }
  }
  for (const delay of (completed ? [0] : [0, 3000, 8000])) {
    if (delay) await new Promise<void>((resolve) => setTimeout(() => resolve(), delay))
    if (!current()) return
    try {
      const raw = await s.api('school/schedule/snapshot')
      if (!current()) return
      const weeks = parseWeeks(raw)
      setToday(s, weeks)
      s.offlineSchedule = false
      if (s.scheduleReady || !owner.schoolLogin) return
    } catch (e) {
      if (!current()) return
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
  @Prop @Watch('collectionFinished') update: number = 0
  page: string = ''
  @State busy: boolean = false
  @State syncing: boolean = false
  @State dark: boolean = false
  @State error: string = ''
  @State section: string = ''
  @State raw: string = ''
  @State caption: string = ''
  @State empty: string = ''
  @State weeks: Week[] = []
  @State notice: string = ''
  @State revision: number = 0
  @State gpaRaw: string = ''
  @State jobs: SchoolJob[] = []
  @State fields: SchoolField[] = []
  @State username: string = ''
  private requestId: number = 0
  private syncId: number = 0
  private dialog?: CustomDialogController
  private finish?: (body: string) => void

  aboutToAppear(): void {
    this.dark = (this.getUIContext().getHostContext() as common.UIAbilityContext)?.config?.colorMode ===
      ConfigurationConstant.ColorMode.COLOR_MODE_DARK
    this.section = sections[this.page]
    this.revision = this.s.schoolRevision
    if (this.s.demo) {
      this.raw = this.section === 'rooms' ? sampleRooms(Date.now()) : sampleExams(Date.now())
      return
    }
    this.readData()
  }

  private collectionFinished(): void {
    if (this.section && !this.syncing && this.s.account && this.s.schoolRevision === this.revision &&
      this.username === this.s.account.username) this.readData(true)
  }

  aboutToDisappear(): void {
    this.requestId++
    this.stopSync()
  }

  private stopSync(): void {
    this.syncId++
    this.finish?.('')
    this.dialog?.close()
    this.dialog = undefined
    this.finish = undefined
    this.syncing = false
    this.notice = ''
  }

  private verify(state: SyncState): Promise<string> {
    return new Promise<string>((resolve) => {
      this.finish = resolve
      this.dialog = new CustomDialogController({
        builder: Verification({
          stage: state.state, syncing: true, hint: state.hint ?? '', rejected: state.reason === 'code_rejected',
          done: (action: string, code: string) => {
            resolve(!action ? '' : action === 'password' ? JSON.stringify({ action: action, password: code }) :
              action === 'submit' ? JSON.stringify({ action: action, code: code }) : JSON.stringify({ action: action }))
          }
        }),
        autoCancel: false,
        cancel: () => resolve('')
      })
      this.dialog.open()
    })
  }

  private async sync(section: string): Promise<void> {
    if (this.s.demo || !this.s.account || this.syncing || this.busy) return
    if (this.username !== this.s.account.username || this.revision !== this.s.schoolRevision) return
    const id = ++this.syncId
    const owner = this.s.account
    const current = (): boolean => id === this.syncId && owner === this.s.account && this.s.schoolRevision === this.revision
    this.syncing = true
    this.notice = '正在同步…'
    this.error = ''
    try {
      const result = await syncSection(this.s, section, current, (label: string) => this.notice = label,
        (state: SyncState) => this.verify(state), (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms)))
      if (!current()) return
      this.s.notify(result)
      if (this.section === 'jobs') {
        const raw = await this.s.api('school/' + (section === 'schedule' ? 'schedule/snapshot' : section))
        if (!current()) return
        if (section === 'schedule') setToday(this.s, parseWeeks(raw))
      }
      if (current()) await this.readData(true)
    } catch (e) {
      if (current()) this.error = schoolError((e as Error).message)
    } finally {
      if (id === this.syncId) {
        this.finish = undefined
        this.dialog = undefined
        this.syncing = false
        this.notice = ''
      }
    }
  }

  private display(path: string, raw: string, local: boolean): void {
    if (!raw) return
    if (path === 'jobs') {
      this.jobs = JSON.parse(raw) as SchoolJob[]
    } else if (path === 'gpa' && this.section === 'scores') {
      this.gpaRaw = raw
    } else if (path === 'schedule/snapshot') {
      this.weeks = parseWeeks(raw)
      setToday(this.s, this.weeks)
      this.s.offlineSchedule = local
    } else if (path === 'profile') {
      this.fields = profileFields(raw)
    } else if (path === 'cet') {
      this.fields = cetRows(raw)
    }
    if (path === this.section) this.raw = raw
    if (this.raw && !['rooms','jobs','schedule/snapshot'].includes(this.section)) {
      const info = schoolInfo(this.section, this.raw, this.jobs)
      this.caption = info.caption
      this.empty = info.empty
    }
  }

  private async readData(force: boolean = false, refreshRooms: boolean = false): Promise<void> {
    const owner = this.s.account
    if (!owner || !this.s.signedIn || this.s.demo) return
    const id = ++this.requestId
    if (this.revision !== this.s.schoolRevision || this.username !== owner.username) {
      this.raw = ''
      this.caption = ''
      this.empty = ''
      this.weeks = []
      this.fields = []
      this.jobs = []
      this.gpaRaw = ''
    }
    this.username = owner.username
    this.revision = this.s.schoolRevision
    const current = (): boolean => id === this.requestId && this.s.account === owner && this.s.schoolRevision === this.revision
    this.busy = true
    this.error = ''
    this.notice = ''
    const section = this.section
    let collect = false
    const paths = ['rooms','jobs','schedule/snapshot'].includes(section) ? [section] :
      section === 'scores' ? [section, 'gpa', 'jobs'] : [section, 'jobs']
    try {
      for (const path of paths) {
        const copy = this.s.schoolCopy('school/' + path)
        if (copy) {
          try { this.display(path, copy, true) } catch { /* Re-read the damaged copy below. */ }
        }
      }
      for (const path of paths) {
        const endpoint = 'school/' + path
        if (!force && this.raw && section !== 'jobs' && path !== 'schedule/snapshot' && this.s.cache.currentDay(endpoint)) continue
        const raw = await this.s.api(endpoint)
        if (!current()) return
        if (path === 'rooms') {
          collect = refreshRooms && owner.schoolLogin && this.s.school &&
            roomSnapshotNeedsSync(raw, this.s.schoolCopy('school/schedule/snapshot'))
          if (raw === 'null' && this.raw && this.raw !== 'null') {
            this.error = '暂未取得新的空教室数据，显示上次保存的批次。'
            continue
          }
        }
        this.display(path, raw, false)
      }
    } catch (e) {
      if (current()) this.error = schoolError((e as Error).message) + (this.raw ? ' 显示已保存资料。' : '')
    } finally {
      if (id === this.requestId) this.busy = false
    }
    if (collect && current()) await this.sync('rooms')
  }

  @Builder
  chip(title: string, active: boolean, action: () => void) {
    Text(title).fontSize(14).fontColor(active ? Color.White : $r('app.color.teal'))
      .padding({ left: 12, right: 12, top: 9, bottom: 9 }).borderRadius(18)
      .backgroundColor(active ? '#005E70' : $r('app.color.foam')).onClick(action)
  }

  @Builder
  signIn() {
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
  }

  @Builder
  action(label: string, run: () => void) {
    Button(label).type(ButtonType.Capsule).height(44).padding({ left: 12, right: 12 })
      .backgroundColor(Color.Transparent).fontColor($r('app.color.teal')).fontSize(14)
      .enabled(!this.busy && !this.syncing).onClick(run)
  }

  @Builder
  top() {
    Stack() {
      Text(this.section === 'gpa' ? '学分绩与排名' : this.page).fontSize(19).fontWeight(FontWeight.Bold)
        .fontColor($r('app.color.ink')).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        .constraintSize({ maxWidth: '58%' })
      Row() {
        Image($r('app.media.mint_chevron_left')).width(40).height(40).padding(9).borderRadius(20)
          .backgroundColor($r('app.color.paper')).colorFilter(tint(this.dark ? 0xE6F4F5 : 0x0E2731))
          .accessibilityText('返回').onClick(() => this.s.nav.pop())
        Blank()
        if (this.s.demo) {
          Text('演示数据').schoolCaption()
        } else if (this.s.account) {
          if (['scores','cet','gpa'].includes(this.section)) {
            Image(this.s.gradesHidden ? $r('app.media.mint_eye_off') : $r('app.media.mint_eye'))
              .width(40).height(40).borderRadius(20).padding(9).backgroundColor($r('app.color.paper'))
              .colorFilter(tint(this.dark ? 0xE6F4F5 : 0x0E2731))
              .accessibilityText(this.s.gradesHidden ? '显示成绩与排名' : '隐藏成绩与排名')
              .onClick(() => this.s.setGradesHidden(!this.s.gradesHidden))
          } else if (this.section === 'rooms') {
            this.action('刷新', () => this.readData(true, true))
          } else if (this.section !== 'jobs' && this.s.school) {
            this.action('同步教务', () => this.sync(this.section.split('/')[0]))
          }
        }
      }.width('100%').padding({ left: 16, right: 12 })
    }.width('100%').constraintSize({ minHeight: 56 })
  }

  @Builder
  hub() {
    Column() {
      ForEach(hubPages, (title: string, i: number) => {
        if (i > 0) {
          Divider().color($r('app.color.ink')).opacity(0.07).margin({ left: 68 })
        }
        Row({ space: 12 }) {
          Image(hubImages[i]).width(40).height(40).padding(9).borderRadius(13)
            .backgroundColor((this.dark ? tilesDark : tilesLight)[i % 6])
            .colorFilter(tint((this.dark ? colorsDark : colorsLight)[i % 6]))
          Text(title).fontSize(16).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink')).layoutWeight(1)
          Image($r('app.media.mint_chevron_right')).width(16).height(16)
            .colorFilter(tint(this.dark ? 0xACC7CC : 0x506D75))
        }.width('100%').padding({ left: 16, right: 16, top: 10, bottom: 10 }).onClick(() => this.s.open(title))
      })
    }.width('100%').borderRadius(22).clip(true).backgroundColor($r('app.color.paper'))
    Text('同步管理').fontSize(16).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    Column() {
      ForEach(syncTitles, (title: string, i: number) => {
        if (i > 0) {
          Divider().color($r('app.color.ink')).opacity(0.07)
        }
        Row() {
          Column({ space: 3 }) {
            Text(title === '四六级成绩' ? '四六级' : title).fontSize(16).fontWeight(FontWeight.Medium)
              .fontColor($r('app.color.ink'))
            Text(taskLabel(this.jobs, sections[title].split('/')[0])).schoolCaption()
          }.layoutWeight(1).alignItems(HorizontalAlign.Start)
          if (this.s.school) {
            this.action('同步', () => this.sync(sections[title].split('/')[0]))
          }
        }.width('100%').padding({ top: 8, bottom: 8 })
      })
    }.width('100%').padding({ left: 16, right: 16, top: 4, bottom: 4 }).borderRadius(22)
      .backgroundColor($r('app.color.paper'))
  }

  @Builder
  records() {
    if (this.empty && !this.busy && !this.error) {
      Text(this.empty).fontSize(16).fontColor($r('app.color.ink'))
    }
    if (this.section === 'rooms') {
      RoomBoard({ s: this.s, raw: this.raw })
    } else if (this.section === 'schedule/snapshot') {
      if (this.weeks.length) {
        TimetableView({ s: this.s, weeks: this.weeks, onTimesChanged: () => setToday(this.s, this.weeks) })
      } else {
        Text('暂无新的完整周课表，可手动同步。').schoolCaption()
      }
      this.chip('重新读取', false, () => this.readData(true))
    } else if (this.section === 'scores') {
      ScoreDetails({ s: this.s, gpa: this.gpaRaw, raw: this.raw, hidden: this.s.gradesHidden })
    } else if (this.section === 'profile') {
      Column({ space: 8 }) {
        ForEach(this.fields, (field: SchoolField) => {
          Row({ space: 8 }) {
            Text(field.name).fontSize(16).fontColor($r('app.color.muted')).layoutWeight(42)
            Text(field.value).fontSize(16).fontColor($r('app.color.ink')).layoutWeight(58)
          }.width('100%')
        })
      }.width('100%').padding(16).borderRadius(22).backgroundColor($r('app.color.paper'))
      Text('仅供本人查看。').schoolCaption().fontSize(14)
    } else if (!this.empty) {
      if (this.section === 'gpa') {
        SchoolTrends({ s: this.s, raw: this.raw, hidden: this.s.gradesHidden, rankFirst: this.page === '成绩排名' })
      } else if (this.section === 'exams') {
        ExamBoard({ s: this.s, raw: this.raw })
      } else if (this.section === 'progress') {
        StudyProgress({ s: this.s, raw: this.raw })
      } else if (this.section === 'innovation') {
        InnovationBoard({ s: this.s, raw: this.raw })
      } else if (this.section === 'cet') {
        ForEach(this.fields, (field: SchoolField) => {
          Column({ space: 8 }) {
            Row({ space: 10 }) {
              Text(field.name).layoutWeight(1).fontSize(16).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
              Text(this.s.gradesHidden ? '•••' : field.value).fontColor($r('app.color.teal'))
                .fontSize(this.s.gradesHidden || field.value === '未公布' ? 16 : 28).fontWeight(FontWeight.Bold)
            }.width('100%')
            Text(field.date).schoolCaption().fontSize(14)
          }.width('100%').alignItems(HorizontalAlign.Start).padding(16).borderRadius(22).backgroundColor($r('app.color.paper'))
        })
      }
    }
    if (!this.s.demo && !['rooms','schedule/snapshot'].includes(this.section)) {
      Row() {
        Text(this.caption).schoolCaption().fontSize(12).layoutWeight(1)
        if (this.s.school && ['scores','gpa','cet'].includes(this.section)) {
          this.action('同步教务', () => this.sync(this.section))
        }
      }.width('100%')
    }
  }

  build() {
    Column() {
      this.top()
      Scroll() {
        Column({ space: this.section === 'rooms' ? 9 : 12 }) {
          if (!this.s.demo && (!this.s.account || this.username !== this.s.account?.username)) {
            this.signIn()
          } else if (this.s.schoolRevision !== this.revision) {
            Text('本机教务副本已清除，请重新读取或核验学校身份。').schoolCaption()
            this.chip('重新读取', true, () => this.readData(true))
            this.chip('学校身份', false, () => this.s.open('学校身份'))
          } else {
            if (this.notice) {
              Row() {
                Text(this.notice).schoolCaption().layoutWeight(1)
                if (this.syncing) {
                  Button('停止等待').onClick(() => this.stopSync())
                }
              }.width('100%')
            }
            if (this.error) {
              Text(this.error).fontColor($r('app.color.amber')).fontSize(14)
              this.action('重新读取', () => this.readData(true))
            }
            if (this.section === 'jobs') {
              this.hub()
            } else if (this.raw) {
              this.records()
            } else if (this.busy) {
              LoadingProgress().width(38).height(38).color($r('app.color.teal'))
            }
          }
        }.alignItems(HorizontalAlign.Start).width('100%').constraintSize({ maxWidth: 640 })
          .padding({ left: this.section === 'rooms' ? 10 : 16, right: this.section === 'rooms' ? 10 : 16,
            top: 10, bottom: 30 })
      }.layoutWeight(1).width('100%').align(Alignment.Top).scrollBar(BarState.Off)
    }.width('100%').height('100%')
  }
}
