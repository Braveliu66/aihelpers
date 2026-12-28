import { Inbox } from '../Inbox'
import { Campus } from '../Campus'
import { attachInbox, forgetSchoolInbox, checkLocal } from '../InboxService'
import { TaskBoard } from '../TaskBoard'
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

  private timer: number = -1
  aboutToDisappear(): void { clearInterval(this.timer) }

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
    this.s.onForgetSchool = () => { if (this.s.account) forgetSchoolInbox(this.s) }
    this.timer = setInterval(() => checkLocal(this.s),30000)
    this.s.onIdentity = () => {
      attachInbox(this.s)
      usage.account(!this.s.demo && this.s.account ? this.s.account.username : '')
      loadGoals(this.s)
    }
    this.s.browseCampus = () => {
      if (!host) return
      const ability = host as common.UIAbilityContext
      ability.openLink('https://hitwh.space/').catch(() => this.s.notify('无法打开校园知识库'))
    }
    this.s.onLogin = () => { this.tab = 0 }
    this.s.refreshSchedule = () => {
      if (this.s.layout.includes('重要事情')) loadImportant(this.s).catch(() => {})
      if (this.s.layout.includes('奶蛙')) loadEventCard(this.s).catch(() => {})
      if (this.s.layout.includes('AI 日报')) loadDailyCard(this.s).catch(() => {})
      const owner = this.s.account
      loadToday(this.s).then(() => {
        if (owner && owner === this.s.account && this.s.school && !this.s.offlineSchedule) {
          this.s.prepareSchool().catch(() => {})
        }
      }).catch(() => this.s.notify('未能读取今日课程'))
    }
    if (host) {
      relationalStore.getRdbStore(host, { name: 'planner.db', encrypt: true, securityLevel: relationalStore.SecurityLevel.S3 })
        .then((store: relationalStore.RdbStore) => { this.s.attachStore(store); usage.attach(store) })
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
    } else if (!this.s.demo && ['校园资讯','校招信息','资讯正文'].includes(name)) {
      Campus({s:this.s,page:name,param:param})
    } else if (!this.s.demo && (name === '待办清单' || (name === '添加待办' && param === '待办清单') ||
      (name === '内容详情' && param.startsWith('待办清单|')))) {
      TaskBoard({ s: this.s, page: name, param: param })
    } else if (!this.s.demo && name === '每日复盘') {
      Journal({ s: this.s, page: name, param: param })
    } else if ((!this.s.demo && !!sections[name]) || (this.s.demo && !this.s.state && ['考试安排', '空闲教室'].includes(name))) {
      NavDestination() {
        Academic({ s: this.s, page: name })
      }.onShown(() => usage.page(name)).hideTitleBar(true).backgroundColor($r('app.color.canvas'))
    } else {
      NavDestination() {
        Detail({ s: this.s, page: name, param: param })
      }.onShown(() => usage.page(name)).title(name === '常用功能' ? '编辑常用功能' : (['教务处登录', '账号登录', '账号注册'].includes(name) && !this.s.demo ? '登录问小懂' : name)).backgroundColor($r('app.color.canvas'))
    }
  }

  @Builder
  bar(i: number) {
    Column({ space: 2 }) {
      Image(icon(this.tabs[i])).width(23).height(23)
        .opacity(this.tab === i ? 1 : 0.75)
      Text(this.tabs[i]).fontSize(12).fontWeight(this.tab === i ? FontWeight.Bold : FontWeight.Medium)
        .fontColor(this.tab === i ? $r('app.color.teal') : $r('app.color.muted'))
    }.width('94%').height(53).justifyContent(FlexAlign.Center).borderRadius(28)
      .backgroundColor(this.tab === i ? $r('app.color.foam') : Color.Transparent)
  }

  build() {
    Navigation(this.s.nav) {
      if (this.s.busy) {
        LoadingProgress().width(48).height(48).color($r('app.color.teal'))
      } else {
        Tabs({ barPosition: BarPosition.End, index: this.tab }) {
          TabContent() { Home({ s: this.s }) }.tabBar(this.bar(0))
          TabContent() { Features({ s: this.s }) }.tabBar(this.bar(1))
          TabContent() { Mine({ s: this.s }) }.tabBar(this.bar(2))
        }.barOverlap(true).barFloatingStyle({ barBottomMargin: 12 }).barHeight(63)
          .barBackgroundColor($r('app.color.paper')).onChange((i: number) => { this.tab = i; usage.page(this.tabs[i]) }).scrollable(false)
      }
    }.hideTitleBar(true).mode(NavigationMode.Stack).navDestination(this.destination)
      .onNavBarStateChange((visible:boolean) => { if (visible) usage.page(this.tabs[this.tab]) })
      .backgroundColor($r('app.color.canvas'))
  }
}
