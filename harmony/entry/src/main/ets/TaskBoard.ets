import { usage } from './StatsUsage'
import { util } from '@kit.ArkTS'
import { Session } from './Session'
import { TaskDoc, taskTabs, taskToday, taskFilter, taskWait, quickTask, taskActive, taskUndo, taskFinish,
  copyTask, TaskFolder, folderOrder, duplicateBranch, dropFolder } from './TaskData'
import { TaskEditor } from './TaskEditor'
import { TaskGraph, TaskCalendar } from './TaskViews'

@Component
export struct TaskBoard {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State private tab: string = '接下来'
  @State private mode: string = '清单'
  @State private date: string = taskToday()
  @State private folder: string = ''
  @State private byFolder: boolean = false
  @State private search: string = ''
  @State private searching: boolean = false
  @State private panel: string = ''
  @State private quick: string = ''
  @State private editing: boolean = false
  @State private draft: TaskDoc = new TaskDoc()
  @State private multi: boolean = false
  @State private selected: string[] = []
  @State private now: number = Date.now()
  @State private prior: TaskDoc[] = []
  @State private folderMenu: string = ''
  @State private dragging: string = ''
  @State private dragY: number = 0
  private undoEpoch: number = 0
  private timer: number = -1

  aboutToAppear(): void {
    if (this.page === '添加待办') this.createTasks(false,false)
    else if (this.page === '内容详情') {
      const d = this.s.findTask(this.param.slice(this.param.indexOf('|')+1))
      if (d) this.edit(d)
    }
    this.tick()
  }

  private tick(): void {
    this.now = Date.now()
    this.timer = setTimeout(() => this.tick(),60000-this.now%60000)
  }

  aboutToDisappear(): void { clearTimeout(this.timer) }

  private visible(): TaskDoc[] {
    return taskFilter(this.s.taskDocs,this.mode === '清单' ? this.tab : '全部',this.folder,this.search,this.now,this.byFolder)
  }

  private folders(): TaskDoc[] { return this.s.taskDocs.filter((d:TaskDoc) => d.kind === 'folder' && !d.removed) }

  private clear(): void { this.multi = false; this.selected = [] }

  private go(tab: string, folder: string = ''): void {
    this.folder = folder
    this.tab = tab
    this.mode = '清单'
    this.panel = ''
    this.search = ''
    this.searching = false
    this.clear()
  }

  private back(): boolean {
    if (this.editing) this.closeEditor()
    else if (this.panel) this.panel = ''
    else if (this.multi) this.clear()
    else if (this.searching) { this.searching = false; this.search = '' }
    else if (this.folder || this.tab !== '接下来' || this.mode !== '清单') this.go('接下来')
    else return false
    return true
  }

  private edit(d: TaskDoc): void {
    this.panel = ''
    this.draft = d
    this.editing = true
    this.prior = []
  }

  private closeEditor(): void {
    this.editing = false
    if (this.page !== '待办清单') this.s.nav.pop()
  }

  private ask(message: string, run: () => void): void {
    const epoch = this.s.taskEpoch
    this.getUIContext().showAlertDialog({message:message,
      primaryButton:{value:'取消',action:() => {}},secondaryButton:{value:'确认',action:() => {
        if (epoch === this.s.taskEpoch) run()
        else this.s.notify('待办已有变化，请重新选择')
      }}})
  }

  private save(batch: TaskDoc[], message: string = '已更新'): boolean {
    if (!batch.length) return false
    const ids = new Set(batch.map((d:TaskDoc) => d.id))
    const prior = this.s.taskDocs.filter((d:TaskDoc) => ids.has(d.id))
    if (!this.s.saveTasks(batch)) return false
    this.prior = prior.length === batch.length ? prior : []
    this.undoEpoch = this.s.taskEpoch
    this.clear()
    this.panel = ''
    this.now = Date.now()
    this.s.notify(message)
    return true
  }

  private createTasks(split: boolean, chain: boolean): void {
    const day = this.mode === '日历' ? this.date : taskToday()
    if (!this.quick.trim()) {
      this.edit(quickTask('',util.generateRandomUUID(),this.folders(),this.folder,day))
      return
    }
    const lines = split ? this.quick.split('\n').filter((v:string) => !!v.trim()) : [this.quick]
    const added: TaskDoc[] = []
    for (const line of lines) {
      const d = quickTask(line,util.generateRandomUUID(),this.folders(),this.folder,day)
      if (chain && added.length) d.parents = [added[added.length-1].id]
      added.push(d)
    }
    if (this.save(added,'已添加 '+added.length+' 项')) this.quick = ''
  }

  private complete(batch: TaskDoc[]): void {
    const undo = this.mode === '清单' && this.tab === '已完成'
    const at = Date.now()
    const run = (): void => {
      try {
        const old = this.s.nextTasks()
        if (!this.save(batch.map((d:TaskDoc) => undo ? taskUndo(d) : taskFinish(d,false,at)),undo ? '已撤销最近一次记录' : '已更新 '+batch.length+' 项')) return
        this.s.pulse()
        const unlocked = this.s.nextTasks().find((row:string) => !old.includes(row))
        if (!undo && unlocked) this.s.notify('解锁 '+unlocked.split('|')[0])
      } catch { this.s.notify('请核对重复日期') }
    }
    if (!undo && batch.some((d:TaskDoc) => taskActive(d) && !!taskWait(d,this.s.taskDocs,at))) this.ask('还有等待中的事项，确认提前完成？',run)
    else run()
  }

  private choose(d: TaskDoc): void {
    if (this.multi) {
      this.selected = this.selected.includes(d.id) ? this.selected.filter((id:string) => id !== d.id) : this.selected.concat([d.id])
    } else if (!d.removed) this.edit(d)
  }

  private erase(batch: TaskDoc[]): void {
    this.ask('永久删除所选事项？删除后无法恢复。',() => {
      if (this.s.purgeTasks(batch.map((d:TaskDoc) => d.id),this.s.taskEpoch)) { this.prior = []; this.clear() }
    })
  }

  private change(batch: TaskDoc[], run: (d:TaskDoc) => void): void {
    const items = batch.map(copyTask)
    for (const d of items) run(d)
    this.save(items)
  }

  private batch(): TaskDoc[] { return this.visible().filter((t:TaskDoc) => this.selected.includes(t.id)) }

  private group(d: TaskDoc): string {
    if (this.byFolder) return this.folders().find((t:TaskDoc) => t.id === d.folder)?.title || '收集箱'
    return this.tab === '接下来' ? d.deadline.slice(0,10) || '无截止时间' : ''
  }

  private info(d: TaskDoc): string {
    const history = this.tab === '已完成'
    const last = history && !d.abandoned ? d.history[d.history.length-1] : undefined
    const status = d.abandoned ? '已放弃' : last?.skip ? '已跳过' : (history || d.done) ? '已完成' : ''
    return [status,taskActive(d) && !history ? taskWait(d,this.s.taskDocs,this.now) : '',
      (last ? last.deadline || last.date : d.deadline).replace('T',' '),d.repeat,
      d.tags.map((v:string) => '#'+v).join(' ')].filter((v:string) => !!v).join(' · ')
  }

  @Builder
  action(label: string, run: () => void) {
    Text(label).fontSize(14).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal'))
      .padding(9).constraintSize({minHeight:42}).onClick(run)
  }

  @Builder
  chip(name: string, active: boolean, run: () => void) {
    Text(name).fontSize(14).fontColor(active ? $r('app.color.teal') : $r('app.color.ink'))
      .fontWeight(active ? FontWeight.Bold : FontWeight.Medium).borderRadius(12)
      .padding({left:14,right:14,top:9,bottom:9}).backgroundColor(active ? $r('app.color.foam') : $r('app.color.paper'))
      .onClick(run)
  }

  @Builder
  taskToolbar() {
    Row() {
      Image($r('app.media.mint_chevron_left')).width(40).height(40).padding(9).borderRadius(20)
        .backgroundColor($r('app.color.paper')).accessibilityText('返回').onClick(() => { if (!this.back()) this.s.nav.pop() })
      Text(this.multi ? '已选 '+this.selected.length : this.folders().find((d:TaskDoc) => d.id === this.folder)?.title ||
        (this.mode === '清单' ? this.tab : this.mode)).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        .textAlign(TextAlign.Center).layoutWeight(1).fontSize(19).maxLines(1).textOverflow({overflow:TextOverflow.Ellipsis})
      this.action('文件夹', () => this.panel = '文件夹')
      this.action('更多', () => this.panel = '更多')
    }.width('100%').height(56)
    if (this.searching) {
      TextInput({text:this.search,placeholder:'标题、描述、课程、#标签，空格组合'})
        .onChange((v:string) => this.search = v)
    }
    if (this.mode === '清单') {
      Scroll() {
        Row({space:7}) {
          ForEach(taskTabs,(tab:string) => {
            this.chip(tab,this.tab === tab,() => { this.tab = tab; this.clear() })
          })
        }
      }.scrollable(ScrollDirection.Horizontal).width('100%').scrollBar(BarState.Off).align(Alignment.Start)
    }
    if (this.multi) {
      Scroll() {
        Row() {
          this.action('全选', () => this.selected = this.visible().map((d:TaskDoc) => d.id))
          if (this.tab === '回收站') {
            this.action('恢复', () => this.change(this.batch(),(d:TaskDoc) => d.removed = 0))
            this.action('永久删除', () => this.erase(this.batch()))
          } else if (this.tab === '已完成') {
            this.action('撤销最近一次', () => this.complete(this.batch()))
          } else {
            this.action('完成', () => this.complete(this.batch().filter(taskActive)))
            this.action('改期', () => {
              const batch = this.batch()
              const epoch = this.s.taskEpoch
              this.getUIContext().showDatePickerDialog({onDateAccept:(date:Date) => {
                if (epoch === this.s.taskEpoch) this.change(batch,(d:TaskDoc) => d.date = taskToday(date.getTime()))
              }})
            })
            this.action('移动', () => this.panel = '移动')
            this.action('暂停', () => this.change(this.batch(),(d:TaskDoc) => d.paused = true))
            this.action('恢复', () => this.change(this.batch(),(d:TaskDoc) => d.paused = false))
            this.action('放弃', () => this.change(this.batch().filter(taskActive),(d:TaskDoc) => d.abandoned = true))
            this.action('删除', () => this.change(this.batch(),(d:TaskDoc) => d.removed = Date.now()))
          }
          this.action('取消', () => this.clear())
        }
      }.scrollable(ScrollDirection.Horizontal).width('100%').scrollBar(BarState.Off)
    }
  }
  private newFolder(parent: string): void {
    const d = quickTask('',util.generateRandomUUID(),[],parent,taskToday())
    d.kind = 'folder'
    this.edit(d)
  }

  private reorder(folder: TaskDoc): void {
    const order = folderOrder(this.s.taskDocs).map((f:TaskFolder) => f.doc)
    const target = order[order.findIndex((d:TaskDoc) => d.id === folder.id)+Math.round(this.dragY/58)]
    this.dragging = ''
    this.dragY = 0
    if (!target || target.folder !== folder.folder || target.id === folder.id) return
    const siblings = order.filter((d:TaskDoc) => d.folder === folder.folder).map(copyTask)
    const dest = siblings.findIndex((d:TaskDoc) => d.id === target.id)
    siblings.splice(siblings.findIndex((d:TaskDoc) => d.id === folder.id),1)
    siblings.splice(dest,0,copyTask(folder))
    siblings.forEach((d:TaskDoc,index:number) => d.order = index)
    if (this.s.saveTasks(siblings)) this.s.notify('已调整文件夹')
  }

  @Builder
  folderItem(f: TaskFolder) {
    Row() {
      Text(f.doc.icon || '▤').fontSize(23).fontColor(f.doc.color).padding(9)
        .translate({y:this.dragging === f.doc.id ? this.dragY : 0})
        .gesture(GestureGroup(GestureMode.Sequence,LongPressGesture().onAction(() => {
          this.dragging = f.doc.id; this.dragY = 0; this.folderMenu = ''
        }),PanGesture().onActionUpdate((e:GestureEvent) => this.dragY = e.offsetY)
          .onActionEnd(() => this.reorder(f.doc))).onCancel(() => this.dragging = ''))
      Column({space:3}) {
        Text(f.doc.title).fontColor($r('app.color.ink')).maxLines(1)
        Text(f.completed+' / '+f.total+' 已完成').fontSize(12).fontColor($r('app.color.muted'))
      }.layoutWeight(1).alignItems(HorizontalAlign.Start).onClick(() => {
        if (this.panel === '移动') this.change(this.batch(),(d:TaskDoc) => d.folder = f.doc.id)
        else this.go('全部',f.doc.id)
      })
      if (this.panel !== '移动') {
        this.action('•••',() => this.folderMenu = this.folderMenu === f.doc.id ? '' : f.doc.id)
      }
    }.padding({left:Math.min(f.depth,5)*12}).width('100%').height(53).borderRadius(12)
      .backgroundColor(this.folder === f.doc.id ? $r('app.color.foam') : Color.Transparent)
    if (this.panel !== '移动' && this.folderMenu === f.doc.id) {
      Flex({wrap:FlexWrap.Wrap}) {
        this.action('新建子文件夹', () => this.newFolder(f.doc.id))
        this.action('编辑与移动', () => this.edit(f.doc))
        this.action('复制文件夹', () => this.save(duplicateBranch(this.s.taskDocs,f.doc,() => util.generateRandomUUID())))
        this.action('删除文件夹，内容移至上级', () => {
          if (this.folder === f.doc.id) this.folder = f.doc.folder
          this.save(dropFolder(this.s.taskDocs,f.doc,Date.now()))
        })
      }
    }
  }

  @Builder
  menu() {
    Column().width('100%').height('100%').backgroundColor('#55000000').onClick(() => this.panel = '')
    Scroll() {
      Column({space:5}) {
        Text(this.panel === '文件夹' ? '待办清单' : this.panel).fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).padding(10)
        if (this.panel === '更多') {
          this.action('搜索与筛选', () => { this.searching = !this.searching; this.search = ''; this.panel = '' })
          this.action(this.byFolder ? '按截止分组' : '按文件夹分组', () => { this.byFolder = !this.byFolder; this.panel = '' })
          this.action(this.multi ? '退出多选' : '多选', () => {
            this.multi = !this.multi; this.selected = []; this.mode = '清单'; this.panel = ''
          })
          this.action('账号同步', () => { this.panel = ''; this.s.open('数据与同步') })
        } else if (this.panel === '拆分') {
          this.action('逐行添加', () => this.createTasks(true,false))
          this.action('按顺序串联', () => this.createTasks(true,true))
        } else {
          if (this.panel === '移动') {
            this.action('收集箱', () => this.change(this.batch(),(d:TaskDoc) => d.folder = ''))
          } else {
            Flex({wrap:FlexWrap.Wrap}) {
              ForEach(['接下来','全部','等待中','回收站'],(t:string) => { this.action(t,() => this.go(t)) })
            }
            Divider()
            this.action('＋ 新建文件夹', () => this.newFolder(''))
          }
          ForEach(folderOrder(this.s.taskDocs),(f:TaskFolder) => {
            this.folderItem(f)
          })
          if (this.panel === '文件夹') {
            Text('长按左侧图标拖动同级文件夹排序').fontSize(12).fontColor($r('app.color.muted'))
            ForEach(this.s.taskDocs.filter((d:TaskDoc) => d.kind === 'folder' && d.removed > 0),(d:TaskDoc) => {
              this.action('恢复文件夹 · '+d.title,() => this.change([d],(item:TaskDoc) => item.removed = 0))
            })
          }
        }
        this.action('关闭', () => this.panel = '')
      }.width('100%').padding(14).alignItems(HorizontalAlign.Start)
    }.width('82%').constraintSize({maxWidth:360,maxHeight:'88%'}).backgroundColor($r('app.color.paper')).borderRadius(22)
  }

  @Builder
  list(rows: TaskDoc[]) {
    List({space:8}) {
      if (!rows.length) {
        ListItem() {
          Text('在下方添加事项').fontColor($r('app.color.muted')).textAlign(TextAlign.Center).width('100%').padding(32)
        }
      }
      ForEach(rows,(d:TaskDoc,i:number) => {
        ListItem() {
          Column({space:6}) {
            if (this.group(d) && (i === 0 || this.group(rows[i-1]) !== this.group(d))) {
              Text(this.group(d)).fontWeight(FontWeight.Medium).fontColor($r('app.color.teal')).padding(6)
            }
            Row({space:8}) {
              if (!d.removed || this.multi) {
                Text((this.multi ? this.selected.includes(d.id) : this.tab === '已完成' || !taskActive(d)) ? '✓' : '')
                  .textAlign(TextAlign.Center).width(26).height(26).fontWeight(FontWeight.Bold).fontColor($r('app.color.teal'))
                  .border({width:2,color:$r('app.color.teal'),radius:13}).accessibilityText('选择或完成 '+d.title)
                  .onClick(() => { if (this.multi) this.choose(d); else this.complete([d]) })
              }
              Column({space:5}) {
                Text(d.title).fontSize(16).maxLines(3).textOverflow({overflow:TextOverflow.Ellipsis})
                  .fontColor(taskActive(d) && taskWait(d,this.s.taskDocs,this.now) ? $r('app.color.muted') : $r('app.color.ink'))
                if (this.info(d)) {
                  Text(this.info(d)).fontSize(12).fontColor($r('app.color.muted'))
                }
              }.alignItems(HorizontalAlign.Start).padding({top:12,bottom:12}).layoutWeight(1).onClick(() => this.choose(d))
              if (!this.multi && d.removed) {
                this.action('恢复',() => this.change([d],(item:TaskDoc) => item.removed = 0))
                this.action('永久删除',() => this.erase([d]))
              } else if (!this.multi) {
                Text(d.star ? '★' : '☆').fontColor($r('app.color.teal')).fontSize(23).padding(9)
                  .onClick(() => this.change([d],(item:TaskDoc) => item.star = !item.star))
              }
            }.padding({left:12,right:6}).constraintSize({minHeight:62}).width('100%').borderRadius(16)
              .backgroundColor($r('app.color.paper'))
          }.alignItems(HorizontalAlign.Start).width('100%')
        }
      },(t:TaskDoc,i:number) => t.id+'-'+i+'-'+this.s.taskEpoch+'-'+this.tab+'-'+this.byFolder+'-'+this.now)
    }.layoutWeight(1).width('100%')
  }

  @Builder
  bottom() {
    if (this.prior.length && this.undoEpoch === this.s.taskEpoch) {
      Row() {
        Text('已更新 '+this.prior.length+' 项').fontColor($r('app.color.muted')).layoutWeight(1)
        this.action('撤销', () => { if (this.s.saveTasks(this.prior,this.undoEpoch)) this.prior = [] })
        this.action('关闭', () => this.prior = [])
      }.width('100%')
    }
    Row({space:6}) {
      TextArea({text:this.quick,placeholder:'＋ 明天下午3点 交报告 #实验'}).maxLines(4).layoutWeight(1).borderRadius(17)
        .backgroundColor($r('app.color.paper')).onChange((v:string) => this.quick = v)
      if (this.quick.includes('\n')) {
        this.action('拆分',() => this.panel = '拆分')
      }
      Button(this.quick.trim() ? '添加' : '详情')
        .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => this.createTasks(false,false))
    }.width('100%')
    Row() {
      ForEach(['清单','日历','关系图'], (name:string) => {
        Text(name).fontSize(15).fontWeight(FontWeight.Medium).height(42).layoutWeight(1).textAlign(TextAlign.Center)
          .backgroundColor(name === this.mode ? $r('app.color.foam') : Color.Transparent).borderRadius(18)
          .fontColor(name === this.mode ? $r('app.color.teal') : $r('app.color.muted')).onClick(() => this.mode = name)
      })
    }.width('100%').backgroundColor($r('app.color.paper')).borderRadius(18)
  }

  build() {
    NavDestination() {
      Stack() {
        if (this.editing) {
          TaskEditor({s:this.s,initial:this.draft,close:() => this.closeEditor()})
        } else {
          Column({space:8}) {
            this.taskToolbar()
            if (this.mode === '日历') {
              TaskCalendar({s:this.s,rows:this.visible(),date:$date,edit:(d:TaskDoc) => this.edit(d),
                update:(d:TaskDoc) => this.save([d])})
            } else if (this.mode === '关系图') {
              TaskGraph({rows:this.visible(),edit:(d:TaskDoc) => this.edit(d),update:(d:TaskDoc) => this.save([d])})
            } else {
              this.list(this.visible())
            }
            if (!this.multi) {
              this.bottom()
            }
          }.width('100%').height('100%').constraintSize({maxWidth:680}).padding({left:12,right:12,bottom:10})
            .enabled(!this.panel)
          if (this.panel) {
            this.menu()
          }
        }
      }.width('100%').height('100%')
    }.onShown(() => usage.page('待办清单')).hideTitleBar(true).backgroundColor($r('app.color.canvas')).onBackPressed(() => this.back())
  }
}
