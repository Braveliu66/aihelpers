import { curves } from '@kit.ArkUI'
import { Session } from './Session'
import { ProgressField, ProgressRow, StudyReport, progressLabels, studyReport } from './StudyProgressData'

@Extend(Text)
function progressCaption() {
  .fontSize(15).lineHeight(22).fontColor($r('app.color.muted'))
}

@Component
export struct StudyProgress {
  @ObjectLink s: Session
  @Prop @Watch('refresh') raw: string = ''
  @State selected: number = 0
  @State pressed: number = -1
  @State report: StudyReport = new StudyReport()
  private owner: string = ''
  private revision: number = 0

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    this.revision = this.s.schoolRevision
    this.refresh()
  }

  allowed(): boolean {
    return this.s.signedIn && !this.s.demo && !!this.owner && this.owner === this.s.account?.username &&
      this.revision === this.s.schoolRevision
  }

  refresh(): void {
    this.report = this.allowed() ? studyReport(this.raw) : new StudyReport()
  }

  rows(): ProgressRow[] {
    return this.report.groups[this.selected] ?? []
  }

  @Builder
  choices() {
    Scroll() {
      Row({ space: 6 }) {
        ForEach(progressLabels, (label: string, index: number) => {
          Text(label).fontSize(14).lineHeight(20).maxLines(1)
            .fontWeight(this.selected === index ? FontWeight.Bold : FontWeight.Medium)
            .fontColor(this.selected === index ? $r('app.color.teal') : $r('app.color.muted'))
            .padding({ left: 13, right: 13, top: 11, bottom: 11 }).borderRadius(18)
            .backgroundColor(this.selected === index ? $r('app.color.foam') : $r('app.color.paper'))
            .animation({ duration: 220 })
            .scale({ x: this.pressed === index ? 0.975 : 1, y: this.pressed === index ? 0.975 : 1 })
            .animation({ duration: this.pressed === index ? 65 : 300,
              curve: this.pressed === index ? curves.cubicBezierCurve(0.4, 0, 0.2, 1) :
                curves.interpolatingSpring(0, 1, 530, 29) })
            .onTouch((event: TouchEvent) => {
              if (event.type === TouchType.Down) this.pressed = index
              if (event.type === TouchType.Up || event.type === TouchType.Cancel) this.pressed = -1
            })
            .onClick(() => this.selected = index)
        })
      }
    }.width('100%').align(Alignment.Start).scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
  }

  @Builder
  sheet(row: ProgressRow) {
    Column({ space: 8 }) {
      Text(row.title).fontSize(17).lineHeight(24).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      ForEach(row.fields, (field: ProgressField) => {
        Row({ space: 8 }) {
          Text(field.label).layoutWeight(42).fontSize(16).lineHeight(24).fontColor($r('app.color.muted'))
          Text(field.value).layoutWeight(58).fontSize(16).lineHeight(24).fontColor($r('app.color.ink'))
        }.width('100%').alignItems(VerticalAlign.Top)
      })
    }.width('100%').alignItems(HorizontalAlign.Start).padding(16).borderRadius(22)
    .backgroundColor($r('app.color.paper')).margin({ top: 4, bottom: 4 })
  }

  build() {
    Column({ space: 12 }) {
      if (this.allowed()) {
        if (this.report.message) {
          Text(this.report.message).progressCaption()
        } else {
          Text('仅供参考，毕业认定以学校审核为准。').progressCaption()
          this.choices()
          if (this.rows().length === 0) {
            Text('暂无该项记录').progressCaption()
          } else {
            ForEach(this.rows(), (row: ProgressRow) => {
              this.sheet(row)
            })
          }
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
