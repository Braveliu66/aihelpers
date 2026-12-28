import { Session, toggle } from './Session'

@Component
export struct AssistantPanel {
  @ObjectLink s: Session
  page: string = ''
  @State period: number = 0
  @State chosen: string[] = []
  @State added: string[] = []
  private proposals: string[] = []
  private amounts: string[] = ['0.18', '3.60', '8.40']
  private usage: string[] = ['1,800', '36,000', '84,000']

  aboutToAppear(): void {
    if (this.page === '联合规划') {
      this.proposals = this.s.source.page(this.page).rows.map((row: string) => {
        const parts = row.split('|')
        return parts[1] + '|' + parts[0]
      })
      this.chosen = this.proposals.filter((row: string) => !this.s.rows('待办清单').includes(row))
    }
  }

  addTasks(): void {
    const tasks = this.s.rows('待办清单')
    const fresh = this.chosen.filter((row: string) => !tasks.includes(row))
    if (!fresh.length) return
    this.added = fresh
    this.s.replace('待办清单', fresh.concat(tasks))
    this.chosen = []
  }

  undo(): void {
    this.s.replace('待办清单', this.s.rows('待办清单').filter((row: string) => !this.added.includes(row)))
    this.s.done = this.s.done.filter((row: string) => !this.added.includes(row))
    this.chosen = this.added.slice()
    this.added = []
  }

  @Builder
  costs() {
    Text('模拟账单 · 不产生费用').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    Row({ space: 8 }) {
      ForEach(['今日', '本月', '累计'], (label: string, i: number) => {
        Button(label).layoutWeight(1).height(40).fontSize(15)
          .fontColor(this.period === i ? Color.White : $r('app.color.teal'))
          .backgroundColor(this.period === i ? '#005E70' : $r('app.color.foam'))
          .onClick(() => this.period = i)
      })
    }.width('100%')
    Row({ space: 14 }) {
      Text('¥ ' + this.amounts[this.period]).fontSize(28).fontWeight(FontWeight.Bold).fontColor($r('app.color.teal'))
      Text(this.usage[this.period] + ' Token').fontSize(14).fontColor($r('app.color.muted'))
    }
    Text('示例月预算 ¥ 10.00，已用 36%。预算只用于对照，本机未调用付费模型。')
      .fontSize(13).fontColor($r('app.color.muted'))
  }

  @Builder
  plan() {
    Text('本周复习建议').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    ForEach(this.proposals, (row: string) => {
      Row({ space: 10 }) {
        Column({ space: 4 }) {
          Text(row.split('|')[0]).fontSize(16).fontColor($r('app.color.ink'))
          Text(row.split('|')[1]).fontSize(13).fontColor($r('app.color.muted'))
        }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        if (this.s.rows('待办清单').includes(row)) {
          Text('已加入').fontSize(14).fontColor($r('app.color.teal'))
        } else {
          Checkbox().select(this.chosen.includes(row)).selectedColor('#007786').accessibilityText(row.split('|')[0])
            .onChange((on: boolean) => {
              if (on !== this.chosen.includes(row)) this.chosen = toggle(this.chosen, row)
            })
        }
      }.width('100%')
    })
    if (this.chosen.length > 0) {
      Button('将 ' + this.chosen.length + ' 项加入演示待办').width('100%').height(46)
        .fontColor(Color.White).backgroundColor('#005E70').onClick(() => this.addTasks())
    }
    Row({ space: 10 }) {
      Button('查看待办').layoutWeight(1).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
        .onClick(() => this.s.open('待办清单'))
      if (this.added.length > 0) {
        Button('撤销上次添加').layoutWeight(1).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .onClick(() => this.undo())
      }
    }.width('100%')
  }

  @Builder
  memory() {
    Row() {
      Text('使用示例记忆').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
      Toggle({ type: ToggleType.Switch, isOn: this.s.switches.includes('示例记忆') }).selectedColor('#007786')
        .onChange((on: boolean) => {
          if (on !== this.s.switches.includes('示例记忆')) this.s.switches = toggle(this.s.switches, '示例记忆')
        })
    }.width('100%')
    Text(this.s.switches.includes('示例记忆') ? '按学习偏好建议 · 上午读教材，晚上做练习。' : '通用建议 · 今天安排一次阅读和一次练习。')
      .fontSize(15).fontColor($r('app.color.teal'))
    Text('仅切换上方示例，不会读取对话或保存个人偏好。').fontSize(13).fontColor($r('app.color.muted'))
  }

  build() {
    Column({ space: 14 }) {
      if (this.page === '模型与费用') {
        this.costs()
      } else if (this.page === '联合规划') {
        this.plan()
      } else {
        this.memory()
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(17).borderRadius(22).backgroundColor($r('app.color.paper'))
  }
}
