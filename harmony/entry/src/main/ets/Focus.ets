import { Session } from './Session'
import { Clock, FocusEntry, remaining, syncClock, readHistory } from './FocusLogic'
import { localDay, duration } from './JournalData'

function hhmm(t: number): string {
  const d = new Date(t)
  return String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0')
}

@Component
export struct Focus {
  @ObjectLink s: Session
  @State private clock: Clock = new Clock()
  @State private now: number = Date.now()
  @State private history: FocusEntry[] = []
  @State private options: boolean = false
  @State private immersive: boolean = false
  private timer: number = -1
  private phases: string[] = ['专注', '短休息', '长休息']
  private modes: string[] = ['单轮', '手动', '整组循环']

  aboutToAppear(): void {
    this.act('check')
    const account = this.s.account
    this.timer = setInterval(() => {
      if (this.s.demo || this.s.account !== account) return
      this.now = Date.now()
      if (this.clock.status === 'run' && remaining(this.clock, this.now) === 0) {
        this.act('check')
        this.s.pulse()
      }
    }, 1000)
  }

  aboutToDisappear(): void {
    clearInterval(this.timer)
  }

  private act(action: string): void {
    this.now = Date.now()
    this.clock = syncClock(this.s, this.now, action)
    this.history = readHistory(this.s)
  }

  private confirm(action: string): void {
    const account = this.s.account
    const title = action === 'stop' ? '结束本轮' : '重新开始'
    this.getUIContext().showAlertDialog({
      title: title + '？',
      message: '已经投入的专注时间会记入统计，未完成的轮次不计入目标。',
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: title, action: () => {
        if (this.s.account === account && !this.s.demo) this.act(action)
      } }
    })
  }

  private change(i: number, value: number): void {
    const next = JSON.parse(JSON.stringify(this.clock)) as Clock
    if (i < 3) next.minutes[i] = value
    if (i === 3) next.every = value
    if (i === 4) next.goal = value
    if (i === 5) next.mode = value
    if (this.s.saveLocal('focusTimer', JSON.stringify(next))) this.clock = next
  }

  private countdown(): string {
    const seconds = Math.ceil(remaining(this.clock, this.now) / 1000)
    return String(Math.floor(seconds / 60)).padStart(2, '0') + ':' + String(seconds % 60).padStart(2, '0')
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
  setting(name: string, i: number, value: number, max: number) {
    Row({ space: 9 }) {
      Text(name).fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1)
      Button('−').width(40).enabled(value > 1).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => this.change(i, value - 1))
      Text(value.toString()).fontSize(16).width(40).textAlign(TextAlign.Center).fontColor($r('app.color.ink'))
      Button('＋').width(40).enabled(value < max).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => this.change(i, value + 1))
    }.width('100%')
  }

  @Builder
  settings() {
    Column({ space: 12 }) {
      Row({ space: 6 }) {
        ForEach(this.modes, (title: string, i: number) => {
          Button(title).fontSize(14).layoutWeight(1).backgroundColor(this.clock.mode === i ? '#005E70' : $r('app.color.foam'))
            .fontColor(this.clock.mode === i ? Color.White : $r('app.color.teal')).onClick(() => this.change(5, i))
        })
      }.width('100%')
      Text(['专注后自动休息，休息结束后停止。', '每个阶段都需要手动开始。', '轮流专注和休息，长休息结束后停止。'][this.clock.mode])
        .fontSize(13).fontColor($r('app.color.muted'))
      this.setting('专注（分）', 0, this.clock.minutes[0], 180)
      this.setting('短休息（分）', 1, this.clock.minutes[1], 60)
      this.setting('长休息（分）', 2, this.clock.minutes[2], 120)
      this.setting('长休息间隔（轮）', 3, this.clock.every, 12)
      this.setting('每日目标（个）', 4, this.clock.goal, 24)
      Text('时长从下一阶段生效。设置自动保存在本机。').fontSize(13).fontColor($r('app.color.muted'))
    }.padding(16).width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
  }

  @Builder
  dial() {
    Column({ space: 8 }) {
      Text((this.clock.status === 'run' ? '正在' : this.clock.status === 'pause' ? '已暂停 · ' : '准备') + this.phases[this.clock.phase])
        .fontSize(16).fontColor('#E6F6F5').margin({ top: 28 })
      Text(this.countdown()).fontSize(62).fontWeight(FontWeight.Bold).fontColor(Color.White)
      Text(this.clock.status === 'pause' ? '暂停期间不计时' :
        '预计 ' + hhmm(this.now + remaining(this.clock, this.now)) + ' 结束').fontSize(14).fontColor('#CCECEC')
      Image($r('app.media.mint_focus_coast')).width('100%').aspectRatio(320 / 150)
      Progress({ value: this.clock.status === 'idle' || this.clock.status === 'wait' ? 0 :
        100 * (1 - remaining(this.clock, this.now) / this.clock.duration), total: 100 })
        .width('84%').color('#8CDCDC').backgroundColor('#3D6D70').margin({ bottom: 20 })
    }.width('100%').backgroundColor('#103F44').borderRadius(28).clip(true)
  }

  build() {
    Column({ space: 13 }) {
      Row() {
        Button(this.options ? '收起设置' : '专注设置').fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .onClick(() => { this.options = !this.options; this.immersive = false })
        Blank()
        Button(this.immersive ? '退出沉浸' : '沉浸').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent)
          .onClick(() => { this.immersive = !this.immersive; this.options = false })
      }.width('100%')
      if (this.options) {
        this.settings()
      }
      this.dial()
      Text(this.modes[this.clock.mode] + '    ·    ' + this.round() + ' / ' + this.clock.every)
        .fontColor($r('app.color.muted')).fontSize(15)
      Button(this.clock.status === 'run' ? '暂停' : this.clock.status === 'pause' ? '继续' : '开始' + this.phases[this.clock.phase])
        .width('100%').height(52).backgroundColor('#005E70').fontColor(Color.White).fontSize(19)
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
      if (!this.immersive) {
        Column({ space: 12 }) {
          Row() {
            Text('今日专注\n' + duration(this.today().reduce((sum: number, item: FocusEntry) => sum + item.seconds, 0)))
              .fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1)
            Text('每日目标\n' + this.goalCount() + ' / ' + this.clock.goal + ' 个  ›').fontSize(15).fontColor($r('app.color.ink'))
          }.width('100%')
          Progress({ value: Math.min(this.goalCount(), this.clock.goal), total: this.clock.goal }).width('100%').color('#30A8AA')
        }.width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(20).onClick(() => this.s.open('数据统计'))
        Text('切回时会核对计时进度，暂不发送系统提醒。').fontColor($r('app.color.muted')).fontSize(13)
      }
    }.width('100%').constraintSize({ maxWidth: 550 })
  }
}
