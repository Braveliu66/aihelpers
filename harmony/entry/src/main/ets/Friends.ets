import { Account } from './Account'
import { Session, icon } from './Session'
import { FriendsSnapshot, friendError, readFriends } from './FriendsData'

@Extend(Text)
function friendCaption() {
  .fontSize(14).lineHeight(22).fontColor($r('app.color.muted'))
}

@Component
export struct Friends {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  private owner: Account | undefined = undefined
  private generation: number = 0
  @State result: FriendsSnapshot = new FriendsSnapshot()
  @State busy: boolean = false
  @State error: string = ''
  @State limit: number = 12
  @State expanded: boolean = false

  aboutToAppear(): void {
    this.owner = this.s.account
  }

  aboutToDisappear(): void {
    this.clearView()
    this.owner = undefined
  }

  private active(): boolean {
    return !this.s.demo && this.s.signedIn && !!this.owner && this.s.account === this.owner
  }

  private clearView(): void {
    this.generation++
    this.result = new FriendsSnapshot()
    this.error = ''
    this.limit = 12
    this.expanded = false
    this.busy = false
  }

  private async check(): Promise<void> {
    if (!this.active() || this.busy) return
    this.clearView()
    this.busy = true
    const id = this.generation
    const active = (): boolean => id === this.generation && this.active()
    try {
      const view = await readFriends((path: string, method: string) => this.s.api(path, method), active)
      if (active()) this.result = view
    } catch (e) {
      if (active()) this.error = friendError((e as Error).message)
    } finally {
      if (active()) this.busy = false
    }
  }

  @Builder
  heading(label: string, symbol: Resource) {
    Row({ space: 10 }) {
      Image(symbol).width(35).height(35).backgroundColor($r('app.color.paper')).padding(8).borderRadius(13)
      Text(label).fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    }.width('100%')
  }

  @Builder
  welcome() {
    Column({ space: 12 }) {
      this.heading('本校同学，每周认识新朋友', icon('同频交友'))
      Text('同频交友仅对已核验的本校在读同学开放。报名后，匹配卡会展示教务核验的性别和在读认证。')
        .friendCaption()
    }.width('100%').padding(18).alignItems(HorizontalAlign.Start).backgroundColor($r('app.color.foam')).borderRadius(20)
    Column({ space: 14 }) {
      this.heading('查看本人记录', icon('隐私与安全'))
      Text('确认后将从平台读取已有的学籍核验状态、交友资格、本期报名及匹配历史。不会发起校方核验、报名或收取聊天消息。')
        .friendCaption()
      if (!this.s.account) {
        Button('登录后查看').width('100%').backgroundColor('#005E70').onClick(() => this.s.open('账号登录'))
      } else if (!this.active()) {
        Text('账号已切换，请重新打开同频交友。').friendCaption()
      } else {
        if (this.error) {
          Text(this.error).friendCaption()
        } else if (this.result.reason) {
          Text(this.result.reason).fontSize(16).lineHeight(24).fontColor($r('app.color.ink'))
        }
        Button(this.error || this.result.reason ? '重新核对' : '同意并查看我的资格和记录')
          .width('100%').backgroundColor('#005E70').onClick(() => this.check())
      }
    }.width('100%').padding(18).alignItems(HorizontalAlign.Start).backgroundColor($r('app.color.paper')).borderRadius(20)
  }

  @Builder
  roundPanel() {
    Column({ space: 14 }) {
      this.heading('本校在读已核验', icon('学校身份'))
      Row({ space: 10 }) {
        Text(this.result.round + ' 期').fontSize(19).fontWeight(FontWeight.Bold)
          .fontColor($r('app.color.ink')).layoutWeight(1)
        Text(this.result.registered ? '已报名' : '未报名').fontSize(15).fontColor($r('app.color.teal'))
          .backgroundColor($r('app.color.paper')).padding(9).borderRadius(13)
      }.width('100%')
      Row({ space: 10 }) {
        ForEach(['报名截止', '结果揭晓'], (label: string, i: number) => {
          Column({ space: 6 }) {
            Text(label).friendCaption()
            Text(i === 0 ? this.result.cutoff : this.result.reveal).fontColor($r('app.color.teal'))
              .fontSize(18).fontWeight(FontWeight.Bold)
          }.layoutWeight(1).backgroundColor($r('app.color.paper')).padding(12).borderRadius(15)
        })
      }.width('100%')
      Text('北京时间  ·  核对于 ' + this.result.checked).friendCaption()
    }.width('100%').padding(18).alignItems(HorizontalAlign.Start).backgroundColor($r('app.color.foam')).borderRadius(20)
    if (this.result.registered) {
      Column({ space: 12 }) {
        Row({ space: 8 }) {
          Text('我的报名信息').fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold).fontSize(18).layoutWeight(1)
          Button(this.expanded ? '收起' : '查看').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.expanded = !this.expanded)
        }.width('100%')
        if (this.expanded) {
          Text(this.result.registration).fontColor($r('app.color.ink')).fontSize(15).lineHeight(27)
        }
      }.width('100%').padding(18).alignItems(HorizontalAlign.Start).borderRadius(20).backgroundColor($r('app.color.paper'))
    }
  }

  @Builder
  historyPanel() {
    Column({ space: 12 }) {
      this.heading('匹配记录', icon('课程表'))
      if (this.result.history.length === 0) {
        Text('暂无已截止的匹配记录。').friendCaption()
      }
      ForEach(this.result.history.slice(0, this.limit), (label: string) => {
        Divider().color($r('app.color.rule'))
        Text(label).fontSize(15).fontColor($r('app.color.ink'))
      })
      if (this.result.history.length > this.limit) {
        Button('查看更多').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.limit += 12)
      }
    }.width('100%').padding(18).alignItems(HorizontalAlign.Start).borderRadius(20).backgroundColor($r('app.color.paper'))
  }

  build() {
    Column({ space: 12 }) {
      if (this.active() && this.busy) {
        LoadingProgress().height(34).width(34).color($r('app.color.teal'))
        Text('正在核对本人状态…').friendCaption()
      } else if (this.active() && this.result.round) {
        this.roundPanel()
        this.historyPanel()
        Row({ space: 12 }) {
          Button('刷新').backgroundColor('#005E70').layoutWeight(1).onClick(() => this.check())
          Button('隐藏记录').backgroundColor($r('app.color.paper')).fontColor($r('app.color.teal'))
            .layoutWeight(1).onClick(() => this.clearView())
        }.width('100%')
        Text('此页仅供查看，不展示候选人资料。').friendCaption()
      } else {
        this.welcome()
      }
    }.width('100%')
  }
}
