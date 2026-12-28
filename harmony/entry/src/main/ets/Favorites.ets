import { groups, move } from './Preview'
import { Session } from './Session'

const tools = groups.reduce((all: string[], group: string[]) => all.concat(group), new Array<string>())

@Component
export struct Favorites {
  @ObjectLink s: Session
  @State private selected: string[] = []

  aboutToAppear(): void {
    this.selected = this.s.pins.slice()
  }

  @Builder
  orderButton(name: string, up: boolean, enabled: boolean) {
    Image(up ? $r('app.media.mint_chevron_up') : $r('app.media.mint_chevron_down'))
      .width(48).height(48).padding(12).opacity(enabled ? 1 : 0.35).enabled(enabled)
      .accessibilityText((up ? '上移' : '下移') + name)
      .onClick(() => {
        const index = this.selected.indexOf(name)
        this.selected = move(this.selected, index, index + (up ? -1 : 1))
      })
  }

  build() {
    Column() {
      Row() {
        Text('已选择 ' + this.selected.length + ' / 4').fontSize(13).fontColor($r('app.color.muted')).layoutWeight(1)
        Text('恢复默认').fontSize(14).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal'))
          .height(48).onClick(() => this.selected = groups[0].slice(0, 4))
      }.width('100%')
      ForEach(this.selected, (name: string, index: number) => {
        Row() {
          Image($r('app.media.mint_remove')).width(48).height(48).padding(14).accessibilityText('移除' + name)
            .onClick(() => this.selected = this.selected.filter((item: string) => item !== name))
          Text(name).fontSize(16).fontColor($r('app.color.ink')).layoutWeight(1)
          this.orderButton(name, true, index > 0)
          this.orderButton(name, false, index + 1 < this.selected.length)
        }.width('100%')
      }, (name: string, index: number) => name + index.toString() + this.selected.length.toString())

      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(tools.filter((name: string) => !this.selected.includes(name)), (name: string) => {
          Text('＋ ' + name).fontSize(14).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
            .padding({ left: 12, right: 12, top: 7, bottom: 7 }).borderRadius(8)
            .border({ width: 1, color: $r('app.color.muted') }).margin({ right: 6, top: 6, bottom: 6 })
            .enabled(this.selected.length < 4).opacity(this.selected.length < 4 ? 1 : 0.38)
            .onClick(() => {
              if (this.selected.length < 4) this.selected = this.selected.concat([name])
            })
        }, (name: string) => name)
      }.width('100%')
      Row({ space: 10 }) {
        Button('取消').layoutWeight(1).height(42).backgroundColor(Color.Transparent)
          .fontColor($r('app.color.teal')).border({ width: 1, color: $r('app.color.muted') })
          .onClick(() => this.s.nav.pop())
        Button('保存').layoutWeight(1).height(42).backgroundColor($r('app.color.teal')).fontColor($r('app.color.paper'))
          .onClick(() => {
            this.s.pins = this.selected.slice()
            this.s.savePreferences()
            this.s.nav.pop()
          })
      }.padding({ top: 10, bottom: 24 }).width('100%')
    }.width('100%').padding({ left: 4, right: 4 })
  }
}
