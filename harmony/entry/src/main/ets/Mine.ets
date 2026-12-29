import { Frog } from './Frog'
import { ProfileStatus } from './ProfilePanel'
import { Session, icon, frogs } from './Session'

@Component
export struct Mine {
  @ObjectLink s: Session
  private groups: string[][] = [
    ['教务个人数据', '首页卡片'],
    ['我的 AI 伙伴', '模型与 API', '记忆管理', '目标与规划', '管理关注'],
    ['数据与同步', '消息通知', '隐私与安全']
  ]
  private tints: number[] = [0x207D46, 0x2567BE, 0xC15A21, 0x7861BA]

  private tint(i: number): ColorFilter {
    const rgb = this.tints[i % 4]
    return new ColorFilter([0, 0, 0, 0, (rgb >> 16) / 255, 0, 0, 0, 0, ((rgb >> 8) & 255) / 255,
      0, 0, 0, 0, (rgb & 255) / 255, 0, 0, 0, 1, 0])
  }
  private shades: string[] = ['#E3F4E3', '#E5F0FF', '#FFF0E3', '#F0EAFE']

  @Builder
  title() {
    Row() {
      Text('我的').fontSize(29).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
      Image(icon('设置')).width(42).height(42).padding(11).backgroundColor($r('app.color.paper'))
        .borderRadius(21).accessibilityText('应用设置').onClick(() => this.s.open('设置'))
    }.width('100%')
  }

  identity(): string {
    if (this.s.demo) return '离线演示 · 虚构数据'
    if (this.s.school) return '哈尔滨工业大学（威海）'
    return this.s.signedIn ? '问小懂账号' : '尚未登录'
  }

  @Builder
  profile() {
    Row({ space: 13 }) {
      if (this.s.profileAvatar) {
        Image(this.s.profileAvatar).width(56).height(56).objectFit(ImageFit.Cover).borderRadius(28)
      } else if (this.s.demo || this.s.avatar !== 0) {
        Image(frogs[this.s.avatar]).width(56).height(56)
      } else {
        Image(icon('我的')).colorFilter(this.tint(0)).width(56).height(56).padding(14).borderRadius(28).backgroundColor('#E3F4E3')
      }
      Column({ space: 4 }) {
        Text(this.s.name || (this.s.school ? '教务账号' : '体验访客')).fontSize(19).fontWeight(FontWeight.Bold)
          .fontColor($r('app.color.ink')).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        Text(this.identity()).fontSize(14).fontColor($r('app.color.muted'))
        if (this.s.account && !this.s.demo) {
          ProfileStatus({ s: this.s })
        }
      }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      Text(this.s.demo || this.s.signedIn ? '编辑' : '登录').fontSize(14).fontColor($r('app.color.teal'))
    }.width('100%').padding({ top: 2, bottom: 3 }).onClick(() => this.s.open('账号资料'))
    if (!this.s.demo && !this.s.signedIn) {
      Row({ space: 10 }) {
        if (!this.s.signedIn) {
          Button('账号登录').fontSize(15).layoutWeight(1).backgroundColor('#005E70')
            .fontColor(Color.White).onClick(() => this.s.open('账号登录'))
        }
        if (!this.s.school) {
          Button('教务处登录').fontSize(15).layoutWeight(1).backgroundColor($r('app.color.foam'))
            .fontColor($r('app.color.teal')).onClick(() => this.s.open('教务处登录'))
        }
      }.width('100%')
    }
    Column({ space: 4 }) {
      Row({ space: 6 }) {
        Image(icon('奶蛙工作台')).width(17).height(17)
        Text('AI 用量').fontSize(16).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      }
      Text(this.s.demo ? '离线演示 · 不产生费用' : '使用自己的 API，费用以模型服务商账单为准')
        .fontSize(13).fontColor($r('app.color.muted'))
    }.alignItems(HorizontalAlign.Start).width('100%').padding(15).backgroundColor($r('app.color.foam'))
      .borderRadius(20).onClick(() => this.s.open('模型与费用'))
  }

  @Builder
  group(items: string[]) {
    Column() {
      ForEach(items, (name: string, i: number) => {
        if (i > 0) {
          Divider().color($r('app.color.rule'))
        }
        Row({ space: 10 }) {
          Image(name === '模型与 API' ? $r('app.media.mint_layout_grid') : icon(name))
            .width(30).height(30).padding(6).colorFilter(this.tint(i))
            .backgroundColor(this.shades[i % 4]).borderRadius(9)
          Text(name).fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1)
          if (name === '我的 AI 伙伴') {
            if (this.s.demo) {
              Image(frogs[this.s.look]).width(23).height(23)
            } else {
              Frog({ value: this.s.frog, side: 23 })
            }
            Text('奶蛙').fontSize(14).fontColor($r('app.color.muted'))
          }
          Image($r('app.media.mint_chevron_right')).width(16).height(16)
        }.width('100%').constraintSize({ minHeight: 48 }).onClick(() => this.s.open(name))
      }, (name: string) => name)
    }.width('100%').padding({ left: 14, right: 14, top: 5, bottom: 5 }).backgroundColor($r('app.color.paper'))
      .borderRadius(20)
  }

  build() {
    Scroll() {
      Column({ space: 12 }) {
        this.title()
        this.profile()
        ForEach(this.groups, (group: string[]) => {
          this.group(group)
        })
        if (this.s.demo) {
          this.group(['演示状态'])
        } else {
          this.group(this.s.account?.schoolLogin ? ['组织认证', '问题反馈'] : ['问题反馈'])
        }
        if (this.s.demo || this.s.signedIn || this.s.school) {
          Button(this.s.demo ? '退出离线演示' : '退出登录').width('100%').fontSize(15)
            .fontColor('#C44531').backgroundColor(Color.Transparent).onClick(() => this.s.logout())
        } else {
          Button('进入离线演示').width('100%').fontSize(15).backgroundColor($r('app.color.foam'))
            .fontColor($r('app.color.teal')).onClick(() => this.s.enterDemo()).enabled(!this.s.busy)
        }
        Text('更多功能').width('100%').fontSize(15).fontWeight(FontWeight.Bold).fontColor($r('app.color.muted'))
        this.group(['学校身份', '外观与动效', '学分绩', '学习进度', '创新学分'])
        this.group(['奶蛙工作台', '聊一聊', '复习试排'])
      }.width('100%').constraintSize({ maxWidth: 640 }).padding({ left: 16, right: 16, top: 16, bottom: 110 })
    }.height('100%').width('100%').align(Alignment.Top).scrollBar(BarState.Off)
  }
}
