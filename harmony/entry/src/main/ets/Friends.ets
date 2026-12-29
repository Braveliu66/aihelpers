import { Account } from './Account'
import { Session, icon } from './Session'
import { FriendsEditor } from './FriendsEditor'
import { FriendSocial } from './FriendSocial'
import { FriendDraft, loadEditor, submitFriend, FriendsSnapshot, friendError, readFriends, modes } from './FriendsData'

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
  @StorageProp('appForeground') @Watch('visibilityChanged') foreground: boolean = true
  private registration: FriendDraft | undefined = undefined

  aboutToAppear(): void {
    this.owner = this.s.account
  }

  aboutToDisappear(): void {
    if (this.draft?.action === 'answers') this.checkpoint(this.draft, '')
    this.clearView()
    this.owner = undefined
  }

  private visibilityChanged(): void {
    if (!this.foreground && this.draft?.action === 'answers') this.checkpoint(this.draft, '')
  }

  private active(): boolean {
    return !this.s.demo && this.s.signedIn && !!this.owner && this.s.account === this.owner
  }

  private clearView(): void {
    this.generation++
    this.draft = undefined
    this.registration = undefined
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
    if (this.draft?.action === 'register') this.registration = this.draft
    this.draft = undefined
    try {
      const draft = await loadEditor(action, this.result.round,
        (path: string, method: string) => this.s.api(path, method), active)
      if (!active()) return
      if (action === 'register') {
        const saved = this.registration
        if (saved && saved.round === draft.round) {
          draft.mode = saved.mode
          draft.choice = saved.choice
          draft.answer = saved.answer
          draft.lower = saved.lower
        } else if (draft.mode !== this.result.mode) {
          draft.mode = this.result.mode
          draft.choice = ''
        }
      }
      this.draft = draft
    } catch (e) {
      if (active()) {
        this.clearView()
        this.error = friendError((e as Error).message)
      }
    } finally {
      if (active()) this.busy = false
    }
  }

  private async checkpoint(draft: FriendDraft, destination: string): Promise<void> {
    if (!this.active() || this.saving || draft.action !== 'answers') return
    const generation = this.generation
    const owner = this.owner
    const session = this.s
    const active = (): boolean => session.account === owner && session.signedIn && !session.demo
    this.saving = true
    this.error = ''
    try {
      if (draft.dirty) {
        await submitFriend(draft, (path: string, method: string, body?: string) => session.api(path, method, body), active)
      }
      if (!active() || this.generation !== generation) return
      draft.dirty = false
      this.saving = false
      if (this.result.answered >= 0 && draft.supportsImportant) {
        this.result.answered = draft.count(draft.questions.items.length)
        this.result.core = draft.count(draft.coreSize())
      }
      if (destination === 'register') this.edit('register')
      if (destination === 'home') {
        this.draft = undefined
        if (draft.registered) this.s.notify('已保存，请在截止前更新已有报名')
      }
    } catch (e) {
      if (!active() || this.generation !== generation) return
      const message = (e as Error).message
      this.saving = false
      if (message === 'HTTP 401' || message === 'HTTP 403') this.clearView()
      this.error = '进度未确认。' + friendError(message)
    }
  }

  private confirmPause(): void {
    const paused = this.result.paused
    this.getUIContext().showAlertDialog({
      title: paused ? '恢复交友' : '暂停交友',
      message: paused ? '恢复联系和收取消息，仍需本人报名。' : '撤回未揭晓报名，暂停匹配、联系和收取消息。',
      primaryButton: { value: '返回', action: () => {} },
      secondaryButton: { value: '确认', action: () => this.changePause(paused) }
    })
  }

  private async changePause(paused: boolean): Promise<void> {
    if (!this.active() || this.busy || this.saving) return
    const generation = ++this.generation
    const active = (): boolean => generation === this.generation && this.active()
    this.busy = true
    try {
      const draft = await loadEditor('profile', this.result.round,
        (path: string, method: string) => this.s.api(path, method), active)
      if (draft.card.paused !== paused) throw new Error('HTTP 409')
      draft.card.paused = !paused
      await submitFriend(draft, (path: string, method: string, body?: string) => this.s.api(path, method, body), active)
      if (active()) { this.busy = false; this.check() }
    } catch (e) {
      if (active()) { this.clearView(); this.error = friendError((e as Error).message) }
    }
  }

  private async save(draft: FriendDraft): Promise<void> {
    if (!this.active() || !this.draft || this.saving || !this.owner) return
    if (draft.action !== this.draft.action) return
    const generation = ++this.generation
    const active = (): boolean => generation === this.generation && this.active()
    this.saving = true
    this.error = ''
    try {
      await submitFriend(draft, (path: string, method: string, body?: string) => this.s.api(path, method, body), active)
      if (!active()) return
      this.s.notify(draft.action === 'exit' ? '已退出同频交友' :
        draft.action === 'cancel' ? '已取消报名' : draft.action === 'register' ? '本期报名已保存' : '已保存，请在截止前更新已有报名')
      if (draft.action === 'activities' && this.registration) {
        this.saving = false
        this.edit('register')
        return
      }
      this.clearView()
      if (draft.action !== 'exit') this.check()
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
      Text('教务直登或有效绑定后可自愿报名。每周最多推荐 3 人，彼此选中就能开聊。匹配卡将展示教务性别和认证标识。')
        .friendCaption()
    }.width('100%').padding(18).alignItems(HorizontalAlign.Start).backgroundColor($r('app.color.foam')).borderRadius(20)
    Column({ space: 14 }) {
      this.heading('查看本人记录', icon('隐私与安全'))
      Text('确认后将从平台读取已有的教务身份、交友资格、问卷进度、报名偏好及匹配历史。不会发起校方核验、报名或收取聊天消息。')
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
      this.heading('教务已认证', icon('学校身份'))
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
          Text('已报名 · ' + modes[this.result.mode]).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold).fontSize(18).layoutWeight(1)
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
        FriendsEditor({ draft: this.draft,
          progress: (d: FriendDraft, destination: string) => this.checkpoint(d, destination),
          edit: (action: string) => this.edit(action),
          send: (d: FriendDraft) => this.save(d), cancel: () => {
            this.draft = undefined
            this.registration = undefined
            this.error = ''
          } })
          .enabled(!this.saving)
        if (this.saving) {
          LoadingProgress().height(30).width(30)
        }
        if (this.error) {
          Text(this.error).friendCaption()
          if (this.draft.action === 'answers') {
            Button('重试保存').onClick(() => { if (this.draft) this.checkpoint(this.draft, '') })
            Button('放弃未保存的修改并返回').onClick(() => this.check())
          }
        }
      } else if (this.active() && this.busy) {
        LoadingProgress().height(34).width(34).color($r('app.color.teal'))
        Text('正在核对本人状态…').friendCaption()
      } else if (this.active() && this.result.round) {
        this.roundPanel()
        if (this.result.empty) {
          Text('这周暂时没有遇到特别合适的同学。我们会保留你的偏好，下次参加时不用重新填写。').friendCaption()
          Button('修改偏好').onClick(() => this.edit(this.result.mode === 'partner' ? 'activities' : 'answers'))
        }
        if (this.result.openRounds.length) {
          Button('查看最近推荐').width('100%').onClick(() => this.social = this.result.openRounds[0])
        }
        if (!this.result.registered) {
          Row({ space: 8 }) {
            ForEach(Object.keys(modes), (mode: string) => {
              Button(modes[mode]).layoutWeight(1)
                .fontColor(this.result.mode === mode ? Color.White : $r('app.color.teal'))
                .backgroundColor(this.result.mode === mode ? $r('app.color.teal') : $r('app.color.foam'))
                .onClick(() => { this.result.mode = mode; this.registration = undefined })
            })
          }.width('100%')
        }
        Button(this.result.registered ? '修改报名' : '参加本周匹配').width('100%').backgroundColor('#005E70')
          .onClick(() => this.edit(this.result.mode !== 'partner' && this.result.answered >= 0 && this.result.answered < 4 ?
            'answers' : 'register'))
        if (this.result.registered) {
          Button('取消本周报名').onClick(() => this.edit('cancel'))
        }
        Button('我的同频问卷' + (this.result.answered >= 0 ? ' · ' + this.result.answered + ' / 25' : ''))
          .width('100%').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.edit('answers'))
        if (this.result.answered >= 0 && this.result.answered < 25) {
          Text(this.result.core >= 8 ? '基础问答已完成，其余题目可以按兴趣补答。' :
            '先试试 8 道基础题，其余自愿补充。').friendCaption()
        }
        Button('好友与交友消息').width('100%').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.social = 'list')
        Button('黑名单').backgroundColor($r('app.color.paper')).fontColor($r('app.color.teal'))
          .onClick(() => this.social = 'blocks')
        Row({ space: 8 }) {
          Button('交友卡').onClick(() => this.edit('profile'))
          Button('搭子需求').onClick(() => this.edit('activities'))
          Button('暂停交友').onClick(() => this.confirmPause())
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
          Button('恢复交友').onClick(() => this.confirmPause())
        }
        if (!this.result.bound) {
          Button('教务处登录').onClick(() => this.s.open('教务处登录'))
        } else if (this.result.missingGender) {
          Button('查看教务个人数据').onClick(() => this.s.open('教务个人数据'))
        }
        Button('退出同频交友').fontColor($r('app.color.amber')).backgroundColor(Color.Transparent)
          .onClick(() => this.edit('exit'))
      }
    }.width('100%')
  }
}
