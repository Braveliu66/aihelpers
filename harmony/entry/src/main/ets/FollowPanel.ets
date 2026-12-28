import { Session } from './Session'
import { Account } from './Account'
import { FollowRow, FollowSource, FollowState, FollowWatch, sources, sourceOf, followKey, parseFollow, watching,
  readFollow, changeSource, toggleWatch } from './FollowData'

@Extend(Text)
function followHint() {
  .fontSize(13).fontColor($r('app.color.muted')).lineHeight(20)
}

@Component
export struct FollowPanel {
  @ObjectLink s: Session
  private owner: Account | undefined = undefined
  private raw: string = ''
  private sequence: number = 0
  @State prefs: FollowState = parseFollow('')
  @State failed: boolean = false
  @State busy: boolean = false
  @State picking: string = ''
  @State issue: string = ''
  @State rows: FollowRow[] = []
  @State limit: number = 12

  aboutToAppear(): void {
    this.owner = this.s.account
    this.load()
  }

  aboutToDisappear(): void {
    this.sequence++
  }

  private active(): boolean {
    return !!this.owner && this.owner === this.s.account && !this.s.demo && this.s.signedIn
  }

  private load(): void {
    if (!this.active()) return
    try {
      this.raw = this.s.readLocal(followKey)
      this.prefs = parseFollow(this.raw)
      this.failed = false
      this.refresh()
    } catch {
      this.failed = true
    }
  }

  private apply(next: FollowState): void {
    if (!this.active() || this.failed) return
    if (this.raw !== this.s.readLocal(followKey)) {
      this.s.notify('关注记录已变化，请重新核对')
      this.load()
      return
    }
    const raw = JSON.stringify(next)
    if (!this.s.saveLocal(followKey, raw)) return
    this.prefs = next
    this.raw = raw
    this.refresh()
  }

  private change(source: FollowSource, on: boolean): void {
    if (on === this.prefs.enabled.includes(source.key) || (on && source.school && !this.s.school)) return
    if (!on && this.prefs.watches.some((w: FollowWatch) => w.source === source.key)) {
      this.getUIContext().showAlertDialog({
        title: '关闭' + source.label + '？', message: '将同时取消这一类的单项关注。',
        primaryButton: { value: '保留', action: () => {} },
        secondaryButton: { value: '关闭', action: () => this.apply(changeSource(this.prefs, source.key, false, false)) }
      })
    } else {
      this.apply(changeSource(this.prefs, source.key, on, this.s.school))
    }
  }

  private watch(row: FollowWatch): void {
    if (watching(this.prefs, row)) {
      this.apply(toggleWatch(this.prefs, row, this.s.school))
      return
    }
    this.getUIContext().showAlertDialog({
      title: '帮我盯着', message: row.title + '\n按' + (row.id ? '这条记录' : '同名项目') + '匹配，不会开启整个分类。',
      primaryButton: { value: '返回', action: () => {} },
      secondaryButton: { value: '确认关注', action: () => {
        if (this.active() && (!sourceOf(row.source).school || this.s.school) && !watching(this.prefs, row)) {
          this.apply(toggleWatch(this.prefs, row, this.s.school))
        }
      } }
    })
  }

  private async refresh(pick: string = ''): Promise<void> {
    if (!this.active()) return
    const turn = ++this.sequence
    const current = (): boolean => turn === this.sequence && this.active()
    this.picking = pick
    this.busy = true
    this.rows = []
    this.issue = ''
    this.limit = 12
    const warnings: string[] = []
    for (const source of sources) {
      const key = source.key
      if (pick ? key !== pick : !this.prefs.enabled.includes(key) &&
        !this.prefs.watches.some((w: FollowWatch) => w.source === key)) continue
      try {
        const rows = await readFollow(this.s, this.prefs, key, current, !!pick)
        if (!current()) return
        if (rows.length) this.rows = this.rows.concat(rows)
        else warnings.push(source.label + '暂无可核实项目')
      } catch {
        if (!current()) return
        warnings.push(source.label + '未能核实')
      }
    }
    if (current()) {
      this.issue = warnings.join(' · ')
      this.busy = false
    }
  }

  @Builder
  settings() {
    Text('主动分析来源').fontWeight(FontWeight.Bold).fontSize(18).fontColor($r('app.color.ink'))
    Text('弱陪伴 · 进入此页时核对已关注内容。仅在应用内显示，不发通知、不调用模型、不修改计划。').followHint()
    Text('只读本机记录和平台已有快照。选单项会临时查看该类记录，关闭分类会同时取消其单项关注。').followHint()
    if (!this.s.school) {
      Text('教务来源需要先核验学校身份。').followHint()
    }
    ForEach(sources, (source: FollowSource) => {
      Row({ space: 6 }) {
        Text(source.label).fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1)
        Button('选单项').fontSize(13).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .enabled(!source.school || this.s.school).onClick(() => this.refresh(source.key))
        Toggle({ type: ToggleType.Switch, isOn: this.prefs.enabled.includes(source.key) }).selectedColor('#007786')
          .accessibilityText(source.label).enabled(this.prefs.enabled.includes(source.key) || !source.school || this.s.school)
          .onChange((on: boolean) => this.change(source, on))
      }.width('100%')
    }, (source: FollowSource) => source.key)
    Divider().color($r('app.color.rule'))
    Text('单项关注 · ' + this.prefs.watches.length).fontWeight(FontWeight.Bold).fontSize(17).fontColor($r('app.color.ink'))
    ForEach(this.prefs.watches, (watch: FollowWatch) => {
      Row({ space: 8 }) {
        Text(sourceOf(watch.source).label + ' · ' + watch.title).layoutWeight(1).fontSize(15).fontColor($r('app.color.ink'))
        Button('取消关注').fontSize(13).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .onClick(() => this.watch(watch))
      }.width('100%')
    })
  }

  @Builder
  results() {
    Row({ space: 8 }) {
      Text(this.picking ? sourceOf(this.picking).label + ' · 选单项' : '关注动态').fontSize(18)
        .fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
      if (this.busy) {
        LoadingProgress().width(24).height(24)
      }
      Button(this.picking ? '返回关注' : '重新核对').fontSize(14).fontColor(Color.White).backgroundColor('#005E70')
        .enabled(!!this.picking || !this.busy).onClick(() => this.refresh())
    }.width('100%')
    if (this.issue) {
      Text(this.issue).followHint()
    }
    ForEach(this.rows.slice(0, this.limit), (row: FollowRow) => {
      if (!sourceOf(row.source).school || this.s.school) {
        Row({ space: 8 }) {
          Column({ space: 4 }) {
            Text(sourceOf(row.source).label).fontSize(12).fontColor($r('app.color.teal'))
            Text(row.title).fontSize(16).fontColor($r('app.color.ink'))
            Text(row.note).followHint()
          }.layoutWeight(1).alignItems(HorizontalAlign.Start)
          if (this.picking) {
            Button(watching(this.prefs, row) ? '取消关注' : '帮我盯着').fontSize(13)
              .fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam')).onClick(() => this.watch(row))
          } else {
            Button('查看').fontSize(13).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
              .onClick(() => this.s.open(row.page, row.param))
          }
        }.width('100%')
      }
    }, (row: FollowRow, index: number) => row.source + ':' + row.id + ':' + index)
    if (this.rows.length > this.limit) {
      Button('加载更多').fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
        .onClick(() => this.limit += 12)
    }
  }

  build() {
    Column({ space: 12 }) {
      if (!this.active()) {
        Text('登录后可按类别开启主动分析，访客不保存关注记录。').followHint()
        Button('账号登录').backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.s.open('账号登录'))
      } else if (this.failed) {
        Text('无法读取本机关注记录，已暂停写入。').followHint()
        Button('重试').backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.load())
      } else {
        if (this.picking || this.prefs.watches.length > 0 || this.prefs.enabled.length > 0) {
          this.results()
          Divider().color($r('app.color.rule'))
        }
        if (!this.picking) {
          this.settings()
        }
      }
    }.width('100%').padding(16).alignItems(HorizontalAlign.Start).borderRadius(20).backgroundColor($r('app.color.paper'))
  }
}
