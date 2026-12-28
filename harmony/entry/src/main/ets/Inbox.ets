import { Session, icon } from './Session'
import { Account } from './Account'
import { usage } from './StatsUsage'
import { InboxRow, Change, changes, filtered, inboxTabs, noticeTarget, messageCategory } from './InboxModel'
import { refreshInbox, inboxRows, localAction, checkLocal } from './InboxService'
import { InboxSettings } from './InboxSettings'

function messageTime(created: number): string {
  const date = new Date(created)
  return new Date(created - date.getTimezoneOffset()*60000).toISOString().slice(5,16).replace('T',' ')
}

@Extend(Text)
function inboxCaption() {
  .fontColor($r('app.color.muted')).fontSize(13).lineHeight(20)
}

@Component
export struct Inbox {
  @ObjectLink s: Session
  page: string = ''
  private owner?: Account
  private timer: number = -1
  private version: number = -1
  @State rows: InboxRow[] = []
  @State busy: boolean = false
  @State problem: string = ''
  @State tab: string = '全部'
  @State unread: boolean = false
  @State detail: string = ''
  @State settings: boolean = false
  @State targeting: boolean = false
  @State ready: boolean = false
  @State selected: string[] = []

  aboutToAppear():void {
    this.owner = this.s.account
    this.settings = this.page !== '消息中心'
    if (!this.active()) return
    checkLocal(this.s)
    this.reload()
    this.refresh([],true)
    this.timer = setInterval(() => {
      if (this.active() && !this.busy && this.version !== this.s.inboxEpoch) this.reload()
    },1500)
  }

  aboutToDisappear():void {
    this.owner = undefined
    this.rows = []
    clearInterval(this.timer)
  }

  private active():boolean {
    return !!this.owner && this.owner === this.s.account && this.s.signedIn && !this.s.demo && this.owner.expiresAt*1000 > Date.now()
  }

  private back():boolean {
    if (this.settings && this.page === '消息中心') this.settings = false
    else if (this.detail) this.detail = ''
    else if (this.selected.length) this.selected = []
    else return false
    return true
  }

  private reload():void {
    try {
      this.version = this.s.inboxEpoch
      this.rows = inboxRows(this.s,this.ready)
      this.selected = this.selected.filter((key:string) => this.rows.some((m:InboxRow) => m.key === key))
    } catch { this.rows = []; this.problem = '本机消息暂时无法读取' }
  }

  private async refresh(requests:Change[]=[],full:boolean=false):Promise<void> {
    if (this.busy || !this.active()) return
    this.busy = true
    this.problem = ''
    const owner = this.owner
    try {
      const target = await refreshInbox(this.s,requests,full)
      if (!this.active() || this.owner !== owner) return
      this.targeting = target
      this.ready = true
    } catch (e) {
      if (!this.active() || this.owner !== owner) return
      this.ready = false
      const message = (e as Error).message
      this.problem = message === 'HTTP 401' ? '登录已失效，请重新登录' :
        message === 'HTTP 403' ? '此账号暂时无法查看消息' :
        requests.length ? '操作结果尚未确认，请联网刷新核对。' : '部分消息尚未更新，联网后可重试。'
    } finally {
      if (this.active() && this.owner === owner) {
        this.busy = false
        this.reload()
      }
    }
  }

  private visible():InboxRow[] {
    if (!this.active()) return []
    return filtered(this.rows,this.tab,this.unread).filter((m:InboxRow) =>
      (this.s.school || (messageCategory(m.type) !== '教务' && !m.id.startsWith('article:') && !m.id.startsWith('conflict:'))) &&
      !(this.s.gradesHidden && m.type === 'grade'))
  }

  private current():InboxRow[] {
    if (!this.active()) return []
    return this.rows.filter((m:InboxRow) => m.key === this.detail && !(this.s.gradesHidden && m.type === 'grade') &&
      (this.s.school || (messageCategory(m.type) !== '教务' && !m.id.startsWith('article:') && !m.id.startsWith('conflict:'))))
  }

  private toggle(key:string):void {
    this.selected = this.selected.includes(key) ? this.selected.filter((v:string) => v !== key) : this.selected.concat([key])
  }

  private openRow(row:InboxRow):void {
    if (this.selected.length) { this.toggle(row.key); return }
    this.detail = row.key
    if (!row.read || row.admin && !row.receipt) this.act([row],'read')
  }

  private act(rows:InboxRow[],action:string):void {
    if (this.busy || !this.active() || !rows.length) return
    const requests = changes(rows,action)
    if (!localAction(this.s,rows,action)) { this.problem = '本机消息保存失败，请重试'; return }
    this.selected = []
    if (action === 'delete') this.detail = ''
    this.reload()
    if (requests.length) this.refresh(requests)
  }

  private remove(rows:InboxRow[]):void {
    if (!rows.length) return
    this.getUIContext().showAlertDialog({title:'删除 '+rows.length+' 条消息？',
      message:'原始内容和个人计划会保留。已同步的消息也会从其他设备移除。',
      primaryButton:{value:'取消',action:() => {}},
      secondaryButton:{value:'删除',action:() => this.act(rows,'delete')}})
  }

  @Builder
  action(label:string,run:()=>void) {
    Text(label).fontSize(14).fontColor($r('app.color.teal')).fontWeight(FontWeight.Medium)
      .padding(9).constraintSize({minHeight:42}).onClick(run)
  }

  @Builder
  chip(label:string,value:boolean,run:()=>void) {
    Text(label).fontSize(14).fontWeight(value ? FontWeight.Bold : FontWeight.Medium)
      .fontColor(value ? $r('app.color.teal') : $r('app.color.ink')).borderRadius(12)
      .padding({left:14,right:14,top:9,bottom:9})
      .backgroundColor(value ? $r('app.color.foam') : $r('app.color.paper')).onClick(run)
  }

  @Builder
  titleBar() {
    Stack() {
      Text(this.settings ? '消息通知' : this.detail ? '消息详情' : '消息中心').fontSize(19)
        .fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Row() {
        Image($r('app.media.mint_chevron_left')).width(40).height(40).padding(9).borderRadius(20)
          .backgroundColor($r('app.color.paper')).accessibilityText('返回').onClick(() => { if (!this.back()) this.s.nav.pop() })
        Blank()
        if (!this.detail && !this.settings && this.active()) {
          this.action('刷新',() => { checkLocal(this.s); this.refresh([],true) })
          Image($r('app.media.mint_settings')).width(40).height(40).padding(9).borderRadius(20)
            .backgroundColor($r('app.color.paper')).accessibilityText('通知设置').onClick(() => this.settings = true)
        }
      }.width('100%')
    }.width('100%').height(56)
  }

  @Builder
  detailView() {
    Scroll() {
      Column({space:12}) {
        if (!this.current().length) {
          Text('消息已撤回、过期或暂不可用。').inboxCaption().padding(18)
        }
        ForEach(this.current(),(m:InboxRow) => {
          Column({space:12}) {
            Text(m.label+'  ·  '+messageTime(m.created)).fontColor($r('app.color.teal')).fontSize(13)
            Text(m.title).fontSize(23).fontWeight(FontWeight.Bold).lineHeight(31).fontColor($r('app.color.ink'))
            if (m.admin) {
              Text('管理员可查看本通知的送达和阅读时间。').inboxCaption()
            }
            if (m.body.trim()) {
              Divider().color($r('app.color.rule'))
              Text(m.body).fontSize(16).lineHeight(27).fontColor($r('app.color.ink')).copyOption(CopyOptions.InApp)
            }
          }.padding(18).alignItems(HorizontalAlign.Start).width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
          if (noticeTarget(m).page) {
            Button('打开 '+noticeTarget(m).page).width('100%').backgroundColor('#005E70')
              .onClick(() => { const dest = noticeTarget(m); this.s.open(dest.page,dest.param) })
          }
          Row() {
            this.action(m.favorite ? '取消收藏' : '收藏',() => this.act([m],m.favorite ? 'unfavorite' : 'favorite'))
            Blank()
            this.action('删除',() => this.remove([m]))
          }.enabled(!this.busy).width('100%')
        })
      }.alignItems(HorizontalAlign.Start).width('100%')
    }.width('100%').layoutWeight(1).align(Alignment.Top)
  }

  @Builder
  list(items:InboxRow[]) {
    Scroll() {
      Row({space:8}) {
        ForEach(inboxTabs,(t:string) => {
          this.chip(t,this.tab === t,() => { this.tab = t; this.selected = [] })
        })
      }
    }.width('100%').scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).align(Alignment.Start)
    Scroll() {
      Row({space:6}) {
        if (!this.selected.length) {
          this.chip('只看未读',this.unread,() => this.unread = !this.unread)
          this.action('全部已读',() => this.act(items.filter((m:InboxRow) => !m.read),'mark'))
          this.action('清理当前列表',() => this.remove(items))
        } else {
          this.action('取消 '+this.selected.length,() => this.selected = [])
          this.action('全选',() => this.selected = items.map((m:InboxRow) => m.key))
          this.action('已读',() => this.act(items.filter((m:InboxRow) => this.selected.includes(m.key)),'mark'))
          this.action('删除',() => this.remove(items.filter((m:InboxRow) => this.selected.includes(m.key))))
        }
      }
    }.enabled(!this.busy).width('100%').scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).align(Alignment.Start)
    Text('长按多选。管理员可查看所发通知的送达及首次打开时间。批量标记已读不会发送阅读回执。').inboxCaption()
    List({space:10}) {
      if (!items.length && !this.busy) {
        ListItem() {
          Column({space:12}) {
            Image(this.tab === '收藏' ? $r('app.media.mint_star') : icon('消息中心')).width(32).height(32)
            Text(this.unread ? '当前没有未读消息' : '暂无消息').inboxCaption()
          }.width('100%').padding(48)
        }
      }
      ForEach(items,(m:InboxRow) => {
        ListItem() {
          Column({space:6}) {
            Row({space:7}) {
              if (this.selected.includes(m.key)) {
                Text('✓').fontColor($r('app.color.teal')).accessibilityText('已选择')
              } else if (!m.read) {
                Circle().width(8).height(8).fill($r('app.color.teal')).accessibilityText('未读')
              }
              Text(m.label).fontColor(m.read ? $r('app.color.muted') : $r('app.color.teal')).fontSize(13).layoutWeight(1)
              if (m.favorite) {
                Image($r('app.media.mint_star')).width(16).height(16).accessibilityText('已收藏')
              }
              Text(messageTime(m.created)).inboxCaption()
            }.width('100%')
            Text(m.title).fontSize(17).fontWeight(m.read ? FontWeight.Medium : FontWeight.Bold).fontColor($r('app.color.ink'))
            if (m.body.trim()) {
              Text(m.body).fontColor($r('app.color.muted')).fontSize(14).maxLines(2).textOverflow({overflow:TextOverflow.Ellipsis})
            }
          }.width('100%').padding(16).borderRadius(18).alignItems(HorizontalAlign.Start)
            .backgroundColor(this.selected.includes(m.key) ? $r('app.color.foam') : $r('app.color.paper'))
            .gesture(GestureGroup(GestureMode.Exclusive,LongPressGesture().onAction(() => this.toggle(m.key)),
              TapGesture().onAction(() => this.openRow(m))))
        }
      })
    }.layoutWeight(1).width('100%').enabled(!this.busy)
  }

  build() {
    NavDestination() {
      Column({space:8}) {
        this.titleBar()
        if (!this.active()) {
          Column({space:18}) {
            Image(icon('消息中心')).width(68).height(68).padding(19).backgroundColor($r('app.color.foam')).borderRadius(34)
            Text('登录后使用消息中心和通知设置。').inboxCaption()
            Button('登录后查看').backgroundColor('#005E70').onClick(() => this.s.open('账号登录'))
          }.layoutWeight(1).width('100%').justifyContent(FlexAlign.Center)
        } else {
          if (this.busy) {
            Progress({value:0,type:ProgressType.Linear}).width('100%').height(3).style({enableScanEffect:true})
          }
          if (this.problem) {
            Row() {
              Text(this.problem).inboxCaption().layoutWeight(1)
              this.action('重试',() => this.refresh([],true))
            }.width('100%')
          }
          if (this.settings) {
            InboxSettings({s:this.s,ready:this.ready && !this.busy,targeting:this.targeting,
              target:() => this.refresh(changes([],this.targeting ? 'targeting-off' : 'targeting-on'))})
          } else if (this.detail) {
            this.detailView()
          } else {
            this.list(this.visible())
          }
        }
      }.width('100%').height('100%').constraintSize({maxWidth:660}).alignItems(HorizontalAlign.Start)
        .padding({left:16,right:16,bottom:8})
    }.onShown(() => usage.page(this.page)).hideTitleBar(true).backgroundColor($r('app.color.canvas'))
      .onBackPressed(() => this.back())
  }
}
