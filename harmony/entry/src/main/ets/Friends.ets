import { Account } from './Account'
import { Session, icon } from './Session'
import { FriendsEditor } from './FriendsEditor'
import { FriendSocial } from './FriendSocial'
import { FriendDraft, loadEditor, submitFriend, FriendsSnapshot, friendError, readFriends } from './FriendsData'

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
  @State draft: FriendDraft | undefined = undefined
  @State saving: boolean = false
  @State expanded: boolean = false
  @State social: string = ''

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
    this.draft = undefined
    this.saving = false
    this.result = new FriendsSnapshot()
    this.error = ''
    this.limit = 12
    this.expanded = false
    this.social = ''
    this.busy = false
  }

  private async edit(action: string): Promise<void> {
    if (!this.active() || this.busy || this.saving) return
    const generation = ++this.generation
    const active = (): boolean => generation === this.generation && this.active()
    this.busy = true
    this.error = ''
    try {
      const draft = await loadEditor(action, this.result.round,
        (path: string, method: string) => this.s.api(path, method), active)
      if (active()) this.draft = draft
    } catch (e) {
      if (active()) {
        this.clearView()
        this.error = friendError((e as Error).message)
      }
    } finally {
      if (active()) this.busy = false
    }
  }

  private async save(student: string, draft: FriendDraft): Promise<void> {
    if (!this.active() || !this.draft || this.saving || !this.owner) return
    if (draft.action !== this.draft.action) return
    const generation = ++this.generation
    const active = (): boolean => generation === this.generation && this.active()
    this.saving = true
    this.error = ''
    try {
      await submitFriend(draft, (path: string, method: string, body?: string) => this.s.api(path, method, body),
        active, student, this.owner.schoolLogin ? this.owner.deviceKey : '')
      if (!active()) return
      this.s.notify(draft.action === 'exit' ? '已退出同频交友' : draft.action === 'authorize' ?
        '已提交授权，请查看核验状态' : draft.action === 'revoke' ? '已撤销核验授权' :
        draft.action === 'cancel' ? '已取消报名' : draft.action === 'register' ? '本期报名已保存' : '已保存，请在截止前更新已有报名')
      this.clearView()
      if (!['exit', 'revoke'].includes(draft.action)) this.check()
    } catch (e) {
      if (!active()) return
      const message = (e as Error).message
      if (message !== 'HTTP 400' && message !== 'HTTP 422') this.clearView()
      this.error = '提交结果未确认。' + friendError(message)
    } finally {
      if (active()) this.saving = false
    }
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
        if (this.result.openRounds.includes(label.slice(0, 10))) {
          Button('查看匹配结果').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.social = label.slice(0, 10))
        }
      })
      if (this.result.history.length > this.limit) {
        Button('查看更多').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.limit += 12)
      }
    }.width('100%').padding(18).alignItems(HorizontalAlign.Start).borderRadius(20).backgroundColor($r('app.color.paper'))
  }

  build() {
    Column({ space: 12 }) {
      if (this.active() && this.social) {
        FriendSocial({ s: this.s, initial: this.social, back: () => this.check() })
      } else if (this.active() && this.draft) {
        FriendsEditor({ draft: this.draft, direct: this.s.school,
          send: (student: string, d: FriendDraft) => this.save(student, d), cancel: () => { this.draft = undefined; this.error = '' } })
          .enabled(!this.saving)
        if (this.saving) {
          LoadingProgress().height(30).width(30)
        }
        if (this.error) {
          Text(this.error).friendCaption()
        }
      } else if (this.active() && this.busy) {
        LoadingProgress().height(34).width(34).color($r('app.color.teal'))
        Text('正在核对本人状态…').friendCaption()
      } else if (this.active() && this.result.round) {
        this.roundPanel()
        Button('好友与交友消息').width('100%').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.social = 'list')
        Button('黑名单').backgroundColor($r('app.color.paper')).fontColor($r('app.color.teal'))
          .onClick(() => this.social = 'blocks')
        Button(this.result.registered ? '更新报名' : '参加本周匹配').width('100%').backgroundColor('#005E70')
          .onClick(() => this.edit('register'))
        if (this.result.registered) {
          Button('取消本周报名').onClick(() => this.edit('cancel'))
        }
        Row({ space: 8 }) {
          Button('交友卡').onClick(() => this.edit('profile'))
          Button('性格问答').onClick(() => this.edit('answers'))
          Button('搭子需求').onClick(() => this.edit('activities'))
        }
        this.historyPanel()
        Row({ space: 12 }) {
          Button('刷新').backgroundColor('#005E70').layoutWeight(1).onClick(() => this.check())
          Button('隐藏记录').backgroundColor($r('app.color.paper')).fontColor($r('app.color.teal'))
            .layoutWeight(1).onClick(() => this.clearView())
        }.width('100%')
        Text('自填公开内容审核通过后展示。').friendCaption()
      } else {
        this.welcome()
      }
      if (this.active() && this.result.checkedAccess && !this.draft && !this.busy && !this.social) {
        if (this.result.paused) {
          Button('编辑交友卡并恢复匹配').onClick(() => this.edit('profile'))
        }
        if (this.result.bound && !this.result.pending && !this.result.round && !this.result.paused) {
          Button('查看学籍核验授权').onClick(() => this.edit('authorize'))
        }
        if (this.result.authorized) {
          Button('撤销核验授权').onClick(() => this.edit('revoke'))
        }
        Button('退出同频交友').fontColor($r('app.color.amber')).backgroundColor(Color.Transparent)
          .onClick(() => this.edit('exit'))
      }
    }.width('100%')
  }
}
