import { curves } from '@kit.ArkUI'

export function pressCurve(down:boolean):AnimateParam {
  return down ? {duration:65,curve:curves.cubicBezierCurve(0.4,0,0.2,1)} :
    {curve:curves.interpolatingSpring(0,1,530,29)}
}

@Component
export struct MintPage {
  @Prop @Watch('enter') active:boolean = false
  @Prop motion:boolean = true
  @BuilderParam content:() => void
  @State amount:number = 1
  private timer:number = -1

  aboutToAppear():void { this.enter() }
  aboutToDisappear():void { clearTimeout(this.timer) }

  private enter():void {
    clearTimeout(this.timer)
    if (!this.active || !this.motion) { this.amount = 1; return }
    this.amount = 0
    this.timer = setTimeout(() => {
      this.getUIContext().animateTo({duration:245,curve:curves.cubicBezierCurve(0.4,0,0.2,1)},() => this.amount = 1)
    },16)
  }

  build() {
    Stack() { this.content() }
      .width('100%').height('100%').opacity(0.52+0.48*this.amount).translate({x:20*(1-this.amount)})
  }
}
