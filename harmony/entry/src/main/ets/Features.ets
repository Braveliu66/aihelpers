import { common } from '@kit.AbilityKit'
import { categories, groups, matchTool } from './Preview'
import { Session } from './Session'

const tiles: Record<string, Resource[]> = {
  '课程表': [$r('app.media.mint_jade_calendar_days'), $r('app.media.mint_pin_jade_calendar_days')],
  '查成绩': [$r('app.media.mint_blue_chart_no_axes_combined'), $r('app.media.mint_pin_blue_chart_no_axes_combined')],
  '考试安排': [$r('app.media.mint_orange_book_open_check'), $r('app.media.mint_pin_orange_book_open_check')],
  '空闲教室': [$r('app.media.mint_violet_landmark'), $r('app.media.mint_pin_violet_landmark')],
  '教务个人数据': [$r('app.media.mint_blue_graduation_cap'), $r('app.media.mint_pin_blue_graduation_cap')],
  '重要事情': [$r('app.media.mint_orange_bell'), $r('app.media.mint_pin_orange_bell')],
  '待办清单': [$r('app.media.mint_blue_list_checks'), $r('app.media.mint_pin_blue_list_checks')],
  '番茄专注': [$r('app.media.mint_coral_timer'), $r('app.media.mint_pin_coral_timer')],
  '每日复盘': [$r('app.media.mint_orange_notebook_pen'), $r('app.media.mint_pin_orange_notebook_pen')],
  '个人知识库': [$r('app.media.mint_jade_folder_open'), $r('app.media.mint_pin_jade_folder_open')],
  '数据统计': [$r('app.media.mint_violet_chart_column'), $r('app.media.mint_pin_violet_chart_column')],
  '校园资讯': [$r('app.media.mint_orange_megaphone'), $r('app.media.mint_pin_orange_megaphone')],
  '校招信息': [$r('app.media.mint_blue_briefcase_business'), $r('app.media.mint_pin_blue_briefcase_business')],
  'AI 日报': [$r('app.media.mint_violet_newspaper'), $r('app.media.mint_pin_violet_newspaper')],
  '校园知识库': [$r('app.media.mint_jade_book_open'), $r('app.media.mint_pin_jade_book_open')],
  '活动日历': [$r('app.media.mint_jade_calendar_days'), $r('app.media.mint_pin_jade_calendar_days')],
  '闲置集市': [$r('app.media.mint_orange_shopping_bag'), $r('app.media.mint_pin_orange_shopping_bag')],
  '临时组队': [$r('app.media.mint_blue_users_round'), $r('app.media.mint_pin_blue_users_round')],
  '任务委托': [$r('app.media.mint_blue_list_checks'), $r('app.media.mint_pin_blue_list_checks')],
  '同频交友': [$r('app.media.mint_violet_users_round'), $r('app.media.mint_pin_violet_users_round')],
  '好物分享': [$r('app.media.mint_coral_gift'), $r('app.media.mint_pin_coral_gift')],
  '经验分享': [$r('app.media.mint_jade_messages_square'), $r('app.media.mint_pin_jade_messages_square')]
}

@Component
export struct Features {
  @ObjectLink s: Session
  @State private query: string = ''
  @State private focused: boolean = false
  @State private columns: number = 4
  private input: TextInputController = new TextInputController()

  private launch(name: string): void {
    this.input.stopEditing()
    this.s.open(name)
  }

  private results(): string[] {
    return Object.keys(tiles).filter((name: string) => matchTool(name, this.query))
  }

  private unpinned(index: number): string[] {
    return groups[index].filter((name: string) => !this.s.pins.includes(name))
  }

  @Builder
  header() {
    Row() {
      Text('功能').fontSize(31).lineHeight(41).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
      Image($r('app.media.mint_bell_neutral')).width(40).height(40).padding(9.5)
        .borderRadius(20).backgroundColor($r('app.color.paper')).margin({ right: 4 })
        .accessibilityText('消息中心').onClick(() => this.launch('消息中心'))
    }.width('100%').constraintSize({ minHeight: 48 })

    Row() {
      Image($r('app.media.mint_search_neutral')).width(20).height(20).margin({ left: 14, right: 14 })
      TextInput({ text: this.query, placeholder: '搜索校园功能', controller: this.input })
        .layoutWeight(1).padding(0).fontSize(16).fontColor($r('app.color.ink'))
        .placeholderColor($r('app.color.muted')).backgroundColor(Color.Transparent)
        .onChange((value: string) => this.query = value)
        .onFocus(() => this.focused = true).onBlur(() => this.focused = false)
      if (this.query.length > 0) {
        Image($r('app.media.mint_x')).width(48).height(48).padding(14)
          .accessibilityText('清空搜索').onClick(() => this.query = '')
      }
    }.width('100%').constraintSize({ minHeight: 56 }).borderRadius(15)
      .backgroundColor(this.focused ? $r('app.color.paper') : $r('app.color.rule'))
  }

  @Builder
  grid(names: () => string[], featured: boolean) {
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(names(), (name: string, index: number) => {
        Column({ space: 5 }) {
          Image(tiles[name][featured ? 1 : 0]).width(featured ? 46 : 43).height(featured ? 46 : 43)
          Text(name === '任务委托' ? '任务委托（仅安卓）' : name).fontSize(13).lineHeight(17).fontColor($r('app.color.ink')).textAlign(TextAlign.Center)
        }.width((100 / this.columns).toString() + '%').padding({ top: index < this.columns ? 0 : 12 })
          .onClick(() => this.launch(name))
      }, (name: string, index: number) => name + index.toString())
    }.width('100%')
  }

  @Builder
  common() {
    Column() {
      Row() {
        Text('常用功能').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
        Row({ space: 4 }) {
          Image($r('app.media.mint_pencil')).width(14).height(14)
          Text('编辑').fontSize(14).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal'))
        }.height(48).padding({ left: 12, right: 12 }).onClick(() => this.launch('常用功能'))
      }.width('100%').padding({ left: 10, right: 10 })
      if (this.s.pins.length > 0) {
        this.grid(() => this.s.pins, true)
      } else {
        Text('＋ 添加常用功能').height(48).fontSize(14).fontColor($r('app.color.teal'))
          .onClick(() => this.launch('常用功能'))
      }
    }.width('100%').padding({ left: 6, right: 6, bottom: 9 }).borderRadius(21).backgroundColor($r('app.color.paper'))
  }

  @Builder
  group(title: string, items: string[]) {
    if (items.length === 1 && items[0] === '教务个人数据') {
      Row({ space: 8 }) {
        Image($r('app.media.mint_education')).width(23).height(23)
        Text('教务个人数据').layoutWeight(1).fontSize(16).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
        Image($r('app.media.mint_chevron_right_neutral')).width(16).height(16)
      }.width('100%').padding({ left: 14, right: 14, top: 11, bottom: 11 }).borderRadius(18)
        .backgroundColor($r('app.color.paper')).onClick(() => this.launch('教务个人数据'))
    } else if (items.length > 0) {
      Column({ space: 4 }) {
        Row() {
          Text(title).fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
          if (items.length === 5 && items[4] === '数据统计') {
            Row({ space: 4 }) {
              Image($r('app.media.mint_chart_column')).width(15).height(15)
              Text('数据统计').fontSize(13).fontColor($r('app.color.teal'))
              Image($r('app.media.mint_chevron_right')).width(14).height(14)
            }.padding({ top: 7, bottom: 7 }).onClick(() => this.launch('数据统计'))
          }
        }.width('100%').constraintSize({ minHeight: 32 })
        this.grid(() => items.length === 5 && items[4] === '数据统计' ? items.slice(0, 4) : items, false)
      }.width('100%')
    }
  }

  build() {
    Scroll() {
      Column({ space: 9 }) {
        this.header()
        if (this.query.trim().length > 0) {
          Text(this.results().length > 0 ? '搜索结果' : '没有匹配的功能')
            .fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
          this.grid(() => this.results(), false)
        } else {
          this.common()
          ForEach(categories, (title: string, index: number) => {
            this.group(title, this.unpinned(index))
          }, (title: string) => title + this.s.pins.join(','))
        }
      }.width('100%').constraintSize({ maxWidth: 640 }).alignItems(HorizontalAlign.Start)
        .padding({ left: 16, right: 16, top: 11, bottom: 110 })
        .onAreaChange((_, area) => {
          const scale = (this.getUIContext().getHostContext() as common.UIAbilityContext)?.config.fontSizeScale ?? 1
          this.columns = Math.min(4, Math.max(1, Math.floor((Number(area.width) - 32) / (76 * scale))))
        })
    }.height('100%').width('100%').align(Alignment.Top).scrollBar(BarState.Off)
  }
}
