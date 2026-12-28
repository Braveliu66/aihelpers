import { Session } from './Session'
import { channels, Conditions, moveTab, tabs, validRange } from './Feed'

interface Options {
  degrees: string[]
  majors: string[]
}

@Component
export struct CampusFilters {
  @ObjectLink s: Session
  jobs: boolean = false
  current: Conditions = new Conditions()
  order: string[] = []
  apply: (value: Conditions) => void = () => {}
  save: (value: string[]) => void = () => {}
  @State draft: Conditions = new Conditions()
  @State sorted: string[] = []
  @State invalid: boolean = false
  @State picking: boolean = false
  @State keyword: string = ''
  @State degrees: string[] = []
  @State majors: string[] = []
  @State loading: boolean = false
  @State failed: boolean = false
  private closed: boolean = false

  aboutToAppear(): void {
    this.draft = this.current.copy()
    this.sorted = this.order.slice()
    if (this.jobs && !this.sorted.length) this.options()
  }

  aboutToDisappear(): void {
    this.closed = true
  }

  accept(raw: string): void {
    const data = JSON.parse(raw) as Options
    if (!Array.isArray(data.degrees) || !Array.isArray(data.majors)) throw new Error('Invalid options')
    this.degrees = data.degrees
    this.majors = data.majors
    this.loading = false
  }

  async options(): Promise<void> {
    const owner = this.s.account
    if (!owner || this.s.demo) return
    const path = 'campus/job-options'
    this.loading = true
    try {
      const preview = this.s.cache.preview(path)
      if (preview) this.accept(preview)
    } catch { this.loading = true }
    try {
      const raw = await this.s.api(path)
      if (!this.closed && owner === this.s.account) this.accept(raw)
    } catch {
      if (this.closed || owner !== this.s.account) return
      this.degrees = []
      this.majors = []
      this.loading = false
      this.failed = true
    }
  }

  matches(): string[] {
    const key = this.keyword.trim().toLowerCase()
    return this.majors.filter((major: string) => major.toLowerCase().includes(key))
  }

  select(name: string): void {
    this.draft.major = name
    this.picking = false
  }

  @Builder
  button(label: string, primary: boolean, run: () => void) {
    Button(label).backgroundColor(primary ? $r('app.color.teal') : $r('app.color.foam'))
      .fontColor(primary ? Color.White : $r('app.color.teal')).fontSize(15).layoutWeight(primary ? 1.5 : 1).onClick(run)
  }

  @Builder
  sorting() {
    ForEach(this.sorted, (key: string, index: number) => {
      Row() {
        Text(String(index + 1)).width(26).fontColor($r('app.color.teal'))
        Text(channels[key]).layoutWeight(1).fontColor($r('app.color.ink'))
        ForEach([-1, 1], (step: number) => {
          Image(step < 0 ? $r('app.media.mint_chevron_up') : $r('app.media.mint_chevron_down'))
            .width(44).height(44).padding(12).accessibilityText((step < 0 ? '上移' : '下移') + channels[key])
            .opacity(index + step < 0 || index + step >= this.sorted.length ? 0.25 : 1)
            .enabled(index + step >= 0 && index + step < this.sorted.length)
            .onClick(() => this.sorted = moveTab(this.sorted, index, index + step))
        })
      }.width('100%')
    }, (key: string, index: number) => key + index)
    Row({ space: 10 }) {
      this.button('恢复默认', false, () => this.sorted = tabs(true))
      this.button('保存', true, () => this.save(this.sorted))
    }.width('100%')
  }

  @Builder
  picker() {
    TextInput({ text: this.keyword, placeholder: '专业名称或关键词' }).maxLength(128)
      .onChange((value: string) => this.keyword = value)
    Button('不限专业').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent).onClick(() => this.select(''))
    if (!this.matches().length) {
      Text('暂无对应选项，可直接使用关键词。').fontSize(14).fontColor($r('app.color.muted'))
    } else {
      List() {
        ForEach(this.matches(), (name: string) => {
          ListItem() {
            Text(name).width('100%').padding({ top: 14, bottom: 14 })
              .fontColor(this.draft.major === name ? $r('app.color.teal') : $r('app.color.ink'))
              .onClick(() => this.select(name))
          }
        }, (name: string) => name)
      }.width('100%').height(260)
    }
    Row({ space: 10 }) {
      this.button('返回', false, () => this.picking = false)
      Button('使用关键词').layoutWeight(1.5).backgroundColor($r('app.color.teal'))
        .enabled(!!this.keyword.trim()).onClick(() => this.select(this.keyword.trim()))
    }.width('100%')
  }

  @Builder
  recruitment() {
    Text('学历').fontWeight(FontWeight.Medium).fontColor($r('app.color.ink'))
    if (this.loading) {
      LoadingProgress().width(28).height(28)
    } else if (this.failed) {
      Text('选项加载失败，可重新打开筛选或输入专业关键词。').fontSize(14).fontColor($r('app.color.muted'))
    }
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(Array.from(new Set<string>([''].concat(this.degrees, this.draft.degree))), (name: string) => {
        Button(name || '不限').fontSize(14).margin({ right: 6, bottom: 6 })
          .backgroundColor(this.draft.degree === name ? $r('app.color.teal') : $r('app.color.foam'))
          .fontColor(this.draft.degree === name ? Color.White : $r('app.color.teal'))
          .onClick(() => this.draft.degree = name)
      }, (name: string) => name)
    }
    Button('专业    ' + (this.draft.major || '不限')).width('100%').backgroundColor($r('app.color.foam'))
      .fontColor($r('app.color.teal')).enabled(!this.loading).onClick(() => {
        this.keyword = this.draft.major
        this.picking = true
      })
    Text('招聘未注明学历或专业时，该项按符合处理。').fontSize(13).fontColor($r('app.color.muted'))
  }

  @Builder
  fields() {
    if (this.jobs) {
      this.recruitment()
    }
    Text(this.jobs ? '招聘单位' : '发布单位').fontColor($r('app.color.ink'))
    TextInput({ text: this.draft.publisher }).maxLength(128).onChange((v: string) => this.draft.publisher = v)
    Text('发布起始日期').fontColor($r('app.color.ink'))
    TextInput({ text: this.draft.from, placeholder: '年-月-日' }).onChange((v: string) => this.draft.from = v.trim())
    Text('发布结束日期').fontColor($r('app.color.ink'))
    TextInput({ text: this.draft.to, placeholder: '年-月-日' }).onChange((v: string) => this.draft.to = v.trim())
    if (this.invalid) {
      Text('请输入正确的日期范围，例如 2026-12-01').fontSize(14).fontColor('#B3261E')
    }
    Row({ space: 10 }) {
      this.button('重置条件', false, () => {
        this.draft = new Conditions()
        this.invalid = false
      })
      this.button('应用', true, () => {
        this.invalid = !validRange(this.draft.from, this.draft.to)
        if (!this.invalid) this.apply(this.draft.copy())
      })
    }.width('100%')
  }

  build() {
    Scroll() {
      Column({ space: 12 }) {
        Text(this.sorted.length ? '校招栏目排序' : this.picking ? '选择专业' : '筛选信息')
          .fontSize(20).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        if (this.sorted.length) {
          this.sorting()
        } else if (this.picking) {
          this.picker()
        } else {
          this.fields()
        }
      }.alignItems(HorizontalAlign.Start).width('100%').padding(20)
    }.width('100%').align(Alignment.Top)
  }
}
