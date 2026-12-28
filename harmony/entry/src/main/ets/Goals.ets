import { util } from '@kit.ArkTS'
import { Session } from './Session'
import { Goal, beijingDay, copyGoal, homeRows, parseGoals, priorities, progress, routeStages, statuses,
  taskRow, updateGoal, validGoal } from './GoalData'
import { JournalCalendar } from './JournalCalendar'

export function loadGoals(s: Session): void {
  if (s.demo) return
  try {
    s.replace('目标与规划', homeRows(parseGoals(s.readLocal('goals'))))
  } catch {
    s.notify('暂时读不到本机目标')
  }
}

@Extend(Text)
function goalHint() {
  .fontSize(14).fontColor($r('app.color.muted'))
}

@Component
export struct Goals {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State private goals: Goal[] = []
  @State private draft: Goal = new Goal('')
  @State private preview: Goal[] = []
  @State private mode: string = ''
  @State private picking: string = ''
  @State private task: string = ''
  @State private day: string = beijingDay()
  private raw: string = ''
  private owner: string = ''
  private taskIds: Map<string, string> = new Map()

  aboutToAppear(): void {
    try {
      this.owner = this.s.account?.username ?? ''
      this.raw = this.s.readLocal('goals')
      this.goals = parseGoals(this.raw)
      if (this.page === '新建目标' || this.param) {
        this.beginGoal()
        this.draft.title = this.param === '目标与规划' ? '' : this.param
      }
    } catch {
      this.mode = '读取失败'
    }
  }

  private current(): boolean {
    return !this.s.demo && this.owner === (this.s.account?.username ?? '') && this.raw === this.s.readLocal('goals')
  }

  private save(items: Goal[], keepOpen: boolean = false): boolean {
    if (!this.current()) {
      this.s.notify('目标已变化，请重新打开')
      return false
    }
    const raw = JSON.stringify(items)
    if (!this.s.saveLocal('goals', raw)) return false
    this.raw = raw
    this.goals = items
    this.s.replace('目标与规划', homeRows(items))
    if (!keepOpen) {
      this.mode = ''
      this.picking = ''
      this.s.notify('已保存到本机')
    }
    return true
  }

  private beginGoal(parent: string = '', stage: boolean = false): void {
    this.draft = new Goal(util.generateRandomUUID())
    this.draft.parent = parent
    this.draft.stage = stage
    this.mode = '新建'
  }

  private select(goal: Goal, mode: string): void {
    this.draft = copyGoal(goal)
    this.mode = mode
    if (mode === '新增待办') {
      this.day = goal.start > beijingDay() ? goal.start : beijingDay()
      this.task = ''
    }
    if (mode === '阶段路线') this.preview = routeStages(this.goals, goal, beijingDay(), () => util.generateRandomUUID())
  }

  private kind(): string {
    return this.draft.stage ? '阶段' : this.draft.parent ? '子目标' : '目标'
  }

  private taskId(row: string): string {
    const id = this.taskIds.get(row) ?? this.s.taskId(row)
    if (id) this.taskIds.set(row, id)
    return id
  }

  private linked(goal: Goal): string[] {
    if (!goal.tasks.length) return []
    return this.s.rows('待办清单').filter((row: string) => goal.tasks.includes(this.taskId(row)))
  }

  private done(goal: Goal): number {
    return this.linked(goal).filter((row: string) => this.s.done.includes(row)).length
  }

  private link(row: string, selected: boolean, keepOpen: boolean): boolean {
    const id = this.taskId(row)
    if (!id) return false
    const next = copyGoal(this.draft)
    next.tasks = next.tasks.filter((task: string) => task !== id)
    if (selected) next.tasks.push(id)
    if (!this.save(updateGoal(this.goals, next), keepOpen)) return false
    this.draft = next
    return true
  }

  private add(): void {
    const row = taskRow(this.task, this.day, beijingDay())
    if (!row || !this.current()) {
      this.s.notify('请检查待办名称、日期和当前目标')
      return
    }
    if (this.s.rows('待办清单').includes(row)) {
      this.s.notify('已有相同待办，请使用关联待办')
      return
    }
    if (this.s.addTask(row) && !this.link(row, true, false)) {
      this.s.notify('待办已保存，关联失败，请在「关联待办」中重试')
    }
  }

  @Styles
  card() {
    .width('100%').padding(16).borderRadius(21).backgroundColor($r('app.color.paper'))
  }

  @Builder
  action(label: string, run: () => void) {
    Text(label).fontSize(14).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal'))
      .padding({ left: 8, right: 8 }).constraintSize({ minHeight: 42 }).onClick(run)
  }

  @Builder
  confirm(run: () => void, valid: () => boolean) {
    Button('确认保存').width('100%').height(46).fontSize(16).fontColor($r('app.color.paper'))
      .backgroundColor($r('app.color.teal')).enabled(valid()).onClick(run)
  }

  @Builder
  chips(options: string[], priority: boolean) {
    Row({ space: 8 }) {
      ForEach(options, (name: string, index: number) => {
        Text(name).fontSize(14).padding({ left: 15, right: 15, top: 9, bottom: 9 }).borderRadius(10)
          .fontColor($r('app.color.teal'))
          .backgroundColor((priority ? this.draft.priority === index + 1 : this.draft.status === name) ?
            $r('app.color.foam') : $r('app.color.canvas'))
          .onClick(() => {
            if (priority) this.draft.priority = index + 1
            else this.draft.status = name
          })
      })
    }.width('100%')
  }

  @Builder
  date(name: string, value: () => string, set: (day: string) => void) {
    Row() {
      Text(name + '  ' + (value() || '选择日期')).fontColor($r('app.color.teal')).fontSize(15)
        .height(42).layoutWeight(1).onClick(() => this.picking = this.picking === name ? '' : name)
      if (name !== '计划日期' && value()) {
        this.action('清除', () => {
          set('')
          this.picking = ''
        })
      }
    }.width('100%')
    if (this.picking === name) {
      JournalCalendar({ selected: value() || beijingDay(), first: name === '计划日期' ? beijingDay() : '',
        last: '9999-12-31', pick: (day: string) => {
          set(day)
          this.picking = ''
        } })
    }
  }

  @Builder
  editor() {
    TextInput({ text: this.draft.title, placeholder: this.kind() + '名称' })
      .onChange((value: string) => this.draft.title = value)
    TextInput({ text: this.draft.standard, placeholder: '衡量标准' })
      .onChange((value: string) => this.draft.standard = value)
    this.chips(priorities, true)
    this.chips(statuses, false)
    this.date('开始', () => this.draft.start, (day: string) => this.draft.start = day)
    this.date('结束', () => this.draft.end, (day: string) => this.draft.end = day)
    if (this.draft.end && this.draft.start > this.draft.end) {
      Text('结束日期不能早于开始日期').goalHint()
    }
    TextInput({ text: this.draft.result, placeholder: '实际结果 · 留空表示未测' })
      .onChange((value: string) => this.draft.result = value)
    TextInput({ text: this.draft.minutes ? String(this.draft.minutes) : '', placeholder: '累计投入分钟 · 手动记录' })
      .type(InputType.Number).maxLength(10).onChange((value: string) => this.draft.minutes = Number(value))
    this.confirm(() => this.save(updateGoal(this.goals, this.draft)), () => validGoal(this.draft))
  }

  @Builder
  links() {
    Text('同一待办可以关联多个目标，完成状态共用。勾选后立即保存。').goalHint()
    if (!this.s.rows('待办清单').length) {
      Text('暂无待办').goalHint()
    }
    ForEach(this.s.rows('待办清单'), (row: string) => {
      Row({ space: 8 }) {
        Checkbox().select(this.draft.tasks.includes(this.taskId(row))).selectedColor($r('app.color.teal'))
          .onChange((checked: boolean) => {
            if (checked !== this.draft.tasks.includes(this.taskId(row))) this.link(row, checked, true)
          })
        Text(row.split('|')[0]).layoutWeight(1).fontColor($r('app.color.ink'))
        Text(this.s.done.includes(row) ? '已完成' : '未完成').goalHint()
      }.width('100%').constraintSize({ minHeight: 46 })
    })
    this.action('新增待办', () => this.select(this.draft, '新增待办'))
  }

  @Builder
  stages() {
    ForEach(this.preview, (g: Goal) => {
      Text(g.title).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Text(g.start + ' – ' + g.end).goalHint()
      Text(g.standard).goalHint()
      Divider().color($r('app.color.rule'))
    })
    this.confirm(() => {
      let next = this.goals.slice()
      for (const g of this.preview) next = updateGoal(next, g)
      this.save(next)
    }, () => this.preview.length > 0)
  }

  @Builder
  item(g: Goal) {
    Column({ space: 8 }) {
      if (g.parent) {
        Text((this.goals.find((p: Goal) => p.id === g.parent)?.title ?? '') + (g.stage ? ' · 阶段' : ' · 子目标'))
          .fontSize(14).fontColor($r('app.color.teal'))
      }
      Text(g.title).fontSize(19).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Text(priorities[g.priority - 1] + ' · ' + g.status + (g.start ? '  ' + g.start + ' 起' : '') +
        (g.end ? '  ' + g.end + ' 止' : '')).goalHint()
      if (g.standard) {
        Text('衡量标准 · ' + g.standard).goalHint()
      }
      if (g.result) {
        Text('结果 · ' + g.result).goalHint()
      }
      if (g.minutes > 0) {
        Text('投入 · ' + g.minutes + ' 分钟').goalHint()
      }
      if (progress(this.goals, g)) {
        Text(progress(this.goals, g)).goalHint()
      }
      if (this.linked(g).length) {
        Text('关联待办 · 已完成 ' + this.done(g) + ' / ' + this.linked(g).length).goalHint()
        Progress({ value: this.done(g), total: this.linked(g).length, type: ProgressType.Linear })
          .color($r('app.color.teal')).width('100%')
      }
      Flex({ wrap: FlexWrap.Wrap }) {
        this.action('编辑', () => this.select(g, '编辑'))
        this.action('关联待办', () => this.select(g, '关联待办'))
        this.action('新增待办', () => this.select(g, '新增待办'))
        if (!g.stage) {
          this.action('加子目标', () => this.beginGoal(g.id))
          this.action('加阶段', () => this.beginGoal(g.id, true))
          if (g.status === '进行中' && !progress(this.goals, g) && (!g.end || g.end >= beijingDay())) {
            this.action('阶段路线', () => this.select(g, '阶段路线'))
          }
        }
      }.width('100%')
    }.card().alignItems(HorizontalAlign.Start)
  }

  build() {
    Column({ space: 12 }) {
      if (this.mode === '读取失败') {
        Text('暂时读不到本机目标，请稍后重试。').goalHint()
      } else if (!this.mode) {
        Button('复习试排').width('100%').height(46).fontSize(16).fontColor($r('app.color.paper'))
          .backgroundColor($r('app.color.teal')).onClick(() => this.s.open('复习试排'))
        Button('新建目标').width('100%').height(46).fontSize(16).fontColor($r('app.color.paper'))
          .backgroundColor($r('app.color.teal')).onClick(() => this.beginGoal())
        if (!this.goals.length) {
          Text('从一个目标开始，例如六级听力或实习申请。可以拆成子目标和阶段，关联已有待办。').goalHint()
        }
        ForEach(this.goals, (g: Goal) => {
          this.item(g)
        }, (g: Goal) => JSON.stringify(g))
      } else {
        Column({ space: 10 }) {
          Row() {
            Text(this.mode + (this.mode === '编辑' || this.mode === '新建' ? this.kind() : ' · ' + this.draft.title))
              .fontWeight(FontWeight.Bold).fontSize(19).fontColor($r('app.color.ink')).layoutWeight(1)
            this.action(this.mode === '关联待办' ? '完成' : '取消', () => {
              this.mode = ''
              this.picking = ''
            })
          }.width('100%')
          if (this.mode === '编辑' || this.mode === '新建') {
            this.editor()
          } else if (this.mode === '关联待办') {
            this.links()
          } else if (this.mode === '新增待办') {
            TextInput({ text: this.task, placeholder: '待办名称' }).maxLength(100)
              .onChange((value: string) => this.task = value)
            this.date('计划日期', () => this.day, (day: string) => this.day = day)
            this.confirm(() => this.add(), () => !!taskRow(this.task, this.day, beijingDay()))
          } else {
            this.stages()
          }
        }.card().alignItems(HorizontalAlign.Start)
      }
    }.width('100%')
  }
}
