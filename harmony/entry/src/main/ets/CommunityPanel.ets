import { Session, frogs, toggle } from './Session'

@Component
export struct CommunityPanel {
  @ObjectLink s: Session
  page: string = ''

  private preferenceKey(): string {
    return this.page === '临时组队' ? '加入操场夜跑' : '喜欢阿禾'
  }

  private active(): boolean {
    return this.s.switches.includes(this.preferenceKey())
  }

  private latestTrade(): string {
    const row = this.s.rows('交易消息')[0]
    return row ? row.split('|').slice(0, 2).join(' · ') : '暂时没有消息'
  }

  @Builder
  action(start: string, cancel: string) {
    Button(this.active() ? cancel : start)
      .fontSize(14).fontWeight(FontWeight.Medium).height(42)
      .fontColor(this.active() ? $r('app.color.teal') : Color.White)
      .backgroundColor(this.active() ? $r('app.color.paper') : '#005E70')
      .onClick(() => {
        this.s.switches = toggle(this.s.switches, this.preferenceKey())
        this.s.pulse()
      })
  }

  @Builder
  inbox() {
    Row({ space: 12 }) {
      Image($r('app.media.mint_messages_square')).width(42).height(42)
        .padding(10).borderRadius(14).backgroundColor($r('app.color.paper'))
      Column({ space: 5 }) {
        Text('最近消息').fontSize(16).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text(this.latestTrade()).fontSize(14).fontColor($r('app.color.muted'))
          .maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
      }.layoutWeight(1).alignItems(HorizontalAlign.Start)
      Image($r('app.media.mint_chevron_right')).width(18).height(18)
    }.width('100%').padding(16).backgroundColor($r('app.color.foam')).borderRadius(22)
      .onClick(() => this.s.open('交易消息'))
  }

  @Builder
  team() {
    Column({ space: 10 }) {
      Row({ space: 10 }) {
        Column({ space: 6 }) {
          Text('操场夜跑 · 3 公里').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
          Text('周五 19:30  ·  北门集合').fontSize(14).fontColor($r('app.color.amber'))
        }.alignItems(HorizontalAlign.Start).layoutWeight(1)
        this.action('模拟加入', '退出队伍')
      }.width('100%')
      Row({ space: 5 }) {
        ForEach([1, 2, 3, 4, 5], (seat: number) => {
          Blank().layoutWeight(1).height(6).borderRadius(3)
            .backgroundColor(seat <= (this.active() ? 4 : 3) ? $r('app.color.amber') : $r('app.color.paper'))
        })
        Text(this.active() ? '还差 1 人' : '还差 2 人').fontSize(13).fontColor($r('app.color.amber')).margin({ left: 6 })
      }.width('100%')
      Text('仅供体验，暂未开放真实组队').fontSize(13).fontColor($r('app.color.muted'))
    }.width('100%').alignItems(HorizontalAlign.Start).padding(17).backgroundColor($r('app.color.warm')).borderRadius(22)
  }

  @Builder
  friend() {
    Row({ space: 12 }) {
      Image(frogs[3]).width(78).height(78).objectFit(ImageFit.Contain)
      Column({ space: 6 }) {
        Text('阿禾').fontSize(19).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text('喜欢看海、画画和听现场').fontSize(14).fontColor($r('app.color.violet'))
        Row({ space: 8 }) {
          this.action('喜欢', '取消喜欢')
          Text('不会通知对方').fontSize(12).fontColor($r('app.color.muted')).layoutWeight(1)
        }.width('100%')
      }.layoutWeight(1).alignItems(HorizontalAlign.Start)
    }.width('100%').padding(16).backgroundColor($r('app.color.lilac')).borderRadius(22)
  }

  build() {
    if (this.page === '闲置集市') {
      this.inbox()
    } else if (this.page === '临时组队') {
      this.team()
    } else if (this.page === '同频交友') {
      this.friend()
    }
  }
}
