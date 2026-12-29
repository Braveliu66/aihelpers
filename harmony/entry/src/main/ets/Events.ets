import { common } from '@kit.AbilityKit'
import { EventEditor } from './EventEditor'
import { EventSettings } from './EventSettings'
import { Session } from './Session'
import { RemotePhoto } from './RemotePhoto'
import { ProfileAvatar } from './ProfileAvatar'
import { Activity, Benefit, Choice, EventPage, Mark, benefits, sources, options, choices, beijingMinute, dates,
  Block, linkHost, moveMonth, eventRows, shift, rangeQuery, detailQuery, filterChoices, scopeLabel, fit,
  canManage, publisher, revoked } from './EventData'
import { eventAction, eventAgenda, eventDays, EventAgenda, eventPreferences, saved, refreshEvents,
  setSync, setMark, loadEventCard } from './EventService'

export { loadEventCard }

interface DayCell {
  day: string
  marked: boolean
  scheduled: boolean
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
  @State actionName: string = ''
  @State note: string = ''
  private timer: number = -1
  private generation: number = 0
  private ownerId: string = ''
  private publishedByMe: boolean = false
  private agendaKey: string = ''
  private cachedAgenda: EventAgenda = new EventAgenda()

  aboutToAppear(): void {
    if (this.page === '偏好与目标') return
    if (this.page === '我的活动') {
      this.tab = '我的'
      if (this.param === '发布') this.section = '发布'
    }
    if (this.page === '编辑活动') {
      this.ownerId = this.param
      this.publishedByMe = true
    }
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
    if (['HTTP 401', 'HTTP 403', 'HTTP 404', 'HTTP 409'].includes(message)) {
      this.s.replace('活动日历', [])
      this.data = undefined
    }
    this.errorText = message === 'HTTP 409' ? '活动版本已变化，请刷新后重新核对' : message === 'HTTP 403' ? '请核对威海校区教务身份和当前发布权限' :
      message === 'HTTP 404' ? '活动已不可见' : message === 'HTTP 401' ? '请重新登录' :
        message === 'Local save' ? '本机保存失败，请刷新核对状态' : '暂时无法核对活动，请刷新重试'
  }

  async load(): Promise<void> {
    const owner = this.s.account
    if (!owner || this.s.demo || !this.s.signedIn) return
    const seq = ++this.generation
    this.errorText = ''
    this.actionName = ''
    this.note = ''
    this.data = undefined
    this.busy = true
    try {
      const mine = this.tab === '我的'
      const calendar = this.tab === '日历'
      const query = this.page === '活动详情' || this.page === '编辑活动' ? detailQuery(this.ownerId, this.publishedByMe) :
        mine && this.section === '发布' ? 'mine=true' : rangeQuery(calendar ? this.day : this.now.slice(0, 10), calendar)
      const page = await refreshEvents(this.s, query, false, mine && this.section !== '发布')
      if (seq !== this.generation || this.s.account !== owner) return
      if ((this.page === '活动详情' || this.page === '编辑活动') && (page.items.length !== 1 || page.items[0].id !== this.ownerId)) {
        throw new Error('HTTP 404')
      }
      if (this.page === '编辑活动' && !canManage(page.items[0], page.me)) throw new Error('HTTP 403')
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
    const prefs = eventPreferences(this.s)
    const agenda = this.agenda()
    return choices(this.data, saved(this.s).items, this.now, prefs, agenda.blocks, agenda.uncertain)
  }

  visible(): Choice[] {
    return filterChoices(this.all(), this.filters, this.search, this.only, this.now.slice(0, 10), this.tab === '我的')
  }

  rows(): Choice[] {
    return eventRows(this.visible(), this.tab, this.section, this.day, this.now.slice(0, 10))
  }

  agenda(): EventAgenda {
    if (!this.data) return new EventAgenda()
    const key = JSON.stringify([this.generation, this.s.identityRevision, this.s.school, this.s.schoolRevision,
      this.s.homeRevision, this.s.taskEpoch, this.now, this.s.rows('event-preferences')[0]])
    if (this.agendaKey !== key) {
      const days = eventDays(this.data)
      if (this.tab === '日历') days.push(...dates(this.day).filter((d: string) => !days.includes(d)))
      this.cachedAgenda = eventAgenda(this.s, eventPreferences(this.s), days)
      this.agendaKey = key
    }
    return this.cachedAgenda
  }

  publishDay(): string {
    const today = this.now.slice(0, 10)
    return this.param > today && /^\d{4}-\d\d-\d\d$/.test(this.param) ? this.param : shift(today, 1)
  }

  visit(link: string): void {
    if (!linkHost(link)) return
    const context = this.getUIContext().getHostContext() as common.UIAbilityContext
    context.openLink(link).catch(() => this.s.notify('无法打开链接，请检查网址或浏览器'))
  }

  mark(row: Choice, followed: boolean, registered: boolean, attended: boolean): void {
    this.change({ id: row.event.id, session: row.slot.id, followed: followed, registered: registered,
      attended: attended, version: row.event.version })
  }

  async respond(event: Activity): Promise<void> {
    const owner = this.s.account
    if (!owner || this.busy || !this.actionName) return
    const seq = this.generation
    const cancel = this.actionName === '取消活动'
    this.busy = true
    try {
      await eventAction(this.s, event, cancel, this.note)
      if (this.s.account !== owner || this.generation !== seq) return
      this.actionName = ''
      this.s.notify(cancel ? '活动已取消' : '反馈已提交')
      if (cancel) {
        loadEventCard(this.s)
        await this.load()
      }
    } catch (error) {
      if (this.s.account === owner && this.generation === seq) this.fail((error as Error).message)
    } finally {
      this.busy = false
    }
  }

  calendarDays(): DayCell[] {
    const grid = dates(this.day)
    const start = Math.floor(grid.indexOf(this.day) / 7) * 7
    const shown = this.week ? grid.slice(start, start + 7) : grid
    const active = new Set<string>(this.visible().map((c: Choice) => c.slot.start.slice(0, 10)))
    const planned = new Set<string>(this.agenda().blocks.map((b: Block) => b.start.slice(0, 10)))
    return shown.map((d: string): DayCell => ({ day: d, marked: active.has(d), scheduled: planned.has(d) }))
  }

  move(day: string): void {
    const reload = day.slice(0, 7) !== this.day.slice(0, 7)
    this.day = day
    if (reload) this.load()
  }

  step(n: number): void {
    if (this.week) this.move(shift(this.day, n * 7))
    else this.move(moveMonth(this.day, n))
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
    if (this.data) {
      Row({ space: 8 }) {
        this.action('偏好与目标', () => this.s.open('偏好与目标'))
        this.action('＋ 发布活动', () => this.s.open('发布活动', this.tab === '日历' ? this.day : ''))
      }.width('100%').justifyContent(FlexAlign.End)
    }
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
      this.chips(['关注', '报名', '已参加', '发布'], -1)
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
            Row({ space: 3 }) {
              Circle().width(5).height(5).fill(cell.day === this.day ? Color.White : $r('app.color.teal')).opacity(cell.marked ? 1 : 0)
              if (cell.scheduled) {
                Circle().width(5).height(5).fill($r('app.color.amber'))
              }
            }
          }.width('14.28%').height(42).justifyContent(FlexAlign.Center).borderRadius(16)
            .backgroundColor(cell.day === this.day ? '#005E70' : cell.day === this.now.slice(0, 10) ? $r('app.color.foam') : Color.Transparent)
            .onClick(() => this.move(cell.day))
        }, (cell: DayCell) => cell.day + cell.marked + cell.scheduled)
      }.width('100%')
      Row({ space: 10 }) {
        Text('●  活动').eventCaption().fontColor($r('app.color.teal'))
        if (this.agenda().blocks.length) {
          Text('●  我的日程').eventCaption().fontColor($r('app.color.amber'))
        }
        this.action('回到今天', () => this.move(this.now.slice(0, 10)))
      }
      if (this.agenda().uncertain.includes(this.day)) {
        Text('当天有课程未设置节次时间').eventCaption().fontColor($r('app.color.amber'))
      }
      ForEach(this.agenda().blocks.filter((b: Block) => b.start.slice(0, 10) === this.day), (b: Block) => {
        Text(b.label + ' · ' + b.start.slice(11) + (b.end ? ' – ' + b.end.slice(11) : '')).eventCaption()
      })
    }.panel().padding(10)
  }

  @Builder
  author(event: Activity) {
    Row({space: 8}) {
      if (event.avatar) {
        Row() {
          RemotePhoto({ s: this.s, path: 'campus/events/photos/' + event.avatar, photoHeight: 36 })
        }.width(36).height(36).borderRadius(18).clip(true)
      } else if (event.byline) {
        ProfileAvatar({s: this.s, version: event.byline.avatarVersion ?? '', name: publisher(event), side: 36})
      }
      Text(publisher(event)).eventCaption().layoutWeight(1).maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
      if (revoked(event)) {
        Text('发布时已认证').eventCaption()
      } else if (event.verified) {
        Text('认证组织').eventCaption().fontColor($r('app.color.teal'))
      }
    }.width('100%')
  }

  @Builder
  item(row: Choice, featured: boolean) {
    Column({ space: 7 }) {
      if (featured && row.event.poster) {
        RemotePhoto({ s: this.s, path: 'campus/events/photos/' + row.event.poster, photoHeight: 160 })
      }
      Text((featured ? '为你推荐  /  ' : '') + row.event.kind + (row.event.sessions.length > 1 ? ' · 共 ' + row.event.sessions.length + ' 场' : ''))
        .fontSize(13).fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
      Text(row.event.title).eventHeading().fontSize(featured ? 22 : 17).maxLines(3).textOverflow({ overflow: TextOverflow.Ellipsis })
      Text(row.slot.start.replace('T', ' ') + '  ·  ' + (row.slot.place || '地点待定')).eventCaption()
      if (row.reason !== row.event.kind) {
        Text(row.reason).eventCaption().fontColor($r('app.color.amber'))
      }
      if (row.event.benefits.length) {
        Text(row.event.benefits.map((b: Benefit) => benefits[b.type] + (b.amount ? ' ' + b.amount + (b.unit ?? '') : '')).join(' · ')).eventCaption()
      }
      this.author(row.event)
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
          Text(scopeLabel(b.scope ?? event.eligible) + ' · ' + (this.data ? fit(b.scope ?? event.eligible, this.data.me) : '待核对')).eventCaption()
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
      this.author(row.event)
      if (row.event.orgIntro) {
        Text(row.event.orgIntro).eventCaption()
      }
      Text(row.event.kind + (revoked(row.event) ? ' · 组织认证已撤销' : ' · ' + sources[row.event.source])).eventCaption()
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
      if (row.event.link && linkHost(row.event.link)) {
        this.action('查看原文 · ' + linkHost(row.event.link), () => this.visit(row.event.link ?? ''))
      }
      if (row.event.owned && row.event.note) {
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
      if (row.slot.signup && linkHost(row.slot.signup)) {
        Button('前往报名 · ' + linkHost(row.slot.signup)).enabled(row.signup && !this.busy).fontSize(14)
          .backgroundColor('#005E70').onClick(() => this.visit(row.slot.signup ?? ''))
      } else if (!row.slot.instructions && !row.event.qr) {
        Text('报名方式待核对').eventCaption()
      }
      if (row.reason !== row.event.kind) {
        Text(row.reason).eventCaption().fontColor($r('app.color.amber'))
      }
      Text('可见范围  ' + scopeLabel(row.event.visible)).eventCaption()
      if (row.conflict && !row.reason.includes('时间冲突')) {
        Text('与' + row.conflict + '时间冲突').eventCaption().fontColor($r('app.color.amber'))
      }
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
            .onClick(() => this.mark(row, !row.mark.followed, row.mark.registered, !!row.mark.attended))
          Button(row.mark.registered ? '撤销报名标记' : '标记已报名').layoutWeight(1.4).fontSize(14)
            .fontColor(Color.White).backgroundColor('#005E70').enabled(!this.busy && (row.signup || row.mark.registered))
            .onClick(() => this.mark(row, row.mark.followed, !row.mark.registered, !!row.mark.attended))
        }.width('100%')
      }
    }.panel().alignItems(HorizontalAlign.Start)
    this.recognition(row.event)
    Column({ space: 8 }) {
      Text('我的安排').eventHeading()
      if (row.mark.version && row.mark.version !== row.event.version) {
        Text('活动有更新，请核对场次、报名和认定变化。').eventCaption()
        this.action('已核对变化', () => this.mark(row, row.mark.followed, row.mark.registered, !!row.mark.attended))
      }
      Row() {
        Text('已参加 · 仅本机').eventCaption().layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: !!row.mark.attended })
          .enabled(!this.busy && (!!row.mark.attended || row.event.state === 'published' && this.now >= row.slot.start))
          .onChange((v: boolean) => this.mark(row, row.mark.followed, row.mark.registered, v))
      }.width('100%')
      if (canManage(row.event, this.data?.me)) {
        if (this.publishedByMe) {
          Row({ space: 10 }) {
            this.action('编辑活动', () => this.s.open('编辑活动', row.event.id))
            this.action('取消活动', () => this.actionName = '取消活动')
          }
        } else {
          this.action('前往我的发布管理最新版本', () => this.s.open('我的活动', '发布'))
        }
      } else if (!row.event.owned) {
        this.action('信息有误或举报', () => this.actionName = '举报活动')
      }
      if (this.actionName) {
        if (this.actionName === '取消活动') {
          Text('将取消整个活动及全部场次，请确认。').eventCaption()
        } else {
          TextArea({ text: this.note, placeholder: '请描述需要核对的问题' }).maxLength(500).height(100)
            .onChange((v: string) => this.note = v)
        }
        Row({ space: 8 }) {
          this.action('返回', () => { this.actionName = ''; this.note = '' })
          Button('确认' + this.actionName).fontSize(14).enabled(!this.busy && (this.actionName === '取消活动' || !!this.note.trim()))
            .backgroundColor('#005E70').onClick(() => this.respond(row.event))
        }
      }
    }.panel().alignItems(HorizontalAlign.Start)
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
        if (this.page === '偏好与目标') {
          EventSettings({ s: this.s })
        } else if (this.page === '活动日历' || this.page === '我的活动') {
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
          if (this.page !== '编辑活动' && this.page !== '发布活动' && this.agenda().warnings.length) {
            Text(this.agenda().warnings.join(' · ')).eventCaption().fontColor($r('app.color.amber'))
          }
          if (this.page === '编辑活动' || this.page === '发布活动') {
            EventEditor({ s: this.s, page: this.data, day: this.page === '发布活动' ? this.publishDay() : '',
              denied: (reason: string) => this.fail(reason) })
          } else if (this.page === '活动详情') {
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
