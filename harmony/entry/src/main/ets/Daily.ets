import { common } from '@kit.AbilityKit'
import { move } from './Preview'
import { Session, toggle } from './Session'
import { DailyItem, DailyReader, DailyReport, changeFavorite, dailySections, dailySync, dailyTabs, pendingRead,
  readFavorites, readLatest, updateDailyCard, validDailyLink } from './DailyData'

export { loadDailyCard } from './DailyData'

@Extend(Text)
function dailyHint() {
  .fontSize(14).lineHeight(21).fontColor($r('app.color.muted'))
}

@Extend(Button)
function dailyAction() {
  .fontSize(14).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
}

@Component
export struct Daily {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State tabs: string[] = dailyTabs('')
  @State tab: string = '头条'
  @State expanded: string[] = []
  @State sorting: boolean = false
  @State saved: boolean = false
  @State busy: boolean = false
  @State issue: string = ''
  @State hint: string = ''
  @State reader: DailyReader | undefined = undefined
  @State report: DailyReport | undefined = undefined
  @State favorites: DailyItem[] | undefined = undefined
  @State pending: string = ''
  @State revision: number = 0

  aboutToAppear(): void {
    if (!this.s.account || this.s.demo) return
    this.tabs = dailyTabs(this.s.readLocal('daily.tabs'))
    this.tab = this.tabs[0]
    this.pending = pendingRead(this.s)
    this.sync(true)
  }

  fail(error: Error): void {
    if (error.message === 'HTTP 401' || error.message === 'HTTP 403') {
      this.reader = undefined
      this.report = undefined
      this.favorites = undefined
      updateDailyCard(this.s)
      this.issue = '无法访问日报，请重新登录。'
      return
    }
    this.issue = this.pending ? '已在本机标记看完，下次同步时补传。' : '暂时无法同步，请稍后刷新。'
  }

  async sync(reload: boolean, date: string = '', subscribe?: boolean): Promise<void> {
    const owner = this.s.account
    if (this.busy || !owner || this.s.demo) return
    this.busy = true
    this.issue = ''
    if (reload) {
      this.favorites = undefined
      this.report = undefined
      this.hint = ''
      this.expanded = []
      this.revision++
    }
    try {
      const reader = await dailySync(this.s, date, subscribe)
      if (this.s.account !== owner) return
      this.reader = reader
      this.pending = pendingRead(this.s)
      if (reload) {
        const latest = readLatest(await this.s.api('ai-daily/latest'))
        if (this.s.account !== owner) return
        this.report = latest.report ?? undefined
        if (!this.report) {
          this.hint = latest.state === 'disabled' ? '日报服务暂未开启' :
            latest.state === 'pending' ? '今天的日报尚未就绪' : '本次更新失败，请稍后刷新'
        }
      }
      updateDailyCard(this.s, this.report ? reader : undefined, this.report)
      if (reload) {
        const favorites = readFavorites(await this.s.api('ai-daily/favorites'))
        if (this.s.account === owner) this.favorites = favorites
      }
    } catch (error) {
      if (this.s.account !== owner) return
      this.pending = pendingRead(this.s)
      if (date || (reload && !this.report)) updateDailyCard(this.s, this.reader, this.report)
      this.fail(error as Error)
    } finally {
      this.busy = false
    }
  }

  async collect(item: DailyItem): Promise<void> {
    const owner = this.s.account
    const previous = this.favorites
    if (this.busy || !owner || this.s.demo || !previous) return
    const add = !this.collected(item.id)
    this.busy = true
    this.issue = ''
    try {
      await changeFavorite(this.s, item.id, add)
      if (this.s.account !== owner) return
      this.favorites = add ? [item].concat(previous) : previous.filter((row: DailyItem) => row.id !== item.id)
    } catch (error) {
      if (this.s.account === owner) this.fail(error as Error)
    } finally {
      this.busy = false
    }
  }

  collected(id: string): boolean {
    return this.favorites?.some((item: DailyItem) => item.id === id) ?? false
  }

  entries(): DailyItem[] {
    if (this.saved) return this.favorites ?? []
    return this.report ? dailySections(this.report, this.tab) : []
  }

  finished(): boolean {
    const date = this.report?.date ?? ''
    return (this.reader?.readDate ?? '') >= date || this.pending >= date
  }

  order(tabs: string[]): void {
    if (this.s.saveLocal('daily.tabs', tabs.join(','))) this.tabs = tabs
  }

  async openLink(link: string): Promise<void> {
    if (!validDailyLink(link)) return
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      await context.openLink(link)
    } catch {
      this.s.notify('未找到可打开链接的应用')
    }
  }

  @Builder
  link(label: string, value: string) {
    if (validDailyLink(value)) {
      Button(label).dailyAction().backgroundColor(Color.Transparent).onClick(() => this.openLink(value))
    }
  }

  @Builder
  options() {
    Row({ space: 8 }) {
      Text(this.saved ? '我的收藏' : this.report?.date ?? 'AIHOT').fontColor($r('app.color.ink'))
        .fontWeight(FontWeight.Bold).fontSize(16).layoutWeight(1)
      Button(this.saved ? '返回日报' : '我的收藏').dailyAction().onClick(() => {
        this.saved = !this.saved
        this.sorting = false
        this.expanded = []
      })
      Button('刷新').dailyAction().enabled(!this.busy).onClick(() => this.sync(true))
    }.width('100%')
    if (!this.saved) {
      Row({ space: 8 }) {
        Column({ space: 4 }) {
          Text('AIHOT · 每天北京时间 08:30 更新').fontColor($r('app.color.ink')).fontSize(14)
          Text('订阅后首页显示新一期，点「看完」后隐藏').dailyHint().fontSize(13)
        }.alignItems(HorizontalAlign.Start).layoutWeight(1)
        Button(this.reader?.subscribed ? '取消订阅' : '订阅日报').dailyAction().enabled(!!this.reader && !this.busy)
          .onClick(() => this.sync(false, '', !this.reader?.subscribed))
      }.width('100%').padding(14).borderRadius(18).backgroundColor($r('app.color.paper'))
      Row({ space: 6 }) {
        Scroll() {
          Row({ space: 6 }) {
            ForEach(this.tabs, (name: string) => {
              Button(name).fontSize(14).backgroundColor(this.tab === name ? $r('app.color.teal') : $r('app.color.paper'))
                .fontColor(this.tab === name ? Color.White : $r('app.color.ink')).onClick(() => { this.tab = name })
            }, (name: string) => name)
          }
        }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).layoutWeight(1)
        Button(this.sorting ? '完成' : '排序').dailyAction().onClick(() => { this.sorting = !this.sorting })
      }.width('100%')
      if (this.sorting) {
        Column({ space: 8 }) {
          ForEach(this.tabs, (name: string, i: number) => {
            Row({ space: 6 }) {
              Text(name).fontColor($r('app.color.ink')).layoutWeight(1)
              Button('上移').dailyAction().enabled(i > 0).onClick(() => this.order(move(this.tabs, i, i - 1)))
              Button('下移').dailyAction().enabled(i < this.tabs.length - 1).onClick(() => this.order(move(this.tabs, i, i + 1)))
            }.width('100%')
          }, (name: string, i: number) => name + i)
          Button('恢复默认排序').dailyAction().onClick(() => this.order(dailyTabs('')))
        }.width('100%').padding(14).borderRadius(18).backgroundColor($r('app.color.paper'))
      }
    }
  }

  @Builder
  story(item: DailyItem) {
    Column({ space: 10 }) {
      Row({ space: 8 }) {
        Text(item.title).fontSize(17).lineHeight(25).fontColor($r('app.color.ink'))
          .fontWeight(FontWeight.Medium).layoutWeight(1)
        Image($r('app.media.mint_chevron_right')).width(18).height(18)
          .rotate({ angle: this.expanded.includes(item.id) ? -90 : 90 })
          .accessibilityText(this.expanded.includes(item.id) ? '收起' : '展开')
      }.width('100%').onClick(() => { this.expanded = toggle(this.expanded, item.id) })
      if (this.expanded.includes(item.id)) {
        if (item.source) {
          Text(item.source).fontColor($r('app.color.teal')).fontSize(13)
        }
        if (item.summary) {
          Text(item.summary).fontColor($r('app.color.ink')).lineHeight(25).fontSize(16)
        }
        Row() {
          this.link('AIHOT', item.url)
          this.link('原文', item.original)
          Blank()
          if (item.id) {
            Button(this.collected(item.id) ? '取消收藏' : '收藏').dailyAction()
              .enabled(!!this.favorites && !this.busy).onClick(() => this.collect(item))
          }
        }.width('100%')
      }
    }.width('100%').padding(16).alignItems(HorizontalAlign.Start).borderRadius(20).backgroundColor($r('app.color.paper'))
  }

  build() {
    Column({ space: 12 }) {
      if (!this.s.account || this.s.demo) {
        Text('登录后即可阅读和收藏 AI 日报，无需订阅。').dailyHint()
        Button('账号登录').dailyAction().onClick(() => this.s.open('账号登录'))
      } else {
        this.options()
        if (this.busy) {
          LoadingProgress().width(30).height(30).color($r('app.color.teal'))
        }
        if (this.issue) {
          Text(this.issue).dailyHint().fontColor($r('app.color.amber'))
        }
        if (this.saved && this.favorites?.length === 0) {
          Text('展开日报中的资讯，点「收藏」即可在这里回看。').dailyHint()
        } else if (!this.saved && this.hint) {
          Text(this.hint).dailyHint()
        } else if (!this.saved && this.report && !this.entries().length) {
          Text('本栏今天暂无资讯').dailyHint()
        }
        ForEach(this.entries(), (item: DailyItem) => {
          this.story(item)
        }, (item: DailyItem) => this.revision + ':' + (this.saved ? '收藏' : this.tab) + ':' + item.id)
        if (!this.saved) {
          if (this.report) {
            Button(this.finished() ? '已看完' : '看完').width('100%').height(46).backgroundColor($r('app.color.teal'))
              .enabled(!this.finished() && !this.busy).onClick(() => this.sync(false, this.report?.date ?? ''))
            if (!this.finished()) {
              Text('标记整期看完，隐藏首页卡片').dailyHint()
            }
          }
          Row() {
            this.link('本期来源', this.report?.url ?? '')
            this.link('往期日报', 'https://aihot.news/daily')
          }
        }
      }
    }.width('100%')
  }
}
