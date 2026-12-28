import { GradePoint, chartTicks, gradeTerm, termAt } from './SchoolTrendsData'

@Component
export struct GradeTrend {
  @Prop @Watch('draw') points: GradePoint[] = []
  @Prop rank: boolean = false
  @Prop @Watch('draw') selected: string = ''
  choose: (term: string) => void = () => {}
  @State viewport: number = 0
  private scroll: Scroller = new Scroller()
  private ctx: CanvasRenderingContext2D = new CanvasRenderingContext2D(new RenderingContextSettings(true))
  private downX: number = 0
  private downY: number = 0
  private ready: boolean = false

  columnWidth(): number {
    return Math.max(63, this.viewport / Math.max(1, this.points.length))
  }

  active(point: GradePoint): boolean {
    return gradeTerm(point.term) === gradeTerm(this.selected)
  }

  draw(): void {
    const c = this.ctx
    if (!this.ready || !c.width || !this.points.length) return
    const w = this.columnWidth()
    const current = this.points.findIndex((point: GradePoint) => this.active(point))
    const target = current < 0 ? this.points.length - 1 : current
    this.scroll.scrollTo({ xOffset: Math.max(0, w * (target + 0.5) - this.viewport / 2), yOffset: 0 })
    c.clearRect(0, 0, c.width, c.height)
    const manager = this.getUIContext().getHostContext()?.resourceManager
    if (!manager) return
    const hex = (resource: Resource, fallback: string): string => {
      try { return '#' + manager.getColorSync(resource.id).toString(16).padStart(6,'0').slice(-6) }
      catch { return fallback }
    }
    const ink = hex($r('app.color.teal'),'#005E70')
    const fill = hex($r('app.color.paper'),'#FFFFFF')
    const gradient = c.createLinearGradient(0, 32, 0, 130)
    gradient.addColorStop(0, '#3D' + ink.slice(1))
    gradient.addColorStop(1, '#03' + ink.slice(1))
    c.setLineDash([3, 4])
    c.lineWidth = 1
    c.strokeStyle = hex($r('app.color.rule'),'#D7E8EA')
    c.beginPath()
    for (let i = 0; i < 4; i++) {
      c.moveTo(0, 32 + 98 * i / 3)
      c.lineTo(c.width, 32 + 98 * i / 3)
    }
    c.stroke()
    c.strokeStyle = ink
    if (current >= 0) {
      const x = (current + 0.5) * w
      c.beginPath()
      c.moveTo(x, this.points[current].y)
      c.lineTo(x, 130)
      c.stroke()
    }
    c.setLineDash([])
    c.lineWidth = 3
    c.fillStyle = gradient
    for (let i = 1; i < this.points.length; i++) {
      if (!this.points[i].connect) continue
      const mid = w * i
      const a = this.points[i - 1].y
      const b = this.points[i].y
      c.beginPath()
      c.moveTo(mid - w / 2, a)
      c.bezierCurveTo(mid, a, mid, b, mid + w / 2, b)
      c.stroke()
      c.lineTo(mid + w / 2, 130)
      c.lineTo(mid - w / 2, 130)
      c.closePath()
      c.fill()
    }
    this.points.forEach((point: GradePoint, i: number) => {
      const x = w * (i + 0.5)
      if (current === i) this.dot(x, point.y, 11, '#33' + ink.slice(1))
      this.dot(x, point.y, current === i ? 7 : 5, current === i ? fill : ink)
      this.dot(x, point.y, current === i ? 5 : 3, current === i ? ink : fill)
    })
  }

  dot(x: number, y: number, radius: number, color: string): void {
    this.ctx.beginPath()
    this.ctx.fillStyle = color
    this.ctx.arc(x, y, radius, 0, Math.PI * 2)
    this.ctx.fill()
  }

  touch(event: TouchEvent): void {
    if (this.points.length * 63 > this.viewport || !event.touches.length) return
    const finger = event.touches[0]
    if (event.type === TouchType.Down) {
      this.downX = finger.x
      this.downY = finger.y
    } else if (event.type === TouchType.Move && Math.abs(finger.x - this.downX) > Math.max(6, Math.abs(finger.y - this.downY))) {
      this.choose(termAt(this.points, finger.x, this.columnWidth()))
    }
  }

  build() {
    Row() {
      Stack({ alignContent: Alignment.TopStart }) {
        ForEach(chartTicks(this.points, this.rank), (tick: number, i: number) => {
          Text(String(tick)).fontColor($r('app.color.muted')).fontSize(12).lineHeight(16)
            .position({ x: 0, y: 24 + i * 98 / 3 })
        })
      }.width(28).height(164)
      Scroll(this.scroll) {
        Stack({ alignContent: Alignment.TopStart }) {
          Canvas(this.ctx).width('100%').height(144).onReady(() => { this.ready = true; this.draw() })
          Row() {
            ForEach(this.points, (point: GradePoint) => {
              Stack({ alignContent: Alignment.TopStart }) {
                Text(point.label).fontSize(12).fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
                  .width('100%').textAlign(TextAlign.Center).position({ x: 0, y: point.y - 32 })
                Text(gradeTerm(point.term)).fontSize(12).width('100%').textAlign(TextAlign.Center)
                  .fontColor(this.active(point) ? $r('app.color.teal') : $r('app.color.muted'))
                  .fontWeight(this.active(point) ? FontWeight.Bold : FontWeight.Normal).position({ x: 0, y: 142 })
              }.width(this.columnWidth()).height(164).onClick(() => this.choose(point.term))
                .accessibilityText(point.term + ' ' + point.label)
            })
          }
        }.width(this.columnWidth() * this.points.length).height(164).onTouch((event: TouchEvent) => this.touch(event))
      }.layoutWeight(1).height(164).scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
        .onAreaChange((_: Area, area: Area) => {
          if (this.viewport === Number(area.width)) return
          this.viewport = Number(area.width)
          this.draw()
        })
    }.width('100%')
  }
}
