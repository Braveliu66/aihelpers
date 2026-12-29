import { Account } from './Account'
import { Session } from './Session'
import { pickAvatar } from './ProfilePhoto'

interface Organization {
  id: string
  name: string
  avatar: string
  intro: string
}

interface OrganizationList {
  items: Organization[]
}

@Extend(Text)
function orgNote() {
  .fontSize(14).lineHeight(22).fontColor($r('app.color.muted'))
}

@Component
export struct OrganizationPanel {
  @ObjectLink s: Session
  private owner: Account | undefined = undefined
  @State items: Organization[] = []
  @State code: string = ''
  @State name: string = ''
  @State avatar: string = ''
  @State intro: string = ''
  @State busy: boolean = false
  @State message: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account
    this.run('list')
  }

  aboutToDisappear(): void {
    this.owner = undefined
    this.reset()
    this.items = []
  }

  active(): boolean {
    return !this.s.demo && this.s.signedIn && this.owner?.schoolLogin === true && this.owner === this.s.account
  }

  reset(): void {
    this.code = ''
    this.name = ''
    this.avatar = ''
    this.intro = ''
    this.message = ''
  }

  async choose(): Promise<void> {
    if (!this.active() || this.busy || !this.name) return
    this.busy = true
    try {
      const avatar = await pickAvatar()
      if (avatar && this.active()) this.avatar = avatar
    } catch {
      if (this.active()) this.message = '无法读取这张图片，请重新选择。'
    } finally {
      this.busy = false
    }
  }

  async run(action: string): Promise<void> {
    if (!this.active() || this.busy) return
    const code = this.code.trim()
    if (action !== 'list' && !/^[0-9a-fA-F]{32}$/.test(code)) {
      this.message = '请输入 32 位组织邀请码。'
      return
    }
    const path = 'campus/events/organizations'
    this.busy = true
    this.message = ''
    try {
      if (action === 'list') {
        const list = JSON.parse(await this.s.api(path, 'GET')) as OrganizationList
        if (this.active()) this.items = list.items
      } else if (action === 'check' && !this.name) {
        const raw = await this.s.api(path, 'POST', JSON.stringify({ op: 'check', code: code }))
        const item = JSON.parse(raw) as Organization
        if (this.active() && this.code.trim() === code) this.name = item.name
      } else if (action === 'claim' && this.name) {
        const intro = this.intro.trim()
        const raw = await this.s.api(path, 'POST', JSON.stringify({ op: 'claim', code: code, intro: intro, avatar: this.avatar }))
        if (!this.active()) return
        const result = JSON.parse(raw) as Organization
        if (!result.id || result.name !== this.name) throw new Error('HTTP 409')
        const org: Organization = { id: result.id, name: result.name, intro: intro, avatar: this.avatar }
        this.items = this.items.concat([org])
        this.reset()
        this.message = '认证成功，可使用组织署名。'
      }
    } catch (e) {
      if (!this.active()) return
      const reason = (e as Error).message
      if (action === 'list' || reason === 'HTTP 403') this.items = []
      if (['HTTP 403', 'HTTP 404', 'HTTP 409'].includes(reason)) this.reset()
      this.message = reason === 'HTTP 403' ? '请使用威海校区教务账号直接登录。' :
        reason === 'HTTP 404' && action !== 'list' ? '邀请码无效、已使用或已过期，请联系管理员。' :
        reason === 'HTTP 409' ? '组织或账号状态已变化，请刷新列表核对。' :
        reason === 'HTTP 400' ? '请检查邀请码和组织资料。' :
        action === 'claim' ? '认证结果未知，请先刷新列表核对。' : '未能获取组织信息，请检查网络后重试。'
    } finally {
      this.busy = false
    }
  }

  @Builder
  badge(name: string, avatar: string) {
    Row({ space: 12 }) {
      if (avatar?.startsWith('data:image/jpeg;base64,/9j/')) {
        Image(avatar).width(48).height(48).borderRadius(24).objectFit(ImageFit.Cover)
      } else {
        Text(Array.from(name)[0]).fontSize(20).fontColor($r('app.color.teal')).textAlign(TextAlign.Center)
          .width(48).height(48).borderRadius(24).backgroundColor($r('app.color.foam'))
      }
      Text(name).fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
    }.width('100%')
  }

  build() {
    Column({ space: 14 }) {
      if (!this.active()) {
        Text('请先用本校教务账号直接登录，再领取组织认证。').orgNote()
        Button('教务处登录').onClick(() => this.s.open('教务处登录'))
      } else {
        Row() {
          Text('已认证组织').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
          Button('刷新列表').fontSize(14).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.run('list'))
        }.width('100%')
        ForEach(this.items, (item: Organization) => {
          this.badge(item.name, item.avatar)
          if (item.intro) {
            Text(item.intro).orgNote()
          }
        }, (item: Organization) => item.id)
        Divider().color($r('app.color.rule'))
        if (!this.name) {
          Text('使用邀请码认证').fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
          Text('向管理员领取邀请码。认证后可用组织身份发布校园内容，不会修改个人头像和昵称。').orgNote()
          TextInput({ text: this.code, placeholder: '组织邀请码' }).maxLength(64).enableAutoFill(false)
            .onChange((v: string) => this.code = v.trim())
          Button('核对组织名称').width('100%').backgroundColor('#005E70').enabled(!!this.code)
            .onClick(() => this.run('check'))
        } else {
          this.badge(this.name, this.avatar)
          Button(this.avatar ? '更换组织头像' : '选择组织头像').backgroundColor($r('app.color.foam'))
            .fontColor($r('app.color.teal')).onClick(() => this.choose())
          TextArea({ text: this.intro, placeholder: '组织简介（选填）' }).maxLength(240)
            .onChange((v: string) => this.intro = v)
          Text('这些信息用于公开署名。确认认证后邀请码失效，交接或撤销请联系管理员。').orgNote()
          Button('确认认证').width('100%').backgroundColor('#005E70').onClick(() => this.run('claim'))
          Button('更换邀请码').backgroundColor(Color.Transparent).fontColor($r('app.color.teal'))
            .onClick(() => this.reset())
        }
        if (this.busy) {
          LoadingProgress().width(30).height(30).color($r('app.color.teal'))
        }
        if (this.message) {
          Text(this.message).orgNote().fontColor($r('app.color.teal'))
        }
      }
    }.width('100%').padding(16).alignItems(HorizontalAlign.Start).borderRadius(20)
      .backgroundColor($r('app.color.paper')).enabled(!this.busy)
  }
}
