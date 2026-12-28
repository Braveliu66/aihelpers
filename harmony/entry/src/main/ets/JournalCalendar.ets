import { localDay, monthCells } from './JournalData'

@Component
export struct JournalCalendar {
  @Prop selected: string
  @Prop marked: string[] = []
  @Prop first: string = ''
  @Prop last: string = localDay()
  review: boolean = false
  pick: (day: string) => void = () => {}
  @State private month: string = ''

  aboutToAppear(): void {
    this.month = this.selected.slice(0, 8) + '01'
  }

  private move(delta: number): string {
    const d = new Date(this.month + 'T00:00:00Z')
    d.setUTCMonth(d.getUTCMonth() + delta)
    return d.toISOString().slice(0, 10)
  }

  private allowed(day: string): boolean {
    return !!day && day >= this.first && day <= this.last
  }

  @Builder
  arrow(label: string, delta: number) {
    Text(label).fontSize(14).height(40).padding(5).fontColor($r('app.color.teal'))
      .enabled(this.move(delta) <= this.last && this.move(delta).slice(0, 7) >= this.first.slice(0, 7))
      .onClick(() => this.month = this.move(delta))
  }

  build() {
    Column({ space: 6 }) {
      Row() {
        if (!this.review) {
          this.arrow('上年', -12)
        }
        this.arrow('上月', -1)
        Text(this.review ? this.month.slice(0, 4) + ' 年 ' + Number(this.month.slice(5, 7)) + ' 月' : this.month.slice(0, 7))
          .fontWeight(this.review ? FontWeight.Normal : FontWeight.Bold).fontColor($r('app.color.ink'))
          .layoutWeight(1).textAlign(TextAlign.Center)
        this.arrow('下月', 1)
        if (!this.review) {
          this.arrow('下年', 12)
        }
      }.width('100%')
      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(['一', '二', '三', '四', '五', '六', '日'], (label: string) => {
          Text(label).fontSize(13).height(28).fontColor($r('app.color.muted')).textAlign(TextAlign.Center).width('14.28%')
        })
        ForEach(monthCells(this.month), (day: string) => {
          Text(day ? String(Number(day.slice(8))) : '').fontSize(this.review ? 13 : 15).width('14.28%')
            .height(38)
            .fontColor(!this.review && day === this.selected ? $r('app.color.paper') : $r('app.color.ink'))
            .border({ width: this.review && day === this.selected ? 1 : 0, color: $r('app.color.teal') })
            .backgroundColor(!this.review && day === this.selected ? $r('app.color.teal') :
              this.marked.includes(day) ? $r('app.color.foam') : Color.Transparent)
            .textAlign(TextAlign.Center).borderRadius(this.review ? 50 : 15).opacity(this.allowed(day) ? 1 : 0.3)
            .enabled(this.allowed(day)).onClick(() => this.pick(day))
        }, (day: string, i: number) => day + i.toString())
      }.width('100%')
    }.width('100%')
  }
}
