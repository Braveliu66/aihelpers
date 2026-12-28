import { common, ConfigurationConstant } from '@kit.AbilityKit'
import { Session } from './Session'
import { InnovationField, InnovationGroup, InnovationItem, innovationGroups } from './InnovationBoardData'

@Component
export struct InnovationBoard {
  @ObjectLink s: Session
  @Prop @Watch('refresh') raw: string = ''
  @State groups: InnovationGroup[] = []
  @State failed: boolean = false
  @State dark: boolean = false
  private owner: string = ''
  private revision: number = 0

  aboutToAppear(): void {
    const config = (this.getUIContext().getHostContext() as common.UIAbilityContext)?.config
    this.dark = config?.colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK
    this.owner = this.s.account?.username ?? ''
    this.revision = this.s.schoolRevision
    this.refresh()
  }

  allowed(): boolean {
    return this.s.signedIn && !this.s.demo && !!this.owner && this.s.account?.username === this.owner &&
      this.revision === this.s.schoolRevision
  }

  refresh(): void {
    this.groups = []
    this.failed = false
    if (!this.allowed()) return
    try {
      this.groups = innovationGroups(this.raw)
    } catch {
      this.failed = true
    }
  }

  @Builder
  sheet(item: InnovationItem) {
    Column({ space: 8 }) {
      Row({ space: 10 }) {
        Text(item.title).layoutWeight(1).fontSize(17).lineHeight(24).fontWeight(FontWeight.Bold)
          .fontColor(this.dark ? '#E6F4F5' : '#0E2731')
        if (item.credits) {
          Text(item.credits).fontSize(16).lineHeight(24).fontWeight(600).fontColor($r('app.color.teal'))
        }
      }.width('100%')
      ForEach(item.fields, (field: InnovationField) => {
        Row({ space: 8 }) {
          Text(field.label).layoutWeight(42).fontSize(16).lineHeight(24).fontColor(this.dark ? '#ACC7CC' : '#506D75')
          Text(field.value).layoutWeight(58).fontSize(16).lineHeight(24).fontColor(this.dark ? '#E6F4F5' : '#0E2731')
        }.width('100%').alignItems(VerticalAlign.Top)
      })
    }.width('100%').padding(16).borderRadius(22).backgroundColor(this.dark ? '#19333C' : '#FFFFFF')
    .margin({ top: 4, bottom: 4 })
  }

  build() {
    Column({ space: 12 }) {
      if (this.allowed()) {
        if (this.failed || !this.groups.length) {
          Text(this.failed ? '创新学分记录无法解析，请重新读取' : '暂无已核实的记录')
            .fontSize(15).lineHeight(22).fontColor(this.dark ? '#ACC7CC' : '#506D75')
        } else {
          ForEach(this.groups, (group: InnovationGroup) => {
            Text(group.category).fontSize(16).lineHeight(24).fontWeight(600)
              .fontColor(this.dark ? '#E6F4F5' : '#0E2731').padding({ top: 8, bottom: 8 })
            ForEach(group.items, (item: InnovationItem) => {
              this.sheet(item)
            })
          })
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
