import { syncClock } from './FocusLogic'
import { usage } from './StatsUsage'
import { Session, toggle } from './Session'
import { DateRange, Entry, JournalBook, Summary, duration, editBook, feelings, focusRecords, hasContent,
  localDay, moodLabels, readBook, recorded, shiftDay, summarize, tomorrow, weekIndex, validDay, canRestore,
  sameDraft, snapshotId, toggleSnapshot } from './JournalData'
import { JournalCalendar } from './JournalCalendar'
import { TaskDoc, TaskFinish } from './TaskData'

@Extend(Text)
function journalHint() {
  .fontSize(13).fontColor($r('app.color.muted'))
}

@Component
export struct Journal {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State private book: JournalBook = new JournalBook()
  @State private draft: Entry = new Entry(localDay())
  @State private today: string = localDay()
  @State private link: string = ''
  private timer: number = -1
  private scroller: Scroller = new Scroller()
  @State private expanded: string[] = []
  @State private panel: string = ''
  @State private target: string = ''
  @State private focus: Summary = new Summary()
  @State private tasks: TaskFinish[] = []
  @State private error: boolean = false
  @State private allowFocus: boolean = false
  @State private allowTasks: boolean = false
  private owner: string = ''
  private raw: string = ''

  aboutToAppear(): void {
    try { syncClock(this.s,Date.now()) } catch { this.s.notify('专注记录暂时无法更新') }
    this.owner = this.s.account?.username ?? ''
    this.timer = setInterval(() => this.today = localDay(), 30000)
    this.read()
  }

  private read(): void {
    this.error = false
    try {
      this.raw = this.s.readLocal('journal')
      this.book = readBook(this.raw)
      if (this.raw && JSON.stringify(this.book) !== this.raw) this.persist(this.book)
      const draft = this.s.readLocal('journalDraft')
      if (draft) {
        const entry = JSON.parse(draft) as Entry
        if (!validDay(entry.day) || entry.day > localDay()) throw new Error('invalid draft')
        this.load(entry.day, entry)
        this.s.notify('已恢复未保存的复盘')
      } else {
        this.load(validDay(this.param) && this.param <= localDay() ? this.param : localDay())
      }
    } catch {
      this.error = true
    }
  }

  aboutToDisappear(): void {
    clearInterval(this.timer)
    if (this.page === '每日复盘' && !this.error && this.sameOwner()) {
      const draft = this.dirty() ? JSON.stringify(this.draft) : ''
      if (this.s.readLocal('journalDraft') !== draft) this.s.saveLocal('journalDraft', draft)
    }
  }

  private sameOwner(): boolean {
    return !this.s.demo && this.owner === (this.s.account?.username ?? '')
  }

  private persist(book: JournalBook, clearDraft: boolean = false): boolean {
    if (!this.sameOwner() || this.raw !== this.s.readLocal('journal')) {
      this.s.notify('记录已变化，请重新打开')
      return false
    }
    const raw = JSON.stringify(book)
    if (!this.s.saveLocal('journal', raw, clearDraft ? 'journalDraft' : '', '')) return false
    this.book = book
    this.raw = raw
    return true
  }

  private saved(): Entry | undefined {
    return this.book.entries.find((e: Entry) => !e.removed && e.day === this.draft.day)
  }

  private dirty(): boolean {
    return !sameDraft(this.draft, this.saved() ?? new Entry(this.draft.day))
  }

  private load(day: string, restored?: Entry): void {
    this.panel = ''
    const e = this.book.entries.find((item: Entry) => !item.removed && item.day === day)
    this.draft = restored ?? (e ? JSON.parse(JSON.stringify(e)) as Entry : new Entry(day))
    this.readLink()
    const fields: string[] = []
    if (this.draft.obstacle.trim()) fields.push('遇到的困难')
    if (this.draft.next.trim()) fields.push('明天第一件事')
    if (this.draft.mood || this.draft.feelings.length) fields.push('心情')
    if (this.footprintsFilled()) fields.push('足迹')
    this.expanded = fields
    if (this.footprintsFilled()) this.readFootprints()
  }

  private readFootprints(): void {
    const day = this.draft.day
    this.tasks = this.book.tasks ? this.s.taskFinishes().filter((task: TaskFinish) =>
      task.at > 0 && localDay(task.at) === day).sort((a: TaskFinish, b: TaskFinish) => a.at - b.at) : []
    try {
      this.focus = this.book.focus ? summarize(new DateRange(day, day), new JournalBook(),
        focusRecords(this.s.readLocal('focusHistory')), []) : new Summary()
    } catch {
      this.focus = new Summary()
      this.focus.seconds = -1
      this.s.notify('暂时读不到专注记录')
    }
  }

  private choose(day: string): void {
    if (day && (!validDay(day) || day > localDay())) return
    if (day === this.draft.day) this.panel = ''
    else if (!this.dirty()) this.leave(day)
    else {
      this.target = day
      this.panel = '离开'
    }
  }

  private leave(day: string): void {
    if (day) {
      this.scroller.scrollEdge(Edge.Top)
      this.load(day)
    } else this.s.nav.pop()
  }

  private back(): boolean {
    if (this.panel) this.panel = ''
    else if (this.error) this.s.nav.pop()
    else this.choose('')
    return true
  }

  private update(entry: Entry, action: string): boolean {
    try {
      const book = editBook(this.book, entry, action)
      const keep = action === 'restore' && this.dirty()
      if (!this.persist(book, !keep)) return false
      if (keep) this.choose(entry.day)
      else if (action === 'save') this.panel = ''
      else this.leave(entry.day)
      this.s.notify(action === 'trash' ? '已移入回收站' : action === 'restore' ? '已恢复' : '已保存到本机')
      return true
    } catch {
      this.s.notify('无法更新复盘，请检查日期和内容')
      return false
    }
  }

  private footprintsFilled(): boolean {
    return this.draft.seconds >= 0 || this.draft.done >= 0 || this.draft.titles.length > 0
  }

  private readLink(): void {
    const task = this.s.taskDocs.find((t: TaskDoc) => t.origin === this.draft.day)
    this.link = !task ? '' : task.removed ? '这项待办已删除，可在待办清单的回收站中恢复。' :
      '已加入 ' + shiftDay(this.draft.day, 1) + ' 待办 · 在待办清单中修改'
  }

  private addNext(): void {
    this.panel = ''
    const day = tomorrow(this.draft.day, localDay())
    if (!day || !this.draft.next.trim() || this.link || !this.sameOwner()) return
    const row = this.draft.next.trim().replace(/\|/g, '｜') + '|' + day
    if (this.s.rows('待办清单').includes(row)) {
      this.s.notify('已有相同待办')
    } else if (this.s.addTask(row, this.draft.day)) {
      this.readLink()
    }
  }

  @Styles
  card() {
    .width('100%').padding({ left: 18, right: 18, top: 8, bottom: 8 }).borderRadius(22)
      .backgroundColor($r('app.color.paper'))
  }

  @Builder
  action(label: string, run: () => void, enabled: boolean = true) {
    Text(label).fontSize(14).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal'))
      .padding(8).constraintSize({ minHeight: 40 }).enabled(enabled).opacity(enabled ? 1 : 0.4).onClick(run)
  }

  @Builder
  dateBar() {
    Row() {
      Column({ space: 3 }) {
        Text(this.draft.day.slice(0, 4) + ' 年  星期' + '一二三四五六日'.charAt(weekIndex(this.draft.day))).journalHint()
        Text(Number(this.draft.day.slice(5, 7)) + ' 月 ' + Number(this.draft.day.slice(8)) + ' 日')
          .fontSize(25).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      }.layoutWeight(1).alignItems(HorizontalAlign.Start).onClick(() => this.panel = '历史日历')
      if (this.draft.day !== this.today) {
        this.action('今天', () => this.choose(localDay()))
      }
      Row() {
        Image($r('app.media.mint_chevron_left')).width(42).height(42).padding(12).accessibilityText('前一天')
          .onClick(() => this.choose(shiftDay(this.draft.day, -1)))
        Image($r('app.media.mint_chevron_right')).width(42).height(42).padding(12).accessibilityText('后一天')
          .enabled(this.draft.day < this.today).opacity(this.draft.day < this.today ? 1 : 0.3)
          .onClick(() => this.choose(shiftDay(this.draft.day, 1)))
      }.backgroundColor($r('app.color.rule')).borderRadius(22)
    }.width('100%').padding({ top: 4, bottom: 4 })
  }

  @Builder
  menu() {
    Menu() {
      MenuItem({ content: '历史日历' }).onClick(() => this.panel = '历史日历')
      MenuItem({ content: '回收站' }).onClick(() => this.panel = '回收站')
      if (this.saved()) {
        MenuItem({ content: '删除这篇复盘' }).contentFontColor('#B3261E').onClick(() => this.panel = '删除')
      }
    }
  }

  @Builder
  controls() {
    Column({ space: 10 }) {
      if (this.panel === '历史日历') {
        Text('复盘日历').fontSize(21).fontColor($r('app.color.ink'))
        JournalCalendar({ selected: this.draft.day, marked: recorded(this.book), last: this.today,
          review: true, pick: (day: string) => this.choose(day) })
        Text('底色表示已写复盘 · 可补写过去的日期').journalHint()
        Row() {
          this.action('关闭', () => this.panel = '')
          this.action('回到今天', () => this.choose(localDay()))
        }.width('100%').justifyContent(FlexAlign.End)
      } else if (this.panel === '回收站') {
        Text('复盘回收站').fontSize(21).fontColor($r('app.color.ink'))
        Text('删除后保留 30 天。恢复不会覆盖已有复盘。').journalHint()
        if (!this.book.entries.some((e: Entry) => e.removed > 0)) {
          Text('暂无已删除的复盘').journalHint().padding(16)
        }
        ForEach(this.book.entries.filter((e: Entry) => e.removed > 0), (e: Entry) => {
          Row() {
            Text(e.day).fontColor($r('app.color.ink')).layoutWeight(1)
            this.action('恢复', () => this.update(e, 'restore'),
              canRestore(this.book, e, this.dirty() ? this.draft.day : ''))
          }.width('100%')
        }, (e: Entry) => e.day + e.removed)
        this.action('关闭', () => this.panel = '')
      } else if (this.panel === '删除') {
        Text('移入回收站？').fontSize(21).fontColor($r('app.color.ink'))
        Text('保留 30 天，未保存的修改会丢失。已添加的待办不受影响。').journalHint()
        Row() {
          this.action('取消', () => this.panel = '')
          this.action('删除', () => {
            const saved = this.saved()
            if (saved) this.update(saved, 'trash')
          })
        }.width('100%').justifyContent(FlexAlign.End)
      } else if (this.panel === '离开') {
        Text('复盘还没保存').fontSize(21).fontColor($r('app.color.ink'))
        Text('离开前要保存这次修改吗？').journalHint()
        Flex({ wrap: FlexWrap.Wrap, justifyContent: FlexAlign.End }) {
          this.action('继续编辑', () => this.panel = '')
          this.action('放弃', () => {
            if (this.sameOwner() && this.s.saveLocal('journalDraft', '')) {
              this.draft = this.saved() ?? new Entry(this.draft.day)
              this.leave(this.target)
            }
          })
          this.action('保存并离开', () => {
            if (this.update(this.draft, 'save')) this.leave(this.target)
          }, hasContent(this.draft))
        }.width('100%')
      } else if (this.panel === '添加') {
        Text('加入 ' + shiftDay(this.draft.day, 1) + ' 的待办？').fontSize(21).fontColor($r('app.color.ink'))
        Text('「' + this.draft.next.trim() + '」\n\n只添加这一项，不会保存复盘。').fontColor($r('app.color.ink'))
        Row() {
          this.action('取消', () => this.panel = '')
          this.action('确认添加', () => this.addNext(), !!tomorrow(this.draft.day, this.today))
        }.width('100%').justifyContent(FlexAlign.End)
      } else if (this.panel === '授权') {
        Text('允许复盘读取').fontSize(21).fontColor($r('app.color.ink'))
        Text('仅在本机回顾使用，随时可以关闭。已单独保存到日记的内容可在日记中移除。').journalHint()
        this.choice(() => '专注时长和完整番茄数', () => this.allowFocus, () => this.allowFocus = !this.allowFocus)
        this.choice(() => '完成数量和已完成待办标题', () => this.allowTasks, () => this.allowTasks = !this.allowTasks)
        Row() {
          this.action('取消', () => this.panel = '')
          this.action('确定', () => {
            const next = new JournalBook()
            next.entries = this.book.entries
            next.focus = this.allowFocus
            next.tasks = this.allowTasks
            if (this.persist(next)) {
              this.panel = ''
              this.expanded = this.expanded.filter((field: string) => field !== '待办')
              this.readFootprints()
            }
          })
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(20)
  }

  @Builder
  fold(name: string, filled: () => boolean) {
    Row() {
      Text(name === '足迹' ? (this.draft.day === this.today ? '今日足迹' : '当日足迹') : name)
        .fontSize(15).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink')).layoutWeight(1)
      if (filled() && !this.expanded.includes(name)) {
        Text('已记录').fontSize(13).fontColor($r('app.color.teal'))
      }
      Image($r('app.media.mint_chevron_right_neutral')).width(16).height(16)
        .rotate({ angle: this.expanded.includes(name) ? 90 : 0 }).animation({ duration: 180 })
    }.width('100%').constraintSize({ minHeight: 49 })
      .accessibilityDescription(this.expanded.includes(name) ? '已展开' : '已收起')
      .onClick(() => {
        if (name === '足迹' && !this.expanded.includes(name)) this.readFootprints()
        this.expanded = toggle(this.expanded, name)
      })
  }

  @Builder
  mood() {
    Row() {
      ForEach(moodLabels, (label: string, index: number) => {
        Column({ space: 5 }) {
          Text(['😞', '🙁', '😐', '🙂', '😄'][index]).fontSize(26)
          Text(label).fontSize(13).fontColor(this.draft.mood === index + 1 ? $r('app.color.teal') : $r('app.color.muted'))
        }.layoutWeight(1).padding({ top: 8, bottom: 8 }).borderRadius(14)
          .backgroundColor(this.draft.mood === index + 1 ? $r('app.color.foam') : Color.Transparent)
          .onClick(() => this.draft.mood = this.draft.mood === index + 1 ? 0 : index + 1)
      })
    }.width('100%')
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(feelings, (name: string) => {
        Text(name).fontSize(14).fontColor(this.draft.feelings.includes(name) ? $r('app.color.teal') : $r('app.color.muted'))
          .padding({ left: 16, right: 16, top: 9, bottom: 9 }).borderRadius(22).margin({ right: 8, bottom: 8 })
          .backgroundColor(this.draft.feelings.includes(name) ? $r('app.color.foam') : $r('app.color.canvas'))
          .onClick(() => this.draft.feelings = toggle(this.draft.feelings, name))
      })
    }.padding({ top: 12, bottom: 4 }).width('100%')
  }

  @Builder
  choice(label: () => string, checked: () => boolean, change: () => void) {
    Row({ space: 6 }) {
      Checkbox().select(checked()).selectedColor($r('app.color.teal'))
        .onChange((value: boolean) => { if (value !== checked()) change() })
      Text(label()).fontSize(14).fontColor($r('app.color.ink')).layoutWeight(1).onClick(change)
    }.width('100%').constraintSize({ minHeight: 44 })
  }

  @Builder
  footprints() {
    Row() {
      Text(this.book.focus || this.book.tasks ? '仅勾选的快照随复盘保存' : '授权后可选择专注和待办记录')
        .journalHint().layoutWeight(1)
      this.action('数据授权', () => {
        this.allowFocus = this.book.focus
        this.allowTasks = this.book.tasks
        this.panel = '授权'
      })
    }.width('100%')
    if ((this.book.focus && this.focus.seconds >= 0) || this.draft.seconds >= 0) {
      this.choice(() => '专注 ' + duration(this.draft.seconds >= 0 ? this.draft.seconds : this.focus.seconds) +
        ' · ' + (this.draft.seconds >= 0 ? this.draft.count : this.focus.count) + ' 个番茄',
        () => this.draft.seconds >= 0, () => {
          this.draft.seconds = this.draft.seconds >= 0 ? -1 : this.focus.seconds
          this.draft.count = this.draft.seconds >= 0 ? this.focus.count : 0
        })
    }
    if (this.book.tasks || this.draft.done >= 0) {
      this.choice(() => '完成 ' + (this.draft.done >= 0 ? this.draft.done : this.tasks.length) + ' 项待办',
        () => this.draft.done >= 0, () => this.draft.done = this.draft.done >= 0 ? -1 : this.tasks.length)
    }
    ForEach(this.draft.titles, (title: string, i: number) => {
      this.choice(() => title, () => true,
        () => this.draft = toggleSnapshot(this.draft, snapshotId(this.draft, i), title))
    }, (title: string, i: number) => snapshotId(this.draft, i) + '/' + i + '/' + title)
    if (this.book.tasks) {
      this.action(this.expanded.includes('待办') ? '收起待办' : '选择具体待办', () => this.expanded = toggle(this.expanded, '待办'))
      if (this.expanded.includes('待办')) {
        if (!this.tasks.length) {
          Text('当天没有完成记录').journalHint()
        }
        ForEach(this.tasks.filter((task: TaskFinish) => !this.draft.titleIds?.includes(task.id)), (task: TaskFinish) => {
          this.choice(() => task.title, () => false, () => this.draft = toggleSnapshot(this.draft, task.id, task.title))
        }, (task: TaskFinish) => task.id)
      }
    }
  }

  @Builder
  editor() {
    Scroll(this.scroller) {
      Column({ space: 12 }) {
        this.dateBar()
        Column() {
          TextArea({ text: this.draft.win, placeholder: '有什么想记住的小事？' }).accessibilityText('今日收获')
            .backgroundColor(Color.Transparent).fontSize(17).fontColor($r('app.color.ink')).padding({ top: 12, bottom: 12 })
            .placeholderColor($r('app.color.muted')).lineHeight(27).maxLength(10000).constraintSize({ minHeight: 159 })
            .maxLines(10).onChange((value: string) => this.draft.win = value.slice(0, 10000))
          Divider().color($r('app.color.rule'))
          this.fold('遇到的困难', () => !!this.draft.obstacle.trim())
          if (this.expanded.includes('遇到的困难')) {
            TextArea({ text: this.draft.obstacle, placeholder: '哪里卡住了？' }).backgroundColor(Color.Transparent)
              .fontSize(17).fontColor($r('app.color.ink')).padding({ top: 12, bottom: 12 }).constraintSize({ minHeight: 78 })
              .accessibilityText('遇到的困难').placeholderColor($r('app.color.muted')).lineHeight(27).maxLength(10000)
              .maxLines(10).onChange((value: string) => this.draft.obstacle = value.slice(0, 10000))
          }
          Divider().color($r('app.color.rule'))
          this.fold('明天第一件事', () => !!this.draft.next.trim())
          if (this.expanded.includes('明天第一件事')) {
            TextInput({ text: this.draft.next, placeholder: '从一件小事开始' }).backgroundColor(Color.Transparent)
              .accessibilityText('明天第一件事').placeholderColor($r('app.color.muted')).height(51)
              .fontSize(17).fontColor($r('app.color.ink')).padding(0).maxLength(100)
              .onChange((value: string) => this.draft.next = value)
            if (this.link) {
              Text(this.link).fontSize(14).fontColor($r('app.color.ink'))
            } else if (tomorrow(this.draft.day, this.today)) {
              this.action(this.draft.day === this.today ? '＋ 加入明日待办' : '＋ 加入今日待办',
                () => this.panel = '添加', !!this.draft.next.trim())
            }
          }
        }.card()
        Column() {
          this.fold('心情', () => this.draft.mood > 0 || this.draft.feelings.length > 0)
          if (this.expanded.includes('心情')) {
            this.mood()
          }
          Divider().color($r('app.color.rule'))
          this.fold('足迹', () => this.footprintsFilled())
          if (this.expanded.includes('足迹')) {
            this.footprints()
          }
        }.card()
      }.width('100%').padding({ top: 6, bottom: 6, left: 16, right: 16 })
    }.layoutWeight(1).width('100%').align(Alignment.Top).scrollBar(BarState.Off)
    Row() {
      Button(this.saved() && !this.dirty() ? '已保存到本机' : '保存复盘')
        .fontSize(16).width('100%').height(48).fontColor($r('app.color.paper')).backgroundColor($r('app.color.teal'))
        .enabled(this.dirty() && hasContent(this.draft)).onClick(() => this.update(this.draft, 'save'))
    }.width('100%').padding({ left: 16, right: 16, top: 8, bottom: 8 })
  }

  build() {
    NavDestination() {
      Stack() {
        Column() {
          Row() {
            Image($r('app.media.mint_chevron_left')).width(44).height(44).padding(10).accessibilityText('返回')
              .onClick(() => this.back())
            Text('每日复盘').fontSize(19).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
              .layoutWeight(1).textAlign(TextAlign.Center)
            Image($r('app.media.mint_ellipsis')).width(44).height(44).padding(10).accessibilityText('更多操作')
              .enabled(!this.error).bindMenu(this.menu())
          }.width('100%').height(56).padding({ left: 12, right: 12 })
          if (this.error) {
            this.action('重新读取本日记录', () => this.read())
          } else {
            this.editor()
          }
        }.width('100%').constraintSize({ maxWidth: 620 }).height('100%').enabled(!this.panel)
        if (this.panel) {
          Column().width('100%').height('100%').backgroundColor('#55000000').onClick(() => this.panel = '')
          Scroll() {
            this.controls()
          }.width('90%').constraintSize({ maxWidth: 380, maxHeight: '90%' })
            .backgroundColor($r('app.color.paper')).borderRadius(26).clip(true)
        }
      }.width('100%').height('100%')
    }.onShown(() => usage.page('每日复盘')).hideTitleBar(true).backgroundColor($r('app.color.canvas')).onBackPressed(() => this.back())
  }
}
