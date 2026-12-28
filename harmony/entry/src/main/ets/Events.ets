import { Session } from './Session'
import { RemotePhoto } from './RemotePhoto'
import { Activity, Benefit, Choice, EventPage, Mark, benefits, sources, options, choices, beijingMinute, dates,
  shift, rangeQuery, detailQuery, filterChoices, scopeLabel, fit } from './EventData'
import { saved, refreshEvents, setSync, setMark, loadEventCard } from './EventService'

export { loadEventCard }

interface DayCell {
  day: string
  marked: boolean
}

@Extend(Text)
function eventCaption() {
  .fontSize(14).lineHeight(21).fontColor($r('app.color.muted'))
}

@Extend(Text)
function eventHeading() {
  .fontSize(17).fontWeight(FontWeight.Bold).lineHeight(25).fontColor($r('app.color.ink'))
}

@Component
export struct Events {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State data: EventPage | undefined = undefined
  @State tab: string = '推荐'
  @State section: string = '关注'
  @State now: string = beijingMinute(Date.now())
  @State day: string = beijingMinute(Date.now()).slice(0, 10)
  @State week: boolean = false
  @State filters: string[] = options.map((group: string[]) => group[0])
  @State search: string = ''
  @State only: boolean = false
  @State expanded: boolean = false
  @State busy: boolean = false
  @State errorText: string = ''
  @State selected: string = ''
  private timer: number = -1
  private generation: number = 0
  private ownerId: string = ''
  private publishedByMe: boolean = false

  aboutToAppear(): void {
    if (this.page === '我的活动') this.tab = '我的'
    if (this.page === '活动详情') {
      this.publishedByMe = this.param.startsWith('mine:')
      const key = this.publishedByMe ? this.param.slice(5) : this.param
      this.ownerId = key.slice(0, 36)
      this.selected = key.slice(37)
    }
    this.timer = setInterval(() => { this.now = beijingMinute(Date.now()) }, 60000)
    this.load()
  }

  aboutToDisappear(): void {
    this.generation++
    clearInterval(this.timer)
  }

  fail(message: string): void {
    if (['HTTP 401', 'HTTP 403', 'HTTP 404'].includes(message)) {
      this.s.replace('活动日历', [])
      this.data = undefined
    }
    this.errorText = message === 'HTTP 403' ? '请先核实威海校区教务身份' :
      message === 'HTTP 404' ? '活动已不可见' : message === 'HTTP 401' ? '请重新登录' :
        message === 'Local save' ? '本机保存失败，请刷新核对状态' : '暂时无法核对活动，请刷新重试'
  }

  async load(): Promise<void> {
    const owner = this.s.account
    if (!owner || this.s.demo || !this.s.signedIn) return
    const seq = ++this.generation
    this.errorText = ''
    this.data = undefined
    this.busy = true
    try {
      const mine = this.tab === '我的'
      const calendar = this.tab === '日历'
      const query = this.page === '活动详情' ? detailQuery(this.ownerId, this.publishedByMe) :
        mine && this.section === '发布' ? 'mine=true' : rangeQuery(calendar ? this.day : this.now.slice(0, 10), calendar)
      const page = await refreshEvents(this.s, query, false, mine && this.section !== '发布')
      if (seq !== this.generation || this.s.account !== owner) return
      if (this.page === '活动详情' && (page.items.length !== 1 || page.items[0].id !== this.ownerId)) {
        throw new Error('HTTP 404')
      }
      if (this.page === '活动详情' && !this.selected) this.selected = page.items[0].sessions[0].id
      this.data = page
    } catch (error) {
      if (seq === this.generation && this.s.account === owner) this.fail((error as Error).message)
    } finally {
      if (seq === this.generation) this.busy = false
    }
  }

  async change(next?: Mark): Promise<void> {
    const owner = this.s.account
    if (!owner || this.busy || this.s.demo) return
    this.busy = true
    this.errorText = ''
    try {
      if (next) await setMark(this.s, next)
      else await setSync(this.s, !saved(this.s).sync)
      if (owner !== this.s.account) return
      if (!next) await this.load()
      if (owner === this.s.account) loadEventCard(this.s)
    } catch (error) {
      if (owner === this.s.account) this.fail((error as Error).message)
    } finally {
      this.busy = false
    }
  }

  all(): Choice[] {
    if (!this.data) return []
    return choices(this.data, saved(this.s).items, this.now)
  }

  visible(): Choice[] {
    return filterChoices(this.all(), this.filters, this.search, this.only, this.now.slice(0, 10), this.tab === '我的')
  }

  rows(): Choice[] {
    const today = this.now.slice(0, 10)
    const end = shift(today, 30)
    const found = new Set<string>()
    const list = this.visible().filter((c: Choice) => {
      const day = c.slot.start.slice(0, 10)
      if (this.tab === '日历') return day === this.day
      if (this.tab === '我的') {
        if (this.section === '关注') return c.mark.followed
        if (this.section === '报名') return c.mark.registered
      } else if (c.event.state !== 'published' || day < today || day > end) return false
      if (found.has(c.event.id)) return false
      found.add(c.event.id)
      return true
    })
    if (this.tab !== '推荐') list.sort((a: Choice, b: Choice) => a.slot.start.localeCompare(b.slot.start))
    return list
  }

  calendarDays(): DayCell[] {
    const grid = dates(this.day)
    const start = Math.floor(grid.indexOf(this.day) / 7) * 7
    const shown = this.week ? grid.slice(start, start + 7) : grid
    const active = new Set<string>(this.visible().map((c: Choice) => c.slot.start.slice(0, 10)))
    return shown.map((d: string): DayCell => ({ day: d, marked: active.has(d) }))
  }

  move(day: string): void {
    const reload = day.slice(0, 7) !== this.day.slice(0, 7)
    this.day = day
    if (reload) this.load()
  }

  step(n: number): void {
    if (this.week) this.move(shift(this.day, n * 7))
    else this.move(shift(this.day.slice(0, 8) + '01', n < 0 ? -1 : 31).slice(0, 8) + '01')
  }

  @Styles
  panel() {
    .width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(20)
  }

  @Builder
  action(label: string, run: () => void) {
    Button(label).fontSize(14).height(36).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
      .onClick(run)
  }

  @Builder
  chips(names: string[], index: number) {
    Scroll() {
      Row({ space: 6 }) {
        ForEach(names, (name: string) => {
          Button(name).height(34).padding({ left: 13, right: 13 }).fontSize(14)
            .backgroundColor((index === -1 ? this.section : this.filters[index]) === name ? '#005E70' : $r('app.color.paper'))
            .fontColor((index === -1 ? this.section : this.filters[index]) === name ? Color.White : $r('app.color.ink'))
            .onClick(() => {
              if (index === -1) {
                this.section = name
                this.load()
              } else {
                this.filters = this.filters.map((old: string, i: number) => i === index ? name : old)
              }
            })
        }, (name: string) => name)
      }
    }.width('100%').scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).align(Alignment.Start)
  }

  @Builder
  eventFilters() {
    Row({ space: 8 }) {
      if (this.page !== '我的活动') {
        Button('推荐').height(36).fontSize(15).backgroundColor(this.tab === '推荐' ? '#005E70' : $r('app.color.paper'))
          .fontColor(this.tab === '推荐' ? Color.White : $r('app.color.teal'))
          .onClick(() => { this.tab = '推荐'; this.load() })
        Button('日历').height(36).fontSize(15).backgroundColor(this.tab === '日历' ? '#005E70' : $r('app.color.paper'))
          .fontColor(this.tab === '日历' ? Color.White : $r('app.color.teal'))
          .onClick(() => { this.tab = '日历'; this.load() })
        this.action('我的', () => this.s.open('我的活动'))
      }
      Blank()
      Image($r('app.media.mint_sliders_horizontal')).width(36).height(36).padding(8).backgroundColor($r('app.color.paper')).borderRadius(18)
        .accessibilityText('筛选').onClick(() => this.expanded = !this.expanded)
    }.width('100%')
    if (this.expanded) {
      Search({ value: this.search, placeholder: '活动、主办方或地点' }).height(44).backgroundColor($r('app.color.paper'))
        .onChange((text: string) => this.search = text)
      ForEach(options, (group: string[], index: number) => {
        this.chips(group, index)
      })
      Row() {
        Checkbox().select(this.only).onChange((on: boolean) => this.only = on)
        Text('只看可优先考虑的场次').eventCaption().layoutWeight(1)
        this.action('重置', () => {
          this.filters = options.map((g: string[]) => g[0])
          this.search = ''
          this.only = false
        })
      }.width('100%')
    } else if (this.search || this.only || this.filters.some((v: string, i: number) => v !== options[i][0])) {
      this.action('筛选中 · 调整条件 ›', () => this.expanded = true)
    }
    if (this.tab === '我的') {
      this.chips(['关注', '报名', '发布'], -1)
    }
  }

  @Builder
  calendar() {
    Column({ space: 10 }) {
      Row({ space: 8 }) {
        this.action('‹', () => this.step(-1))
        Text(this.day.slice(0, 7)).eventHeading().layoutWeight(1).textAlign(TextAlign.Center)
        this.action('›', () => this.step(1))
        this.action(this.week ? '月' : '周', () => this.week = !this.week)
      }.width('100%')
      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(['一', '二', '三', '四', '五', '六', '日'], (label: string) => {
          Text(label).eventCaption().width('14.28%').height(28).textAlign(TextAlign.Center)
        })
        ForEach(this.calendarDays(), (cell: DayCell) => {
          Column({ space: 3 }) {
            Text(Number(cell.day.slice(8)).toString()).fontSize(14).fontColor(cell.day === this.day ? Color.White :
              cell.day.slice(0, 7) === this.day.slice(0, 7) ? $r('app.color.ink') : $r('app.color.muted'))
            Circle().width(5).height(5).fill(cell.day === this.day ? Color.White : $r('app.color.teal'))
              .opacity(cell.marked ? 1 : 0)
          }.width('14.28%').height(42).justifyContent(FlexAlign.Center).borderRadius(16)
            .backgroundColor(cell.day === this.day ? '#005E70' : cell.day === this.now.slice(0, 10) ? $r('app.color.foam') : Color.Transparent)
            .onClick(() => this.move(cell.day))
        }, (cell: DayCell) => cell.day + cell.marked)
      }.width('100%')
      this.action('回到今天', () => this.move(this.now.slice(0, 10)))
    }.panel().padding(10)
  }

  @Builder
  item(row: Choice, featured: boolean) {
    Column({ space: 7 }) {
      Text((featured ? '为你推荐  /  ' : '') + row.event.kind + ' · ' + sources[row.event.source])
        .fontSize(13).fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
      Text(row.event.title).eventHeading().fontSize(featured ? 22 : 17).maxLines(3).textOverflow({ overflow: TextOverflow.Ellipsis })
      Text(row.slot.start.replace('T', ' ') + '  ·  ' + (row.slot.place || '地点待定')).eventCaption()
      if (row.reason !== row.event.kind) {
        Text(row.reason).eventCaption().fontColor($r('app.color.amber'))
      }
      Text((row.event.nickname || '校方公开信息') + (row.event.sessions.length > 1 ? '  ·  共 ' + row.event.sessions.length + ' 场' : ''))
        .eventCaption()
    }.panel().alignItems(HorizontalAlign.Start).backgroundColor(featured ? $r('app.color.foam') : $r('app.color.paper'))
      .onClick(() => this.s.open('活动详情', (this.tab === '我的' && this.section === '发布' ? 'mine:' : '') +
        row.event.id + ':' + row.slot.id))
  }

  @Builder
  listing() {
    Row() {
      Text((this.tab === '日历' ? this.day : this.tab === '我的' ? '我的' + this.section : '近期活动') + '  ' + this.rows().length)
        .eventHeading().layoutWeight(1)
      this.action('刷新', () => this.load())
    }.width('100%')
    if (this.tab === '推荐') {
      Text('未来 30 天 · 北京时间').eventCaption().width('100%')
    }
    ForEach(this.rows(), (row: Choice, i: number) => {
      this.item(row, this.tab === '推荐' && i === 0 && row.primary)
    }, (row: Choice, i: number) => row.event.id + ':' + row.slot.id + ':' + row.event.version + ':' + row.reason + ':' + i)
    if (!this.rows().length && !this.busy && !this.errorText) {
      Text('暂无符合条件的场次').eventCaption().padding(16)
    }
  }

  @Builder
  recognition(event: Activity) {
    Column({ space: 8 }) {
      Text('认定与条件').eventHeading()
      if (!event.benefits.length) {
        Text('未注明学分或其他认定').eventCaption()
      } else {
        Text(event.creditVerified ? '认定依据已核对' : event.verified ? '组织声明 · 未核对' :
          event.source === 'school' ? '官网信息 · 未核对认定' : '同学线索 · 未核对').eventCaption()
        ForEach(event.benefits, (b: Benefit) => {
          Text(benefits[b.type] + ' · ' + (b.amount ? b.amount + (b.unit ?? '') : '数量未说明')).eventHeading()
          Text(scopeLabel(b.scope) + ' · ' + (this.data ? fit(b.scope, this.data.me) : '待核对')).eventCaption()
          if (b.label || b.condition) {
            Text([b.label, b.condition].filter((v: string | undefined) => !!v).join(' · ')).eventCaption()
          }
        })
        Text('实际认定以审核结果为准').eventCaption()
      }
    }.panel().alignItems(HorizontalAlign.Start)
  }

  @Builder
  detail(row: Choice) {
    Column({ space: 10 }) {
      Text(row.event.kind + ' · ' + sources[row.event.source] + ' · ' + row.event.nickname).eventCaption()
      Text(row.event.title).eventHeading().fontSize(22).lineHeight(31)
      if (row.event.poster) {
        RemotePhoto({ s: this.s, path: 'campus/events/photos/' + row.event.poster })
      }
      if (row.event.host) {
        Text('主办方  ' + row.event.host).eventCaption()
      }
      if (row.event.summary) {
        Text(row.event.summary).fontSize(15).lineHeight(23).fontColor($r('app.color.ink'))
      }
      if (row.event.note) {
        Text(row.event.note).eventCaption().fontColor($r('app.color.amber'))
      }
    }.panel().alignItems(HorizontalAlign.Start)
    Column({ space: 9 }) {
      Text(row.slot.start.replace('T', ' ') + ' – ' + (row.slot.end?.replace('T', ' ') || '结束待定'))
        .eventHeading().fontColor($r('app.color.teal'))
      Text(row.slot.place || '地点待定').eventHeading()
      if (row.slot.limit) {
        Text('限额 ' + row.slot.limit + ' 人 · 非剩余名额').eventCaption()
      }
      if (row.slot.opens) {
        Text('开放报名  ' + row.slot.opens.replace('T', ' ')).eventCaption()
      }
      if (row.slot.deadline) {
        Text('报名截止  ' + row.slot.deadline.replace('T', ' ')).eventCaption()
      }
      if (row.slot.instructions) {
        Text(row.slot.instructions).eventCaption()
      }
      if (row.event.qr) {
        Text('报名二维码 · 提交前请核对主办方').eventCaption()
        RemotePhoto({ s: this.s, path: 'campus/events/photos/' + row.event.qr })
      }
      if (row.slot.signup) {
        Text('报名方式  ' + row.slot.signup).eventCaption().copyOption(CopyOptions.LocalDevice)
      }
      if (row.reason !== row.event.kind) {
        Text(row.reason).eventCaption().fontColor($r('app.color.amber'))
      }
      Text('可见范围  ' + scopeLabel(row.event.visible)).eventCaption()
      if (row.event.source === 'school' && row.fit === '待核对') {
        Text('参加资格待核对，请以校方原文为准').eventCaption()
      } else {
        Text('参加范围  ' + scopeLabel(row.event.eligible) + ' · ' + row.fit).eventCaption()
      }
      Text('所有时间均为北京时间。请向主办方报名，完成后自行标记，标记不占名额。').eventCaption()
      if (row.event.state === 'published' || row.mark.followed || row.mark.registered) {
        Row({ space: 8 }) {
          Button(row.mark.followed ? '取消关注' : '关注').layoutWeight(1).fontSize(14)
            .fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
            .enabled(!this.busy && (row.event.state === 'published' || row.mark.followed))
            .onClick(() => this.change({ id: row.event.id, session: row.slot.id,
              followed: !row.mark.followed, registered: row.mark.registered }))
          Button(row.mark.registered ? '撤销报名标记' : '标记已报名').layoutWeight(1.4).fontSize(14)
            .fontColor(Color.White).backgroundColor('#005E70').enabled(!this.busy && (row.signup || row.mark.registered))
            .onClick(() => this.change({ id: row.event.id, session: row.slot.id,
              followed: row.mark.followed, registered: !row.mark.registered }))
        }.width('100%')
      }
    }.panel().alignItems(HorizontalAlign.Start)
    this.recognition(row.event)
  }

  @Builder
  details() {
    if (this.all().length > 1) {
      Scroll() {
        Row({ space: 8 }) {
          ForEach(this.all().sort((a: Choice, b: Choice) => a.slot.start.localeCompare(b.slot.start)), (item: Choice) => {
            Button(item.slot.start.slice(5).replace('T', ' ')).height(35).fontSize(14)
              .fontColor(this.selected === item.slot.id ? Color.White : $r('app.color.teal'))
              .backgroundColor(this.selected === item.slot.id ? '#005E70' : $r('app.color.paper'))
              .onClick(() => this.selected = item.slot.id)
          }, (item: Choice) => item.slot.id)
        }
      }.width('100%').scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
    }
    ForEach(this.all().filter((row: Choice) => row.slot.id === this.selected), (row: Choice) => {
      this.detail(row)
    }, (row: Choice) => JSON.stringify(row))
    if (!this.all().some((row: Choice) => row.slot.id === this.selected)) {
      Text('场次已变化，请返回活动日历重新选择').eventCaption()
    }
  }

  @Builder
  syncOptions() {
    Column({ space: 7 }) {
      Text(saved(this.s).sync ? '关注和报名标记已开启账号同步。关闭后保留本机和账号中已有的记录。' :
        '标记仅保存在本机当前账号下。开启同步后，将合并本机和账号里的关注与报名标记。').eventCaption()
      Button(saved(this.s).sync ? '关闭标记同步' : '开启标记同步').fontSize(14).fontColor($r('app.color.teal'))
        .backgroundColor($r('app.color.foam')).enabled(!this.busy).onClick(() => this.change())
    }.panel().alignItems(HorizontalAlign.Start)
  }

  build() {
    Column({ space: 12 }) {
      if (!this.s.signedIn || this.s.demo) {
        Text('登录后可查看本校活动').eventCaption()
        this.action('教务处登录', () => this.s.open('教务处登录'))
        this.action('账号登录', () => this.s.open('账号登录'))
      } else {
        if (this.page !== '活动详情') {
          this.eventFilters()
        }
        if (this.busy) {
          LoadingProgress().width(32).height(32).color($r('app.color.teal'))
        }
        if (this.errorText) {
          Text(this.errorText).eventCaption()
          this.action('刷新', () => this.load())
        }
        if (this.data) {
          if (this.page === '活动详情') {
            this.details()
          } else {
            if (this.tab === '日历') {
              this.calendar()
            }
            this.listing()
          }
        }
        if ((this.data || saved(this.s).sync) && (this.tab === '我的' || this.page === '活动详情')) {
          this.syncOptions()
        }
      }
    }.width('100%')
  }
}
