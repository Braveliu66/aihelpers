import { curves } from '@kit.ArkUI'
import { MintPage, pressCurve } from '../MintMotion'
import { Inbox } from '../Inbox'
import { refreshProfile } from '../ProfilePanel'
import { Campus } from '../Campus'
import { attachInbox, forgetSchoolInbox, checkLocal } from '../InboxService'
import { watchInbox } from '../BackgroundInbox'
import { ForegroundSync } from '../ForegroundSync'
import { TaskBoard } from '../TaskBoard'
import { Teams } from '../Teams'
import { usage } from '../StatsUsage'
import { Journal } from '../Journal'
import { sections } from '../AcademicData'
import { loadImportant } from '../Important'
import { common } from '@kit.AbilityKit'
import { loadGoals } from '../Goals'
import { loadDailyCard } from '../Daily'
import { loadEventCard } from '../EventService'
import { preferences, relationalStore } from '@kit.ArkData'
import { Home } from '../Home'
import { Features } from '../Features'
import { Mine } from '../Mine'
import { Academic, loadToday } from '../Academic'
import { Session, icon } from '../Session'
import { Detail } from '../Detail'

@Entry
@Component
struct Index {
  @State s: Session = new Session()
  @State tab: number = 0
  private tabs: string[] = ['首页', '功能', '我的']

  @StorageProp('appForeground') @Watch('visibilityChanged') foreground: boolean = true
  private planner?: relationalStore.RdbStore
  private sync: ForegroundSync = new ForegroundSync(this.s)
  private timer: number = -1

  private visibilityChanged(): void {
    if (this.foreground) this.sync.tick(Math.floor(Date.now()/1000))
    else this.sync.reset()
  }

  aboutToDisappear(): void {
    clearInterval(this.timer)
    this.sync.reset()
  }

  aboutToAppear(): void {
    const context = this.getUIContext()
    const host = context.getHostContext()
    this.s.notify = (message: string) => context.getPromptAction().showToast({ message: message })
    try {
      if (host) this.s.prefs = preferences.getPreferencesSync(host, { name: 'display' })
    } catch {
      this.s.notify('无法读取本机布局')
    }
    this.s.onTaskChange = () => checkLocal(this.s)
    this.s.onTaskEdit = () => { if (this.foreground) this.sync.edited() }
    this.s.onForgetSchool = () => { if (this.s.account) forgetSchoolInbox(this.s) }
    this.timer = setInterval(() => {
      if (this.foreground) this.sync.tick(Math.floor(Date.now()/1000))
    },1000)
    this.s.onIdentity = () => {
      this.sync.reset()
      this.s.backgroundChecking = false
      const owner = this.s.account
      if (this.planner) watchInbox(this.planner,owner).then((ok:boolean) => {
        if (this.s.account === owner) this.s.backgroundChecking = ok
      }).catch(() => {
        if (owner && this.s.account === owner) this.s.notify('系统暂未接受后台消息检查，打开应用后会继续同步。')
      })
      attachInbox(this.s)
      refreshProfile(this.s)
      usage.account(!this.s.demo && this.s.account ? this.s.account.username : '')
      loadGoals(this.s)
    }
    this.s.browseCampus = () => {
      if (!host) return
      const ability = host as common.UIAbilityContext
      ability.openLink('https://hitwh.space/').catch(() => this.s.notify('无法打开校园知识库'))
    }
    this.s.onLogin = () => { this.tab = 0 }
    this.s.refreshSchedule = (force:boolean = false) => {
      if (force) {
        // 同步结束前发出的旧读取不能覆盖新副本，已保存的离线资料继续可用。
        this.s.cache.schoolEpoch++
        this.s.schoolUpdate++
      } else if (this.s.layout.includes('重要事情')) loadImportant(this.s).catch(() => {})
      if (this.s.layout.includes('奶蛙')) loadEventCard(this.s).catch(() => {})
      if (this.s.layout.includes('AI 日报')) loadDailyCard(this.s).catch(() => {})
      const owner = this.s.account
      const revision = this.s.schoolRevision
      const update = this.s.schoolUpdate
      loadToday(this.s,force).then(async () => {
        if (!owner || owner !== this.s.account || revision !== this.s.schoolRevision || update !== this.s.schoolUpdate) return
        if (this.s.school && !this.s.offlineSchedule) await this.s.prepareSchool(force)
        if (force && owner === this.s.account && revision === this.s.schoolRevision &&
          this.s.layout.includes('重要事情')) loadImportant(this.s).catch(() => {})
      }).catch(() => this.s.notify('未能读取今日课程'))
    }
    if (host) {
      relationalStore.getRdbStore(host, { name: 'planner.db', encrypt: true, securityLevel: relationalStore.SecurityLevel.S3 })
        .then((store: relationalStore.RdbStore) => {
          this.planner = store
          this.s.attachStore(store)
          usage.attach(store)
        })
        .catch(() => this.s.notify('无法打开本机待办'))
        .finally(() => { this.s.restore() })
    } else {
      this.s.restore()
    }
  }

  @Builder
  destination(name: string, param: string) {
    if (!this.s.demo && ['消息中心','消息通知','通知设置'].includes(name)) {
      Inbox({s:this.s,page:name})
    } else if (!this.s.demo && name === '临时组队') {
      Teams({ s:this.s, param:param })
    } else if (!this.s.demo && ['校园资讯','校招信息','资讯正文'].includes(name)) {
      Campus({s:this.s,page:name,param:param})
    } else if (!this.s.demo && (name === '待办清单' || (name === '添加待办' && param === '待办清单') ||
      (name === '内容详情' && param.startsWith('待办清单|')))) {
      TaskBoard({ s: this.s, page: name, param: param })
    } else if (!this.s.demo && name === '每日复盘') {
      Journal({ s: this.s, page: name, param: param })
    } else if ((!this.s.demo && !!sections[name]) || (this.s.demo && !this.s.state && ['考试安排', '空闲教室'].includes(name))) {
      NavDestination() {
        Academic({ s: this.s, page: name, update: this.s.schoolUpdate })
      }.onShown(() => usage.page(name)).hideTitleBar(true).backgroundColor($r('app.color.canvas'))
    } else {
      NavDestination() {
        Detail({ s: this.s, page: name, param: param })
      }.onShown(() => usage.page(name)).title(name === '常用功能' ? '编辑常用功能' : (['教务处登录', '账号登录', '账号注册'].includes(name) && !this.s.demo ? '登录问小懂' : name)).backgroundColor($r('app.color.canvas'))
    }
  }

  onPageShow():void {
    if (this.tab === 0 && !this.s.busy) this.s.homeRevision++
  }

  onBackPress(): boolean {
    if (this.s.homePicker) { this.s.homePicker = false; return true }
    if (this.s.homeEditing) { this.s.homeEditing = false; return true }
    return false
  }

  @State pressed:number = -1
  private filled:Resource[] = [$r('app.media.mint_house_on'),$r('app.media.mint_grid_on'),$r('app.media.mint_user_on')]

  @Builder
  bar() {
    Stack({alignContent:Alignment.Start}) {
      Row().width('33.333%').height(54).borderRadius(28).backgroundColor($r('app.color.foam'))
        .translate({x:(100*this.tab)+'%'})
        .animation(this.s.motion ? {curve:curves.interpolatingSpring(0,1,460,32.6)} : undefined)
      Row() {
        ForEach(this.tabs,(name:string,i:number) => {
          Column({space:2}) {
            Image(this.tab === i ? this.filled[i] : icon(name)).width(23).height(23)
              .fillColor(this.tab === i ? $r('app.color.teal') : $r('app.color.ink'))
            Text(name).fontSize(12).fontWeight(this.tab === i ? FontWeight.Bold : FontWeight.Medium)
              .fontColor(this.tab === i ? $r('app.color.teal') : $r('app.color.ink'))
          }.layoutWeight(1).height(54).justifyContent(FlexAlign.Center).borderRadius(28)
            .scale({x:this.pressed === i ? 0.975 : 1,y:this.pressed === i ? 0.975 : 1})
            .animation(this.s.motion ? pressCurve(this.pressed === i) : undefined)
            .onTouch((event:TouchEvent) => { this.pressed = this.s.motion && event.type === TouchType.Down ? i : -1 })
            .accessibilityText(name+(this.tab === i ? '，已选中' : ''))
            .onClick(() => {
              if (this.tab === i) return
              this.tab = i
              usage.page(name)
              if (i === 0) this.s.homeRevision++
            })
        })
      }.width('100%')
    }.width('83%').constraintSize({maxWidth:338}).padding(5).borderRadius(36)
      .backgroundColor($r('app.color.paper')).shadow({radius:12,color:'#30386863',offsetY:3}).margin({bottom:12})
  }

  build() {
    Navigation(this.s.nav) {
      if (this.s.busy) {
        LoadingProgress().width(48).height(48).color($r('app.color.teal'))
      } else {
        Stack({alignContent:Alignment.Bottom}) {
          Tabs({ index: this.tab }) {
            TabContent() {
              MintPage({active:this.tab === 0, motion:this.s.motion}) {
                Home({s:this.s,revision:this.s.homeRevision+'/'+this.s.taskEpoch+'/'+this.s.schoolRevision+
                  '/'+this.s.school+'/'+this.s.scheduleReady})
              }
            }
            TabContent() {
              MintPage({active:this.tab === 1, motion:this.s.motion}) { Features({s:this.s}) }
            }
            TabContent() {
              MintPage({active:this.tab === 2, motion:this.s.motion}) { Mine({s:this.s}) }
            }
          }.barHeight(0).animationDuration(0).scrollable(false)
          if (!this.s.homeEditing) { this.bar() }
        }.width('100%').height('100%')
      }
    }.hideTitleBar(true).mode(NavigationMode.Stack).navDestination(this.destination)
      .onNavBarStateChange((visible:boolean) => {
        if (visible) {
          usage.page(this.tabs[this.tab])
          if (this.tab === 0) this.s.homeRevision++
        }
      })
      .backgroundColor($r('app.color.canvas'))
  }
}
