import { ProfileAvatar } from './ProfileAvatar'
import { util } from '@kit.ArkTS'
import { Session } from './Session'
import { Account } from './Account'
import { appLive } from './TeamLive'
import { stamp, friendError } from './FriendsData'
import { FriendSocialData, FriendThread, FriendHistory, FriendMessage, FriendResultCard, FriendInvite,
  FriendPlan, FriendBlock, CommonActivity, validFriendPlan } from './FriendSocialData'

@Extend(Text)
function socialHint() {
  .fontSize(14).lineHeight(22).fontColor($r('app.color.muted'))
}

@Extend(Button)
function socialAction() {
  .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
}

@Component
export struct FriendSocial {
  @ObjectLink s: Session
  initial: string = ''
  back: () => void = () => {}
  private owner: Account | undefined = undefined
  private timer: number = -1
  private liveTimer: number = -1
  @State busy: boolean = false
  @State error: string = ''
  @State list: boolean = false
  @State cards: FriendResultCard[] = []
  @State index: number = 0
  @State expanded: boolean = false
  @StorageProp('appForeground') @Watch('foregroundChanged') foreground: boolean = true
  private fromOpener: boolean = false
  private seen: boolean = false
  @State threads: FriendThread[] = []
  @State chat: FriendThread | undefined = undefined
  @State history: FriendHistory = new FriendHistory()
  @State text: string = ''
  @State confirm: string = ''
  @State reason: string = ''
  @State evidence: string = ''
  @State rating: number = 4
  @State met: boolean = false
  @State blocks: FriendBlock[] = []
  @State plan: FriendPlan | undefined = undefined
  @State adding: string = ''
  private taskEpoch: number = -1
  private target: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account
    this.list = this.initial === 'list'
    appLive.consume('friendship')
    this.load()
    this.liveTimer = setInterval(() => {
      if (!this.foreground || !this.active() || this.busy || this.confirm || this.adding || this.plan) return
      if ((this.chat || this.cards.length) && appLive.consume('friendship')) this.load()
    }, 1000)
  }

  aboutToDisappear(): void {
    this.owner = undefined
    clearTimeout(this.timer)
    clearInterval(this.liveTimer)
  }

  private active(): boolean {
    return !!this.owner && this.s.account === this.owner && this.s.signedIn && !this.s.demo
  }

  private selected(): boolean {
    return this.cards.some((c: FriendResultCard) => c.selected)
  }

  private foregroundChanged(): void {
    if (this.foreground && (this.chat || this.cards.length)) this.load()
  }

  private async recordSeen(): Promise<void> {
    const card = this.cards[this.index]
    if (!this.active() || !card || card.matched || this.seen) return
    this.seen = true
    try {
      await new FriendSocialData(this.s, () => this.active()).seen(card)
    } catch (e) {
      this.seen = false
      if (this.active() && (e as Error).message !== 'HTTP 404') this.s.notify('查看记录未同步，仍可能收到提醒。')
    }
  }

  private async load(action: string = '', kind: string = '', target: string = this.target,
    invite?: FriendInvite): Promise<void> {
    if (!this.active() || this.busy) return
    this.busy = true
    this.error = ''
    clearTimeout(this.timer)
    const data = new FriendSocialData(this.s, () => this.active())
    const card = this.cards[this.index]
    this.confirm = ''
    this.adding = ''
    try {
      if (action === 'acceptCard' || action === 'withdraw') {
        await data.choose(this.initial, card.id, action === 'withdraw' ? 'pending' : 'accept')
      } else if (action === 'unblock') {
        await data.unblock(kind)
      } else if (action === 'plan' && this.plan) {
        await data.plan(target, this.plan)
        if (!this.active()) return
        this.plan = undefined
        this.s.notify('邀约已发送，等待对方确认')
      } else if (action === 'task' && invite) {
        const saved = await data.addTask(target, invite, this.taskEpoch, util.generateRandomUUID())
        if (!this.active()) return
        this.s.notify(saved ? '已加入待办' : '已添加过，请在待办中核对时间')
        return
      } else if (invite) {
        await data.respond(target, invite.id, invite.revision, action)
      } else if (action === '举报' || action === '拉黑' || action === '反馈') {
        if (action === '反馈') await data.feedback(this.chat?.id ?? card.id, this.rating, this.reason, this.met)
        else await data.safety(this.chat?.peer ?? card.peer, action, this.reason, this.evidence)
        if (!this.active()) return
        this.s.notify('已提交')
        if (action === '拉黑') {
          this.back()
          return
        }
      } else if (action === 'receive') {
        await data.receive()
      } else if (action === 'read') {
        await data.markRead(target)
      } else if (action === 'send') {
        await data.send(target, this.history.pending?.text ?? this.text, util.generateRandomUUID())
        this.text = ''
      } else if (action) {
        await data.relate(target, action, kind)
        if (action === 'close') target = ''
      }
      if (!this.active()) return
      if (target !== this.target) this.text = ''
      this.target = target
      this.chat = undefined
      this.history = new FriendHistory()
      this.cards = []
      this.expanded = false
      this.threads = []
      if (this.initial === 'blocks') {
        const blocks = await data.blocks()
        if (this.active()) this.blocks = blocks
      } else if (target) {
        const thread = await data.thread(target)
        if (!this.active()) return
        if (this.fromOpener && !thread.openers.includes(this.text)) {
          this.text = ''
          this.fromOpener = false
        }
        const draft = this.plan
        if (draft && thread.invites.some((i: FriendInvite) => i.id === draft.id && i.revision !== draft.revision)) {
          this.plan = undefined
        }
        this.history = data.local(target)
        this.chat = thread
      } else if (this.list) {
        const rows = await data.threads()
        if (this.active()) this.threads = rows
      } else {
        const cards = await data.cards(this.initial)
        if (!this.active()) return
        const current = action ? -1 : cards.findIndex((c: FriendResultCard) => c.id === card?.id)
        this.index = current >= 0 ? current : Math.max(0, cards.findIndex((c: FriendResultCard) => c.selected))
        this.cards = cards
        if (cards.length && !cards[0].matched) {
          const deadline = Math.min(...cards.map((c: FriendResultCard) => c.deadline))
          this.timer = setTimeout(() => {
            this.cards = []
            this.confirm = ''
            this.error = '本轮选择已截止，请刷新结果。'
          }, Math.max(0, deadline - Date.now()))
        }
      }
    } catch (e) {
      if (!this.active()) return
      this.chat = undefined
      this.cards = []
      this.threads = []
      this.history = new FriendHistory()
      const reason = (e as Error).message
      this.error = action === 'task' && (reason === 'Task save' || reason === 'HTTP 409') ?
        '待办未添加，请刷新核对邀约和本机待办。' : reason === 'Storage' ? '本机保存失败，请检查存储空间后刷新。未确认的发送可按原编号重试。' :
        (action ? '操作结果请刷新核对。' : '') + friendError(reason)
    } finally {
      if (this.active()) this.busy = false
    }
  }

  @Builder
  person(label: string, version: string) {
    Row({ space: 10 }) {
      ProfileAvatar({ s: this.s, version: version, name: label })
      Text(label).fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
    }.width('100%')
  }

  @Builder
  title(label: string) {
    Text(label).fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
  }

  @Builder
  safety() {
    Row({ space: 12 }) {
      Button('反馈').socialAction().onClick(() => {
        this.reason = ''; this.rating = 4; this.met = false; this.confirm = '反馈'
      })
      Button('举报').socialAction().onClick(() => { this.reason = ''; this.evidence = ''; this.confirm = '举报' })
      Button('拉黑').backgroundColor(Color.Transparent).fontColor($r('app.color.amber'))
        .onClick(() => this.confirm = '拉黑')
    }
    if (this.confirm) {
      if (this.confirm === '反馈') {
        Text('这次匹配合适吗？').socialHint()
        Row({ space: 5 }) {
          ForEach([1,2,3,4,5], (n: number) => {
            Button(n.toString()).width(42).backgroundColor(n === this.rating ? '#005E70' : '#657A80')
              .onClick(() => this.rating = n)
          })
        }
        TextArea({ text: this.reason, placeholder: '建议（可选）' }).maxLength(200)
          .onChange((v: string) => this.reason = v)
        Row({ space: 8 }) {
          Checkbox().select(this.met).onChange((v: boolean) => this.met = v)
          Text('已一起参加活动').socialHint()
        }
      } else if (this.confirm === '举报') {
        TextArea({ text: this.reason, placeholder: '举报原因' }).maxLength(200)
          .onChange((v: string) => this.reason = v)
        TextArea({ text: this.evidence, placeholder: '自愿提供的证据（可选）' }).maxLength(1000)
          .onChange((v: string) => this.evidence = v)
        Text('只提交你填写的内容，聊天记录不会自动上传。').socialHint()
      } else {
        Text(this.confirm === '拉黑' ? '拉黑后结束联系，双方无法继续发送消息或再次匹配。' :
          '结束与对方的所有关系？之后无法继续发送消息。').socialHint()
      }
      Row({ space: 10 }) {
        Button('取消').socialAction().onClick(() => this.confirm = '')
        Button('确认' + this.confirm).enabled(this.confirm !== '举报' || !!this.reason.trim())
          .onClick(() => this.load(this.confirm === '结束聊天' ? 'close' : this.confirm))
      }
    }
  }

  @Builder
  result(card: FriendResultCard) {
    if (!card.matched) {
      this.title('本周推荐 · ' + (this.index + 1) + ' / ' + this.cards.length)
      Text(card.until + ' 前可选一人，也可以不选。单向选择保密，互选后立即锁定并开启聊天。').socialHint()
      if (this.cards.length > 1) {
        ForEach(this.cards, (item: FriendResultCard, i: number) => {
          Button((i + 1) + ' · ' + item.name.split(' · ')[0] + (item.selected ? '（已选）' : ''))
            .socialAction().enabled(this.index !== i)
            .onClick(() => { this.index = i; this.confirm = ''; this.expanded = false })
        })
      }
    }
    Column({ space: 10 }) {
      Text(this.initial + ' 期').socialHint()
      this.person(card.name, card.avatarVersion)
      Button((card.scores || '匹配依据') + (this.expanded ? '  ▴' : '  ▾')).width('100%')
        .fontSize(18).backgroundColor($r('app.color.teal')).onClick(() => this.expanded = !this.expanded)
      if (this.expanded) {
        ForEach(card.basis, (line: string) => {
          Text(line).socialHint()
        })
        Text('分数表示当前偏好的契合程度，无法预测交友成功率。').socialHint()
      }
      ForEach(card.lines, (line: string, i: number) => {
        Text(line).fontSize(16).lineHeight(24).fontColor($r('app.color.ink'))
      }, (line: string, i: number) => i + line)
      if (card.matched) {
        Button('已互选 · 聊一聊').backgroundColor('#005E70').width('100%')
          .onClick(() => this.load('', '', card.id))
      } else if (card.selected) {
        Text('已选择这位同学，互选前可以撤回或改选。').socialHint()
        Button('撤回选择').onClick(() => this.load('withdraw'))
      } else {
        Text('认识对方不代表同意见面。').socialHint()
        Button(this.selected() ? '改选这位同学' : '想认识这位同学').backgroundColor('#005E70').width('100%')
          .onClick(() => this.load('acceptCard'))
      }
    }.width('100%').alignItems(HorizontalAlign.Start).backgroundColor($r('app.color.foam')).padding(14).borderRadius(16)
      .onVisibleAreaChange([0], (visible: boolean) => { if (visible && this.foreground) this.recordSeen() })
    if (!card.matched) {
      Row({ space: 12 }) {
        if (this.cards.length > 1) {
          Button('看下一位').socialAction().onClick(() => {
            this.index = (this.index + 1) % this.cards.length
            this.confirm = ''
            this.expanded = false
          })
        }
        if (!this.selected()) {
          Button('暂时不选').socialAction().onClick(() => this.back())
        }
      }
    }
    this.safety()
  }

  @Builder
  inbox() {
    if (!this.threads.length) {
      this.title('慢慢认识一个人')
      Text('双方都点「想认识」后，聊天会出现在这里。').socialHint()
    } else {
      ForEach(this.threads, (row: FriendThread) => {
        Divider().color($r('app.color.rule'))
        this.person(row.name, row.avatarVersion)
        if (row.friendship === 'accepted' || row.partner === 'accepted') {
          Text((row.friendship === 'accepted' ? '好友  ' : '') + (row.partner === 'accepted' ? '长期搭子' : '')).socialHint()
        }
        Button('进入聊天 · ' + row.unread + ' 条未读').socialAction().onClick(() => this.load('', '', row.id))
      })
    }
  }

  @Builder
  relation(kind: string, label: string, state: string) {
    if (state === 'sent') {
      Text('等待对方接受' + label + '申请').socialHint()
    } else if (state === 'accepted') {
      Text('已成为' + label).socialHint()
    } else if (state === 'received') {
      Row({ space: 8 }) {
        Button('接受' + label + '申请').socialAction().onClick(() => this.load('accept', kind))
        Button('拒绝').socialAction().onClick(() => this.load('decline', kind))
      }
    } else if (state === 'none') {
      Button('申请成为' + label).socialAction().onClick(() => this.load('request', kind))
    }
  }

  @Builder
  blackList() {
    this.title('黑名单')
    if (!this.blocks.length) {
      Text('暂无拉黑记录').socialHint()
    }
    ForEach(this.blocks, (peer: FriendBlock) => {
      Text(peer.nickname).fontColor($r('app.color.ink'))
      if (this.confirm === peer.publicId) {
        Row({ space: 8 }) {
          Button('取消').socialAction().onClick(() => this.confirm = '')
          Button('确认解除拉黑').onClick(() => this.load('unblock', peer.publicId))
        }
      } else {
        Button('解除拉黑').socialAction().onClick(() => this.confirm = peer.publicId)
      }
    })
  }

  @Builder
  planEditor(row: FriendThread, draft: FriendPlan) {
    this.title('活动邀约')
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(row.activities, (activity: CommonActivity) => {
        if (!draft.revision || draft.activity === activity.id) {
          Button(activity.name).margin({ right: 6, bottom: 6 }).enabled(!draft.revision)
            .backgroundColor(draft.activity === activity.id ? '#005E70' : '#657A80')
            .onClick(() => draft.activity = activity.id)
        }
      })
    }
    Text('北京日期 YYYY-MM-DD').socialHint()
    TextInput({ text: draft.day }).maxLength(10).onChange((v: string) => draft.day = v)
    Text('开始与结束时间 HH:mm').socialHint()
    Row({ space: 8 }) {
      TextInput({ text: draft.begin }).layoutWeight(1).maxLength(5).onChange((v: string) => draft.begin = v)
      TextInput({ text: draft.finish }).layoutWeight(1).maxLength(5).onChange((v: string) => draft.finish = v)
    }
    TextInput({ text: draft.place, placeholder: '建议校内公共场所' }).maxLength(100)
      .onChange((v: string) => draft.place = v)
    Text('请填写未来的同日时段。修改后需对方重新确认，已添加的待办需手动调整。').socialHint()
    Row({ space: 8 }) {
      Button('取消').socialAction().onClick(() => this.plan = undefined)
      Button('发送邀约').backgroundColor('#005E70').enabled(validFriendPlan(draft, row.now)).onClick(() => this.load('plan'))
    }
  }

  @Builder
  conversation(row: FriendThread) {
    this.person(row.name, row.avatarVersion)
    ForEach(row.lines, (line: string) => {
      Text(line).socialHint()
    })
    if (row.activities.length) {
      Button('邀请一起活动').socialAction().onClick(() => {
        this.adding = ''
        this.plan = new FriendPlan(util.generateRandomUUID(), row.activities[0].id, undefined, row.now)
      })
    }
    ForEach(row.invites, (invite: FriendInvite) => {
      Text(invite.label).socialHint()
      if (invite.respond) {
        Row({ space: 8 }) {
          Button('接受邀约').socialAction().onClick(() => this.load('accept', '', row.id, invite))
          Button('拒绝').socialAction().onClick(() => this.load('decline', '', row.id, invite))
        }
      }
      if (invite.editable && row.activities.length) {
        Button('修改后重新确认').socialAction().onClick(() => {
          this.adding = ''
          this.plan = new FriendPlan(invite.id, invite.activity, invite)
        })
      }
      if (invite.importable) {
        if (this.adding === invite.id) {
          Text('将此邀约保存为本机待办，后续改约需手动调整。').socialHint()
          Row({ space: 8 }) {
            Button('取消').socialAction().onClick(() => this.adding = '')
            Button('确认添加').onClick(() => this.load('task', '', row.id, invite))
          }
        } else {
          Button('添加到我的待办').socialAction().onClick(() => {
            this.taskEpoch = this.s.taskEpoch
            this.adding = invite.id
          })
        }
      }
    })
    this.title('聊天记录')
    Text('聊天仅保存在本机，未收取正文最多中转 72 小时。').socialHint()
    Button('收取全部会话消息并确认保存').socialAction().onClick(() => this.load('receive'))
    ForEach(this.history.messages, (msg: FriendMessage) => {
      Row() {
        Column({ space: 5 }) {
          Text(msg.text).fontColor($r('app.color.ink')).fontSize(16)
          Text(stamp(msg.at)).socialHint()
        }.padding(12).constraintSize({ maxWidth: '85%' }).borderRadius(15)
          .backgroundColor(msg.mine ? $r('app.color.foam') : $r('app.color.canvas'))
      }.width('100%').justifyContent(msg.mine ? FlexAlign.End : FlexAlign.Start)
    })
    if (row.unread > 0 && this.history.messages.some((msg: FriendMessage) => !msg.mine && !!msg.clientId)) {
      Button('标记已收取消息为已读').socialAction().onClick(() => this.load('read'))
    }
    if (this.history.pending) {
      Text('上次发送结果未确认 · ' + this.history.pending.text).socialHint()
      Button('按原编号重试').onClick(() => this.load('send'))
    } else {
      if (!this.text && this.history.messages.length === 0 && row.unread === 0) {
        Text('不知道怎么开口？点选后可以编辑，由你决定是否发送。').socialHint()
        ForEach(row.openers, (tip: string) => {
          Text(tip).fontColor($r('app.color.teal')).padding(12).borderRadius(12)
            .backgroundColor($r('app.color.foam')).width('100%').onClick(() => { this.text = tip; this.fromOpener = true })
        })
      }
      TextArea({ text: this.text, placeholder: '消息' }).maxLength(1000).onChange((v: string) => {
        this.text = v
        this.fromOpener = false
      })
      Button('发送').backgroundColor('#005E70').width('100%').enabled(!!this.text.trim()).onClick(() => this.load('send'))
    }
    Divider().color($r('app.color.rule'))
    this.title('保持联系')
    this.relation('friendship', '好友', row.friendship)
    this.relation('partner', '长期搭子', row.partner)
    Button('解除关系并结束聊天').socialAction().onClick(() => this.confirm = '结束聊天')
    this.safety()
  }

  build() {
    Column({ space: 12 }) {
      Row({ space: 10 }) {
        Button('返回同频交友').socialAction().onClick(() => { this.owner = undefined; this.back() })
        Button('刷新').socialAction().enabled(!this.busy).onClick(() => this.load())
      }
      if (this.busy) {
        LoadingProgress().height(34).width(34)
      } else if (this.active()) {
        if (this.error) {
          Text(this.error).socialHint()
        } else if (this.initial === 'blocks') {
          this.blackList()
        } else if (this.chat && this.plan) {
          this.planEditor(this.chat, this.plan)
        } else if (this.chat) {
          Button('全部会话').socialAction().onClick(() => { this.list = true; this.load('', '', '') })
          this.conversation(this.chat)
        } else if (this.list) {
          this.inbox()
        } else if (this.cards.length) {
          this.result(this.cards[this.index])
        } else {
          Text('本轮暂无可选的同学。').socialHint()
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(16).backgroundColor($r('app.color.paper')).borderRadius(20)
  }
}
