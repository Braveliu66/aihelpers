import { Session } from './Session'

export interface Byline {
  nickname: string
  orgId?: string
  orgVerified?: boolean
  avatarVersion?: string
}

export interface Publisher {
  id: string
  name: string
}

interface Options {
  items: Publisher[]
}

@Component
export struct PublisherChoice {
  @ObjectLink s: Session
  @Prop selected: string
  @Prop provided: Publisher[] | undefined = undefined
  change: (id:string) => void = () => {}
  @State private items: Publisher[] = []
  @State private failed: boolean = false
  private closed: boolean = false

  aboutToAppear(): void {
    if (this.provided === undefined) this.load()
  }

  aboutToDisappear(): void {
    this.closed = true
  }

  async load(): Promise<void> {
    const owner = this.s.account
    if (!owner || this.s.demo) return
    this.failed = false
    try {
      const data = JSON.parse(await this.s.api('campus/events/organizations?options=true')) as Options
      if (!this.closed && this.s.account === owner) this.items = data.items
    } catch {
      if (!this.closed && this.s.account === owner) this.failed = true
    }
  }

  @Builder
  option(id:string, name:string) {
    Button(name).fontSize(14).margin({right:6,bottom:6})
      .backgroundColor(this.selected === id ? '#005E70' : $r('app.color.foam'))
      .fontColor(this.selected === id ? Color.White : $r('app.color.teal')).onClick(() => this.change(id))
  }

  build() {
    Column({space:5}) {
      if ((this.provided ?? this.items).length || this.selected) {
        Text('发布身份').fontColor($r('app.color.ink')).fontSize(15)
        Flex({wrap:FlexWrap.Wrap}) {
          this.option('', '个人')
          ForEach(this.provided ?? this.items, (org:Publisher) => {
            this.option(org.id, org.name)
          }, (org:Publisher) => org.id)
        }.width('100%')
      } else if (this.failed) {
        Button('组织列表未加载，点此重试').fontSize(14).backgroundColor($r('app.color.foam'))
          .fontColor($r('app.color.teal')).onClick(() => this.load())
      }
    }.alignItems(HorizontalAlign.Start).width('100%')
  }
}
