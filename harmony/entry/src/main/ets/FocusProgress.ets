import { Session } from './Session'
import { TaskDoc } from './TaskData'
import { Allocation, FocusRound, FocusEntry, focusRounds, unassigned, validProgress } from './FocusLogic'
import { allocationTime } from './FocusStats'

class TaskProgress {
  id: string = ''
  occurrence: number = 0
  done: string = ''
  total: string = ''
  note: string = ''
}

@Observed
class Draft extends TaskProgress {
  title: string = ''
  minutes: string = ''
}

@Component
export struct FocusProgress {
  @ObjectLink s: Session
  @Prop round: FocusRound
  closePanel: () => void = () => {}
  @State rows: Draft[] = []
  @State choices: TaskDoc[] = []
  @State reserved: Allocation[] = []
  private original: TaskProgress[] = []
  private progressRaw: string = ''
  private historyRaw: string = ''
  private owner: string = ''
  private epoch: number = 0

  aboutToAppear(): void {
    this.owner = this.s.account?.username ?? ''
    this.epoch = this.s.taskEpoch
    this.historyRaw = this.s.readLocal('focusHistory')
    this.progressRaw = this.s.readLocal('taskProgress')
    try {
      this.original = JSON.parse(this.progressRaw || '[]') as TaskProgress[]
      if (!Array.isArray(this.original)) throw new Error('progress')
    } catch {
      this.s.notify('进度记录暂时无法读取，已保留原数据')
      this.closePanel()
      return
    }
    this.choices = this.s.taskDocs.filter((d: TaskDoc) => d.kind !== 'folder' && !d.removed)
    for (const a of this.round.allocation) {
      const task = this.choices.find((d: TaskDoc) => d.id === a.id)
      if (task) this.add(task, String(a.minutes))
      else this.reserved.push(a)
    }
  }

  private add(task: TaskDoc, minutes: string = ''): void {
    const draft = new Draft()
    draft.id = task.id
    draft.title = task.title
    draft.minutes = minutes
    draft.occurrence = task.history[task.history.length - 1]?.at ?? 0
    const old = this.original.find((p: TaskProgress) => p.id === task.id && p.occurrence === draft.occurrence)
    if (old) {
      draft.done = old.done
      draft.total = old.total
      draft.note = old.note
    }
    this.rows.push(draft)
  }

  private available(): TaskDoc[] {
    return this.choices.filter((d: TaskDoc) => !this.rows.some((r: Draft) => r.id === d.id))
  }

  private allocations(): Allocation[] {
    const result = this.reserved.slice()
    for (const row of this.rows) {
      if (row.minutes) result.push({ id: row.id, minutes: /^\d+$/.test(row.minutes) ? Number(row.minutes) : -1 })
    }
    return result
  }

  private left(): number {
    return unassigned(this.round.seconds, this.allocations().map((a: Allocation) => a.minutes))
  }

  private errorText(): string {
    if (!this.choices.length) return '没有可记录的待办，请先创建并保存事项。'
    if (this.left() < 0) return '请填正整数分钟，合计不能超过本次实际专注时长。'
    if (this.rows.some((r: Draft) => !validProgress(r.done, r.total))) {
      return '数量请成对填写，总量须大于零，已做数量应在零和总量之间。'
    }
    return ''
  }

  private save(): void {
    const entries = JSON.parse(this.historyRaw || '[]') as FocusEntry[]
    const record = focusRounds(entries).find((r: FocusRound) => r.first === this.round.first)
    if (this.s.demo || this.owner !== (this.s.account?.username ?? '') || this.epoch !== this.s.taskEpoch ||
      this.historyRaw !== this.s.readLocal('focusHistory') || this.progressRaw !== this.s.readLocal('taskProgress') ||
      !record || record.start !== this.round.start || record.end !== this.round.end) {
      this.s.notify('账号、待办或专注记录已变化，请重新打开。')
      return
    }
    if (this.errorText()) return
    const progress = this.original.filter((p: TaskProgress) => !this.rows.some((r: Draft) => r.id === p.id))
    for (const row of this.rows) {
      if (row.done || row.note.trim()) {
        progress.push({ id: row.id, occurrence: row.occurrence, done: row.done, total: row.total, note: row.note.trim() })
      }
    }
    entries[record.first].allocation = this.allocations()
    if (this.s.saveLocal('focusHistory', JSON.stringify(entries), 'taskProgress', JSON.stringify(progress))) {
      this.closePanel()
    }
  }

  build() {
    Scroll() {
      Column({ space: 12 }) {
        Text('本次专注 · ' + allocationTime(this.round.seconds)).fontWeight(FontWeight.Bold).fontSize(20).fontColor($r('app.color.ink'))
        Text('仅保存在本机。填当前累计进度，保存后替换原值。不会自动勾选完成。').fontSize(14).fontColor($r('app.color.muted'))
        if (this.reserved.length) {
          Text('另有 ' + this.reserved.reduce((s: number, a: Allocation) => s + a.minutes, 0) +
            ' 分钟属于已移除的待办，恢复后可调整。').fontSize(14).fontColor($r('app.color.muted'))
        }
        if (this.available().length) {
          Select(this.available().map((d: TaskDoc): SelectOption => {
            return { value: d.title + (d.date ? ' · ' + d.date : '') + (d.done ? ' · 已完成' : '') }
          })).value('＋ 分配给待办').onSelect((index: number) => {
            const task = this.available()[index]
            if (task) this.add(task)
          })
        }
        ForEach(this.rows, (row: Draft) => {
          Divider()
          Row() {
            Text(row.title).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
            Button('移除分配').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent)
              .onClick(() => this.rows = this.rows.filter((r: Draft) => r.id !== row.id))
          }.width('100%')
          TextInput({ text: row.minutes, placeholder: '本次分钟数，可留空' }).type(InputType.Number)
            .onChange((v: string) => row.minutes = v)
          Row({ space: 8 }) {
            TextInput({ text: row.done, placeholder: '已做' }).type(InputType.Number).layoutWeight(1)
              .onChange((v: string) => row.done = v)
            TextInput({ text: row.total, placeholder: '总量' }).type(InputType.Number).layoutWeight(1)
              .onChange((v: string) => row.total = v)
          }.width('100%')
          TextArea({ text: row.note, placeholder: '文字进度（选填）' }).onChange((v: string) => row.note = v)
        }, (row: Draft) => row.id)
        if (this.left() >= 0) {
          Text('未分配 · ' + allocationTime(this.left())).fontColor($r('app.color.ink'))
        }
        if (this.errorText()) {
          Text(this.errorText()).fontSize(14).fontColor('#C44531')
        }
        Row({ space: 10 }) {
          Button('跳过').backgroundColor(Color.Transparent).fontColor($r('app.color.teal')).onClick(() => this.closePanel())
          Button('确认保存').backgroundColor('#005E70').fontColor(Color.White).enabled(!this.errorText())
            .onClick(() => this.save())
        }.width('100%').justifyContent(FlexAlign.End)
      }.width('100%').padding(20).alignItems(HorizontalAlign.Start)
    }.width('100%')
  }
}
