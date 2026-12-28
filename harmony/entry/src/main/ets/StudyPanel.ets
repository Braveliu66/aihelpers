import { Session } from './Session'

@Component
export struct StudyPanel {
  @ObjectLink s: Session
  page: string = ''
  @State showSummary: boolean = true
  private scores: number[] = []
  private moodPrefix: string = '今天 · 心情速记|'

  aboutToAppear(): void {
    if (this.page === '查成绩') {
      this.scores = this.s.rows('查成绩').map((row: string) => Number(row.split('|')[1].split(' ')[0]))
    }
  }

  currentMood(): string {
    const saved = this.s.rows('每日复盘').find((row: string) => this.isQuickEntry(row))
    return saved ? saved.split('|')[1] : ''
  }

  isQuickEntry(row: string): boolean {
    return row.startsWith(this.moodPrefix) && row.split('|').length === 3
  }

  saveMood(mood: string): void {
    const others = this.s.rows('每日复盘').filter((row: string) => !this.isQuickEntry(row))
    const entry = this.moodPrefix + mood + '|今天的心情可以随时修改，仅在本次体验中保留。'
    this.s.replace('每日复盘', [entry].concat(others))
  }

  @Builder
  figure(label: string, value: string) {
    Column({ space: 4 }) {
      Text(this.showSummary ? value : '•••').fontSize(23).fontWeight(FontWeight.Bold).fontColor($r('app.color.teal'))
      Text(label).fontSize(13).fontColor($r('app.color.muted'))
    }.layoutWeight(1)
  }

  @Builder
  credit(label: string, earned: number, total: number) {
    Column({ space: 8 }) {
      Row() {
        Text(label).fontSize(15).fontColor($r('app.color.ink')).layoutWeight(1)
        Text(earned + ' / ' + total + ' 学分').fontSize(14).fontColor($r('app.color.muted'))
        Text(Math.round(earned * 100 / total) + '%').fontWeight(FontWeight.Bold).fontSize(15)
          .fontColor($r('app.color.teal')).margin({ left: 12 })
      }.width('100%')
      Progress({ value: earned, total: total, type: ProgressType.Linear })
        .style({ strokeWidth: 8 }).width('100%').color($r('app.color.teal')).backgroundColor($r('app.color.foam'))
    }.width('100%')
  }

  build() {
    Column({ space: 16 }) {
      if (this.page === '查成绩') {
        Row() {
          Text('成绩概览').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
          Button(this.showSummary ? '隐藏概览分数' : '显示概览分数').fontSize(14)
            .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.showSummary = !this.showSummary)
        }.width('100%')
        Row() {
          this.figure('算术平均分', (this.scores.reduce((sum: number, n: number) => sum + n, 0) / this.scores.length).toFixed(1))
          this.figure('最高分', String(Math.max(...this.scores)))
          this.figure('最低分', String(Math.min(...this.scores)))
        }.width('100%')
        Button('查看成绩排名').fontSize(15).fontColor($r('app.color.teal')).width('100%')
          .backgroundColor($r('app.color.foam')).onClick(() => this.s.open('成绩排名'))
      } else if (this.page === '学习进度') {
        Text('学分完成情况').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        this.credit('专业必修', 68, 96)
        this.credit('选修课程', 12, 20)
      } else {
        Text('今天感觉怎么样？').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Row({ space: 8 }) {
          ForEach(['有点累', '平静', '充实', '开心'], (mood: string) => {
            Button(mood).fontSize(14).padding({ left: 2, right: 2 }).layoutWeight(1).height(42)
              .backgroundColor(this.currentMood() === mood ? '#005E70' : $r('app.color.foam'))
              .fontColor(this.currentMood() === mood ? Color.White : $r('app.color.teal'))
              .onClick(() => this.saveMood(mood))
          })
        }.width('100%')
        Text(this.currentMood() ? '已记下「' + this.currentMood() + '」，重新选择即可修改。' : '轻点心情即可记录，仅本次体验可见。')
          .fontSize(13).fontColor($r('app.color.muted'))
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(17).backgroundColor($r('app.color.paper')).borderRadius(22)
  }
}
