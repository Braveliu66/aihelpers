import { common } from '@kit.AbilityKit'
import { notificationManager } from '@kit.NotificationKit'
import { Account } from './Account'
import { Session } from './Session'
import { dailySync, DailyReader, updateDailyCard } from './DailyData'
import { inboxTypes, messageCategory } from './InboxModel'
import { InboxPrefs, parseLeads } from './InboxRules'
import { readOptions, saveOptions, checkLocal } from './InboxService'
import { reminderStatus } from './LocalReminder'
import { classRange, periods } from './Timetable'

@Extend(Text)
function optionHint() {
  .fontSize(13).lineHeight(20).fontColor($r('app.color.muted'))
}

@Component
export struct InboxSettings {
  @ObjectLink s: Session
  @Prop targeting: boolean
  @Prop ready: boolean
  target: () => void = () => {}
  @State private prefs: InboxPrefs = new InboxPrefs()
  @State private permitted: boolean = false
  @State private scheduled: string = ''
  @State private editing: string = ''
  @State private leads: string = ''
  @State private times: string[] = []
  @State private dailyReady: boolean = false
  @State private subscribed: boolean = false
  @State private waiting: boolean = false
  @State private problem: string = ''
  @State private damaged: boolean = false
  private owner?: Account
  private checked: number = 0

  aboutToAppear():void {
    this.owner = this.s.account
    this.checked = Number(this.s.readLocal('messages.workerLast'))
    try { this.prefs = readOptions(this.s) } catch { this.damaged = true }
    const saved = this.s.readLocal('class-times').split('|')
    this.times = periods.map((p:string,i:number) => saved[i] ?? '')
    this.permission()
    this.daily()
  }

  aboutToDisappear():void { this.owner = undefined }

  private active():boolean { return !!this.owner && this.s.account === this.owner && !this.s.demo }

  private async permission(action:string=''):Promise<void> {
    if (!this.active()) return
    const context = this.getUIContext().getHostContext() as common.UIAbilityContext
    try {
      if (action === 'request') await notificationManager.requestEnableNotification(context)
      if (action === 'settings') await notificationManager.openNotificationSettingsWithResult(context)
    } catch {
      if (this.active()) this.s.notify('请在系统设置中核对通知权限')
    }
    try { this.permitted = await notificationManager.isNotificationEnabled() } catch { this.permitted = false }
    this.recheck()
  }

  private recheck():void {
    if (!this.active()) return
    checkLocal(this.s,true).then(() => {
      if (this.active()) this.scheduled = reminderStatus()
    })
  }

  private async daily(value?:boolean):Promise<void> {
    if (this.waiting || !this.active()) return
    this.waiting = true
    this.problem = ''
    try {
      const data = value === undefined ? JSON.parse(await this.s.api('ai-daily/subscription')) as DailyReader :
        await dailySync(this.s,'',value)
      if (!this.active()) return
      this.dailyReady = true
      this.subscribed = data.subscribed
      if (value !== undefined) updateDailyCard(this.s,data)
    } catch { if (this.active()) this.problem = '未能核对订阅状态，请联网后重试。' }
    finally { if (this.active()) this.waiting = false }
  }

  private update(change:(p:InboxPrefs)=>void):void {
    if (!this.active() || this.damaged) return
    const p = JSON.parse(JSON.stringify(this.prefs)) as InboxPrefs
    change(p)
    if (!saveOptions(this.s,p)) return
    this.prefs = p
    this.recheck()
  }

  private timesFor(type:string):number[] {
    return type === 'course' ? this.prefs.course : type === 'exam' ? this.prefs.exam : this.prefs.task
  }

  private setLeads():void {
    const values = parseLeads(this.leads)
    if (!values) { this.s.notify('请填写非负整数，多个时间用逗号分隔'); return }
    this.update((p:InboxPrefs) => {
      if (this.editing === 'course') p.course = values
      else if (this.editing === 'exam') p.exam = values
      else p.task = values
    })
    this.editing = ''
  }

  private showTime(n:number):string {
    return String(Math.floor(n/60)).padStart(2,'0')+':'+String(n%60).padStart(2,'0')
  }

  private chooseTime(start:boolean):void {
    const val = start ? this.prefs.start : this.prefs.end
    const time = new Date()
    time.setHours(Math.floor(val/60),val%60)
    this.getUIContext().showTimePickerDialog({selected:time,useMilitaryTime:true,onAccept:(t:TimePickerResult) => {
      const m = (t.hour ?? 0)*60+(t.minute ?? 0)
      this.update((p:InboxPrefs) => { if (start) p.start = m; else p.end = m })
    }})
  }

  @Builder
  control(title:string,value:boolean,active:boolean,run:(on:boolean)=>void) {
    Row({space:10}) {
      Text(title).fontColor($r('app.color.ink')).fontSize(16).layoutWeight(1)
      Toggle({type:ToggleType.Switch,isOn:value}).selectedColor('#007786').enabled(active && !this.damaged)
        .onChange((on:boolean) => { if (on !== value) run(on) })
    }.width('100%').constraintSize({minHeight:48})
  }

  @Builder
  action(title:string,run:()=>void) {
    Text(title).fontColor($r('app.color.teal')).fontSize(14).fontWeight(FontWeight.Medium)
      .padding({top:10,bottom:10,right:10}).constraintSize({minHeight:40}).onClick(run)
  }

  @Builder
  toggleType(type:string) {
    this.control(type === 'daily' ? 'AI 日报新刊提醒' : inboxTypes[type],this.prefs.enabled.includes(type),true,
      (on:boolean) => this.update((p:InboxPrefs) => {
        p.enabled = p.enabled.filter((v:string) => v !== type)
        if (on) p.enabled.push(type)
      }))
  }

  @Builder
  category(name:string) {
    Text(name).fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    Column() {
      ForEach(Object.keys(inboxTypes).filter((key:string) => messageCategory(key) === name &&
        !['ai','sync','event'].includes(key)),(type:string) => {
        if (type === 'daily') {
          this.control('订阅 AI 日报',this.subscribed,this.dailyReady && !this.waiting,(on:boolean) => this.daily(on))
          if (this.subscribed) {
            this.toggleType(type)
          }
          if (this.problem) {
            Text(this.problem).optionHint()
            this.action('重试',() => this.daily())
          }
        } else {
          this.toggleType(type)
        }
        if (['course','exam','task'].includes(type)) {
          this.action('提前 '+this.timesFor(type).join('、')+' 分钟  ›', () => {
            this.leads = this.timesFor(type).join(',')
            this.editing = type
          })
          if (this.editing === type) {
            TextInput({text:this.leads,placeholder:'提前分钟数'}).onChange((v:string) => this.leads = v)
            Text('多个时间用逗号隔开。0 表示到时提醒。').optionHint()
            Row({space:12}) {
              this.action('取消',() => this.editing = '')
              this.action('保存',() => this.setLeads())
            }
          }
        }
        if (type === 'course') {
          this.action('上课时间（北京时间）  ›', () => this.editing = this.editing === 'times' ? '' : 'times')
          if (this.editing === 'times') {
            ForEach(periods,(period:string,index:number) => {
              Row({space:10}) {
                Text(period+' 节').optionHint().width(68)
                TextInput({text:this.times[index],placeholder:'08:00-09:35'}).layoutWeight(1)
                  .onChange((value:string) => { this.times[index] = value })
              }.padding({bottom:5})
            })
            this.action('保存上课时间',() => {
              const times = this.times.map((v:string) => classRange(v))
              if (times.some((v:string,i:number) => !v && !!this.times[i].trim())) {
                this.s.notify('请核对上课时间，结束应晚于开始')
              } else if (this.active() && this.s.saveLocal('class-times',times.join('|'))) {
                this.times = times
                this.editing = ''
                this.recheck()
                this.s.notify('已保存上课时间')
              }
            })
          }
        }
      })
    }.alignItems(HorizontalAlign.Start).padding(16).width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
  }

  build() {
    Scroll() {
      Column({space:12}) {
        Column({space:8}) {
          Text(this.permitted ? '系统通知已开启' : '系统通知未开启').fontSize(18).fontWeight(FontWeight.Medium)
            .fontColor($r('app.color.ink'))
          Text('开关只控制本机系统通知。关闭后仍可在消息中心查看，锁屏不显示敏感正文。').optionHint()
          Text('开启通知后，课程、考试和待办可由系统定时提醒。').optionHint()
          Text(this.s.backgroundChecking ? '后台消息检查已登记，实际送达时间由系统安排。' :
            '后台消息检查未登记，打开应用后会补查。').optionHint()
          if (this.checked > 0) {
            Text('最近一次后台检查 · ' + new Date(this.checked).toLocaleString()).optionHint()
          }
          if (this.permitted && this.scheduled) {
            Text(this.scheduled).optionHint()
          }
          if (!this.permitted) {
            Button('允许系统通知').backgroundColor('#005E70').onClick(() => this.permission('request'))
          }
          this.action('打开系统通知设置  ↗',() => this.permission('settings'))
        }.alignItems(HorizontalAlign.Start).padding(16).width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
        if (this.damaged) {
          Text('通知偏好暂时无法读取，已保留原设置。').optionHint()
        } else {
          ForEach(['AI','教务','规划','互动','系统','校园'],(name:string) => { this.category(name) })
          Text('免打扰').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
          Column() {
            this.control('自定义时段',this.prefs.night,true,(on:boolean) => this.update((p:InboxPrefs) => p.night = on))
            if (this.prefs.night) {
              Row({space:15}) {
                this.action('开始 '+this.showTime(this.prefs.start), () => this.chooseTime(true))
                this.action('结束 '+this.showTime(this.prefs.end), () => this.chooseTime(false))
              }
            }
            this.control('上课期间',this.prefs.inClass,true,(on:boolean) => this.update((p:InboxPrefs) => p.inClass = on))
            this.control('专注期间',this.prefs.focus,true,(on:boolean) => this.update((p:InboxPrefs) => p.focus = on))
            this.control('允许重要提醒打扰',this.prefs.urgent,true,(on:boolean) => this.update((p:InboxPrefs) => p.urgent = on))
          }.alignItems(HorizontalAlign.Start).padding(16).width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
          Column({space:8}) {
            Text('问小懂可使用已获准的学校、学院、年级和专业匹配通知。管理员可查看送达及首次打开详情的时间。关闭后仍可接收全体公告和指定账号通知。').optionHint()
            this.control('按学籍接收定向通知',this.targeting,this.ready,() => this.target())
            if (!this.ready) {
              Text('等待联网核对定向通知状态').optionHint()
            }
          }.padding(16).width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
        }
      }.alignItems(HorizontalAlign.Start).width('100%').padding({bottom:24})
    }.layoutWeight(1).width('100%').align(Alignment.Top)
  }
}
