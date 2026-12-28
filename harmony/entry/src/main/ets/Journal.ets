import { Session, toggle } from './Session'
import { DateRange, Entry, JournalBook, Summary, duration, editBook, feelings, focusRecords, hasContent,
  localDay, moodLabels, readBook, recorded, shiftDay, summarize, tomorrow, weekIndex } from './JournalData'
import { JournalCalendar } from './JournalCalendar'
import { Stats } from './Stats'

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
  @State private original: string = ''
  @State private expanded: string[] = []
  @State private panel: string = ''
  @State private target: string = ''
  @State private focus: Summary = new Summary()
  @State private tasks: string[] = []
  @State private error: boolean = false
  @State private allowFocus: boolean = false
  @State private allowTasks: boolean = false
  private owner: string = ''
  private raw: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    try {
      this.raw = this.s.readLocal('journal')
      this.book = readBook(this.raw)
      if (this.raw && JSON.stringify(this.book) !== this.raw) this.persist(this.book)
      if (this.page === '数据统计') return
      const draft = this.s.readLocal('journalDraft')
      if (draft) {
        const entry = JSON.parse(draft) as Entry
        this.load(entry.day, entry)
        this.s.notify('已恢复未保存的复盘')
      } else {
        this.load(/^\d{4}-\d\d-\d\d$/.test(this.param) && this.param <= localDay() ? this.param : localDay())
      }
    } catch {
      this.error = true
    }
  }

  aboutToDisappear(): void {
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
    return this.original !== JSON.stringify(this.draft)
  }

  private load(day: string, restored?: Entry): void {
    this.panel = ''
    const e = this.book.entries.find((item: Entry) => !item.removed && item.day === day)
    this.original = JSON.stringify(e ?? new Entry(day))
    this.draft = restored ?? JSON.parse(this.original) as Entry
    const fields: string[] = []
    if (this.draft.obstacle) fields.push('遇到的困难')
    if (this.draft.next) fields.push('明天第一件事')
    if (this.draft.mood || this.draft.feelings.length) fields.push('心情')
    if (this.footprintsFilled()) fields.push('足迹')
    this.expanded = fields
    this.readFootprints()
  }

  private readFootprints(): void {
    const day = this.draft.day
    this.tasks = this.book.tasks ? this.s.done.filter((row: string) =>
      this.s.finishedAt(row) > 0 && localDay(this.s.finishedAt(row)) === day).map((row: string) => row.split('|')[0]) : []
    this.focus = this.book.focus ? summarize(new DateRange(day, day), new JournalBook(),
      focusRecords(this.s.readLocal('focusHistory')), []) : new Summary()
  }

  private choose(day: string): void {
    if (day === this.draft.day) this.panel = ''
    else if (!this.dirty()) this.load(day)
    else {
      this.target = day
      this.panel = '离开'
    }
  }

  private update(entry: Entry, action: string): void {
    try {
      const book = editBook(this.book, entry, action)
      if (!this.persist(book, true)) return
      this.load(entry.day)
      this.s.notify(action === 'trash' ? '已移入回收站' : action === 'restore' ? '已恢复' : '已保存到本机')
    } catch {
      this.s.notify('无法更新复盘，请检查日期和内容')
    }
  }

  private footprintsFilled(): boolean {
    return this.draft.seconds >= 0 || this.draft.done >= 0 || this.draft.titles.length > 0
  }

  private addNext(): void {
    const day = tomorrow(this.draft.day, localDay())
    if (!day || !this.draft.next.trim()) return
    const row = this.draft.next.trim().replace(/\|/g, '｜') + '|' + day
    if (this.s.rows('待办清单').includes(row)) this.s.notify('已加入待办')
    else if (this.s.addTask(row)) this.s.notify('已加入 ' + day + ' 待办')
    this.panel = ''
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
      if (this.draft.day !== localDay()) {
        this.action('今天', () => this.choose(localDay()))
      }
      Row() {
        Image($r('app.media.mint_chevron_left')).width(42).height(42).padding(12).accessibilityText('前一天')
          .onClick(() => this.choose(shiftDay(this.draft.day, -1)))
        Image($r('app.media.mint_chevron_right')).width(42).height(42).padding(12).accessibilityText('后一天')
          .enabled(this.draft.day < localDay()).opacity(this.draft.day < localDay() ? 1 : 0.3)
          .onClick(() => this.choose(shiftDay(this.draft.day, 1)))
      }.backgroundColor($r('app.color.rule')).borderRadius(22)
      Image($r('app.media.mint_ellipsis')).width(42).height(42).padding(11).accessibilityText('更多操作')
        .onClick(() => this.panel = this.panel === '更多' ? '' : '更多')
    }.width('100%')
  }

  @Builder
  controls() {
    Column() {
      if (this.panel === '更多') {
        Row() {
          this.action('历史日历', () => this.panel = '历史日历')
          this.action('回收站', () => this.panel = '回收站')
          if (this.saved()) {
            this.action('删除这篇复盘', () => this.panel = '删除')
          }
        }.width('100%').justifyContent(FlexAlign.SpaceBetween)
      } else if (this.panel === '历史日历') {
        JournalCalendar({ selected: this.draft.day, marked: recorded(this.book), pick: (day: string) => this.choose(day) })
        Text('底色表示已写复盘 · 可补写过去的日期').journalHint()
        this.action('回到今天', () => this.choose(localDay()))
      } else if (this.panel === '回收站') {
        Text('删除后保留 30 天。恢复不会覆盖已有复盘。').journalHint()
        if (!this.book.entries.some((e: Entry) => e.removed > 0)) {
          Text('暂无已删除的复盘').journalHint().padding(16)
        }
        ForEach(this.book.entries.filter((e: Entry) => e.removed > 0), (e: Entry) => {
          Row() {
            Text(e.day).fontColor($r('app.color.ink')).layoutWeight(1)
            this.action('恢复', () => this.update(e, 'restore'), !recorded(this.book).includes(e.day) && !this.dirty())
          }.width('100%')
        }, (e: Entry) => e.day + e.removed)
        if (this.dirty()) {
          Text('请先保存或放弃当前修改，再恢复复盘。').journalHint()
        }
      } else if (this.panel === '删除') {
        Text('移入回收站？保留 30 天，未保存的修改会丢失。已添加的待办不受影响。').journalHint()
        this.action('删除', () => {
          const saved = this.saved()
          if (saved) this.update(saved, 'trash')
        })
      } else if (this.panel === '离开') {
        Text('复盘还没保存，离开前要保存这次修改吗？').journalHint()
        Row() {
          this.action('放弃', () => {
            if (this.s.saveLocal('journalDraft', '')) this.load(this.target)
          })
          this.action('保存并离开', () => {
            this.update(this.draft, 'save')
            if (!this.dirty()) this.load(this.target)
          }, hasContent(this.draft))
        }
      } else if (this.panel === '添加') {
        Text('加入 ' + tomorrow(this.draft.day, localDay()) + ' 的待办？只添加这一项，不会保存复盘。').journalHint()
        Text(this.draft.next).fontColor($r('app.color.ink'))
        this.action('确认添加', () => this.addNext())
      }
      if (this.panel !== '更多') {
        this.action(this.panel === '离开' ? '继续编辑' : '关闭', () => this.panel = '')
      }
    }.card()
  }

  @Builder
  fold(name: string, filled: () => boolean) {
    Row() {
      Text(name === '足迹' ? (this.draft.day === localDay() ? '今日足迹' : '当日足迹') : name)
        .fontSize(15).fontWeight(FontWeight.Medium).fontColor($r('app.color.ink')).layoutWeight(1)
      if (filled() && !this.expanded.includes(name)) {
        Text('已记录').fontSize(13).fontColor($r('app.color.teal'))
      }
      Image($r('app.media.mint_chevron_right_neutral')).width(16).height(16)
        .rotate({ angle: this.expanded.includes(name) ? 90 : 0 })
    }.width('100%').constraintSize({ minHeight: 49 }).onClick(() => this.expanded = toggle(this.expanded, name))
  }

  @Builder
  mood() {
    Row() {
      ForEach(moodLabels, (label: string, index: number) => {
        Column({ space: 5 }) {
          Text(['😞', '🙁', '😐', '🙂', '😄'][index]).fontSize(26)
          Text(label).journalHint()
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
    if (this.panel === '授权') {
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
            this.readFootprints()
          }
        })
      }
    } else {
      if (this.book.focus || this.draft.seconds >= 0) {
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
      ForEach(this.draft.titles, (title: string) => {
        this.choice(() => title, () => true, () => this.draft.titles = toggle(this.draft.titles, title))
      })
      if (this.book.tasks) {
        this.action(this.expanded.includes('待办') ? '收起待办' : '选择具体待办', () => this.expanded = toggle(this.expanded, '待办'))
        if (this.expanded.includes('待办')) {
          if (!this.tasks.length) {
            Text('当天没有完成记录').journalHint()
          }
          ForEach(this.tasks.filter((title: string, i: number) => this.tasks.indexOf(title) === i &&
            !this.draft.titles.includes(title)), (title: string) => {
            this.choice(() => title, () => false, () => this.draft.titles = toggle(this.draft.titles, title))
          })
        }
      }
    }
  }

  build() {
    Column({ space: 12 }) {
      if (this.error) {
        Text('暂时读不到本机记录，请稍后重试。').journalHint()
      } else if (this.page === '数据统计') {
        Stats({ s: this.s })
      } else {
        this.dateBar()
        if (this.panel && this.panel !== '授权') {
          this.controls()
        } else {
          Column() {
            TextArea({ text: this.draft.win, placeholder: '有什么想记住的小事？' }).accessibilityText('今日收获')
              .backgroundColor(Color.Transparent).fontSize(17).fontColor($r('app.color.ink')).padding({ top: 12, bottom: 12 })
              .constraintSize({ minHeight: 155 }).maxLines(10).onChange((value: string) => this.draft.win = value.slice(0, 10000))
            Divider().color($r('app.color.rule'))
            this.fold('遇到的困难', () => !!this.draft.obstacle.trim())
            if (this.expanded.includes('遇到的困难')) {
              TextArea({ text: this.draft.obstacle, placeholder: '哪里卡住了？' }).backgroundColor(Color.Transparent)
                .fontSize(17).fontColor($r('app.color.ink')).padding({ top: 12, bottom: 12 }).constraintSize({ minHeight: 78 })
                .maxLines(10).onChange((value: string) => this.draft.obstacle = value.slice(0, 10000))
            }
            Divider().color($r('app.color.rule'))
            this.fold('明天第一件事', () => !!this.draft.next.trim())
            if (this.expanded.includes('明天第一件事')) {
              TextInput({ text: this.draft.next, placeholder: '从一件小事开始' }).backgroundColor(Color.Transparent)
                .fontSize(17).fontColor($r('app.color.ink')).padding(0).maxLength(100)
                .onChange((value: string) => this.draft.next = value)
              if (this.draft.next.trim() && tomorrow(this.draft.day, localDay())) {
                this.action(this.draft.day === localDay() ? '＋ 加入明日待办' : '＋ 加入今日待办', () => this.panel = '添加')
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
          Button(this.saved() && !this.dirty() ? '已保存到本机' : '保存复盘')
            .fontSize(16).width('100%').height(48).fontColor($r('app.color.paper')).backgroundColor($r('app.color.teal'))
            .enabled(this.dirty() && hasContent(this.draft)).onClick(() => this.update(this.draft, 'save'))
          if (this.dirty()) {
            this.action('放弃修改', () => {
              this.target = this.draft.day
              this.panel = '离开'
            })
          }
        }
      }
    }.width('100%')
  }
}
