import { HomeAdvice, homeAdvice, dismissedAdvice } from './FollowData'
import { messageKey } from './ContentKey'
import { common, ConfigurationConstant } from '@kit.AbilityKit'
import { curves } from '@kit.ArkUI'
import { HomeSummary } from './HomeSummary'
import { pressCurve } from './MintMotion'
import { homeName, homeTarget, homeLibrary, homeRowsForDay, displayRows, flattenHome, courseFocus, splitHome, placeHome, nearestCard, CardRect, homeDropZone, DropZone } from './HomeLayout'
import { setHomeHidden } from './Important'
import { visibleHighlights, Highlight } from './HomeLayout'
import { Clock, remaining } from './FocusLogic'
import { HomeFrog } from './Frog'
import { Session, frogs, icon, toggle } from './Session'
import { timetable } from './Preview'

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

  @Prop @Watch('resume') revision:string = ''
  @State note:HomeAdvice | undefined = undefined
  @State focused:boolean = false
  @State undoKey:string = ''
  private undoTimer:number = -1
  private identity:number = -1
  @State compact:boolean = false
  @State pressed:string = ''
  @State completing:string = ''
  @State fading:boolean = false
  @State draft:string[] = []
  @State small:string[] = []
  @State links:string[] = []
  @State choosing:boolean = false
  @State selected:string = ''
  @State moving:string = ''
  @State hover:string = ''
  @State zone:DropZone = 'move'
  @State heights:Record<string,number> = {}
  private held:string = ''
  @State dx:number = 0
  @State dy:number = 0
  private finishTimer:number = -1
  private edgeTimer:number = -1
  private scroll:Scroller = new Scroller()
  private bounds:Record<string,CardRect> = {}
  private viewport:number = 0
  private top:number = 0
  private grabX:number = 0
  private grabY:number = 0
  private fingerX:number = 0
  private fingerY:number = 0

  private fontScale():number {
    return Math.max(1,(this.getUIContext().getHostContext() as common.UIAbilityContext)?.config.fontSizeScale ?? 1)
  }

  private touch(event:TouchEvent,key:string):void {
    this.pressed = event.type === TouchType.Down && this.s.motion && !this.s.homeEditing ? key : ''
  }

  private scaleOf(key:string):number {
    return this.pressed === key ? 0.975 : this.moving === key ? 0.94 : 1
  }

  aboutToAppear(): void {
    this.resume()
    this.timer = setInterval(() => this.resume(),30000)
  }

  private resume():void {
    if (this.identity !== this.s.identityRevision) {
      this.identity = this.s.identityRevision
      this.undoKey = ''
      this.completing = ''
      this.fading = false
      this.taskSnapshot = []
      clearTimeout(this.finishTimer)
      clearTimeout(this.undoTimer)
      this.stopDrag(false)
    }
    try {
      const timer = this.s.readLocal('focusTimer')
      const clock = timer ? JSON.parse(timer) as Clock : new Clock()
      this.focused = clock.phase === 0 && clock.status === 'run' && remaining(clock,Date.now()) > 0
    } catch { this.focused = false }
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
    try {
      this.note = this.s.layout.includes('奶蛙') ? homeAdvice(this.s,Date.now(),messageKey) : undefined
    } catch { this.note = undefined }
  }

  aboutToDisappear(): void {
    clearInterval(this.timer)
    clearTimeout(this.undoTimer)
    clearTimeout(this.finishTimer)
    clearInterval(this.edgeTimer)
  }

  dateLabel(): string {
    return (this.now.getUTCMonth() + 1) + '月' + this.now.getUTCDate() + '日 星期' +
      '日一二三四五六'.charAt(this.now.getUTCDay()) +
      (this.s.school && this.s.scheduleReady && this.s.weekNumber > 0 ? ' · 第'+this.s.weekNumber+'周' : '') +
      (this.s.demo ? ' · 离线演示' : '')
  }

  @Builder
  headerAction(image: Resource, label: string, page: string) {
    Image(image).width(40).height(40).padding(10).borderRadius(20).backgroundColor($r('app.color.paper'))
      .scale({x:this.scaleOf(page),y:this.scaleOf(page)}).animation(this.s.motion ? pressCurve(this.pressed === page) : undefined)
      .onTouch((e:TouchEvent) => this.touch(e,page)).accessibilityText(label).onClick(() => this.s.open(page))
  }

  @Builder
  header() {
    Row({ space: 8 }) {
      Column() {
        Text(this.dateLabel()).homeHint().fontSize(13).lineHeight(19).height(this.compact ? 0 : 23*this.fontScale()).opacity(this.compact ? 0 : 1).clip(true)
        Text('今天').homeTitle().fontSize(this.compact ? 20 : 31).lineHeight(this.compact ? 27 : 41)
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
    }.width('100%').padding({left:17,right:17,top:this.compact ? 5 : 11,bottom:this.compact ? 5 : 11})
      .backgroundColor($r('app.color.canvas')).onTouch(() => {})
  }

  lesson():string {
    if (this.s.demo) return timetable[0][0]
    if (!this.s.school || !this.s.scheduleReady) return ''
    return courseFocus(this.s.lessons,this.now.getUTCHours()*60+this.now.getUTCMinutes()).row
  }

  private badge():string {
    const label = this.s.demo || !this.s.school || !this.s.scheduleReady ? '今日课表' :
      courseFocus(this.s.lessons,this.now.getUTCHours()*60+this.now.getUTCMinutes()).badge
    return label+(this.s.offlineSchedule && this.s.school ? ' · 本机副本' : '')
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
      Text(label).homeHint().fontColor($r('app.color.ink')).lineHeight(21).layoutWeight(1)
    }.width(this.wide('今日课程') ? '78%' : '100%')
  }

  @Builder
  hero() {
    Stack() {
      Column({ space: 6 }) {
        Row({ space: 6 }) {
          Circle().width(7).height(7).fill('#85CED1')
          Text(this.badge()).homeTitle().fontSize(13).fontColor($r('app.color.teal'))
        }
        Text(this.courseTitle()).homeTitle().fontSize(this.wide('今日课程') ? 24 : 19).fontColor($r('app.color.ink')).maxLines(2)
          .textOverflow({ overflow: TextOverflow.Ellipsis }).width(this.wide('今日课程') ? '78%' : '100%')
        if (this.lesson()) {
          this.lessonLine($r('app.media.mint_clock_3'), this.lessonInfo()[0])
          if (this.lessonInfo()[1]) {
            this.lessonLine($r('app.media.mint_map_pin'), this.lessonInfo()[1])
          }
        } else {
          this.lessonLine(icon('课程表'), '查看周课表  ›')
        }
      }.alignItems(HorizontalAlign.Start).justifyContent(FlexAlign.Center).width('100%')
        .constraintSize({ minHeight: this.wide('今日课程') ? 148 : 128 }).padding(this.wide('今日课程') ? 17 : 13)
        .linearGradient({angle:90,colors:this.coast(this.wide('今日课程'))})
    }.width('100%').backgroundImage($r('app.media.mint_coast')).backgroundImageSize(ImageSize.Cover)
      .backgroundImagePosition(Alignment.End).clip(true).borderRadius(20)
      .onClick(() => this.open('课程表'))
  }

  private previewEpoch:number = -1
  private previewMinute:number = -1
  private previewRows:string[] = []

  // 同一帧的卡片宽度、徽标和待办预览共用一次排序。
  private upcoming():string[] {
    if (this.s.demo) return this.s.nextTasks()
    const minute = Math.floor(this.now.getTime()/60000)
    if (this.previewEpoch !== this.s.taskEpoch || this.previewMinute !== minute) {
      this.previewRows = this.s.nextTasks()
      this.previewEpoch = this.s.taskEpoch
      this.previewMinute = minute
    }
    return this.previewRows
  }

  pending(): number {
    return this.upcoming().length
  }

  private coast(wide:boolean):Array<[string,number]> {
    const dark = (this.getUIContext().getHostContext() as common.UIAbilityContext)?.config.colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK
    return dark ? [['#164650',0],['#EB164650',0.53],[wide ? '#60164650' : '#B3164650',1]] :
      [['#D9F4F5',0],['#EBD9F4F5',0.53],[wide ? '#05D9F4F5' : '#B3D9F4F5',1]]
  }

  private rows():string[][] {
    if (this.s.homeEditing) return displayRows(this.draft,this.small,this.split,false)
    const available = this.s.layout.filter((k:string) =>
      k === '重要事情' && !this.s.demo ? this.highlights().length > 0 :
        (k !== '重要事情' && k !== 'AI 日报') || this.s.rows(k).length > 0)
    const count = !this.s.demo && this.s.school && this.s.scheduleReady ? this.s.lessons.length : -1
    const empty = !this.completing && this.pending() === 0 && !this.s.rows('目标与规划').length
    return homeRowsForDay(available,this.s.small,this.split,empty,count,!!this.note,this.s.manualHome)
  }

  private wide(k:string):boolean {
    return !this.rows().some((row:string[]) => row.length === 2 && row.includes(k))
  }

  private featured(k:string):boolean {
    return !this.s.homeEditing && (k === '待办清单' || k === '重要事情' || (k === '奶蛙' && !!this.note)) && this.rows()[0]?.[0] === k
  }

  private open(name:string,param:string=''):void {
    if (!this.s.homeEditing) this.s.open(name,param)
  }

  private taskSnapshot:string[] = []

  private complete(row:string):void {
    if (this.completing || this.s.homeEditing || this.s.done.includes(row)) return
    this.taskSnapshot = this.upcoming().slice(0,3)
    const epoch = this.s.taskEpoch
    this.s.check(row)
    if (!this.s.motion || (!this.s.demo && epoch === this.s.taskEpoch)) return
    this.completing = row
    this.finishTimer = setTimeout(() => {
      this.getUIContext().animateTo({duration:210,curve:Curve.EaseInOut},() => this.fading = true)
      this.finishTimer = setTimeout(() => { this.completing = ''; this.fading = false; this.taskSnapshot = [] },210)
    },210)
  }

  @Builder
  tasks() {
    Row({space:6}) {
      Text('接下来').homeTitle().fontSize(this.wide('待办清单') ? 18 : 15)
      Text(this.pending().toString()).fontSize(12).fontColor($r('app.color.teal'))
        .padding({left:6,right:6,top:2,bottom:2}).backgroundColor($r('app.color.foam')).borderRadius(12)
      if (this.wide('待办清单')) { Image($r('app.media.mint_chevron_right')).width(14).height(14) }
      Blank()
      Image($r('app.media.mint_plus')).width(32).height(32).padding(6).borderRadius(16)
        .backgroundColor($r('app.color.foam')).accessibilityText('添加待办')
        .onClick(() => this.open('添加待办','待办清单'))
    }.width('100%').constraintSize({minHeight:42}).onClick(() => this.open('待办清单'))
    if (this.pending() === 0 && !this.completing) {
      Text('暂时没有可做事项').homeHint().padding({top:13,bottom:13}).onClick(() => this.open('待办清单'))
    } else {
      ForEach((this.completing ? this.taskSnapshot : this.upcoming()).slice(0,this.wide('待办清单') ? 3 : 1),(row:string) => {
        Row({space:6}) {
          Checkbox().select(this.completing === row).selectedColor('#007786')
            .enabled(!this.completing && !this.s.homeEditing)
            .onChange((checked:boolean) => { if (checked) this.complete(row) })
          Text(row.split('|')[0]).fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1).maxLines(2)
            .decoration({type:this.completing === row ? TextDecorationType.LineThrough : TextDecorationType.None})
          if (this.wide('待办清单')) {
            Text(row.split('|')[1] ?? '').homeHint().fontSize(13).constraintSize({maxWidth:'40%'})
          }
        }.width('100%').height(this.completing === row && this.fading ? 0 : 46).clip(true)
          .opacity(this.completing === row && this.fading ? 0 : 1)
          .onClick(() => { if (!this.completing) this.open('内容详情','待办清单|'+row) })
      },(row:string) => row)
    }
  }

  private ignoreAdvice():void {
    const note = this.note
    if (!note || this.s.homeEditing || this.identity !== this.s.identityRevision) return
    try {
      const hidden = JSON.parse(this.s.readLocal(dismissedAdvice) || '[]') as string[]
      if (this.s.saveLocal(dismissedAdvice,JSON.stringify(hidden.concat([note.key]).slice(-500)))) this.resume()
    } catch { this.s.notify('无法保存本次选择') }
  }

  private showAdvice():void {
    const note = this.note
    if (!note || this.s.homeEditing) return
    this.getUIContext().showAlertDialog({
      title:note.title,message:note.reason+'\n'+note.detail,
      primaryButton:{value:'继续追问',action:() => {
        if (this.identity !== this.s.identityRevision) return
        this.resume()
        if (this.note?.key === note.key) this.open('继续追问',note.key)
      }},
      secondaryButton:{value:'查看'+note.page,action:() => {
        if (this.identity !== this.s.identityRevision) return
        this.resume()
        if (this.note?.key === note.key) this.open(note.page)
      }}
    })
  }

  @Builder
  suggestion() {
    Column({space:7}) {
      Row({space:8}) {
        HomeFrog({value:this.s.frog,moving:this.s.motion && !this.focused && !this.s.homeEditing})
          .accessibilityText('奶蛙工作台').onClick(() => this.open('奶蛙工作台'))
        Text('奶蛙建议').homeTitle().layoutWeight(1)
        if (this.wide('奶蛙')) {
          Button('AI 对话').fontSize(14).backgroundColor($r('app.color.teal')).onClick(() => this.open('聊一聊'))
        }
      }.width('100%')
      Text(this.note?.title ?? '').homeTitle().fontSize(17).fontColor($r('app.color.teal')).maxLines(2)
      Text(this.note?.reason ?? '').homeHint().maxLines(3)
      if (this.wide('奶蛙')) {
        Text(this.note?.detail ?? '').homeHint()
        Row() {
          if (this.note?.page === '考试安排') {
            Button('安排复习').fontSize(14).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
              .onClick(() => this.open('复习试排'))
          }
          Blank()
          Button('忽略此条').fontSize(14).backgroundColor(Color.Transparent).fontColor($r('app.color.teal'))
            .onClick(() => this.ignoreAdvice())
        }.width('100%')
      } else {
        Button('AI 对话').fontSize(14).backgroundColor($r('app.color.teal')).onClick(() => this.open('聊一聊'))
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(this.wide('奶蛙') ? 16 : 12)
      .linearGradient({angle:90,colors:this.featured('奶蛙') ? this.coast(this.wide('奶蛙')) :
        [[$r('app.color.paper'),0.5],[$r('app.color.foam'),1]]})
      .backgroundImage($r('app.media.mint_coast')).backgroundImageSize(ImageSize.Cover).borderRadius(20).clip(true)
      .onClick(() => this.showAdvice())
  }

  @Builder
  assistant() {
    Row({ space: 10 }) {
      if (this.s.demo) {
        Image(frogs[this.s.look]).width(49).height(49).accessibilityText('奶蛙装扮').onClick(() => this.open('奶蛙装扮'))
      } else {
        HomeFrog({value:this.s.frog,moving:this.s.motion && !this.focused && !this.s.homeEditing})
          .accessibilityText('奶蛙工作台').onClick(() => this.open('奶蛙工作台'))
      }
      Column({ space: 2 }) {
        Text('问问奶蛙').homeTitle().fontSize(17)
        Text('AI 对话  ›').homeHint().fontColor($r('app.color.teal')).fontSize(13)
      }.alignItems(HorizontalAlign.Start).layoutWeight(1)
      if (this.s.account && this.wide('奶蛙')) {
        Text('•••').fontSize(17).textAlign(TextAlign.Center).width(38).height(38).fontColor($r('app.color.muted'))
          .accessibilityText('管理关注与安排').bindMenu([
            {value:'管理关注',action:() => this.open('管理关注')},
            {value:'复习试排',action:() => this.open('复习试排')},
            {value:'查看安排',action:() => this.open('课程表')}
          ])
      }
    }.width('100%').padding({ left: 13, right: 16, top: 10, bottom: 10 }).borderRadius(20)
      .linearGradient({ angle: 90, colors: [[$r('app.color.paper'), 0.5], [$r('app.color.foam'), 1]] })
      .onClick(() => this.open('聊一聊'))
    if (!this.s.homeEditing && this.s.rows('活动日历').length) {
      Row({ space: 9 }) {
        Image(icon('活动日历')).width(20).height(20)
        Column({ space: 2 }) {
          Text((this.s.demo ? '活动预览 · ' : '活动推荐 · ') + this.summary('活动日历', 1))
            .homeHint().fontSize(13).maxLines(1).fontColor($r('app.color.teal'))
          Text(this.summary('活动日历', 0) || '查看校园活动').homeTitle().fontColor($r('app.color.teal'))
.maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        Image($r('app.media.mint_chevron_right')).width(14).height(14)
      }.width('100%').padding(13).backgroundColor($r('app.color.foam')).borderRadius(18).margin({ top: 6 })
        .onClick(() => {
          if (!this.s.demo && this.s.homeEvent) this.open('活动详情',this.s.homeEvent)
          else this.open('活动日历')
        })
    }
  }

  summary(title: string, index: number): string {
    return (this.s.rows(title)[0] ?? '').split('|')[index] ?? ''
}

  private linkList():string[] {
    return (this.s.homeEditing ? this.links : this.s.links).slice(0,this.wide('快捷入口') ? 4 : 1)
  }

  private steps():number[] {
    const match = this.summary('目标与规划',1).match(/(\d+)\s*\/\s*(\d+)/)
    return match ? [Number(match[1]),Number(match[2])] : [0,0]
  }

  private highlights():Highlight[] {
    return visibleHighlights(this.s.homeHighlights,this.s.homeHidden,this.s.school,this.s.gradesHidden,
      this.now.getTime()-28800000)
  }

  private dismiss(key:string,hide:boolean):void {
    if (this.s.homeEditing || !setHomeHidden(this.s,key,hide)) return
    clearTimeout(this.undoTimer)
    this.undoKey = hide ? key : ''
    if (hide) this.undoTimer = setTimeout(() => this.undoKey = '',5000)
  }

  private inspect(item:Highlight):void {
    if (this.s.homeEditing) return
    const identity = this.identity
    this.getUIContext().showAlertDialog({
      title:item.title,message:item.subtitle,
      primaryButton:{value:'返回列表',action:() => {}},
      secondaryButton:{value:item.page,action:() => {
        if (identity === this.s.identityRevision && this.highlights().some((m:Highlight) => m.key === item.key)) {
          this.open(item.page,item.param)
        }
      }}
    })
  }

  @Builder
  panel(k:string) {
    Row({space:6}) {
      Text(homeName(k)).homeTitle().fontSize(this.wide(k) ? 17 : 15).layoutWeight(1)
      if (k === '重要事情' && !this.s.demo) {
        Text((this.wide(k) ? '全部 ' : '') + this.highlights().length+' ›').fontSize(13).fontColor($r('app.color.teal'))
      } else { Image($r('app.media.mint_chevron_right')).width(16).height(16) }
    }.width('100%').constraintSize({minHeight:32})
    if (k === '目标与规划') {
      if (this.s.rows(k).length) {
        Row({space:10}) {
          if (this.steps()[1]) {
            Stack() {
              Progress({value:this.steps()[0],total:this.steps()[1],type:ProgressType.Ring})
                .width(46).height(46).color($r('app.color.teal')).backgroundColor($r('app.color.foam'))
                .style({strokeWidth:4,enableSmoothEffect:this.s.motion})
              Text(this.steps().join('/')).fontSize(12).fontColor($r('app.color.ink'))
            }
          }
          Text(this.summary(k,0)).fontColor($r('app.color.ink')).maxLines(2).layoutWeight(1)
        }.width('100%')
        if (this.s.rows(k).length > 1) { Text('全部 '+this.s.rows(k).length+' 个目标 ›').homeHint() }
      } else { Text('新建学习目标 ›').homeHint() }
    } else if (k === '重要事情' && !this.s.demo && this.highlights().length) {
      ForEach(this.highlights().slice(0,2),(item:Highlight) => {
        Row({space:8}) {
          Text('✓').fontColor($r('app.color.teal')).width(24).height(24).borderRadius(12).textAlign(TextAlign.Center)
            .border({width:1,color:$r('app.color.teal')}).accessibilityText('关闭事项 '+item.title)
            .onClick(() => this.dismiss(item.key,true))
          Column({space:3}) {
            Text(item.title).homeTitle().maxLines(2).textOverflow({overflow:TextOverflow.Ellipsis})
            Text(item.subtitle).homeHint()
          }.alignItems(HorizontalAlign.Start).layoutWeight(1).onClick(() => this.inspect(item))
        }.width('100%').constraintSize({minHeight:46})
      })
    } else if (k === '重要事情' || k === 'AI 日报') {
      if (this.s.rows(k).length) {
        Text(this.summary(k,0)).homeTitle().maxLines(2).textOverflow({overflow:TextOverflow.Ellipsis})
        Text(this.summary(k,1) || (k === 'AI 日报' ? '最新一期 · 未读' : '')).homeHint()
      } else { Text('有更新时显示').homeHint() }
    } else {
      HomeSummary({s:this.s,name:k,wide:this.wide(k),revision:this.version(k)})
    }
  }

  private version(k:string):string {
    const base = String(this.revision)+'/'+Math.floor(this.now.getTime()/60000)
    if (k === '考试倒计时') return base+'/'+this.s.schoolRevision+'/'+this.s.school
    if (k === '学习统计') return base+'/'+this.s.taskEpoch
    if (k === '消息中心' || k === '校园订阅') return base+'/'+this.s.inboxEpoch
    return base
  }

  @Builder
  card(k:string) {
    if (k === '今日课程') {
      this.hero()
    } else if (k === '奶蛙') {
      if (this.note) { this.suggestion() }
      else { this.assistant() }
    } else if (k === '快捷入口') {
      Row() {
        ForEach(this.linkList(),(link:string) => {
          Column({space:6}) {
            Image(icon(link)).width(24).height(24)
            Text(link).fontColor($r('app.color.ink')).fontSize(14).maxLines(2)
          }.layoutWeight(1).padding({top:12,bottom:12}).onClick(() => this.open(link))
        })
      }.width('100%').padding(8).borderRadius(20).backgroundColor($r('app.color.paper'))
    } else {
      Stack() {
        Column({space:k === '待办清单' ? 0 : 8}) {
          if (k === '待办清单') { this.tasks() }
          else { this.panel(k) }
        }.width('100%').alignItems(HorizontalAlign.Start)
          .constraintSize({minHeight:this.wide(k) ? 80 : 106})
          .padding({left:this.wide(k) ? 16 : 10,right:this.wide(k) ? 16 : 10,top:8,bottom:12})
          .linearGradient({angle:90,colors:this.featured(k) ? this.coast(this.wide(k)) :
            [[$r('app.color.paper'),0],[$r('app.color.paper'),1]]})
      }.width('100%').borderRadius(20).clip(true).backgroundImage($r('app.media.mint_coast'))
        .backgroundImageSize(ImageSize.Cover).backgroundImagePosition(Alignment.End).onClick(() => this.open(homeTarget(k)))
    }
  }
  private change(action:() => void):void {
    if (this.s.motion) this.getUIContext().animateTo({duration:230,curve:Curve.EaseOut},action)
    else action()
  }

  private start(k:string):void {
    this.pressed = ''
    if (!this.s.homeEditing) {
      this.draft = this.s.layout.slice()
      this.small = this.s.small.slice()
      this.links = this.s.links.slice()
      this.s.pulse()
      this.s.homeEditing = true
    }
    this.selected = k
  }

  private finish(save:boolean):void {
    this.stopDrag(false)
    if (save && !this.s.saveHome(this.draft,this.small,this.links)) return
    this.s.homePicker = false
    this.s.homeEditing = false
  }

  private add(k:string):void {
    if (k === '快捷入口') { this.choosing = true; return }
    this.change(() => {
      this.draft = this.draft.concat([k])
      this.selected = k
      this.s.homePicker = false
    })
  }

  private drag(k:string,e:GestureEvent):void {
    const finger = e.fingerList[0]
    const box = this.bounds[k]
    if (!this.s.homeEditing || !box || !finger) return
    this.fingerX = finger.globalX
    this.fingerY = finger.globalY
    if (!this.moving) {
      this.moving = k
      this.selected = k
      if (this.held !== k) {
        this.grabX = this.fingerX-box.x-e.offsetX
        this.grabY = this.fingerY-box.y-e.offsetY
      }
      this.edgeTimer = setInterval(() => {
        if (!this.s.homeEditing || !this.moving) { this.stopDrag(false); return }
        const y = this.fingerY-this.top
        if (y < 92 || y > this.viewport-92) {
          this.scroll.scrollBy(0,y < 92 ? -6 : 6)
          this.positionCard()
        }
      },16)
    }
    this.positionCard()
  }

  private positionCard():void {
    const box = this.bounds[this.moving]
    if (!box) return
    this.dx = this.fingerX-this.grabX-box.x
    this.dy = this.fingerY-this.grabY-box.y
    this.hover = nearestCard(this.draft,this.bounds,this.fingerX,this.fingerY)
    const target = this.bounds[this.hover]
    const zone = target ? homeDropZone(target,this.fingerX,this.fingerY,this.split) : 'move'
    const detach = (zone === 'before' || zone === 'after') && Math.abs(this.dy) > 24 && !this.wide(this.moving)
    this.zone = this.hover !== this.moving || detach ? zone : 'move'
  }

  private stopDrag(drop:boolean):void {
    clearInterval(this.edgeTimer)
    if (!this.moving) return
    this.change(() => {
      if (drop && this.s.homeEditing && this.hover && (this.moving !== this.hover || this.zone !== 'move')) {
        const next = placeHome(this.draft,this.small,this.moving,this.hover,this.zone)
        this.draft = next.order
        this.small = next.small
        this.s.pulse()
      }
      this.zone = 'move'
      this.moving = ''
      this.hover = ''
      this.dx = 0
      this.dy = 0
    })
  }

  private beginHold(event:GestureEvent):void {
    this.held = ''
    const finger = event.fingerList[0]
    if (!finger || this.s.homeEditing) return
    for (const id of flattenHome(this.rows())) {
      const rect = this.bounds[id]
      if (rect && finger.globalX >= rect.x && finger.globalX <= rect.x+rect.w &&
        finger.globalY >= rect.y && finger.globalY <= rect.y+rect.h) {
        this.held = id
        this.grabX = finger.globalX-rect.x
        this.grabY = finger.globalY-rect.y
        this.start(id)
        return
      }
    }
  }

  private resize(k:string,half:boolean):void {
    if (!this.s.homeEditing || !this.draft.includes(k) || this.small.includes(k) === half) return
    this.s.pulse()
    this.change(() => {
      this.selected = k
      this.small = toggle(this.small,k)
    })
  }

  private editHint():string {
    if (this.moving && this.hover && (this.hover !== this.moving || this.zone !== 'move')) {
      if (this.zone === 'left') return '松手放在左半幅'
      if (this.zone === 'right') return '松手放在右半幅'
      if (this.zone === 'before') return '松手在上方独占一行'
      if (this.zone === 'after') return '松手在下方独占一行'
      return '松手调整顺序'
    }
    if (!this.split) return '当前屏宽或字号下以单列显示'
    if (this.selected && this.small.includes(this.selected) && this.wide(this.selected)) {
      return '暂时铺满整行，再选一张半幅即可并排'
    }
    return '拖到卡片两侧并排，拖到上下边缘独占一行'
  }

  private heightFor(k:string,peer:string):number {
    return Math.max(this.heights[k] ?? 0,peer ? this.heights[peer] ?? 0 : 0)
  }

  @Builder
  editControls(k:string,peer:string) {
    Stack() {
      Row().width('100%').height('100%').borderRadius(20)
        .backgroundColor('#0A85CED1')
        .border({width:this.selected === k ? 2 : 1,color:this.selected === k ? $r('app.color.teal') : $r('app.color.muted')})
        .onClick(() => { this.selected = k })
        .gesture(PanGesture().onActionUpdate((e:GestureEvent) => this.drag(k,e))
          .onActionEnd(() => this.stopDrag(true)).onActionCancel(() => this.stopDrag(false)))
      if (this.hover === k && this.moving && this.moving !== k) {
        if (this.zone === 'before' || this.zone === 'after') {
          Row().height(5).width('100%').borderRadius(3).backgroundColor($r('app.color.teal'))
            .position({x:0,y:this.zone === 'before' ? 0 : this.heightFor(k,peer)-5}).hitTestBehavior(HitTestMode.None)
        } else {
          Row().height('100%').width(this.zone === 'move' ? '100%' : '50%')
            .position({x:this.zone === 'right' ? '50%' : 0,y:0}).borderRadius(18)
            .backgroundColor('#6685CED1').border({width:2,color:$r('app.color.teal')}).hitTestBehavior(HitTestMode.None)
        }
      }
      Button('−').fontSize(18).width(30).height(30).padding(0).backgroundColor($r('app.color.teal'))
        .accessibilityText('移除'+homeName(k)).position({x:0,y:0})
        .onClick(() => this.change(() => {
          this.draft = this.draft.filter((id:string) => id !== k)
          this.small = this.small.filter((id:string) => id !== k)
          if (k === '快捷入口') this.links = []
          this.selected = ''
        }))
      Button(this.small.includes(k) ? '↗ 横幅' : '↙ 半幅').fontSize(13).height(32).width(72).padding(0)
        .fontColor($r('app.color.paper')).backgroundColor($r('app.color.teal'))
        .accessibilityText('将'+homeName(k)+'改为'+(this.small.includes(k) ? '横幅' : '半幅'))
        .position({x:'100%',y:'100%'}).translate({x:-74,y:-34})
        .onClick(() => this.resize(k,!this.small.includes(k)))
        .gesture(PanGesture({direction:PanDirection.Horizontal,distance:8})
          .onActionEnd((e:GestureEvent) => {
            if (Math.abs(e.offsetX) >= 20) this.resize(k,e.offsetX < 0)
          }))
    }.width('100%').height(this.heightFor(k,peer))
  }

  @Builder
  tile(k:string,peer:string) {
    Column() {
      Stack() {
        Column() { this.card(k) }.width('100%')
          .onSizeChange((_,size) => {
            const height = Number(size.height ?? 0)
            if (height > 0 && this.heights[k] !== height) {
              const next:Record<string,number> = {}
              Object.keys(this.heights).forEach((id:string) => next[id] = this.heights[id])
              next[k] = height
              this.heights = next
            }
          })
          .hitTestBehavior(this.s.homeEditing ? HitTestMode.None : HitTestMode.Default)
        if (this.s.homeEditing && this.heights[k]) { this.editControls(k,peer) }
      }.width('100%').constraintSize({minHeight:peer ? this.heights[peer] ?? 0 : 0})
        .borderRadius(20).backgroundColor(k === '今日课程' || this.featured(k) ? $r('app.color.foam') : $r('app.color.paper'))
        .scale({x:this.scaleOf(k),y:this.scaleOf(k)})
        .opacity(this.moving === k ? 0.72 : 1)
        .animation(this.s.motion ? pressCurve(this.pressed === k) : undefined)
        .translate({x:this.moving === k ? this.dx : 0,y:this.moving === k ? this.dy : 0})
    }.layoutWeight(1).zIndex(this.moving === k ? 2 : 0)
      .onAreaChange((_:Area,r:Area) => {
        this.bounds[k] = {x:Number(r.globalPosition.x),y:Number(r.globalPosition.y),w:Number(r.width),h:Number(r.height)}
      })
      .onTouch((e:TouchEvent) => this.touch(e,k))
  }

  @Builder
  picker() {
    Stack({alignContent:Alignment.Bottom}) {
      Row().width('100%').height('100%').backgroundColor('#45000000').onClick(() => this.s.homePicker = false)
      Column({space:14}) {
        Row() {
          Text(this.choosing ? '选择快捷入口 · 最多 4 项' : '添加首页卡片').homeTitle().fontSize(18).layoutWeight(1)
          Button('取消').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent)
            .onClick(() => this.s.homePicker = false)
        }.width('100%')
        Scroll() {
          Flex({wrap:FlexWrap.Wrap}) {
            ForEach(this.choosing ? this.s.homeLinks() : homeLibrary.filter((name:string) => !this.draft.includes(name)),
              (name:string) => {
                Button((this.choosing && this.links.includes(name) ? '✓ ' : '＋ ')+(this.choosing ? name : homeName(name)))
                  .margin(4).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal')).fontSize(15)
                  .onClick(() => {
                    if (!this.choosing) this.add(name)
                    else if (this.links.includes(name) || this.links.length < 4) this.links = toggle(this.links,name)
                    else this.s.notify('最多选择 4 个入口')
                  })
              })
          }.width('100%')
        }.constraintSize({maxHeight:'60%'})
        if (this.choosing) {
          Button('添加快捷入口').enabled(this.links.length > 0).onClick(() => {
            this.draft = this.draft.concat(['快捷入口'])
            this.s.homePicker = false
          })
        }
      }.padding(18).backgroundColor($r('app.color.paper')).borderRadius(24).width('100%')
    }.width('100%').height('100%')
  }

  build() {
    Stack({alignContent:Alignment.Top}) {
      Scroll(this.scroll) {
        Column({space:12}) {
          if (!this.s.account && !this.s.demo && !this.s.homeEditing) {
            Button('教务处登录 · 无需注册').fontSize(15).width('100%').height(40)
              .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
              .onClick(() => this.open('教务处登录'))
          }
          if (this.undoKey && !this.s.homeEditing) {
            Button('已收起 1 条 · 撤销').fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
              .onClick(() => this.dismiss(this.undoKey,false))
          }
          Column({space:12}) {
            ForEach(this.rows(),(row:string[]) => {
              Row({space:12}) {
                this.tile(row[0],row[1] ?? '')
                if (row.length === 2) { this.tile(row[1],row[0]) }
              }.width('100%').zIndex(row.includes(this.moving) ? 1 : 0)
            },(row:string[]) => row.join('|'))
          }.width('100%').onAreaChange((_,area) => { this.split = splitHome(Number(area.width),this.fontScale()) })
            .parallelGesture(GestureGroup(GestureMode.Sequence,
              LongPressGesture({duration:450}).onAction((e:GestureEvent) => this.beginHold(e)),
              PanGesture().onActionUpdate((e:GestureEvent) => { if (this.held) this.drag(this.held,e) })
                .onActionEnd(() => { if (this.held) this.stopDrag(true); this.held = '' })
                .onActionCancel(() => { if (this.held) this.stopDrag(false); this.held = '' })
            ).onCancel(() => { if (this.held) this.stopDrag(false); this.held = '' }))
          if (this.rows().length === 0 && !this.s.homeEditing) {
            Button('＋ 添加首页卡片').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
              .onClick(() => { this.start(''); this.choosing = false; this.s.homePicker = true })
          }
        }.width('100%').constraintSize({maxWidth:640})
          .padding({left:18,right:18,top:96+42*(this.fontScale()-1),bottom:106*this.fontScale()})
      }.height('100%').width('100%').align(Alignment.Top).scrollBar(BarState.Off)
        .onAreaChange((_,r) => { this.viewport = Number(r.height); this.top = Number(r.globalPosition.y) })
        .onDidScroll(() => {
          const compact = (this.scroll.currentOffset()?.yOffset ?? 0) > 20
          if (compact !== this.compact) this.change(() => this.compact = compact)
        })
      if (this.s.homeEditing) {
        Row() {
          Column({space:3}) {
            Text('编辑首页').homeTitle().fontSize(21)
            Text(this.editHint()).homeHint().fontSize(12)
          }.alignItems(HorizontalAlign.Start).layoutWeight(1)
          Button('取消').backgroundColor(Color.Transparent).fontColor($r('app.color.teal')).onClick(() => this.finish(false))
        }.width('100%').padding({left:16,right:16,top:8,bottom:8}).backgroundColor($r('app.color.canvas'))
        Row({space:8}) {
          Button('＋ 添加卡片').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent)
            .enabled(this.draft.length < homeLibrary.length).onClick(() => { this.choosing = false; this.s.homePicker = true })
          Button('完成').backgroundColor($r('app.color.teal')).onClick(() => this.finish(true))
        }.padding(8).borderRadius(32).backgroundColor($r('app.color.paper')).shadow({radius:12,color:'#20386863'})
          .position({x:'50%',y:'100%'}).translate({x:'-50%',y:-80})
        if (this.s.homePicker) { this.picker() }
      } else {
        this.header()
      }
    }.width('100%').height('100%').constraintSize({maxWidth:640})
  }
}
