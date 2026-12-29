import { Session } from './Session'
import { CacheRow, cacheLimit } from './ContentCache'
import { TaskSyncPanel } from './TaskSyncPanel'
import { libraryStatus, pendingLibraryStop } from './LibrarySync'

const labels: Record<string,string> = {
  'market': '闲置集市', 'shares': '好物与美食', 'experiences': '经验与求助',
  'campus': '校园资讯与校招', 'ai-daily': 'AI 日报', 'school': '教务离线副本'
}

function amount(bytes: number): string {
  return bytes < 1024 ? bytes + ' B' : bytes < 1048576 ? (bytes / 1024).toFixed(1) + ' KB' :
    (bytes / 1048576).toFixed(2) + ' MB'
}

@Extend(Text)
function cacheCaption() {
  .fontSize(13).fontColor($r('app.color.muted')).lineHeight(21)
}

@Component
export struct CacheSettings {
  @ObjectLink s: Session
  @State rows: CacheRow[] = []
  @State issue: boolean = false
  @State confirming: boolean = false
  @State pages: number = 0
  @State images: number = 0
  @State school: number = 0

  aboutToAppear(): void {
    this.refresh()
  }

  refresh(): void {
    this.issue = false
    this.images = 0
    this.pages = 0
    this.school = 0
    try {
      this.rows = this.s.cache.stats()
      for (const row of this.rows) {
        if (row.module === 'school') this.school = row.pages
        else {
          this.images += row.images
          this.pages += row.pages
        }
      }
    } catch { this.issue = true }
  }

  clear(module: string): void {
    this.confirming = false
    if (!this.s.clearCache(module)) this.s.notify('清除失败，请稍后重试')
    else this.s.notify('已清除' + (labels[module] ?? '浏览缓存'))
    this.refresh()
  }

  librarySummary(revision: number): string {
    try {
      if (pendingLibraryStop(this.s)) return '已暂停同步，请打开知识库重试保存设置。'
      const state = libraryStatus((key:string) => this.s.readRequired(key))
      if (!state.enabled) return '仅在本机保存。开启目录同步后，可与登录同一账号的设备共享资料。'
      return (state.originals ? '目录与原件' : '仅目录') + ' · ' + state.pending + ' 条待同步 · ' +
        state.conflicts + ' 条冲突\n已用 ' + amount(state.usedBytes) + (state.limitBytes ? ' / ' + amount(state.limitBytes) : '')
    } catch {
      return '无法读取本机目录，请打开知识库检查。'
    }
  }

  @Builder
  heading(name: string, size: string) {
    Row() {
      Text(name).fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
      Text(size).fontSize(14).fontColor($r('app.color.teal'))
    }.width('100%')
  }

  build() {
    Column({ space: 14 }) {
      if (!this.s.account) {
        Text('登录后可分别开启待办和知识库同步，管理浏览缓存和教务离线副本。').cacheCaption()
        Button('登录').onClick(() => this.s.open('账号登录'))
      } else if (this.issue) {
        Text('暂时无法计算用量').cacheCaption()
        Button('重试').onClick(() => this.refresh())
      } else {
        TaskSyncPanel({ s: this.s })
        Column({space:10}) {
          this.heading('个人知识库','')
          Text(this.librarySummary(this.s.libraryRevision)).cacheCaption()
          Button('同步与电脑配对').width('100%').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.s.open('个人知识库','同步与电脑配对'))
        }.alignItems(HorizontalAlign.Start).width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(20)
        Column({ space: 10 }) {
          this.heading('浏览缓存', amount(this.images + this.pages) + ' / 500 MB')
          Progress({ value: this.images + this.pages, total: cacheLimit, type: ProgressType.Linear })
            .width('100%').color($r('app.color.teal'))
          Text('图片 ' + amount(this.images) + '　内容 ' + amount(this.pages)).cacheCaption()
          Text('看过的帖子和图片优先从本机加载，最长保留 7 天。空间不足时先清理最久未使用的缓存。').cacheCaption()
          ForEach(this.rows.filter((row: CacheRow) => row.module !== 'school'), (row: CacheRow) => {
            Row({ space: 8 }) {
              Text(labels[row.module] + '  ' + amount(row.pages + row.images))
                .fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1)
              Button('清除').fontSize(14).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
                .onClick(() => this.clear(row.module))
            }.width('100%')
          })
          Button('清除浏览缓存').width('100%').backgroundColor('#005E70').fontColor(Color.White)
            .enabled(this.pages + this.images > 0).onClick(() => this.clear(''))
          Text('仅清除当前账号的浏览内容，保留聊天、草稿、知识库和学习记录。').cacheCaption()
        }.alignItems(HorizontalAlign.Start).width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(20)
        Column({ space: 10 }) {
          this.heading('教务离线副本', amount(this.school))
          Text('课表和已读取的教务记录保存在本机加密库。清除后，需联网重新读取。').cacheCaption()
          if (this.confirming) {
            Row({ space: 10 }) {
              Button('取消').layoutWeight(1).onClick(() => this.confirming = false)
              Button('确认清除教务副本').backgroundColor('#B6443A').fontColor(Color.White)
                .onClick(() => this.clear('school'))
            }.width('100%')
          } else {
            Button('清除教务副本').width('100%').backgroundColor($r('app.color.foam'))
              .fontColor($r('app.color.teal')).enabled(this.school > 0).onClick(() => this.confirming = true)
          }
        }.alignItems(HorizontalAlign.Start).width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(20)
        Text('清除本机缓存不会删除待办、知识库或其他设备的记录。').cacheCaption()
      }
    }.width('100%')
  }
}
