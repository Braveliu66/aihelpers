import { common, ConfigurationConstant } from '@kit.AbilityKit'
import { Session } from './Session'
import { ExamEntry, ExamList, examEntries, examList, countdown } from './ExamBoardData'

const light: string[][] = [['#FFEED6', '#83531D'], ['#DFEEFE', '#315B89'], ['#EDE7FC', '#60518F']]
const dark: string[][] = [['#453622', '#F7D29E'], ['#223952', '#B4D7FD'], ['#35304E', '#D3C6FC']]

@Extend(Text)
function examCaption() {
  .fontSize(15).lineHeight(22).fontColor($r('app.color.muted'))
}

@Component
export struct ExamBoard {
  @ObjectLink s: Session
  @Prop @Watch('reload') raw: string = ''
  @State private night: boolean = false
  @State private selected: number = 0
  @State private pressed: number = -1
  @State private now: number = Date.now()
  @State private view: ExamList = new ExamList()
  private entries: ExamEntry[] = []
  private timer: number = -1
  private owner: string = ''
  private demo: boolean = false
  private revision: number = -1

  aboutToAppear(): void {
    const config = (this.getUIContext().getHostContext() as common.UIAbilityContext)?.config
    this.night = config?.colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK
    this.owner = this.s.account?.username ?? ''
    this.demo = this.s.demo
    this.revision = this.s.schoolRevision
    this.reload()
  }

  aboutToDisappear(): void {
    clearTimeout(this.timer)
  }

  private allowed(): boolean {
    return this.demo === this.s.demo && (this.demo ||
      (this.s.signedIn && !!this.owner && this.owner === this.s.account?.username && this.revision === this.s.schoolRevision))
  }

  private reload(): void {
    clearTimeout(this.timer)
    this.entries = []
    this.view = new ExamList()
    if (!this.allowed()) return
    try {
      this.entries = examEntries(this.raw)
    } catch {
      this.view.empty = '考试记录格式异常，请重新读取'
      return
    }
    this.tick()
  }

  private tick(): void {
    if (!this.allowed()) return
    this.now = Date.now()
    this.view = examList(this.entries, this.selected, this.now)
    this.timer = setTimeout(() => this.tick(), 60000 - this.now % 60000)
  }

  @Builder
  choice(label: string, i: number) {
    Text(label).fontSize(14).lineHeight(20)
      .fontWeight(this.selected === i ? FontWeight.Bold : FontWeight.Medium)
      .fontColor(this.selected === i ? $r('app.color.teal') : $r('app.color.muted'))
      .padding({ left: 13, right: 13, top: 11, bottom: 11 }).borderRadius(18)
      .backgroundColor(this.selected === i ? (this.night ? '#164650' : '#D9F4F5') : $r('app.color.paper'))
      .animation({ duration: 180 })
      .scale({ x: this.pressed === i ? 0.975 : 1, y: this.pressed === i ? 0.975 : 1 })
      .animation({ duration: this.pressed === i ? 65 : 180 })
      .onTouch((event: TouchEvent) => {
        if (event.type === TouchType.Down) this.pressed = i
        else if (event.type === TouchType.Up || event.type === TouchType.Cancel) this.pressed = -1
      })
      .onClick(() => {
        this.selected = i
        this.view = examList(this.entries, i, this.now)
      })
  }

  @Builder
  card(row: ExamEntry) {
    Column({ space: 8 }) {
      Row({ space: 12 }) {
        Image($r('app.media.mint_book_open_check')).width(40).height(40).padding(10).borderRadius(13)
          .fillColor((this.night ? dark : light)[this.selected][1])
          .backgroundColor((this.night ? dark : light)[this.selected][0])
        Column() {
          Row({ space: 10 }) {
            Text(row.title).fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
            if (this.selected === 0) {
              Text(countdown(row, this.now)).fontSize(16).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal'))
            }
          }.width('100%')
          Text(row.type).examCaption()
        }.alignItems(HorizontalAlign.Start).layoutWeight(1)
      }.width('100%')
      Divider().color($r('app.color.ink')).opacity(0.07)
      Row({ space: 8 }) {
        Image($r('app.media.mint_clock_3')).width(17).height(17)
        Text(row.time).fontSize(16).lineHeight(24).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink')).layoutWeight(1)
      }.width('100%')
      Row({ space: 8 }) {
        Image($r('app.media.mint_map_pin')).width(17).height(17)
        Text(row.place).fontSize(16).lineHeight(24).fontColor($r('app.color.ink')).layoutWeight(1)
      }.width('100%')
    }.width('100%').padding(16).borderRadius(22).backgroundColor($r('app.color.paper')).margin({ top: 4, bottom: 4 })
  }

  build() {
    Column({ space: 12 }) {
      if (this.allowed()) {
        if (this.view.labels.length) {
          Scroll() {
            Row({ space: 6 }) {
              ForEach(this.view.labels, (label: string, i: number) => {
                this.choice(label, i)
              })
            }
          }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
        }
        if (this.view.empty) {
          Text(this.view.empty).examCaption().padding(16).width('100%').borderRadius(22)
            .backgroundColor($r('app.color.paper')).margin({ top: 4, bottom: 4 })
        }
        ForEach(this.view.rows, (row: ExamEntry) => {
          this.card(row)
        })
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
