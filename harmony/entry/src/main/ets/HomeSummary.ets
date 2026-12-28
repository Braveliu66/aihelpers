import { Session } from './Session'
import { Activity, DateRange, localDay, weekIndex, shiftDay, focusRecords, readBook, period, summarize } from './JournalData'
import { Clock } from './FocusLogic'
import { TaskFinish } from './TaskData'
import { ExamEntry, examEntries, countdown, sampleExams } from './ExamBoardData'
import { inboxRows, readOptions } from './InboxService'
import { InboxRow, messageCategory } from './InboxModel'

class Snapshot {
  headline:string = ''
  lines:string[] = []
  days:Activity[] = []
  ratio:number = -1
}

function duration(seconds:number):string {
  const min = Math.floor(seconds/60)
  return (min >= 60 ? Math.floor(min/60)+'小时' : '') + (min%60)+'分钟'
}

function snapshot(s:Session,name:string):Snapshot {
  const item = new Snapshot()
  const now = Date.now()
  if (name === '考试倒计时') {
    const raw = s.demo ? sampleExams(now) : s.school ? s.schoolCopy('school/exams') : ''
    if (!raw) { item.headline = '考试安排待核实'; return item }
    const exams = examEntries(raw,true)
    const upcoming = exams.filter((e:ExamEntry) => !e.pending && e.end > now)
    item.headline = upcoming.length ? countdown(upcoming[0],now) : '暂无已定时间的考试'
    item.lines = upcoming.slice(0,3).map((e:ExamEntry,i:number) => (i ? countdown(e,now)+' · ' : '')+
      e.title+'\n'+e.time+' · '+e.place.split(' · ')[0].trim())
    const pending = exams.filter((e:ExamEntry) => e.pending).length
    if (pending > 0) item.lines.push('另有 '+pending+' 场时间待定')
    return item
  }
  if (name === '消息中心' || name === '校园订阅') {
    const campus = name === '校园订阅'
    const options = readOptions(s)
    const rows = inboxRows(s,true).filter((m:InboxRow) => !m.read &&
      (!campus || (messageCategory(m.type) === '校园' && options.enabled.includes(m.type))))
    item.headline = rows.length ? rows.length+' 条未读' : campus ? '在通知设置中订阅栏目' : '没有未读消息'
    item.lines = rows.slice(0,3).map((m:InboxRow) => m.title)
    return item
  }
  const today = localDay(now)
  const weekly = name === '学习统计'
  const range = weekly ? period('周',today,today) : new DateRange(shiftDay(today,-6),today)
  const stats = summarize(range,readBook(s.readLocal('journal')),focusRecords(s.readLocal('focusHistory')),
    weekly ? s.taskFinishes().map((f:TaskFinish) => f.at) : [])
  for (let i=0;i<7;i++) {
    const day = shiftDay(range.first,i)
    item.days.push(stats.days.find((v:Activity) => v.day === day) ?? new Activity(day))
  }
  const last = item.days[6]
  if (weekly) {
    item.headline = duration(stats.seconds)
    item.lines = ['本周专注 · 已完成 '+stats.done+' 项']
  } else if (name === '每日复盘') {
    item.headline = last.review ? '今天已记录' : '写下今天的收获 ›'
    item.lines = ['近七天记录 '+stats.reviews+' 天']
  } else {
    const timer = s.readLocal('focusTimer')
    const goal = timer ? (JSON.parse(timer) as Clock).goal : 8
    item.headline = duration(last.seconds)
    if (goal > 0) item.ratio = Math.min(1,last.count/goal)
    item.lines = ['今日 '+last.count+(goal > 0 ? ' / '+goal : '')+' 轮']
  }
  return item
}

@Component
export struct HomeSummary {
  @ObjectLink s:Session
  name:string = ''
  @Prop wide:boolean = true
  @Prop @Watch('refresh') revision:string = ''
  @State data:Snapshot = new Snapshot()

  aboutToAppear():void { this.refresh() }

  private refresh():void {
    try { this.data = snapshot(this.s,this.name) }
    catch {
      this.data = new Snapshot()
      this.data.headline = '本机记录暂不可用'
    }
  }

  private bar(day:Activity):number {
    const high = Math.max(1,...this.data.days.map((d:Activity) => d.seconds))
    return 3+day.seconds/high*32
  }

  build() {
    Column({space:8}) {
      Row() {
        Text(this.data.headline).fontWeight(FontWeight.Bold).fontSize(this.wide ? 18 : 15)
          .fontColor($r('app.color.teal')).layoutWeight(1)
        if (this.data.ratio >= 0) {
          Progress({value:this.data.ratio*100,total:100,type:ProgressType.Ring}).width(26).height(26)
            .backgroundColor($r('app.color.foam')).color($r('app.color.teal')).style({strokeWidth:3})
        }
      }.width('100%')
      if (this.wide && this.data.days.length) {
        Row() {
          ForEach(this.data.days,(day:Activity,i:number) => {
            Column({space:4}) {
              if (this.name === '每日复盘') {
                Text(i === 6 ? '今' : String(Number(day.day.slice(-2)))).fontSize(13).textAlign(TextAlign.Center)
                  .width(30).height(30).borderRadius(15).fontColor($r('app.color.ink'))
                  .backgroundColor(day.review ? $r('app.color.foam') : $r('app.color.rule'))
              } else {
                Row().height(this.bar(day)).width(13).borderRadius(6)
                  .backgroundColor(day.seconds ? $r('app.color.teal') : $r('app.color.rule'))
                  .animation(this.s.motion ? {duration:245,curve:Curve.EaseInOut} : undefined)
                Text(day.day === localDay() ? '今' : '一二三四五六日'.charAt(weekIndex(day.day)))
                  .fontSize(12).fontColor($r('app.color.muted'))
              }
            }.layoutWeight(1)
          })
        }.width('100%').alignItems(VerticalAlign.Bottom)
      }
      ForEach(this.data.lines.slice(0,this.wide ? 4 : this.name === '消息中心' || this.name === '校园订阅' ? 0 : 1),
        (line:string) => {
          Text(line).fontSize(14).lineHeight(21).fontColor($r('app.color.muted')).maxLines(3)
            .textOverflow({overflow:TextOverflow.Ellipsis})
        })
    }.width('100%').alignItems(HorizontalAlign.Start)
  }
}
