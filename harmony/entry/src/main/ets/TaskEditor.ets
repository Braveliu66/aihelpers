import { common } from '@kit.AbilityKit'
import { parseLeads } from './InboxRules'
import { Session } from './Session'
import { TaskAttachment, TaskDoc, TaskEvent, taskRepeats, taskToday, copyTask, taskUndo, taskFinish, taskActive, taskChecklist, taskTags } from './TaskData'
import { pickTaskFile, exportTaskFile, taskBytes } from './TaskFiles'
import { taskSync, taskProblem } from './TaskSync'

@Extend(Text)
function taskLabel() {
  .fontSize(14).fontColor($r('app.color.muted'))
}

@Component
export struct TaskEditor {
  @ObjectLink s: Session
  initial: TaskDoc = new TaskDoc()
  close: () => void = () => {}
  @State private d: TaskDoc = new TaskDoc()
  @State private choosing: string = ''
  @State private search: string = ''
  @State private preview: boolean = false
  @State private leads: string = ''
  @State private fileBusy: boolean = false
  private epoch: number = 0
  private owner: number = -1
  private added: string[] = []

  aboutToAppear(): void {
    this.d = copyTask(this.initial)
    this.leads = this.d.alerts?.join(',') ?? ''
    this.epoch = this.s.taskEpoch
    this.owner = this.s.identityRevision
  }

  aboutToDisappear(): void {
    if (this.owner === this.s.identityRevision) {
      for (const hash of this.added) this.s.dropTaskBytes(hash)
    }
    this.owner = -1
  }

  private async attachment(file?:TaskAttachment): Promise<void> {
    const active = ():boolean => this.owner === this.s.identityRevision && this.epoch === this.s.taskEpoch
    if (this.fileBusy || this.s.demo) return
    if (!active()) { this.s.notify('待办已有变化，请重新打开'); return }
    this.fileBusy = true
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      if (file) {
        const bytes = await taskSync(this.s).file(file,active)
        if (await exportTaskFile(context,file,bytes,active) && active()) this.s.notify('原件已另存')
      } else {
        const picked = await pickTaskFile(context,this.s,active)
        if (!picked || this.owner !== this.s.identityRevision) return
        this.added.push(picked.hash)
        if (!active()) return
        const files = this.d.attachments ?? []
        if (files.some((f:TaskAttachment) => f.hash === picked.hash)) this.s.notify('此事项已添加相同原件')
        else this.d.attachments = files.concat([picked])
      }
    } catch (e) {
      if (active()) this.s.notify(taskProblem((e as Error).message))
    } finally {
      this.fileBusy = false
    }
  }

  private save(): void {
    const item = copyTask(this.d)
    item.title = item.title.trim()
    if (this.leads.trim()) {
      item.alerts = parseLeads(this.leads)
      if (!item.alerts) { this.s.notify('提醒时间请填非负整数，用逗号分隔'); return }
    }
    if (item.title !== this.initial.title || item.date !== this.initial.date ||
      item.deadline !== this.initial.deadline || item.repeat !== this.initial.repeat) item.legacy = ''
    if (this.s.saveTasks([item],this.epoch)) this.close()
  }

  private folderName(): string {
    return this.s.taskDocs.find((t:TaskDoc) => t.id === this.d.folder)?.title ?? '根目录'
  }

  private pickDate(value: string, set: (v:string) => void): void {
    this.getUIContext().showDatePickerDialog({
      selected: new Date((value || this.d.date).slice(0,10)+'T12:00:00'),
      onDateAccept: (date:Date) => set(taskToday(date.getTime())+value.slice(10))
    })
  }

  private pickTime(value: string, set: (v:string) => void): void {
    this.getUIContext().showTimePickerDialog({
      useMilitaryTime: true, selected: value.length > 10 ? new Date(value.slice(0,16)+':00') : new Date(),
      onAccept: (time:TimePickerResult) => set((value || this.d.date).slice(0,10)+'T'+
        String(time.hour ?? 0).padStart(2,'0')+':'+String(time.minute ?? 0).padStart(2,'0'))
    })
  }

  @Builder
  action(label: string, run: () => void) {
    Text(label).fontSize(14).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal'))
      .padding(9).constraintSize({minHeight:42}).onClick(run)
  }

  @Builder
  dateField(label: string, value: string, timed: boolean, set: (v:string) => void) {
    Row() {
      Text(label).taskLabel().layoutWeight(1)
      this.action(value.slice(0,10) || '选择日期', () => this.pickDate(value,set))
      if (timed) {
        this.action(value.slice(11) || '时间', () => this.pickTime(value,set))
      }
      if (value && label !== '计划日期') {
        this.action('清除', () => set(''))
      }
    }.width('100%')
  }

  @Builder
  choices() {
    if (this.choosing === '前置事项') {
      TextInput({text:this.search,placeholder:'搜索全部文件夹中的事项'}).onChange((v:string) => this.search = v)
    } else {
      this.action('根目录', () => { this.d.folder = ''; this.choosing = '' })
    }
    ForEach(this.s.taskDocs.filter((t:TaskDoc) => !t.removed && t.id !== this.d.id &&
      (this.choosing === '文件夹' ? t.kind === 'folder' : t.kind !== 'folder' && t.title.includes(this.search))),
      (t:TaskDoc) => {
        Row() {
          Text(t.title).fontColor($r('app.color.ink')).layoutWeight(1)
          if (this.choosing === '文件夹' ? this.d.folder === t.id : this.d.parents.includes(t.id)) {
            Text('✓').fontColor($r('app.color.teal'))
          }
        }.width('100%').padding(12).onClick(() => {
          if (this.choosing === '文件夹') { this.d.folder = t.id; this.choosing = '' }
          else this.d.parents = this.d.parents.includes(t.id) ? this.d.parents.filter((id:string) => id !== t.id) :
            this.d.parents.concat([t.id])
        })
      })
  }

  @Builder
  taskFields() {
    Row() {
      this.action(this.d.star ? '★ 标星' : '☆ 标星', () => this.d.star = !this.d.star)
      Select([{value:'低'},{value:'中'},{value:'高'}]).selected(this.d.priority)
        .value('优先级 · '+['低','中','高'][this.d.priority]).onSelect((i:number) => this.d.priority = i)
      Blank()
      this.action(this.preview ? '编辑描述' : '预览', () => this.preview = !this.preview)
    }.width('100%')
    if (this.preview) {
      ForEach((this.d.notes || '暂无描述').split('\n'),(line:string,i:number) => {
        if (/^- \[[ xX]\] /.test(line)) {
          Row() {
            Checkbox().select(line.charAt(3) !== ' ').selectedColor('#007786')
              .onChange((checked:boolean) => this.d.notes = taskChecklist(this.d.notes,i,checked))
            Text(line.slice(6)).fontColor($r('app.color.ink')).layoutWeight(1)
          }.width('100%')
        } else {
          Text(line).fontColor($r('app.color.ink')).copyOption(CopyOptions.InApp)
        }
      },(line:string,i:number) => i+'-'+line)
    } else {
      TextArea({text:this.d.notes,placeholder:'Markdown 描述 · - [ ] 清单'}).constraintSize({minHeight:88}).onChange((v:string) => this.d.notes = v)
    }
    TextInput({text:this.d.course,placeholder:'课程'}).onChange((v:string) => this.d.course = v)
    TextInput({text:this.initial.tags.join(' '),placeholder:'标签，用空格分隔'})
      .onChange((v:string) => this.d.tags = taskTags(v))
    this.dateField('计划日期',this.d.date,false,(v:string) => this.d.date = v)
    this.dateField('可做时间',this.d.available,true,(v:string) => this.d.available = v)
    this.dateField('开始时间',this.d.start,true,(v:string) => this.d.start = v)
    this.dateField('结束时间',this.d.end,true,(v:string) => this.d.end = v)
    this.dateField('截止时间',this.d.deadline,true,(v:string) => this.d.deadline = v)
    TextInput({text:this.d.minutes ? String(this.d.minutes) : '',placeholder:'预计耗时（分钟）'})
      .type(InputType.Number).maxLength(5).onChange((v:string) => this.d.minutes = Number(v))
    TextInput({text:this.leads,placeholder:'提醒 · 提前分钟数，逗号分隔'})
      .onChange((v:string) => { this.leads = v; this.d.alerts = undefined })
    Row() {
      Text(this.leads ? '0 表示到时提醒' : this.d.alerts ? '已关闭提醒' : '默认提前并在截止时提醒').taskLabel().layoutWeight(1)
      this.action('默认', () => { this.leads = ''; this.d.alerts = undefined })
      this.action('关闭', () => { this.leads = ''; this.d.alerts = [] })
    }.width('100%')
    Row() {
      Text('重复').taskLabel().layoutWeight(1)
      Select(taskRepeats.map((v:string): SelectOption => ({value:v}))).value(this.d.repeat || '不重复')
        .onSelect((i:number) => { this.d.repeat = i ? taskRepeats[i] : ''; if (!i) this.d.until = '' })
    }.width('100%')
    if (this.d.repeat) {
      if (this.d.repeat === '自定义') {
        TextInput({text:String(this.d.interval),placeholder:'间隔天数，默认 1'}).type(InputType.Number).maxLength(4)
          .onChange((v:string) => this.d.interval = Number(v) || 1)
      } else if (this.d.repeat === '调休工作日') {
        TextInput({text:this.d.exceptions,placeholder:'调休，如 +2027-01-02,-2027-01-04'}).onChange((v:string) => this.d.exceptions = v)
      } else if (['单周','双周'].includes(this.d.repeat)) {
        Text('请从对应的第一个教学周开始，每隔两周重复。').taskLabel()
      }
      this.dateField('重复到',this.d.until,false,(v:string) => this.d.until = v)
    }
    if (!this.s.demo) {
      this.action(this.fileBusy ? '正在处理附件…' : '＋ 添加附件 · 单份最多 32 MiB', () => { this.attachment() })
      ForEach(this.d.attachments ?? [],(file:TaskAttachment) => {
        Row() {
          Text(file.name+' · '+taskBytes(file.size)).taskLabel().layoutWeight(1)
          this.action('另存',() => { this.attachment(file) })
          this.action('移除',() => {
            this.d.attachments = this.d.attachments?.filter((item:TaskAttachment) => item.hash !== file.hash)
          })
        }.width('100%').enabled(!this.fileBusy)
      })
    }
    this.action('＋ 前置事项 · '+this.d.parents.length, () => { this.choosing = '前置事项'; this.search = '' })
    ForEach(this.s.taskDocs.filter((p:TaskDoc) => this.d.parents.includes(p.id)), (p:TaskDoc) => {
      Text(p.title).taskLabel()
    })
    if (this.d.history.length) {
      Text('完成记录').fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      ForEach(this.d.history.slice().reverse(), (e:TaskEvent) => {
        Text(e.date+(e.skip ? ' · 已跳过' : ' · 完成于 '+new Date(e.at).toLocaleString())).taskLabel()
      })
    }
    if (this.s.taskDocs.some((t:TaskDoc) => t.id === this.d.id)) {
      Flex({wrap:FlexWrap.Wrap}) {
        if (taskActive(this.d)) {
          this.action(this.d.paused ? '恢复' : '暂停', () => this.d.paused = !this.d.paused)
          this.action('放弃', () => this.d.abandoned = true)
          if (this.d.repeat) {
            this.action('跳过本次', () => {
              try { this.d = taskFinish(this.d,true,Date.now()) } catch { this.s.notify('请核对重复日期') }
            })
          }
        }
        if (!taskActive(this.d) || this.d.history.length) {
          this.action('撤销上次完成', () => this.d = taskUndo(this.d))
        }
        this.action('移入回收站', () => { this.d = copyTask(this.initial); this.d.removed = Date.now(); this.save() })
      }
    }
  }

  build() {
    Column() {
      Row() {
        this.action(this.choosing ? '返回' : '取消', () => { if (this.choosing) this.choosing = ''; else this.close() })
        Text(this.choosing || (this.d.kind === 'folder' ? '文件夹' : '事项详情')).fontSize(18).fontWeight(FontWeight.Bold)
          .fontColor($r('app.color.ink')).layoutWeight(1).textAlign(TextAlign.Center)
        Button(this.choosing ? '完成' : '保存').backgroundColor('#005E70').enabled(!this.fileBusy)
          .onClick(() => { if (this.choosing) this.choosing = ''; else this.save() })
      }.width('100%').height(56)
      Scroll() {
        Column({space:10}) {
          if (this.choosing) {
            this.choices()
          } else {
            TextInput({text:this.d.title,placeholder:this.d.kind === 'folder' ? '名称' : '事项'}).onChange((v:string) => this.d.title = v)
            this.action('文件夹 · '+this.folderName(), () => this.choosing = '文件夹')
            if (this.d.kind === 'folder') {
              TextInput({text:this.d.icon,placeholder:'图标或表情'}).onChange((v:string) => this.d.icon = v)
              Row({space:12}) {
                ForEach(['#005E70','#85CED1','#9972C9','#C85D6B','#BA792A'], (color:string) => {
                  Text(this.d.color === color ? '✓' : '').textAlign(TextAlign.Center).fontColor(Color.White)
                    .width(36).height(36).backgroundColor(color).borderRadius(18).onClick(() => this.d.color = color)
                })
              }
            } else {
              this.taskFields()
            }
          }
        }.alignItems(HorizontalAlign.Start).width('100%').padding({bottom:32})
      }.layoutWeight(1).align(Alignment.Top).width('100%')
    }.width('100%').height('100%').padding({left:16,right:16})
  }
}
