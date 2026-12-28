import { Session } from './Session'

const styles = ['Solo', 'Duo', 'Classic']
const choices: string[][] = [
  ['草芽绿', '水漾蓝', '蜜桃粉', '香芋紫', '柠檬黄', '海盐蓝'],
  ['微笑', '开心', '眨眼', '专注'], ['经典', '水手服', '连帽衫', '背带裤'],
  ['无', '小芽', '贝雷帽', '圆眼镜', '星星发卡'], ['单人款', '双人款', '经典款'],
  ['原样', '星光', '爱心'], ['原样', '星光', '爱心']
]

export function lookParts(value: string): number[] {
  const parts = value.split(',')
  return choices.map((list: string[], i: number) => {
    if (i === 4) return parts.length === 4 ? 2 : Math.max(0, styles.indexOf(parts[i]))
    const x = Number(parts[i])
    return Number.isInteger(x) && x >= 0 && x < list.length ? x : 0
  })
}

export function encodeLook(parts: number[]): string {
  return parts.map((v: number, i: number) => i === 4 ? styles[v] : String(v)).join(',')
}

const bodyLayers: Resource[] = [$r('app.media.frog_body0'), $r('app.media.frog_body1'), $r('app.media.frog_body2'), $r('app.media.frog_body3'), $r('app.media.frog_body4'), $r('app.media.frog_body5')]
const headLayers: Resource[] = [$r('app.media.frog_head0'), $r('app.media.frog_head1'), $r('app.media.frog_head2'), $r('app.media.frog_head3'), $r('app.media.frog_head4'), $r('app.media.frog_head5')]
const faceLayers: Resource[] = [$r('app.media.frog_face0'), $r('app.media.frog_face1'), $r('app.media.frog_face2'), $r('app.media.frog_face3')]
const eyeLayers: Resource[] = [$r('app.media.frog_eyes0'), $r('app.media.frog_eyes1'), $r('app.media.frog_eyes2'), $r('app.media.frog_eyes3')]
const outfitLayers: Resource[] = [$r('app.media.frog_outfit0'), $r('app.media.frog_outfit1'), $r('app.media.frog_outfit2'), $r('app.media.frog_outfit3')]
const accessoryLayers: Resource[] = [$r('app.media.frog_accessory1'), $r('app.media.frog_accessory2'), $r('app.media.frog_accessory3'), $r('app.media.frog_accessory4')]

@Component
export struct Frog {
  @Prop value: string = ''
  side: number = 50
  @Prop blinking:boolean = false

  private part(i: number): number {
    return lookParts(this.value)[i]
  }

  build() {
    Stack({ alignContent: Alignment.TopEnd }) {
      if (this.part(4) === 2) {
        Image(bodyLayers[this.part(0)]).width('100%').height('100%')
        Image(outfitLayers[this.part(2)]).width('100%').height('100%')
        Image(headLayers[this.part(0)]).width('100%').height('100%')
        Image(faceLayers[this.part(1)]).width('100%').height('100%')
        if (this.part(1) !== 1) {
          Image(eyeLayers[this.part(1)]).width('100%').height('100%')
            .scale({x:1,y:this.blinking ? 0.06 : 1,centerY:'34.17%'})
            .animation({duration:112,curve:Curve.EaseInOut})
        }
        if (this.part(3) !== 0) {
          Image(accessoryLayers[this.part(3) - 1]).width('100%').height('100%')
        }
      } else {
        Image(this.part(4) === 0 ? $r('app.media.frog_yellow_solo') : $r('app.media.frog_yellow_duo'))
          .width('100%').height('100%').objectFit(ImageFit.Contain).sourceSize({ width: this.side * 3, height: this.side * 3 })
        if (this.part(5 + this.part(4)) !== 0) {
          Text(this.part(5 + this.part(4)) === 1 ? '✦' : '♥').fontSize(this.side * 0.24)
            .fontColor(this.part(5 + this.part(4)) === 1 ? '#168B9B' : '#E55877')
        }
      }
    }.width(this.side).height(this.side)
  }
}

@Component
export struct Wardrobe {
  @ObjectLink s: Session
  @State private draft: number[] = lookParts('')
  @State private bounce: number = 1

  aboutToAppear(): void {
    this.draft = lookParts(this.s.frog)
  }

  @Builder
  picker(label: string, i: number) {
    Column({ space: 5 }) {
      Text(label).fontSize(15).fontColor($r('app.color.muted'))
      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(choices[i], (option: string, j: number) => {
          Button(option).fontSize(15).margin({ right: 8, bottom: 6 })
            .backgroundColor(this.draft[i] === j ? '#005E70' : $r('app.color.foam'))
            .fontColor(this.draft[i] === j ? Color.White : $r('app.color.teal'))
            .onClick(() => { this.draft = this.draft.map((v: number, k: number) => i === k ? j : v) })
        })
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }

  build() {
    Column({ space: 12 }) {
      Column({ space: 6 }) {
        Frog({ value: encodeLook(this.draft), side: 160 })
          .scale({ x: this.bounce, y: this.bounce }).onClick(() => {
            this.s.pulse()
            this.getUIContext().animateTo({ duration: 140, onFinish: () => {
              this.getUIContext().animateTo({ duration: 180 }, () => this.bounce = 1)
            } }, () => this.bounce = 1.08)
          })
        Text('点一点，和奶蛙打个招呼').fontSize(13).fontColor($r('app.color.muted'))
      }.width('100%').padding(12).borderRadius(24).backgroundColor($r('app.color.foam'))
      this.picker('形象', 4)
      if (this.draft[4] === 2) {
        this.picker('颜色', 0)
        this.picker('表情', 1)
        this.picker('服装', 2)
        this.picker('配饰', 3)
      } else {
        this.picker('装饰', this.draft[4] + 5)
      }
      Button(this.s.signedIn ? '保存' : '本次使用').width('100%').height(48).backgroundColor('#005E70').fontColor(Color.White)
        .onClick(() => {
          const value = encodeLook(this.draft)
          if (this.s.account && !this.s.saveLocal('frog', value)) return
          this.s.frog = value
          this.s.nav.pop()
        })
    }.padding(16).width('100%').borderRadius(20).backgroundColor($r('app.color.paper'))
  }
}

// 首页仅在可见且未专注时播放。用渲染线程做 3.1 秒的呼吸周期，眼睛独立眨动。
@Component
export struct HomeFrog {
  @Prop value:string = ''
  @Prop @Watch('syncAnimation') moving:boolean = true
  @State raised:boolean = false
  @State blinking:boolean = false
  private visible:boolean = false
  private timer:number = -1

  aboutToDisappear():void { clearTimeout(this.timer) }

  private blink(delay:number):void {
    this.timer = setTimeout(() => {
      this.blinking = true
      this.timer = setTimeout(() => {
        this.blinking = false
        this.blink(4650-112)
      },112)
    },delay)
  }

  private syncAnimation():void {
    clearTimeout(this.timer)
    this.blinking = false
    this.raised = this.visible && this.moving
    if (this.raised && lookParts(this.value)[4] === 2) this.blink(1097)
  }

  build() {
    Frog({value:this.value,side:44,blinking:this.blinking})
      .scale({x:this.raised && lookParts(this.value)[4] === 2 ? 0.9955 : 1,
        y:this.raised && lookParts(this.value)[4] === 2 ? 1.018 : 1,centerY:'86.67%'})
      .translate({y:lookParts(this.value)[4] === 2 || !this.moving ? 0 : this.raised ? -0.37 : 0.37})
      .animation(this.raised ? {duration:1550,curve:Curve.EaseInOut,iterations:-1,playMode:PlayMode.Alternate} : {duration:0})
      .onVisibleAreaChange([0],(visible:boolean) => { this.visible = visible; this.syncAnimation() })
  }
}
