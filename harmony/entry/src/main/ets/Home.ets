import { Frog } from './Frog'
import { Session, frogs, icon } from './Session'
import { cards, targets, timetable } from './Preview'

@Extend(Text)
function homeTitle() {
  .fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold).fontSize(15)
}

@Extend(Text)
function homeHint() {
  .fontColor($r('app.color.muted')).fontSize(14).maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
}

@Component
export struct Home {
  @ObjectLink s: Session
  @State split: boolean = true
  @State now: Date = new Date(Date.now() + 8 * 3600000)
  private timer: number = -1

  aboutToAppear(): void {
    this.timer = setInterval(() => {
      const current = new Date(Date.now() + 8 * 3600000)
      if (this.s.account && this.s.account.expiresAt <= Date.now() / 1000) {
        this.s.logout()
        this.s.notify('登录已过期，请重新登录')
      } else if (this.s.account && this.now.toISOString().slice(0, 10) !== current.toISOString().slice(0, 10)) {
        this.s.scheduleReady = false
        this.s.lessons = []
        this.s.refreshSchedule()
      }
      this.now = current
    }, 60000)
  }

  aboutToDisappear(): void {
    clearInterval(this.timer)
  }

  dateLabel(): string {
    return (this.now.getUTCMonth() + 1) + '月' + this.now.getUTCDate() + '日 星期' +
      '日一二三四五六'.charAt(this.now.getUTCDay()) + (this.s.demo ? ' · 离线演示' : '')
  }

  @Builder
  headerAction(image: Resource, label: string, page: string) {
    Image(image).width(40).height(40).padding(10).borderRadius(20).backgroundColor($r('app.color.paper'))
      .accessibilityText(label).onClick(() => this.s.open(page))
  }

  @Builder
  header() {
    Row({ space: 8 }) {
      Column() {
        Text(this.dateLabel()).homeHint().fontSize(13).lineHeight(23)
        Text('今天').homeTitle().fontSize(31).lineHeight(41)
      }.alignItems(HorizontalAlign.Start).layoutWeight(1)
      this.headerAction($r('app.media.mint_sliders_horizontal'), '编辑首页', '首页卡片')
      Stack({alignContent:Alignment.TopEnd}) {
        this.headerAction(icon('消息中心'), '消息中心', '消息中心')
        if (!this.s.demo && this.s.account && this.s.inboxUnread > 0) {
          Text(this.s.inboxUnread > 99 ? '99+' : String(this.s.inboxUnread)).fontSize(11).fontColor(Color.White)
            .height(18).constraintSize({minWidth:18}).padding({left:4,right:4}).borderRadius(10)
            .textAlign(TextAlign.Center).backgroundColor('#B33851').hitTestBehavior(HitTestMode.None)
        }
      }
    }.width('100%').margin({ bottom: 8 })
    if (!this.s.school && !this.s.demo) {
      Button('教务处登录 · 无需注册').fontSize(15).width('100%').height(40)
        .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .margin({ bottom: 4 }).onClick(() => this.s.open('教务处登录'))
    }
  }

  lesson(): string {
    if (this.s.demo) return timetable[0][0]
    if (!this.s.school || !this.s.scheduleReady) return ''
    const minutes = this.now.getUTCHours() * 60 + this.now.getUTCMinutes()
    return this.s.lessons.find((row: string) => {
      const end = (row.split('|')[1] ?? '').match(/[–—-]\s*(\d{1,2}):(\d{2})/)
      return !end || Number(end[1]) * 60 + Number(end[2]) > minutes
    }) ?? ''
  }

  courseTitle(): string {
    if (this.lesson()) return this.lesson().split('|')[0]
    if (!this.s.school) return '连接教务账号'
    if (!this.s.scheduleReady) return '查看课程表'
    return this.s.lessons.length ? '今天的课已结束' : '今天没有课'
  }

  lessonInfo(): string[] {
    return (this.lesson().split('|')[1] ?? '').split(' · ')
  }

  @Builder
  lessonLine(image: Resource, label: string) {
    Row({ space: 6 }) {
      Image(image).width(15).height(15)
      Text(label).homeHint().fontColor('#0E2731').lineHeight(21).layoutWeight(1)
    }.width('76%')
  }

  @Builder
  hero() {
    Stack() {
      Column({ space: 6 }) {
        Row({ space: 6 }) {
          Circle().width(7).height(7).fill('#85CED1')
          Text(this.s.offlineSchedule ? '今日课表 · 本机副本' : '今日课表').homeTitle().fontSize(13).fontColor('#005E70')
        }
        Text(this.courseTitle()).homeTitle().fontSize(24).fontColor('#0E2731').maxLines(2)
          .textOverflow({ overflow: TextOverflow.Ellipsis }).width('76%')
        if (this.lesson()) {
          this.lessonLine($r('app.media.mint_clock_3'), this.lessonInfo()[0])
          if (this.lessonInfo()[1]) {
            this.lessonLine($r('app.media.mint_map_pin'), this.lessonInfo()[1])
          }
        } else {
          this.lessonLine(icon('课程表'), '查看周课表  ›')
        }
      }.alignItems(HorizontalAlign.Start).justifyContent(FlexAlign.Center).width('100%')
        .constraintSize({ minHeight: 148 }).padding(17)
        .linearGradient({ angle: 90, colors: [['#D9F4F5', 0], ['#EBD9F4F5', 0.53], ['#05D9F4F5', 1]] })
    }.width('100%').backgroundImage($r('app.media.mint_coast')).backgroundImageSize(ImageSize.Cover)
      .backgroundImagePosition(Alignment.End).clip(true).borderRadius(20)
      .onClick(() => this.s.open('课程表'))
  }

  pending(): number {
    return this.s.nextTasks().length
  }

  pairEmpty(): boolean {
    return this.split && this.s.layout.includes('待办清单') && this.s.layout.includes('目标与规划') &&
      this.pending() === 0 && this.s.rows('目标与规划').length === 0
  }

  visible(): string[] {
    const list = this.s.layout.filter((name: string) =>
      (name !== '重要事情' && name !== 'AI 日报') || this.s.rows(name).length > 0)
    if (this.s.scheduleReady && !this.s.lessons.length && !this.s.demo && list.includes('今日课程')) {
      const index = list.indexOf('今日课程')
      const replacement = ['重要事情', '奶蛙', '待办清单'].find((name: string) =>
        list.includes(name) && (name === '奶蛙' || (name === '待办清单' ? this.pending() > 0 : this.s.rows(name).length > 0)))
      if (replacement) {
        list.splice(list.indexOf(replacement), 1)
        list.splice(list.indexOf('今日课程'), 1, replacement)
      } else list.splice(index, 1)
    }
    if (this.pairEmpty()) {
      const last = Math.max(list.indexOf('待办清单'), list.indexOf('目标与规划'))
      const first = Math.min(list.indexOf('待办清单'), list.indexOf('目标与规划'))
      list.splice(first + 1, 0, list.splice(last, 1)[0])
    }
    return list
  }

  @Builder
  tasks() {
    Row({ space: 6 }) {
      Text('接下来').homeTitle()
      Text(this.pending().toString()).fontSize(13).fontColor($r('app.color.teal'))
        .padding({ left: 6, right: 6, top: 2, bottom: 2 }).backgroundColor($r('app.color.foam')).borderRadius(12)
      Blank()
      Image($r('app.media.mint_plus')).width(32).height(32).padding(6).borderRadius(16)
        .backgroundColor($r('app.color.foam')).accessibilityText('添加待办')
        .onClick(() => this.s.open('添加待办', '待办清单'))
    }.width('100%').constraintSize({ minHeight: 42 })
    if (this.pending() === 0) {
      Text('暂时没有可做事项').homeHint()
    } else if (!this.s.small.includes('待办清单')) {
      ForEach(this.s.nextTasks().slice(0, 3), (row: string) => {
        Row({ space: 6 }) {
          Checkbox().select(this.s.done.includes(row)).selectedColor('#007786')
            .onChange((checked: boolean) => { if (checked !== this.s.done.includes(row)) this.s.check(row) })
          Text(row.split('|')[0]).fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1)
          Text(row.split('|')[1] ?? '').homeHint().fontSize(13)
        }.width('100%')
      }, (row: string) => row)
    }
  }

  @Builder
  assistant() {
    Row({ space: 10 }) {
      if (this.s.demo) {
        Image(frogs[this.s.look]).width(49).height(49).accessibilityText('奶蛙装扮').onClick(() => this.s.open('奶蛙装扮'))
      } else {
        Frog({ value: this.s.frog, side: 49 }).accessibilityText('奶蛙装扮').onClick(() => this.s.open('奶蛙装扮'))
      }
      Column({ space: 2 }) {
        Text('问问奶蛙').homeTitle().fontSize(17)
        Text('AI 对话  ›').homeHint().fontColor($r('app.color.teal')).fontSize(13)
      }.alignItems(HorizontalAlign.Start).layoutWeight(1)
      Image(icon('奶蛙工作台')).width(34).height(34).padding(8).backgroundColor($r('app.color.paper'))
        .borderRadius(17).accessibilityText('奶蛙工作台').onClick(() => this.s.open('奶蛙工作台'))
    }.width('100%').padding({ left: 13, right: 16, top: 10, bottom: 10 }).borderRadius(20)
      .linearGradient({ angle: 90, colors: [[$r('app.color.paper'), 0.5], [$r('app.color.foam'), 1]] })
      .onClick(() => this.s.open('聊一聊'))
    Row({ space: 9 }) {
      Image(icon('活动日历')).width(20).height(20)
      Column({ space: 2 }) {
        Text(this.s.rows('活动日历').length ? (this.s.demo ? '活动预览 · ' : '活动推荐 · ') + this.summary('活动日历', 1) : '活动日历')
          .homeHint().fontSize(13).maxLines(1).fontColor($r('app.color.teal'))
        Text(this.summary('活动日历', 0) || '查看校园活动').homeTitle().fontColor($r('app.color.teal'))
          .maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
      }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      Image($r('app.media.mint_chevron_right')).width(14).height(14)
    }.width('100%').padding(13).backgroundColor($r('app.color.foam')).borderRadius(18).margin({ top: 6 })
      .onClick(() => this.s.open('活动日历'))
  }

  summary(title: string, index: number): string {
    return (this.s.rows(title)[0] ?? '').split('|')[index] ?? ''
  }

  @Builder
  card(title: string) {
    if (title === '今日课程' && !this.s.small.includes(title)) {
      this.hero()
    } else if (title === '奶蛙' && !this.s.small.includes(title)) {
      this.assistant()
    } else {
      Column({ space: 13 }) {
        if (title === '待办清单') {
          this.tasks()
        } else {
          Row({ space: 6 }) {
            Text(title).homeTitle().layoutWeight(1)
            Image(title === '目标与规划' ? $r('app.media.mint_bookmark') : icon(targets[cards.indexOf(title)]))
              .width(17).height(17)
          }.width('100%').constraintSize({ minHeight: 42 })
          if (title === '目标与规划' && this.s.rows(title).length === 0) {
            Text('新建学习目标 ›').homeHint()
          } else if (!this.s.small.includes(title)) {
            Text(this.summary(title, 0) + '  ·  ' + this.summary(title, 1)).homeHint()
          }
        }
      }.width('100%').alignItems(HorizontalAlign.Start).constraintSize({ minHeight: this.pairEmpty() ? 106 : 60 })
        .padding({ left: 11, right: 11, top: 8, bottom: 12 }).backgroundColor($r('app.color.paper')).borderRadius(20)
        .onClick(() => this.s.open(targets[cards.indexOf(title)]))
    }
  }

  build() {
    Scroll() {
      Column({ space: 12 }) {
        this.header()
        Flex({ wrap: FlexWrap.Wrap, justifyContent: FlexAlign.SpaceBetween }) {
          ForEach(this.visible(), (title: string) => {
            Column() {
              this.card(title)
            }.width(this.pairEmpty() && (title === '待办清单' || title === '目标与规划') ? '48.4%' : '100%')
              .margin({ bottom: 12 }).gesture(LongPressGesture().onAction(() => this.s.open('首页卡片')))
          }, (title: string) => title)
        }.width('100%').onAreaChange((_, area) => this.split = Number(area.width) >= 300)
        if (this.visible().length === 0) {
          Button('＋ 添加首页卡片').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.s.open('首页卡片'))
        }
      }.width('100%').constraintSize({ maxWidth: 640 }).padding({ left: 16, right: 16, top: 16, bottom: 110 })
    }.height('100%').width('100%').align(Alignment.Top).scrollBar(BarState.Off)
  }
}
