import { Session } from './Session'
import { TaskDoc, TaskAttachment } from './TaskData'
import { TaskConflict, taskWire } from './TaskMerge'
import { TaskStatus, TaskSync, taskSync } from './TaskSync'

const labels:Record<string,string> = {'date':'计划日','done':'完成','folder':'文件夹','icon':'图标','color':'颜色','order':'排序',
  'goal':'目标','notes':'描述','course':'课程','priority':'优先级','minutes':'预计分钟','deadline':'截止','available':'可做','start':'开始',
  'end':'结束','repeat':'重复','interval':'间隔','exceptions':'调休','until':'重复截止','tags':'标签','parents':'前置事项',
  'finished':'完成时间','removed':'回收时间','abandoned':'放弃','paused':'暂停','star':'星标','alerts':'提醒','attachments':'附件','history':'打卡'}

function differences(d:TaskDoc,other:TaskDoc,docs:TaskDoc[]):string {
  if (d.purged) return '已永久删除'
  const lines = [d.title+(d.removed ? '（回收站）' : '')]
  const item = taskWire(d)
  const against = taskWire(other)
  const name = (id:string):string => docs.find((t:TaskDoc) => t.id === id)?.title ?? id
  for (const key of Object.keys(labels)) {
    if (JSON.stringify(item[key]) === JSON.stringify(against[key])) continue
    let value = item[key] === undefined ? '无' : String(item[key])
    if (key === 'folder') value = d.folder ? name(d.folder) : '根目录'
    else if (key === 'parents') value = d.parents.map(name).join('、') || '无'
    else if (key === 'attachments') value = d.attachments?.map((f:TaskAttachment) => f.name).join('、') || '无'
    else if (key === 'history') value = d.history.map(e => e.date+(e.skip ? ' 跳过' : ' 完成')).join('、') || '无'
    else if (key === 'finished' || key === 'removed') value = item[key] ? new Date(Number(item[key])).toLocaleString() : '无'
    else if (typeof item[key] === 'boolean') value = item[key] ? '是' : '否'
    lines.push(labels[key]+' · '+value)
  }
  return lines.join('\n')
}

@Component
export struct TaskSyncPanel {
  @ObjectLink s:Session
  @State private status:TaskStatus = new TaskStatus()
  @State private busy:boolean = false
  @State private problem:string = ''
  @State private preview:string = ''
  @State private files:boolean = false
  private sync?:TaskSync

  aboutToAppear():void {
    const service = taskSync(this.s)
    this.sync = service
    service.changed = () => {
      if (!service.current(this.s)) return
      this.status = service.status()
      this.busy = service.busy
      this.problem = service.problem
      this.preview = service.preview
      this.files = service.previewFiles
    }
    service.changed()
  }

  aboutToDisappear():void {
    if (this.sync) {
      this.sync.changed = () => {}
      this.sync.dismiss()
    }
  }

  @Builder
  hint(value:string) {
    Text(value).fontSize(14).lineHeight(21).fontColor($r('app.color.muted'))
  }

  @Builder
  action(label:string,run:()=>void,canStop:boolean = false) {
    Button(label).fontSize(14).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
      .enabled(canStop || !this.busy).onClick(run)
  }

  @Builder
  conflict(item:TaskConflict) {
    Column({space:8}) {
      Text('本机 · '+differences(item.local,item.remote,this.s.taskDocs)).fontColor($r('app.color.ink')).fontSize(15)
      Text('云端 · '+differences(item.remote,item.local,this.s.taskDocs)).fontColor($r('app.color.ink')).fontSize(15)
      Row({space:8}) {
        this.action(item.remote.purged ? '本机另存新事项' : '保留本机',() => { this.sync?.resolve(item,false) })
        this.action('采用云端',() => { this.sync?.resolve(item,true) })
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(12).backgroundColor($r('app.color.canvas')).borderRadius(14)
  }

  build() {
    Column({space:10}) {
      Row() {
        Text('待办与附件').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
        Text(this.busy ? '正在核对…' : this.status.enabled ? '同步已开' : '仅本机').fontSize(14).fontColor($r('app.color.teal'))
      }.width('100%')
      if (!this.s.signedIn || this.s.demo) {
        this.hint('访客待办留在本机。登录后可预览并开启当前账号的待办同步。')
        if (!this.s.demo) { this.action('登录问小懂',() => this.s.open('账号登录','数据与同步')) }
      } else if (!this.s.tasksReady()) {
        this.hint('无法读取本机待办，已暂停同步。请重新打开应用。')
      } else {
        if (this.status.settingsPending) {
          this.hint('授权变更待联网确认，已暂停传输。')
          this.action('重试授权变更',() => { this.sync?.sync() })
        }
        if (this.status.enabled) {
          this.hint('待上传 '+this.status.pending+' 项 · 原件同步'+(this.status.files ? '已开' : '未开')+
            (this.status.last ? '\n上次同步 '+new Date(this.status.last).toLocaleString() : ''))
          Flex({wrap:FlexWrap.Wrap}) {
            this.action('立即同步',() => { this.sync?.sync() })
            if (this.status.files) {
              this.action('关闭原件同步',() => { this.sync?.configure(true,false) },true)
            } else if (!this.preview && !this.status.settingsPending) {
              this.action('预览原件同步',() => { this.sync?.showPreview(true) })
            }
            this.action('关闭待办同步',() => { this.sync?.configure(false,false) },true)
          }.width('100%')
          this.hint('关闭待办同步会同时停用原件同步，两端已有的副本会保留。')
        } else if (!this.status.settingsPending && !this.preview) {
          this.hint('合并本设备和账号下的待办。原件需单独开启。')
          this.action('预览待办同步',() => { this.sync?.showPreview(false) })
        }
        if (this.preview) {
          this.hint(this.preview)
          Row({space:8}) {
            this.action('取消',() => { this.sync?.dismiss() })
            Button(this.files ? '确认同步原件' : '确认同步待办').fontSize(14).backgroundColor('#005E70')
              .enabled(!this.busy).onClick(() => { this.sync?.configure(true,this.files) })
          }
        }
        if (this.problem) {
          Text(this.problem).fontSize(14).fontColor($r('app.color.amber'))
        }
        if (this.status.conflicts.length) {
          this.hint('有 '+this.status.conflicts.length+' 项修改冲突，请逐项选择保留的版本。')
          ForEach(this.status.conflicts,(item:TaskConflict) => { this.conflict(item) })
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(16).backgroundColor($r('app.color.paper')).borderRadius(20)
  }
}
