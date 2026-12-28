import { Session } from './Session'
import { TaskDoc, TaskNode, copyTask, taskLayout, taskShift, taskToday, taskMove } from './TaskData'
import { JournalCalendar } from './JournalCalendar'
import { parseWeeks, Lesson, Week } from './Timetable'
import { ExamEntry, examEntries } from './ExamBoardData'

@Extend(Text)
function viewPick(active: boolean) {
  .fontSize(14).fontColor($r('app.color.teal')).padding(10).borderRadius(12)
  .backgroundColor(active ? $r('app.color.foam') : $r('app.color.paper'))
}

@Component
export struct TaskGraph {
  @Prop rows: TaskDoc[] = []
  edit: (d:TaskDoc) => void = () => {}
  update: (d:TaskDoc) => void = () => {}
  @State private mode: string = '查看'
  @State private choice: string = ''
  @State private zoom: number = 1
  @State private panX: number = 0
  @State private panY: number = 0
  private beforeX: number = 0
  private beforeY: number = 0
  private scaleStart: number = 1

  private chosen(): TaskDoc | undefined { return this.rows.find((row:TaskDoc) => row.id === this.choice) }

  private select(d: TaskDoc): void {
    const a = this.chosen()
    if (!a || this.mode === '查看' || a.id === d.id) {
      this.choice = this.choice === d.id ? '' : d.id
      return
    }
    const item = copyTask(d)
    if (this.mode === '连线' && !d.parents.includes(a.id)) {
      item.parents.push(a.id)
      this.update(item)
    } else if (this.mode === '断开' && d.parents.includes(a.id)) {
      this.getUIContext().showAlertDialog({message:'断开 '+a.title+' → '+d.title+'？',
        primaryButton:{value:'取消',action:() => {}},secondaryButton:{value:'断开',action:() => {
          item.parents = item.parents.filter((id:string) => id !== a.id)
          this.update(item)
        }}})
    }
    this.choice = ''
  }

  private links(): string[] {
    const all = new Set<string>()
    for (const forward of [true,false]) {
      const ids = new Set<string>([this.choice])
      let size = 0
      while (size !== ids.size) {
        size = ids.size
        for (const d of this.rows) {
          if (forward && d.parents.some((id:string) => ids.has(id))) ids.add(d.id)
          if (!forward && ids.has(d.id)) d.parents.forEach((id:string) => ids.add(id))
        }
      }
      ids.forEach((id:string) => all.add(id))
    }
    return Array.from(all)
  }

  private paths(nodes: TaskNode[], links: string[], active: boolean): string {
    let path = ''
    for (const n of nodes) {
      for (const id of n.doc.parents) {
        const p = nodes.find((node:TaskNode) => node.doc.id === id)
        if (!p || (links.includes(id) && links.includes(n.doc.id)) !== active) continue
        const x = this.getUIContext().vp2px(p.x*164+84)
        const y = this.getUIContext().vp2px(p.y*108+68)
        const u = this.getUIContext().vp2px(n.x*164+84)
        const v = this.getUIContext().vp2px(n.y*108+8)
        const m = (y+v)/2
        path += 'M'+x+' '+y+' C'+x+' '+m+' '+u+' '+m+' '+u+' '+v+' '
      }
    }
    return path
  }

  @Builder
  graph(nodes: TaskNode[], links: string[]) {
    Stack({alignContent:Alignment.TopStart}) {
      Path().commands(this.paths(nodes,links,false)).stroke($r('app.color.muted')).strokeWidth(2).fill(Color.Transparent)
      Path().commands(this.paths(nodes,links,true)).stroke($r('app.color.teal')).strokeWidth(2).fill(Color.Transparent)
      ForEach(nodes,(n:TaskNode) => {
        Text(n.doc.title).fontSize(15).fontColor($r('app.color.ink')).textAlign(TextAlign.Center)
          .width(152).height(60).maxLines(2).borderRadius(16).padding(6)
          .backgroundColor(links.includes(n.doc.id) ? $r('app.color.foam') : $r('app.color.paper'))
          .border({width:this.choice === n.doc.id ? 2 : 0,color:$r('app.color.teal')})
          .position({x:n.x*164+8,y:n.y*108+8}).onClick(() => this.select(n.doc))
      })
    }.width('100%').height('100%').scale({x:this.zoom,y:this.zoom,centerX:0,centerY:0})
      .translate({x:this.panX,y:this.panY})
  }

  build() {
    Column({space:6}) {
      Row({space:6}) {
        ForEach(['查看','连线','断开'], (m:string) => {
          Text(m).viewPick(this.mode === m).onClick(() => { this.mode = m; this.choice = '' })
        })
        Text('复位').viewPick(false).onClick(() => { this.panX = 0; this.panY = 0; this.zoom = 1; this.choice = '' })
        if (this.chosen()) {
          Text('详情').viewPick(false).onClick(() => { const d = this.chosen(); if (d) this.edit(d) })
        }
      }
      Text(!this.rows.length ? '在下方添加事项' : this.mode === '查看' ? '拖动、双指缩放，点击高亮先后关系' :
        this.choice ? '再点后续事项 · '+this.chosen()?.title : '先点前置事项').fontColor($r('app.color.muted')).fontSize(13)
      Stack() {
        this.graph(taskLayout(this.rows),this.links())
      }.width('100%').layoutWeight(1).clip(true)
        .gesture(GestureGroup(GestureMode.Parallel,
          PanGesture().onActionStart(() => { this.beforeX = this.panX; this.beforeY = this.panY })
            .onActionUpdate((e:GestureEvent) => { this.panX = this.beforeX+e.offsetX; this.panY = this.beforeY+e.offsetY }),
          PinchGesture().onActionStart(() => this.scaleStart = this.zoom)
            .onActionUpdate((e:GestureEvent) => this.zoom = Math.max(0.4,Math.min(2.5,this.scaleStart*e.scale)))))
    }.width('100%').layoutWeight(1)
  }
}

@Component
export struct TaskCalendar {
  @ObjectLink s: Session
  @Prop rows: TaskDoc[] = []
  @Link date: string
  edit: (d:TaskDoc) => void = () => {}
  update: (d:TaskDoc) => void = () => {}
  @State private view: string = '月'
  @State private drag: string = ''
  @State private delta: number = 0

  private week(): string[] {
    const first = taskMove(this.date,-((new Date(this.date).getUTCDay()+6)%7))
    return [0,1,2,3,4,5,6].map((i:number) => taskMove(first,i))
  }

  private school(date: string): string[] {
    if (!this.s.school || !this.s.account) return []
    const result: string[] = []
    const schedule = this.s.schoolCopy('school/schedule/snapshot')
    const exams = this.s.schoolCopy('school/exams')
    try {
      if (schedule) {
        const days = this.week().map((v:string) => v.slice(5).replace('-','/'))
        const week = parseWeeks(schedule).find((w:Week) => w.dates.length === 7 &&
          w.dates.every((v:string,i:number) => v === days[i]) &&
          Math.abs(Date.parse(w.checked.slice(0,10))-Date.parse(date)) < 366*86400000)
        if (week) {
          const index = this.week().indexOf(date)
          week.lessons.filter((l:Lesson) => l.day === index).forEach((l:Lesson) =>
            result.push(l.period+'节　'+l.name+'　'+l.place))
        }
      }
      if (exams) {
        examEntries(exams).filter((e:ExamEntry) => !e.pending && Number.isFinite(e.start) &&
          new Date(e.start+28800000).toISOString().slice(0,10) === date).forEach((e:ExamEntry) =>
          result.push('考试　'+e.time+'　'+e.title))
      }
    } catch { return ['课表或考试安排待核实'] }
    if (!schedule || !exams) result.push('课表或考试安排待核实')
    return result
  }

  private todayRows(): TaskDoc[] {
    return this.rows.filter((d:TaskDoc) => (d.start || d.date).slice(0,10) === this.date)
      .sort((a:TaskDoc,b:TaskDoc) => a.start.localeCompare(b.start))
  }

  @Builder
  row(d:TaskDoc) {
    Row({space:8}) {
      Text(this.drag === d.id ? taskShift(d,this.delta,this.view === '时间轴').start.replace('T',' ') :
        d.start.slice(11) || '全天').fontColor($r('app.color.teal')).fontSize(13)
      Text(d.title).layoutWeight(1).fontColor($r('app.color.ink')).decoration({type:d.done ? TextDecorationType.LineThrough : TextDecorationType.None})
    }.padding(14).borderRadius(12).width('100%').backgroundColor($r('app.color.paper')).onClick(() => this.edit(d))
      .gesture(GestureGroup(GestureMode.Sequence,
        LongPressGesture().onAction(() => { this.drag = d.id; this.delta = 0 }),
        PanGesture().onActionUpdate((e:GestureEvent) => this.delta = Math.trunc(e.offsetY/(this.view === '时间轴' ? 32 : 40)))
          .onActionEnd(() => {
            if (this.delta) {
              const moved = taskShift(d,this.delta,this.view === '时间轴')
              this.update(moved)
              this.date = moved.date
            }
            this.drag = ''
          })).onCancel(() => this.drag = ''))
  }

  build() {
    Scroll() {
      Column({space:8}) {
        Row({space:6}) {
          ForEach(['月','周','时间轴'], (v:string) => {
            Text(v).viewPick(this.view === v).onClick(() => this.view = v)
          })
          Blank()
          Text('今天').viewPick(false).onClick(() => this.date = taskToday())
        }.width('100%')
        if (this.view === '月') {
          JournalCalendar({selected:this.date,last:'2100-12-31',marked:this.rows.map((d:TaskDoc) => (d.start || d.date).slice(0,10)),
            pick:(day:string) => this.date = day})
        } else {
          Row() {
            Text('‹').viewPick(false).onClick(() => this.date = taskMove(this.date,-7))
            Text(this.date).layoutWeight(1).textAlign(TextAlign.Center).fontColor($r('app.color.ink'))
            Text('›').viewPick(false).onClick(() => this.date = taskMove(this.date,7))
          }
          Row() {
            ForEach(this.week(), (date:string) => {
              Text(date.slice(8)).viewPick(date === this.date).layoutWeight(1).textAlign(TextAlign.Center)
                .onClick(() => this.date = date)
            })
          }.width('100%')
        }
        Text('长按事项上下拖动调整'+(this.view === '时间轴' ? '时刻（半小时）' : '计划日')+'，截止时间不变')
          .fontSize(13).fontColor($r('app.color.muted'))
        ForEach(this.school(this.date),(title:string) => {
          Text(title).fontSize(14).fontColor($r('app.color.teal'))
        },(title:string,i:number) => title+i)
        if (!this.todayRows().length) {
          Text('本日没有安排待办').fontColor($r('app.color.muted')).padding(16)
        }
        if (this.view === '时间轴') {
          ForEach([-1,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23],(hour:number) => {
            Text(hour < 0 ? '全天' : String(hour).padStart(2,'0')+':00').fontSize(13).fontColor($r('app.color.muted')).height(36)
            Divider()
            ForEach(this.todayRows().filter((d:TaskDoc) => (d.start.length > 10 ? Number(d.start.slice(11,13)) : -1) === hour),
              (d:TaskDoc) => { this.row(d) })
          })
        } else {
          ForEach(this.todayRows(),(d:TaskDoc) => { this.row(d) })
        }
      }.width('100%').alignItems(HorizontalAlign.Start)
    }.width('100%').layoutWeight(1).align(Alignment.Top)
  }
}
