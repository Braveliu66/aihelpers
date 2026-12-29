import { Session } from './Session'
import { publicAvatar } from './ProfileData'

@Component
export struct ProfileAvatar {
  @ObjectLink s: Session
  @Prop @Watch('load') version: string = ''
  @Prop name: string = ''
  side: number = 36
  @State private image: string = ''
  private generation: number = 0

  aboutToAppear(): void {
    this.load()
  }

  aboutToDisappear(): void {
    this.generation++
    this.image = ''
  }

  async load(): Promise<void> {
    const owner = this.s.account
    const id = ++this.generation
    this.image = ''
    if (!owner || this.s.demo) return
    const image = await publicAvatar(this.version, (path: string) => this.s.api(path))
    if (id === this.generation && this.s.account === owner) this.image = image
  }

  build() {
    Stack() {
      if (this.image) {
        Image(this.image).width(this.side).height(this.side).objectFit(ImageFit.Cover)
      } else {
        Text(Array.from(this.name.trim())[0] || '同').fontSize(this.side * 0.45).fontColor($r('app.color.teal'))
      }
    }.width(this.side).height(this.side).borderRadius(this.side / 2).clip(true).backgroundColor($r('app.color.foam'))
  }
}
