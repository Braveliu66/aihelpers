import { AssistantDesk } from './AssistantDesk'
import { ModelPanel } from './ModelPanel'
import { FollowPanel } from './FollowPanel'
import { ProfilePanel } from './ProfilePanel'
import { CacheSettings } from './CacheSettings'
import { TimetableView, sampleWeeks } from './TimetableView'
import { Wardrobe } from './Frog'
import { Friends } from './Friends'
import { Revision } from './Revision'
import { Boards } from './Boards'
import { Market } from './Market'
import { Important } from './Important'
import { Goals } from './Goals'
import { Library } from './Library'
import { Focus } from './Focus'
import { syncClock } from './FocusLogic'
import { Events } from './Events'
import { Stats } from './Stats'
import { Daily } from './Daily'
import { SignIn } from './SignIn'
import { Feedback } from './Feedback'
import { OrganizationPanel } from './OrganizationPanel'
import { Favorites } from './Favorites'
import { StudyPanel } from './StudyPanel'
import { CommunityPanel } from './CommunityPanel'
import { AssistantPanel } from './AssistantPanel'
import { common, ConfigurationConstant } from '@kit.AbilityKit'
import { Session, frogs, icon, toggle } from './Session'
import { homeLibrary, homeName } from './HomeLayout'
import { cards, groups, move, states, timetable, Topic, lessonAt, periods, matchesSection, recordKey } from './Preview'

@Extend(Text)
function heading() {
  .fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
}

@Extend(Text)
function hint() {
  .fontSize(13).fontColor($r('app.color.muted'))
}

@Component
export struct Detail {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State search: string = ''
  @State text: string = ''
  @State extra: string = ''
  @State day: number = 0
  @State weekly: boolean = true
  @State filter: string = '全部'
  @State chosen: number = 0
  @State ordered: string[] = []
  @State quick:string[] = []
  @State compact: string[] = []
  @State seconds: number = 1500
  @State agreed: boolean = false
  @State zoom: number = 1
  private owner: string = ''
  private record: string = ''
  private clock: number = -1
  private topic: Topic = new Topic('')
  private days: string[] = ['一', '二', '三', '四', '五', '六', '日']
  private accounts: string[] = ['账号登录', '账号注册', '教务处登录']
  private tools: string[] = ['演示状态', '设置', '外观与动效', '常用功能', '首页卡片', '账号资料', '通知设置', '隐私与安全']

  aboutToAppear(): void {
    this.topic = this.s.source.page(this.page)
    if (this.page === '内容详情' || this.page === '讨论') {
      const split = this.param.indexOf('|')
      this.owner = this.param.slice(0, split)
      this.record = this.param.slice(split + 1)
    }
    if (this.owner === '待办清单' && !this.s.demo) {
      this.text = this.record.split('|')[0]
      this.extra = this.record.split('|')[1] ?? ''
    }
    if (this.page === '账号资料') this.text = this.s.name
    this.chosen = this.page === '账号资料' ? this.s.avatar : this.s.look
    if (this.page === '首页卡片' || this.page === '常用功能') {
      this.ordered = (this.page === '首页卡片' ? this.s.layout : this.s.pins).slice()
      this.compact = this.s.small.slice()
      this.quick = this.s.links.slice()
    }
    if (!this.s.demo && this.page === '数据统计') {
      try { syncClock(this.s, Date.now()) } catch { this.s.notify('专注记录暂时无法更新') }
    }
    if (this.s.demo && this.page === '番茄专注') {
      this.tick()
      this.clock = setInterval(() => this.tick(), 1000)
    }
  }

  aboutToDisappear(): void {
    if (this.clock !== -1) clearInterval(this.clock)
  }

  tick(): void {
    if (this.s.deadline > 0) {
      this.s.remaining = Math.max(0, Math.ceil((this.s.deadline - Date.now()) / 1000))
      if (this.s.remaining === 0) this.s.deadline = 0
    }
    this.seconds = this.s.remaining
  }

  toast(message: string): void {
    try {
      this.getUIContext().getPromptAction().showToast({ message: message })
    } catch {
      console.warn('Preview message unavailable')
    }
  }

  back(message: string): void {
    this.s.nav.pop()
    this.toast(message)
  }

  @Styles
  panel() {
    .width('100%').padding(17).backgroundColor($r('app.color.paper')).borderRadius(22)
  }

  @Builder
  primary(label: string | (() => string), run: () => void) {
    Button(typeof label === 'string' ? label : label()).backgroundColor('#005E70').fontColor(Color.White).fontSize(16).width('100%').constraintSize({ minHeight: 48 })
      .onClick(run)
  }

  @Builder
  chip(label: string | (() => string), run: () => void, active: boolean = false) {
    Button(typeof label === 'string' ? label : label()).fontSize(14).fontColor(active ? Color.White : $r('app.color.teal'))
      .backgroundColor(active ? '#005E70' : $r('app.color.foam')).onClick(run)
  }

  @Builder
  links(names: string[]) {
    if (names.length > 0) {
      Column() {
        ForEach(names, (name: string) => {
          Row({ space: 12 }) {
            Image(icon(name)).width(22).height(22)
            Text(name).fontColor($r('app.color.ink')).fontSize(16).layoutWeight(1)
            Image($r('app.media.mint_chevron_right')).width(16).height(16)
          }.width('100%').constraintSize({ minHeight: 50 }).onClick(() => this.s.open(name))
        })
      }.panel().padding({ left: 16, right: 16, top: 6, bottom: 6 })
    }
  }

  @Builder
  login() {
    Column({ space: 14 }) {
      Row({space: 10}) {
        Image($r('app.media.app_icon')).width(48).height(48).borderRadius(14)
        Text('问小懂').fontSize(21).fontWeight(FontWeight.Bold).fontColor('#143D44')
      }.width('100%').padding(14).height(118).borderRadius(18).clip(true)
        .backgroundImage($r('app.media.mint_coast')).backgroundImageSize(ImageSize.Cover).backgroundImagePosition(Alignment.End)
      Text(this.page === '教务处登录' ? '哈尔滨工业大学（威海）' : '校园生活，从今天开始').hint()
      TextInput({ text: this.page === '教务处登录' ? '演示学号' : '演示同学' }).enabled(false)
      TextInput({ text: '虚构口令' }).type(InputType.Password).enabled(false).showPasswordIcon(false)
      Text('仅演示流程，请勿输入真实凭据。不会连接学校或服务器。').hint()
      Row() {
        Checkbox().select(this.agreed).selectedColor('#007786').onChange((on: boolean) => { this.agreed = on })
        Text('我已了解本次仅使用虚构数据').hint().layoutWeight(1)
      }.width('100%')
      this.primary('体验' + this.page, () => {
        if (!this.agreed) { this.toast('请先确认演示说明'); return }
        this.s.switchIdentity(true)
        this.s.nav.clear()
        this.toast('已进入本机演示')
      })
      this.chip('以访客身份查看', () => { this.s.switchIdentity(false); this.s.nav.clear() })
    }.panel()
    this.links(this.accounts.filter((n: string) => n !== this.page))
  }

  @Builder
  looks() {
    Column({ space: 15 }) {
      Image(frogs[this.chosen]).width(184).height(184).onClick(() => this.s.open('图片预览', String(this.chosen)))
      if (this.page === '账号资料') {
        TextInput({ text: this.text, placeholder: '你的昵称' }).maxLength(24).onChange((v: string) => this.text = v)
      }
      Flex({ wrap: FlexWrap.Wrap, justifyContent: FlexAlign.SpaceEvenly }) {
        ForEach(frogs, (frog: Resource, i: number) => {
          Image(frog).width('30%').aspectRatio(1).borderRadius(18).margin({ bottom: 8 })
            .backgroundColor(i === this.chosen ? $r('app.color.foam') : $r('app.color.canvas'))
            .border({ width: this.chosen === i ? 2 : 0, color: '#49A2AE' })
            .onClick(() => this.chosen = i)
        }, (_: Resource, i: number) => String(i))
      }
      Row({ space: 10 }) {
        this.chip('换一套', () => this.chosen = (this.chosen + 1 + Math.floor(Math.random() * 5)) % frogs.length)
        this.chip('恢复默认', () => this.chosen = 0)
      }
      this.primary('保存', () => {
        if (this.page === '账号资料') {
          if (!this.text.trim()) { this.toast('请填写昵称'); return }
          this.s.name = this.text.trim()
          this.s.avatar = this.chosen
        } else this.s.look = this.chosen
        this.back('已保存到本次体验')
      })
    }.panel()
  }

  options(): string[] {
    if (this.page === '首页卡片') return homeLibrary
    return groups.reduce((all: string[], group: string[]) => all.concat(group), new Array<string>())
  }

  reorder(from: number, to: number): void {
    this.ordered = move(this.ordered, from, to)
    this.s.pulse()
  }

  @Builder
  editor() {
    Text(this.page === '首页卡片' ? '点击半幅可并排显示两张卡片。落单时自动铺满整行，也可以在首页长按拖动配对。' : '最多置顶 4 个常用功能，可全部移除。').hint()
    List({ space: 6 }) {
      ForEach(this.ordered, (name: string) => {
        ListItem() {
          Row({ space: 5 }) {
            Text(this.page === '首页卡片' ? homeName(name) : name).fontColor($r('app.color.ink')).fontSize(15).layoutWeight(1)
            if (this.page === '首页卡片') {
              this.chip(() => this.compact.includes(name) ? '改横幅' : '改半幅', () => this.compact = toggle(this.compact, name))
            }
            if (this.ordered.indexOf(name) > 0) {
              this.chip('↑', () => this.reorder(this.ordered.indexOf(name), this.ordered.indexOf(name) - 1))
            }
            this.chip('−', () => this.ordered = toggle(this.ordered, name))
          }.width('100%').padding(10).backgroundColor($r('app.color.paper')).borderRadius(16)
        }
      }, (name: string) => name).onMove((from: number, to: number) => this.reorder(from, to))
    }.width('100%').height(this.ordered.length * 70).scrollBar(BarState.Auto)
    Text('添加').heading()
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(this.options().filter((item: string) => !this.ordered.includes(item)), (name: string) => {
        Button('＋ ' + (this.page === '首页卡片' ? homeName(name) : name)).fontSize(14).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .margin(4).onClick(() => {
            if (this.page === '常用功能' && this.ordered.length >= 4) { this.toast('请先移除一项'); return }
            this.ordered = this.ordered.concat([name])
          })
      })
    }
    if (this.page === '首页卡片' && this.ordered.includes('快捷入口')) {
      Text('快捷入口 · 选择 1 至 4 项').heading()
      Flex({wrap:FlexWrap.Wrap}) {
        ForEach(this.s.homeLinks(),(name:string) => {
          this.chip(() => (this.quick.includes(name) ? '✓ ' : '') + name,() => {
            if (this.quick.length < 4 || this.quick.includes(name)) this.quick = toggle(this.quick,name)
            else this.toast('最多选择 4 个入口')
          })
        })
      }
    }
    this.primary('完成', () => {
      if (this.page === '首页卡片') {
        if (this.ordered.includes('快捷入口') && !this.quick.length) { this.toast('请选择快捷入口'); return }
        if (!this.s.saveHome(this.ordered,this.compact,this.ordered.includes('快捷入口') ? this.quick : [])) return
      } else {
        if (!this.s.savePins(this.ordered)) return
      }
      this.back('布局已更新')
    })
    this.chip('恢复默认', () => {
      this.ordered = this.page === '首页卡片' ? cards.slice() : groups[0].slice(0, 4)
      this.compact = []
    })
  }

  @Builder
  statePicker() {
    Text('切换业务页面的演示状态。首页和设置仍可访问，方便随时切回。').hint()
    ForEach(states, (name: string, i: number) => {
      this.primary((i === this.s.state ? '✓   ' : '') + name, () => { this.s.state = i; this.back('已切换为' + name) })
    })
  }

  @Builder
  unavailable() {
    Column({ space: 18 }) {
      if (this.s.state === 2) {
        LoadingProgress().width(52).height(52).color('#49A2AE')
      } else {
        Image(frogs[2]).width(125).height(125)
      }
      Text(states[this.s.state]).heading()
      Text(['', '这里还没有内容', '正在读取演示数据…', '本次未更新，上次内容仍然保留', '登录后才能查看此页', '当前身份没有查看权限'][this.s.state]).hint()
      if (this.s.state === 4) {
        this.primary('去登录', () => this.s.open('账号登录'))
      }
      this.chip(() => this.s.state === 3 ? '重试' : '恢复正常演示', () => this.s.state = 0)
    }.panel()
  }

  appearance(mode: ConfigurationConstant.ColorMode): void {
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      context.getApplicationContext().setColorMode(mode)
    } catch {
      this.toast('无法切换外观')
    }
  }

  @Builder
  preferences(names: string[]) {
    Column({ space: 14 }) {
      ForEach(names, (name: string) => {
        Row() {
          Text(name).fontColor($r('app.color.ink')).layoutWeight(1)
          Toggle({ type: ToggleType.Switch, isOn: this.s.switches.includes(name) }).selectedColor('#007786')
            .onChange((on: boolean) => {
              if (on !== this.s.switches.includes(name)) this.s.switches = toggle(this.s.switches, name)
              this.s.savePreferences()
            })
        }.width('100%')
      })
      Text(this.page === '外观与动效' ? '浅深色重启后跟随系统，动效与触觉偏好保存在本机。' : '仅演示偏好，不会请求系统权限或发送数据。').hint()
    }.panel()
  }

  @Builder
  timer() {
    Column({ space: 16 }) {
      Stack() {
        Progress({ value: 1500 - this.seconds, total: 1500, type: ProgressType.Ring })
          .width(210).height(210).color('#36A4AE').backgroundColor($r('app.color.foam')).style({ strokeWidth: 10 })
        Text(String(Math.floor(this.seconds / 60)).padStart(2, '0') + ':' + String(this.seconds % 60).padStart(2, '0'))
          .fontSize(37).fontWeight(FontWeight.Bold).fontColor($r('app.color.teal'))
      }
      Text('专注 25 分钟  ·  本次体验不发送系统提醒').hint()
      Row({ space: 12 }) {
        this.chip(() => this.s.deadline > 0 ? '暂停' : (this.seconds === 1500 ? '开始专注' : '继续'), () => {
          this.tick()
          if (this.s.remaining === 0) this.s.remaining = 1500
          this.s.deadline = this.s.deadline > 0 ? 0 : Date.now() + this.s.remaining * 1000
          this.tick()
          this.s.pulse()
        }, true)
        this.chip('重置', () => { this.s.deadline = 0; this.s.remaining = 1500; this.tick() })
      }
    }.panel()
  }

  reply(input: string): void {
    if (!input.trim()) { this.toast('请先输入问题'); return }
    let answer = '这是离线演示。试试问「今天有什么课」或「还有哪些待办」。'
    if (input.includes('课')) answer = this.s.switches.includes('奶蛙读取个人课表') ?
      '今天有两节课。08:00 高等数学，14:00 大学物理。记得带实验手册。' : '还没有课表授权。可在隐私与安全里开启演示。'
    else if (input.includes('待办') && !this.s.switches.includes('奶蛙读取待办')) {
      answer = '尚未授权读取待办，可在隐私与安全里开启演示。'
    } else if (input.includes('待办')) {
      const tasks = this.s.rows('待办清单').filter((r: string) => !this.s.done.includes(r))
      answer = tasks.length > 0 ? tasks.map((r: string) => r.split('|')[0]).join('、') : '今天的待办都完成了。'
    }
    this.s.messages = this.s.messages.concat([input, answer])
    this.text = ''
  }

  @Builder
  chat() {
    Row({ space: 12 }) {
      Image(frogs[this.s.look]).width(72).height(72).onClick(() => this.s.open('奶蛙装扮'))
      Column({ space: 5 }) {
        Text('我是奶蛙').heading()
        Text('本机示例问答，不调用模型。').hint()
      }.alignItems(HorizontalAlign.Start).layoutWeight(1)
    }.panel()
    this.links(['奶蛙工作台', '隐私与安全'])
    ForEach(this.s.messages, (msg: string, i: number) => {
      Row() {
        Text(msg).fontSize(16).fontColor($r('app.color.ink')).padding(14)
          .constraintSize({ maxWidth: '85%' }).backgroundColor(i % 2 === 0 ? $r('app.color.foam') : $r('app.color.paper')).borderRadius(18)
      }.justifyContent(i % 2 === 0 ? FlexAlign.End : FlexAlign.Start).width('100%')
    }, (_: string, i: number) => String(i))
    Row({ space: 8 }) {
      this.chip('今天有什么课', () => this.reply('今天有什么课'))
      this.chip('查看待办', () => this.reply('查看待办'))
    }
    Row({ space: 8 }) {
      TextInput({ text: this.text, placeholder: '问问奶蛙' }).maxLength(180).layoutWeight(1)
        .onChange((v: string) => this.text = v).onSubmit(() => this.reply(this.text))
      this.chip('发送', () => this.reply(this.text), true)
    }.width('100%')
  }

  categories(): string[] {
    if (this.page === '个人知识库') return ['全部', '收藏', '笔记', '文件']
    if (this.page === '活动日历') return ['全部', '12 月 29 日', '12 月 30 日']
    if (this.page === '临时组队') return ['全部', '运动', '学习']
    if (this.page === '校园资讯') return ['全部', '通知公告', '学术讲座']
    if (this.page === '校招信息') return ['全部', '实习信息', '专场招聘']
    if (this.page === '空闲教室') return ['全部', '周一', '周二']
    return []
  }

  @Builder
  categoryBar() {
    Scroll() {
      Row({ space: 8 }) {
        ForEach(this.categories(), (item: string) => {
          Button(item).fontSize(14).fontColor(this.filter === item ? Color.White : $r('app.color.teal'))
            .backgroundColor(this.filter === item ? '#005E70' : $r('app.color.foam'))
            .onClick(() => this.filter = item)
        })
      }
    }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).width('100%').align(Alignment.Start)
  }

  @Builder
  week() {
    Column({ space: 6 }) {
      Row({space: 3}) {
        Text('节次').hint().width(40)
        ForEach(this.days, (day: string, i: number) => {
          Text(day).fontColor($r('app.color.teal')).fontWeight(FontWeight.Medium).textAlign(TextAlign.Center)
            .layoutWeight(1).height(36).onClick(() => { this.day = i; this.weekly = false })
        })
      }.width('100%')
      ForEach(periods, (time: string, i: number) => {
        Row({space: 3}) {
          Text(time).fontSize(11).fontColor($r('app.color.muted')).width(40)
          ForEach(this.days, (day: string, index: number) => {
            if (lessonAt(index, time)) {
              Text(lessonAt(index, time).split('|')[0]).fontSize(12).fontWeight(FontWeight.Medium)
                .textAlign(TextAlign.Center).layoutWeight(1).constraintSize({ minHeight: 70 }).padding(3).borderRadius(9)
                .fontColor(i % 2 === 0 ? $r('app.color.teal') : $r('app.color.violet'))
                .backgroundColor(i % 2 === 0 ? $r('app.color.foam') : $r('app.color.lilac'))
                .onClick(() => this.s.openRow(this.page, lessonAt(index, time)))
            } else {
              Column().height(70).layoutWeight(1).borderRadius(9).backgroundColor($r('app.color.canvas'))
            }
          })
        }.width('100%')
      })
      Text('点课程查看地点，点星期切到当天').hint()
    }.panel().padding(10)
  }

  visibleRows(): string[] {
    if (this.page === '我的活动') return this.s.rows('活动日历').filter((row: string) => this.s.marked.includes(recordKey(this.page, row)))
    const rows = this.page === '课程表' ? timetable[this.day] : this.s.rows(this.page)
    return rows.filter((row: string) => row.includes(this.search.trim()) &&
      matchesSection(this.page, this.filter, row, this.s.marked.includes(recordKey(this.page, row))))
  }

  @Builder
  form() {
    Column({ space: 14 }) {
      Text(this.param).heading()
      TextInput({ text: this.text, placeholder: '填写标题或内容' }).onChange((v: string) => this.text = v).maxLength(60)
      TextArea({ text: this.extra, placeholder: this.param === '待办清单' ? '计划时间，例如明天 12:00' : '补充说明（选填）' })
        .height(116).maxLength(360).onChange((v: string) => this.extra = v)
      Text(this.s.demo ? '只在本次体验中显示，不会发布或发送给其他人。' : '仅存到本机，计划时间为备注，不会发送提醒。').hint()
      this.primary(this.s.demo ? '保存到本机演示' : '保存待办', () => {
        const title = this.text.trim().replace(/\|/g, '｜')
        if (title.length === 0) { this.toast('先填写内容'); return }
        const row = title + '|' + (this.extra.trim().replace(/\|/g, '｜') || '刚刚添加')
        const before = this.s.rows(this.param)
        if (before.includes(row)) { this.toast('已有相同内容'); return }
        if (this.param === '待办清单') {
          if (!this.s.addTask(row)) return
        } else {
          this.s.replace(this.param, [row].concat(before))
        }
        this.back('已添加')
      })
    }.panel()
  }

  @Builder
  rowDetail() {
    Column({ space: 14 }) {
      if (this.owner === '待办清单' && !this.s.demo) {
        TextInput({ text: this.text, placeholder: '待办内容' }).maxLength(60).onChange((v: string) => this.text = v)
        TextArea({ text: this.extra, placeholder: '计划时间或备注' }).maxLength(360).height(96)
          .onChange((v: string) => this.extra = v)
        this.primary('保存修改', () => {
          if (!this.text.trim()) { this.toast('先填写内容'); return }
          const row = this.text.trim().replace(/\|/g, '｜') + '|' + this.extra.trim().replace(/\|/g, '｜')
          if (this.s.editTask(this.record, row)) this.back('待办已更新')
        })
      } else {
        Text(this.record.split('|')[0]).heading()
        Text(this.record.split('|')[1] ?? '').hint()
      }
      if (this.record.split('|').length > 2) {
        Text(this.record.split('|')[2]).fontColor($r('app.color.ink')).fontSize(17).lineHeight(28)
      }
      if (this.s.demo && ['九成新台灯', '高数辅导书', '桌面收纳盒', '海岸摄影展', '冬日读书会'].includes(this.record.split('|')[0])) {
        Image(frogs[1]).width('100%').height(180).backgroundColor($r('app.color.foam')).borderRadius(17)
          .onClick(() => this.s.open('图片预览', '1'))
        Text('示例配图 · 点击放大').hint()
      }
      if (this.owner === '待办清单') {
        this.primary(() => this.s.done.includes(this.record) ? '标为未完成' : '完成待办', () => this.s.check(this.record))
        this.chip('移除待办', () => {
          if (!this.s.deleteTask(this.record)) return
          this.back('已移除')
        })
      } else {
        this.primary(() => this.s.marked.includes(this.param) ? '取消收藏' : '收藏到本次体验', () => {
          this.s.marked = toggle(this.s.marked, this.param)
          this.toast(this.s.marked.includes(this.param) ? '已收藏' : '已取消')
        })
      }
      if (this.owner === '闲置集市') {
        this.chip('联系卖家 · 演示', () => this.s.open('交易消息'))
      }
      if (this.owner === '经验分享') {
        this.chip('参与讨论', () => this.s.open('讨论', this.param))
      }
    }.panel().alignItems(HorizontalAlign.Start)
  }

  @Builder
  feed() {
    if (['查成绩', '学习进度', '每日复盘'].includes(this.page)) {
      StudyPanel({ s: this.s, page: this.page })
    } else if (['闲置集市', '临时组队', '同频交友'].includes(this.page) && !this.search && this.filter === '全部') {
      CommunityPanel({ s: this.s, page: this.page })
    } else if (['模型与费用', '联合规划', '记忆管理'].includes(this.page)) {
      AssistantPanel({ s: this.s, page: this.page })
    }
    if (this.page === '番茄专注') {
      this.timer()
    }
    if (this.page === '课程表') {
      Column({ space: 14 }) {
        Text('第 17 周   ·   12 月 28 日 – 1 月 3 日').heading()
        Row({space: 8}) {
          this.chip(() => this.weekly ? '切换日程' : '查看整周', () => this.weekly = !this.weekly)
        }
      }.panel()
      if (this.weekly) {
        this.week()
      } else {
        Row() {
          ForEach(this.days, (day: string, i: number) => {
            Text(day).fontColor(i === this.day ? Color.White : $r('app.color.teal')).textAlign(TextAlign.Center)
              .layoutWeight(1).height(42).borderRadius(16).backgroundColor(i === this.day ? '#005E70' : $r('app.color.foam'))
              .onClick(() => this.day = i)
          })
        }.width('100%')
      }
    } else if (this.page === '数据统计') {
      Column({ space: 12 }) {
        Text('一周专注时长 · 分钟').heading()
        Row({ space: 8 }) {
          ForEach([45, 60, 25, 80, 100, 25, 50], (n: number, i: number) => {
            Column({ space: 6 }) {
              Text(String(n)).hint()
              Column().height(n).width(19).borderRadius(7).backgroundColor('#49A2AE')
              Text(this.days[i]).hint()
            }.layoutWeight(1)
          }, (_: number, i: number) => String(i))
        }.alignItems(VerticalAlign.Bottom).width('100%')
      }.panel()
    }
    if (this.categories().length > 0) {
      this.categoryBar()
    }
    if (this.page === '活动日历' && this.filter === '全部' && !this.search) {
      Column({space: 8}) {
        Text('近期活动  ·  摄影社').fontColor('#005E70').fontSize(13)
        Text('海岸摄影展').fontWeight(FontWeight.Bold).fontSize(23).fontColor('#143D44')
        Text('12 月 29 日   16:00').fontSize(14).fontColor('#143D44')
      }.width('100%').padding(20).alignItems(HorizontalAlign.Start).borderRadius(20).clip(true)
        .backgroundImage($r('app.media.mint_coast')).backgroundImageSize(ImageSize.Cover).backgroundImagePosition(Alignment.End)
        .onClick(() => this.s.openRow(this.page, this.topic.rows[0]))
    }
    if (this.topic.action) {
      this.primary('＋  ' + this.topic.action, () => this.s.open(this.topic.action, this.page))
    }
    if ((this.s.rows(this.page).length > 1 || this.search.length > 0) && this.page !== '课程表') {
      Search({ value: this.search, placeholder: '筛选' + this.page }).backgroundColor($r('app.color.paper'))
        .onChange((v: string) => this.search = v)
    }
    if (this.visibleRows().length === 0 && (this.topic.links.length === 0 || this.page === '待办清单' || this.page === '课程表' || this.search.length > 0 || this.filter !== '全部')) {
      Text(this.search || this.filter !== '全部' ? '没有匹配的记录' : (this.page === '课程表' ? '当天没有安排课程' : '这里还没有记录')).hint().padding(20)
    }
    ForEach(this.page === '课程表' && this.weekly ? [] : this.visibleRows(), (row: string) => {
      Row({ space: 13 }) {
        if (this.page === '待办清单') {
          Checkbox().select((this.page === '待办清单' && this.s.done.includes(row))).selectedColor('#007786')
            .onChange((checked: boolean) => { if (checked !== (this.page === '待办清单' && this.s.done.includes(row))) this.s.check(row) })
        } else {
          Image(icon(this.page)).width(42).height(42).padding(10).borderRadius(14)
            .backgroundColor($r('app.color.foam'))
        }
        Column({ space: 6 }) {
          Text(row.split('|')[0]).fontSize(17).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
            .decoration({ type: (this.page === '待办清单' && this.s.done.includes(row)) ? TextDecorationType.LineThrough : TextDecorationType.None })
          Text(row.split('|')[1] ?? '').hint()
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        Image(this.s.marked.includes(recordKey(this.page, row)) ? $r('app.media.mint_star') : $r('app.media.mint_chevron_right'))
          .width(18).height(18)
      }.panel().onClick(() => this.s.openRow(this.page, row))
    }, (row: string) => row)
    this.links(this.topic.links)
  }

  build() {
    Scroll() {
      Column({ space: 12 }) {
        if (this.s.demo && this.page !== '演示状态') {
          Text('本机演示    ·    虚构数据').hint().padding({ top: 5, bottom: 5 }).onClick(() => this.s.open('演示状态'))
        }
        if (this.page === '常用功能') {
          Favorites({ s: this.s })
        } else if (!this.s.demo && this.accounts.includes(this.page)) {
          SignIn({ s: this.s, page: this.page, afterLogin: this.param })
        } else if (this.s.demo && this.page === '课程表' && !this.s.state) {
          TimetableView({ s: this.s, weeks: sampleWeeks() })
        } else if (!this.s.demo && this.page === '账号资料') {
          ProfilePanel({ s: this.s })
        } else if (!this.s.demo && this.page === '问题反馈') {
          Feedback({ s: this.s })
        } else if (!this.s.demo && this.page === '组织认证') {
          OrganizationPanel({ s: this.s })
        } else if (!this.s.demo && this.page === '管理关注') {
          FollowPanel({ s: this.s })
        } else if (!this.s.demo && this.page === '数据与同步') {
          CacheSettings({ s: this.s })
        } else if (!this.s.demo && this.page === 'AI 日报') {
          Daily({ s: this.s, page: this.page })
        } else if (!this.s.demo && ['目标与规划', '新建目标'].includes(this.page)) {
          Goals({ s: this.s, page: this.page, param: this.param })
        } else if (!this.s.demo && this.page === '个人知识库') {
          Library({ s: this.s, page: this.page, param: this.param })
        } else if (!this.s.demo && ['好物分享', '经验分享', '好物详情', '经验详情'].includes(this.page)) {
          Boards({ s: this.s, page: this.page, param: this.param })
        } else if (!this.s.demo && ['闲置集市', '交易消息'].includes(this.page)) {
          Market({ s: this.s, page: this.page, param: this.param })
        } else if (!this.s.demo && this.page === '重要事情') {
          Important({ s: this.s })
        } else if (!this.s.demo && this.page === '复习试排') {
          Revision({ s: this.s, page: this.page, param: this.param })
        } else if (!this.s.demo && this.page === '同频交友') {
          Friends({ s: this.s, page: this.page, param: this.param })
        } else if (!this.s.demo && this.page === '奶蛙装扮') {
          Wardrobe({ s: this.s })
        } else if (!this.s.demo && ['奶蛙工作台', '我的 AI 伙伴', '记忆管理', '技能库'].includes(this.page)) {
          AssistantDesk({ s: this.s, page: this.page })
        } else if (!this.s.demo && ['模型与 API', '模型与费用', '聊一聊', '继续追问'].includes(this.page)) {
          ModelPanel({ s: this.s, page: this.page, param: this.param })
        } else if (!this.s.demo && this.page === '隐私与安全') {
          Column({ space: 12 }) {
            Text('账号与凭据').heading()
            Text(this.s.account ? '退出将清除本机登录凭据、教务副本与浏览缓存。' :
              '访客模式不读取本人教务资料，待办与登录账号分开保存。').hint()
            this.primary(this.s.account ? '账号资料与学籍核验' : '登录问小懂', () => this.s.open('账号资料'))
          }.panel()
          if (this.s.account) {
            Row({ space: 10 }) {
              Text('隐藏成绩与排名').heading().layoutWeight(1)
              Toggle({ type: ToggleType.Switch, isOn: this.s.gradesHidden })
                .onChange((on: boolean) => this.s.setGradesHidden(on))
            }.panel()
            this.links(['数据与同步', '管理关注', '模型与 API', '记忆管理'])
          }
        } else if (!this.s.demo && this.page === '设置') {
          ForEach(['账号资料', '外观与动效', '首页卡片', '常用功能', '通知设置', '数据与同步', '隐私与安全', '模型与 API', '问题反馈'], (name: string) => {
            Row({ space: 12 }) {
              Image(icon(name)).width(22).height(22)
              Text(name).fontColor($r('app.color.ink')).layoutWeight(1)
              Image($r('app.media.mint_chevron_right')).width(16).height(16)
            }.panel().onClick(() => this.s.open(name))
          })
        } else if (!this.s.demo && ['番茄专注','专注设置','专注统计','沉浸专注'].includes(this.page)) {
          Focus({ s: this.s, page: this.page })
        } else if (!this.s.demo && ['活动日历', '我的活动', '活动详情', '发布活动', '编辑活动', '偏好与目标'].includes(this.page)) {
          Events({ s: this.s, page: this.page, param: this.param })
        } else if (!this.s.demo && this.page === '数据统计') {
          Stats({ s: this.s })
        } else if (!this.s.demo && !['首页卡片', '外观与动效'].includes(this.page)) {
          Column({ space: 16 }) {
            Image(icon(this.page)).width(46).height(46)
            Text(this.page === '任务委托' ? '任务委托仅安卓端开放' : this.page + '正在迁移到鸿蒙').heading()
            if (!this.s.signedIn) {
              Text('可在离线演示中预览，示例内容不会同步到账号。').hint()
              this.primary('进入离线演示', () => { this.s.enterDemo(); this.s.open(this.page, this.param) })
            } else {
              this.primary('返回', () => { this.s.nav.pop() })
            }
          }.panel()
        } else if (this.accounts.includes(this.page)) {
          this.login()
        } else if (this.page === '演示状态') {
          this.statePicker()
        } else if (this.s.state > 0 && !this.tools.includes(this.page)) {
          this.unavailable()
        } else if (this.page === '首页卡片' || this.page === '常用功能') {
          this.editor()
        } else if (this.page === '账号资料' || this.page === '奶蛙装扮') {
          this.looks()
        } else if (this.page === '图片预览') {
          Image(frogs[Number(this.param)]).width('100%').aspectRatio(1).scale({ x: this.zoom, y: this.zoom })
            .onClick(() => this.zoom = this.zoom === 1 ? 1.6 : 1)
          Text('轻点图片放大或还原').hint()
        } else if (this.page === '我的 AI 伙伴' || this.page === '聊一聊') {
          this.chat()
        } else if (this.page === '讨论') {
          Text(this.record.split('|')[0]).heading()
          ForEach(this.s.rows(this.param), (comment: string) => {
            Text(comment).panel().fontColor($r('app.color.ink'))
          })
          TextInput({ text: this.text, placeholder: '写下演示评论' }).onChange((v: string) => this.text = v)
          this.primary('添加评论', () => {
            if (!this.text.trim()) { this.toast('请填写评论'); return }
            if (this.s.rows(this.param).includes(this.text.trim())) { this.toast('评论已存在'); return }
            this.s.replace(this.param, this.s.rows(this.param).concat([this.text.trim()]))
            this.text = ''
          })
        } else if (this.page === '内容详情') {
          this.rowDetail()
        } else if (this.param) {
          this.form()
        } else if (this.page === '通知设置') {
          this.preferences(['课程提醒', '考试提醒', '活动提醒', '新的交易消息'])
        } else if (this.page === '外观与动效') {
          Row({ space: 8 }) {
            this.chip('跟随系统', () => this.appearance(ConfigurationConstant.ColorMode.COLOR_MODE_NOT_SET))
            this.chip('浅色', () => this.appearance(ConfigurationConstant.ColorMode.COLOR_MODE_LIGHT))
            this.chip('深色', () => this.appearance(ConfigurationConstant.ColorMode.COLOR_MODE_DARK))
          }
          Row() {
            Text('首页与底栏动效').fontColor($r('app.color.ink')).layoutWeight(1)
            Toggle({type:ToggleType.Switch,isOn:this.s.motion}).selectedColor($r('app.color.teal'))
              .onChange((on:boolean) => { this.s.motion = on; this.s.savePreferences() })
          }.width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(16)
          this.preferences(['触觉反馈'])
        } else {
          if (this.page === '隐私与安全') {
            this.preferences(['奶蛙读取待办', '奶蛙读取个人课表'])
          }
          if (this.page === '数据与同步') {
            this.preferences(['同步待办', '同步知识库目录'])
          }
          this.feed()
        }
      }.width('100%').constraintSize({ maxWidth: 720 }).padding({ left: 16, right: 16, top: 10, bottom: 48 })
    }.width('100%').height('100%').align(Alignment.Top).scrollBar(BarState.Off)
  }
}
