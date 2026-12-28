import { common, ConfigurationConstant } from '@kit.AbilityKit'

@Component
export struct FocusCoast {
  @Prop @Watch('draw') fraction: number = 0
  @Prop @Watch('draw') rest: boolean = false
  @Prop immersive: boolean = false
  @Prop @Watch('draw') tick: number = 0
  private ctx: CanvasRenderingContext2D = new CanvasRenderingContext2D(new RenderingContextSettings(true))

  private land(edge: number, xy: number[], color: string): void {
    const c = this.ctx
    const w = c.width
    const h = c.height
    c.beginPath()
    c.moveTo(0, edge * h)
    for (let i = 0; i < xy.length; i += 6) {
      c.bezierCurveTo(w * xy[i], h * xy[i+1], w * xy[i+2], h * xy[i+3], w * xy[i+4], h * xy[i+5])
    }
    c.lineTo(w, h)
    c.lineTo(0, h)
    c.fillStyle = color
    c.fill()
  }

  private draw(): void {
    const c = this.ctx
    const w = c.width
    const h = c.height
    if (!w || !h) return
    const dark = (this.getUIContext().getHostContext() as common.UIAbilityContext)?.config?.colorMode ===
      ConfigurationConstant.ColorMode.COLOR_MODE_DARK
    const sea = h * 0.705
    const rx = w * 0.423
    const ry = h * 0.565
    const sky = c.createLinearGradient(0, 0, 0, sea)
    sky.addColorStop(0, dark ? (this.rest ? '#143F52' : '#103D40') : (this.rest ? '#A9DAE5' : '#B8E8EB'))
    sky.addColorStop(1, dark ? (this.rest ? '#37616D' : '#715152') : (this.rest ? '#E2F8F4' : '#FFEBC8'))
    c.fillStyle = sky
    c.fillRect(0, 0, w, h)
    for (let i = 0; i < 2; i++) {
      c.beginPath()
      c.strokeStyle = i ? '#FFB25D' : dark ? '#88FFFFFF' : '#55345656'
      c.lineWidth = i ? 3 : 1
      c.ellipse(w / 2, sea, rx, ry, 0, Math.PI, Math.PI * (1 + (i ? this.fraction : 1)))
      c.stroke()
    }
    c.lineWidth = 1
    c.strokeStyle = dark ? '#88FFFFFF' : '#77345656'
    for (let i = 0; i <= 60; i++) {
      const x = rx * Math.cos(Math.PI * i / 60)
      const y = ry * Math.sin(Math.PI * i / 60)
      const k = i % 5 === 0 ? 1.07 : 1.045
      c.beginPath()
      c.moveTo(w / 2 - x * 1.025, sea - y * 1.025)
      c.lineTo(w / 2 - x * k, sea - y * k)
      c.stroke()
    }
    const angle = Math.PI * (0.055 + 0.89 * this.fraction)
    const sun = w / 2 - rx * Math.cos(angle)
    const r = Math.min(w, h) * 0.043
    c.beginPath()
    c.arc(sun, sea - ry * Math.sin(angle), r, 0, Math.PI * 2)
    c.fillStyle = '#FFB25D'
    c.fill()
    c.lineWidth = 2
    c.strokeStyle = '#FFF3D0'
    c.stroke()
    this.land(0.66, [0.2,0.59,0.31,0.75,0.60,0.69,0.8,0.65,0.90,0.56,1,0.60], dark ? '#386265' : '#9FC6CA')
    this.land(0.655, [0.13,0.64,0.22,0.67,0.38,0.71,0.72,0.75,0.85,0.64,1,0.635], dark ? '#245158' : '#619BA5')
    const water = c.createLinearGradient(0, sea, 0, h)
    water.addColorStop(0, dark ? '#41737B' : '#85CED1')
    water.addColorStop(1, dark ? '#103542' : '#318582')
    c.fillStyle = water
    c.fillRect(0, sea, w, h - sea)
    for (let i = 0; i <= 48; i++) {
      const y = sea + h * 0.006 * i
      const x = sun + Math.sin(i * 4.75 + this.tick) * r * 0.72
      const len = (0.45 + 0.55 * Math.cos(i * 2.33 + this.tick)) * r * (2.4 - i / 30)
      c.fillStyle = '#BBFFEDB8'
      c.fillRect(x - len, y, len * 2, h * 0.003)
      c.fillStyle = '#55FFFFFF'
      c.fillRect(w * (0.5 + 0.5 * Math.sin(i * 8.5) + 0.02 * Math.sin(this.tick + i)), y, w * 0.055, h * 0.002)
    }
    c.save()
    c.translate(w * (0.58 + (this.rest ? 0.16 : 0.03) * Math.sin(this.tick * 0.18)), h * (0.834 + 0.005 * Math.sin(this.tick * 1.8)))
    const b = Math.min(w, h) * 0.104
    c.beginPath()
    c.moveTo(-0.52*b, 0)
    c.lineTo(-0.04*b, -1.06*b)
    c.lineTo(-0.04*b, 0)
    c.moveTo(0.04*b, -0.79*b)
    c.lineTo(0.45*b, 0)
    c.lineTo(0.04*b, 0)
    c.moveTo(-0.61*b, 0.055*b)
    c.lineTo(0.56*b, 0.055*b)
    c.lineTo(0.39*b, 0.22*b)
    c.lineTo(-0.41*b, 0.22*b)
    c.fillStyle = '#FFF6DA'
    c.fill()
    c.restore()
    this.land(0.715, [0.16,0.75,0.15,0.93,0.64,1.05,0.87,1,0.87,0.84,1,0.805], dark ? '#163F40' : '#286963')
    this.land(0.81, [0.16,0.84,0.16,0.97,0.52,1.04,0.77,0.98,0.88,0.97,1,0.88], dark ? '#092D31' : '#174F4B')
  }

  build() {
    Canvas(this.ctx).width('100%').aspectRatio(this.immersive ? 0.8 : 1)
      .constraintSize({ minHeight: 275, maxHeight: 500 }).onReady(() => this.draw())
  }
}
