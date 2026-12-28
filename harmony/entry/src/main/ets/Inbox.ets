import { messageKey } from './ContentKey'
import { Account } from './Account'
import { Session, icon } from './Session'
import { InboxRow, Change, changes, filtered, syncInbox } from './InboxModel'

function messageTime(created: number): string {
  const date = new Date(created)
  return new Date(created - date.getTimezoneOffset() * 60000).toISOString().slice(5, 16).replace('T', ' ')
}

@Extend(Text)
function inboxCaption() {
  .fontColor($r('app.color.muted')).fontSize(13).lineHeight(20)
}

@Component
export struct Inbox {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  private owner: Account | undefined = undefined
  @State rows: InboxRow[] = []
  @State busy: boolean = false
  @State error: string = ''
  @State tab: string = '全部'
  @State unread: boolean = false
  @State limit: number = 25
  @State detail: string = ''
  @State sheet: boolean = false
  @State settings: boolean = false
  @State targeting: boolean = false

  aboutToAppear(): void {
    this.owner = this.s.account
    this.settings = this.page !== '消息中心'
    this.refresh()
  }

  aboutToDisappear(): void {
    this.owner = undefined
    this.sheet = false
    this.rows = []
  }

  private active(): boolean {
    return !!this.owner && this.owner === this.s.account && this.s.signedIn
  }

  private async refresh(requests: Change[] = [], openKey: string = ''): Promise<void> {
    if (this.busy || !this.active()) return
    this.busy = true
    this.error = ''
    const owner = this.owner
    const current = (): boolean => this.active() && this.owner === owner
    try {
      const state = await syncInbox(requests,
        (path: string, method: string, body: string) => this.s.api(path, method, body), current, messageKey)
      if (!current()) return
      this.rows = state.rows
      this.targeting = state.targeting
      if (openKey) {
        this.detail = openKey
        this.sheet = true
      }
      if (this.sheet && !this.rows.some((m: InboxRow) => m.key === this.detail)) {
        this.sheet = false
        this.s.notify('此消息已删除、撤回或过期')
      }
    } catch (e) {
      if (!current()) return
      this.sheet = false
      this.rows = []
      const status = (e as Error).message
      this.error = status === 'HTTP 401' ? '登录已失效，请重新登录' :
        status === 'HTTP 403' ? '此账号暂时无法查看消息' :
          requests.length ? '操作结果尚未确认，请刷新核对。' : '暂时无法读取消息，请稍后重试。'
    } finally {
      if (current()) this.busy = false
    }
  }

  private confirmChange(title: string, message: string, rows: InboxRow[], action: string): void {
    const owner = this.owner
    this.getUIContext().showAlertDialog({
      title: title,
      message: message,
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '确认', action: () => {
        if (owner === this.owner && this.active()) this.refresh(changes(rows, action))
      } }
    })
  }

  private remove(rows: InboxRow[]): void {
    this.confirmChange('删除 ' + rows.length + ' 条消息？', '其他设备也会移除这些消息。原始业务内容会保留。', rows, 'delete')
  }

  @Builder
  chip(label: string, selected: boolean, action: () => void) {
    Text(label).fontColor(selected ? Color.White : $r('app.color.teal')).fontSize(14)
      .padding({ left: 13, right: 13, top: 9, bottom: 9 }).borderRadius(20)
      .backgroundColor(selected ? '#005E70' : $r('app.color.foam')).enabled(!this.busy).onClick(action)
  }

  @Builder
  settingsPanel() {
    Column({ space: 14 }) {
      Text('按学籍接收定向通知').fontColor($r('app.color.ink')).fontSize(18).fontWeight(FontWeight.Bold)
      Text('使用已授权的学校、学院、年级和专业匹配通知。关闭后仍可收到全体公告和指定账号通知。').inboxCaption()
      Text('管理员可查看通知送达和阅读回执时间。').inboxCaption()
      this.chip(this.targeting ? '已开启 · 点击关闭' : '已关闭 · 点击开启', this.targeting, () => {
        this.confirmChange(this.targeting ? '关闭定向通知？' : '开启定向通知？',
          this.targeting ? '停止按已授权的学籍信息匹配通知。' : '允许平台根据已授权的学籍信息匹配通知。',
          [], this.targeting ? 'targeting-off' : 'targeting-on')
      })
    }.padding(18).width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
      .alignItems(HorizontalAlign.Start)
  }

  @Builder
  meta(item: InboxRow) {
    Row({ space: 7 }) {
      if (!item.read) {
        Circle().width(8).height(8).fill($r('app.color.teal')).accessibilityText('未读')
      }
      Text(item.label).fontColor(item.read ? $r('app.color.muted') : $r('app.color.teal')).fontSize(13).layoutWeight(1)
      if (item.favorite) {
        Image($r('app.media.mint_star')).width(16).height(16).accessibilityText('已收藏')
      }
      Text(messageTime(item.created)).inboxCaption()
    }.width('100%')
  }

  @Builder
  detailPanel() {
    Scroll() {
      Column({ space: 18 }) {
        Text('消息详情').fontColor($r('app.color.ink')).fontSize(18).fontWeight(FontWeight.Bold)
        if (this.active()) {
          ForEach(this.rows.filter((m: InboxRow) => m.key === this.detail), (item: InboxRow) => {
            this.meta(item)
            Text(item.title).fontColor($r('app.color.ink')).fontSize(23).fontWeight(FontWeight.Bold)
            if (item.admin) {
              Text(item.receipt ? '已发送阅读回执' : '发送回执后，管理员可查看送达及阅读时间。').inboxCaption()
            }
            Divider().color($r('app.color.rule'))
            Text(item.body).fontSize(16).lineHeight(27).fontColor($r('app.color.ink'))
            if (item.admin && !item.receipt) {
              this.chip(item.read ? '发送阅读回执' : '标为已读并发送回执', true,
                () => this.refresh(changes([item], 'read')))
            } else if (!item.read) {
              this.chip('标为已读', true, () => this.refresh(changes([item], 'read')))
            }
            Row({ space: 12 }) {
              this.chip(item.favorite ? '取消收藏' : '收藏', false,
                () => this.refresh(changes([item], item.favorite ? 'unfavorite' : 'favorite')))
              this.chip('删除', false, () => this.remove([item]))
            }
          })
        }
        if (this.busy) {
          LoadingProgress().width(28).height(28).color($r('app.color.teal'))
        }
      }.width('100%').alignItems(HorizontalAlign.Start).padding({ top: 22, bottom: 48, left: 22, right: 22 })
    }.width('100%').align(Alignment.Top)
  }

  @Builder
  messageList(list: InboxRow[], pending: InboxRow[]) {
    Scroll() {
      Row({ space: 7 }) {
        this.chip('未读 ' + pending.length, this.unread, () => { this.unread = !this.unread; this.limit = 25 })
        if (pending.length) {
          this.chip('全部已读', false, () => {
            this.confirmChange('标记 ' + pending.length + ' 条未读消息？',
              '当前筛选下的所有未读消息都会同步为已读，包含未展开的消息。不会发送管理员阅读回执。', pending, 'mark')
          })
        }
        if (list.length) {
          this.chip('清理当前列表', false, () => this.remove(list))
        }
      }
    }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
    Text('批量标记不发送回执。可在管理员通知详情里选择发送阅读回执。').inboxCaption()
    if (!list.length) {
      Column({ space: 10 }) {
        Image(icon('消息中心')).width(36).height(36)
        Text(this.unread ? '当前没有未读消息' : '暂无消息').inboxCaption()
      }.width('100%').padding(32)
    }
    ForEach(list.slice(0, this.limit), (item: InboxRow) => {
      Column({ space: 7 }) {
        this.meta(item)
        Text(item.title).fontColor($r('app.color.ink')).fontSize(17)
          .fontWeight(item.read ? FontWeight.Medium : FontWeight.Bold)
        if (item.body) {
          Text(item.body).inboxCaption().maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
        }
      }.width('100%').alignItems(HorizontalAlign.Start).padding(16).borderRadius(18)
        .backgroundColor($r('app.color.paper')).enabled(!this.busy)
        .onClick(() => this.refresh([], item.key))
    })
    if (list.length > this.limit) {
      this.chip('查看更多', false, () => this.limit += 25)
    }
  }

  build() {
    Column({ space: 12 }) {
      if (!this.active()) {
        this.chip('登录后查看', true, () => this.s.open('账号登录'))
      } else {
        Row({ space: 8 }) {
          Text(this.settings ? '通知设置' : this.busy || this.error ? '消息列表' :
            '未读 ' + this.rows.filter((m: InboxRow) => !m.read).length)
            .fontColor($r('app.color.ink')).fontSize(18).fontWeight(FontWeight.Bold).layoutWeight(1)
          this.chip('刷新', false, () => this.refresh())
          this.chip(this.settings ? '消息列表' : '通知设置', false, () => this.settings = !this.settings)
        }.width('100%')
        if (this.busy) {
          LoadingProgress().width(32).height(32).color($r('app.color.teal'))
        } else if (this.error) {
          Text(this.error).inboxCaption()
        } else if (this.settings) {
          this.settingsPanel()
        } else {
          Scroll() {
            Row({ space: 7 }) {
              ForEach(['全部', '互动', '系统', '收藏'], (name: string) => {
                this.chip(name, this.tab === name, () => { this.tab = name; this.limit = 25 })
              })
            }
          }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
          this.messageList(filtered(this.rows, this.tab, this.unread), filtered(this.rows, this.tab, true))
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
      .bindSheet(this.sheet, this.detailPanel(), {
        backgroundColor: $r('app.color.paper'),
        onDisappear: () => { this.sheet = false; this.detail = '' }
      })
  }
}
