import { FocusCoast } from './FocusCoast'
import { common } from '@kit.AbilityKit'
import { window } from '@kit.ArkUI'
import { Session } from './Session'
import { Clock, FocusEntry, FocusRound, remaining, clockChanged, syncClock, readHistory, applySettings, clockText,
  focusRounds, withoutRound } from './FocusLogic'
import { localDay, duration } from './JournalData'
import { FocusStats, hhmm } from './FocusStats'
import { FocusProgress } from './FocusProgress'

@Component
export struct Focus {
  @ObjectLink s: Session
  @Prop page: string = '番茄专注'
  @State private clock: Clock = new Clock()
  @State private draft: Clock = new Clock()
  @State private now: number = Date.now()
  @State private history: FocusEntry[] = []
  @State private latest: FocusRound | undefined = undefined
  @State private editing: FocusRound | undefined = undefined
  @State private flash: number = 0
  @State private wide: boolean = false
  private timer: number = -1
  @State private damaged: boolean = false
  private visible: boolean = false
  private awake: boolean = false
  private owner: string = ''
  private phases: string[] = ['专注', '短休息', '长休息']
  private modes: string[] = ['单轮', '手动', '整组循环']

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    this.act('check')
    this.draft = JSON.parse(JSON.stringify(this.clock)) as Clock
    this.timer = setInterval(() => {
      if (!this.visible || !this.valid()) return
      this.now = Date.now()
      if (this.clock.status === 'run' && (remaining(this.clock, this.now) === 0 || clockChanged(this.s,this.clock,this.now))) this.act('check')
    }, 1000)
  }

  aboutToDisappear(): void {
    clearInterval(this.timer)
    this.visible = false
    this.keepAwake()
  }

  private valid(): boolean {
    return !this.s.demo && (this.s.account?.username ?? '') === this.owner
  }

  private keepAwake(): void {
    const on = this.visible && this.clock.status === 'run' && this.clock.phase === 0 && !!this.clock.awake
    if (on === this.awake) return
    this.awake = on
    window.getLastWindow(this.getUIContext().getHostContext() as common.UIAbilityContext)
      .then((win: window.Window) => win.setWindowKeepScreenOn(this.awake))
      .catch(() => { if (on) this.s.notify('无法保持屏幕常亮') })
  }

  private act(action: string): void {
    if (!this.valid()) return
    this.now = Date.now()
    const before = this.history.length
    const previous = this.clock
    try {
      this.history = readHistory(this.s)
      this.clock = syncClock(this.s, this.now, action)
      this.history = readHistory(this.s)
      this.damaged = false
    } catch {
      this.damaged = true
      return
    }
    if (action === 'check' && previous.status === 'run' && previous.phase !== this.clock.phase &&
      this.clock.alert !== 1) this.s.pulse()
    if (before < this.history.length && previous.status !== 'idle') {
      const last = focusRounds(this.history).pop()
      this.latest = last
      if (last?.complete && this.now - last.end <= 5000) this.flash = this.now + 2600
    }
    if ((this.clock.phase === 0 && this.clock.status === 'run') || this.latest && this.latest.last >= this.history.length) {
      this.latest = undefined
    }
    this.keepAwake()
  }

  private confirm(action: string): void {
    const expected = this.s.readLocal('focusTimer')
    this.getUIContext().showAlertDialog({
      title: action === 'stop' ? '结束本轮？' : '重新开始专注？',
      message: '已专注的时间会保留，未完成的专注不计入番茄数。',
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: action === 'stop' ? '确认结束' : '重新开始', action: () => {
        if (this.valid() && expected === this.s.readLocal('focusTimer')) this.act(action)
      } }
    })
  }

  private remove(round?: FocusRound): void {
    const expected = JSON.stringify(this.history)
    this.getUIContext().showAlertDialog({
      title: round ? '删除本次专注？' : '清空本人全部专注记录？',
      message: '删除后无法恢复，统计和时间分配会同步更新。单独记录的待办进度会保留。',
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '确认删除', action: () => {
        if (!this.valid() || this.s.readLocal('focusHistory') !== expected) {
          this.s.notify('账号或专注记录已变化，请重新打开')
          return
        }
        const next: FocusEntry[] = round ? withoutRound(this.history, round) : []
        if (this.s.saveLocal('focusHistory', JSON.stringify(next))) this.history = next
      } }
    })
  }

  private change(i: number, value: number): void {
    if (i < 3) {
      const list = this.draft.minutes.slice()
      list[i] = value
      this.draft.minutes = list
    } else if (i === 3) this.draft.every = value
    else this.draft.goal = value
  }

  private round(): number {
    if (this.clock.phase === 2) return this.clock.every
    return Math.max(1, Math.min(this.clock.every, this.clock.rounds + (this.clock.phase === 0 ? 1 : 0)))
  }

  private today(): FocusEntry[] {
    return this.history.filter((e: FocusEntry) => localDay(e.end) === localDay(this.now))
  }

  private goalCount(): number {
    return this.today().filter((e: FocusEntry) => e.complete).length
  }

  @Builder
  setting(name: string, i: number, value: number, max: number, unit: string) {
    Row({ space: 8 }) {
      Text(name).fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1)
      Button('−').width(40).enabled(value > 1).backgroundColor(Color.Transparent).fontColor($r('app.color.teal'))
        .accessibilityText('减少' + name).onClick(() => this.change(i, value - 1))
      Text(value + ' ' + unit).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Button('＋').width(40).enabled(value < max).backgroundColor(Color.Transparent).fontColor($r('app.color.teal'))
        .accessibilityText('增加' + name).onClick(() => this.change(i, value + 1))
    }.width('100%')
    Slider({ value: value, min: 1, max: max, step: 1 }).width('100%').height(35).selectedColor($r('app.color.teal'))
      .accessibilityText(name).onChange((v: number) => this.change(i, Math.round(v)))
  }

  @Builder
  settings() {
    Column({ space: 12 }) {
      Text('运行模式').fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Row({ space: 6 }) {
        ForEach(this.modes, (title: string, i: number) => {
          Button(title).fontSize(14).layoutWeight(1).backgroundColor(this.draft.mode === i ? '#005E70' : $r('app.color.foam'))
            .fontColor(this.draft.mode === i ? Color.White : $r('app.color.teal')).onClick(() => this.draft.mode = i)
        })
      }.width('100%')
      Text(['专注后自动休息，休息结束后停止。', '每段结束后，等你手动开始下一段。', '自动交替专注与休息，长休息结束后停止。'][this.draft.mode])
        .fontSize(13).fontColor($r('app.color.muted'))
    }.padding(16).width('100%').alignItems(HorizontalAlign.Start).borderRadius(22).backgroundColor($r('app.color.paper'))
    Column() {
      Text('时长与目标').fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      this.setting('专注', 0, this.draft.minutes[0], 180, '分钟')
      this.setting('短休息', 1, this.draft.minutes[1], 60, '分钟')
      this.setting('长休息', 2, this.draft.minutes[2], 120, '分钟')
      this.setting('长休息间隔', 3, this.draft.every, 12, '轮')
      this.setting('每日目标', 4, this.draft.goal, 24, '个')
      Text('修改时长从下一阶段生效。').fontSize(13).fontColor($r('app.color.muted'))
    }.padding(16).width('100%').alignItems(HorizontalAlign.Start).borderRadius(22).backgroundColor($r('app.color.paper'))
    Column({ space: 12 }) {
      Text('到点提醒').fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Row() {
        Text('前台振动提醒').fontColor($r('app.color.ink')).layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: this.draft.alert !== 1 }).selectedColor($r('app.color.teal'))
          .onChange((on: boolean) => this.draft.alert = on ? 0 : 1)
      }
      Text('遵循触觉反馈设置，暂不发送后台通知。').fontSize(13).fontColor($r('app.color.muted'))
      Divider()
      Row() {
        Text('专注时保持屏幕常亮').fontColor($r('app.color.ink')).layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: !!this.draft.awake }).selectedColor($r('app.color.teal'))
          .onChange((on: boolean) => this.draft.awake = on)
      }
    }.padding(16).width('100%').alignItems(HorizontalAlign.Start).borderRadius(22).backgroundColor($r('app.color.paper'))
    Button('保存设置').width('100%').height(52).backgroundColor('#005E70').fontColor(Color.White)
      .onClick(() => {
        if (!this.valid()) return
        try {
          const next = syncClock(this.s, Date.now())
          applySettings(next, this.draft)
          if (this.s.saveLocal('focusTimer', JSON.stringify(next))) this.s.nav.pop()
        } catch { this.damaged = true }
      })
  }

  private phaseText(): string {
    const name = this.phases[this.clock.phase]
    if (this.clock.status === 'idle') return '准备专注'
    if (this.clock.status === 'pause') return name + '已暂停'
    return this.clock.status === 'wait' ? '下一段 · ' + name : name + '中'
  }

  @Builder
  dial() {
    Stack() {
      FocusCoast({ fraction: this.clock.status === 'idle' || this.clock.status === 'wait' ? 0 :
        1 - remaining(this.clock, this.now) / this.clock.duration, rest: this.clock.phase !== 0,
        tick: this.clock.status === 'run' ? Math.floor(this.now / 1000) : 0, immersive: this.page === '沉浸专注' })
      Column({ space: 4 }) {
        Text(this.phaseText()).letterSpacing(2).fontSize(16).fontColor($r('app.color.ink'))
        Text(clockText(remaining(this.clock, this.now))).fontFamily('monospace').maxLines(1)
          .maxFontSize(65).minFontSize(28).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text(this.flash > this.now ? '专注完成  ·  +1 个番茄' : this.clock.status === 'pause' ? '休息一下，随时继续' :
          '预计 ' + hhmm(this.now + remaining(this.clock, this.now)) + ' 结束').fontSize(14).fontColor($r('app.color.ink'))
      }.width('76%').translate({ y: -24 })
    }.width('100%').borderRadius(28).clip(true)
  }

  @Builder
  actions() {
    Column({ space: 10 }) {
      Row({ space: 5 }) {
        Text(this.modes[this.clock.mode]).fontColor($r('app.color.muted')).fontSize(13)
        ForEach([1,2,3,4,5,6,7,8,9,10,11,12].slice(0, this.clock.every), (n: number) => {
          Row().height(7).width(n === this.round() ? 18 : 7).borderRadius(5).backgroundColor($r('app.color.teal'))
            .opacity(n <= this.round() ? 1 : 0.17).animation({ duration: 200 })
        })
        Text('  ' + this.round() + ' / ' + this.clock.every).fontColor($r('app.color.muted')).fontSize(13)
      }
      Button(this.clock.status === 'run' ? '暂停' : this.clock.status === 'pause' ? '继续' : '开始' + this.phases[this.clock.phase])
        .width('100%').height(56).backgroundColor('#005E70').fontColor(Color.White).fontSize(20)
        .onClick(() => this.act('primary'))
      if (this.clock.status !== 'idle') {
        Row() {
          Button('结束').fontColor('#C44531').backgroundColor(Color.Transparent).onClick(() => this.confirm('stop'))
          if (this.clock.phase !== 0) {
            Button('跳过休息').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent).onClick(() => this.act('skip'))
          }
          Button('重新开始').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent).onClick(() => this.confirm('restart'))
        }
      }
      if (this.latest) {
        Row() {
          Button('记进度与分配时间').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.editing = this.latest)
          Button('跳过').backgroundColor(Color.Transparent).fontColor($r('app.color.teal')).onClick(() => this.latest = undefined)
        }
      }
      if (this.page !== '沉浸专注') {
        Column({ space: 10 }) {
          Row() {
            Column() {
              Text('今日专注').fontSize(13).fontColor($r('app.color.muted'))
              Text(duration(this.today().reduce((sum: number, item: FocusEntry) => sum + item.seconds, 0)))
                .fontSize(19).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
            }.alignItems(HorizontalAlign.Start).layoutWeight(1)
            Column() {
              Text('每日目标').fontSize(13).fontColor($r('app.color.muted'))
              Text(this.goalCount() + ' / ' + this.clock.goal + ' 个').fontSize(19).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
            }.alignItems(HorizontalAlign.End)
            Image($r('app.media.mint_chevron_right')).width(16).height(16).margin({ left: 8 })
          }.width('100%')
          Progress({ value: Math.min(this.goalCount(), this.clock.goal), total: this.clock.goal }).width('100%').color('#30A8AA')
        }.width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(22).onClick(() => this.s.open('专注统计'))
        Text('切回时会核对计时进度，暂不发送系统提醒。').fontColor($r('app.color.muted')).fontSize(13)
      }
    }.width('100%')
  }

  @Builder
  sheet() {
    if (this.editing) {
      FocusProgress({ s: this.s, round: this.editing, closePanel: () => {
        this.editing = undefined
        this.latest = undefined
        this.act('check')
      } })
    }
  }

  build() {
    Column({ space: 12 }) {
      if (this.damaged) {
        Text('专注记录暂时无法读取，已保留原数据。').fontColor($r('app.color.muted'))
        Button('重新读取').onClick(() => this.act('check'))
      } else if (this.page === '专注设置') {
        this.settings()
      } else if (this.page === '专注统计') {
        FocusStats({ history: this.history, today: localDay(this.now), remove: (r?: FocusRound) => this.remove(r),
          edit: (r: FocusRound) => this.editing = r })
      } else {
        Row({ space: 18 }) {
          Blank()
          if (this.page !== '沉浸专注') {
            Image($r('app.media.mint_chart_column')).width(24).height(24).fillColor($r('app.color.teal'))
              .accessibilityText('统计').onClick(() => this.s.open('专注统计'))
            Image($r('app.media.mint_settings')).width(24).height(24).fillColor($r('app.color.teal'))
              .accessibilityText('设置').onClick(() => this.s.open('专注设置'))
          }
          Button(this.page === '沉浸专注' ? '退出沉浸' : '沉浸').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent)
            .onClick(() => {
              if (this.page === '沉浸专注') this.s.nav.pop()
              else this.s.open('沉浸专注')
            })
        }.width('100%')
        if (this.wide) {
          Row({ space: 16 }) {
            Column() { this.dial() }.layoutWeight(115)
            Column() { this.actions() }.layoutWeight(100)
          }.width('100%')
        } else {
          this.dial()
          this.actions()
        }
      }
    }.width('100%').constraintSize({ maxWidth: this.page === '专注设置' ? 580 : 680 })
      .onAreaChange((_, area) => this.wide = Number(area.width) > 600)
      .onVisibleAreaChange([0], (visible: boolean) => {
        this.visible = visible
        if (visible) this.act('check')
        else this.keepAwake()
      })
      .bindSheet(this.editing !== undefined, this.sheet(), { backgroundColor: $r('app.color.paper'),
        onDisappear: () => this.editing = undefined })
  }
}
