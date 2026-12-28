import { Account } from './Account'
import { Session, icon } from './Session'
import { Verification, encodeAppearance, restoreAppearance, verificationBody, parseVerification } from './ProfileData'
import { pickAvatar } from './ProfilePhoto'

@Extend(Text)
function profileHint() {
  .fontSize(14).lineHeight(22).fontColor($r('app.color.muted'))
}

@Extend(Text)
function profileHeading() {
  .fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
}

@Component
export struct ProfilePanel {
  @ObjectLink s: Session
  private owner: Account | undefined = undefined
  @State nickname: string = ''
  @State avatar: string = ''
  @State valid: boolean = false
  @State selecting: boolean = false
  @State status: Verification | undefined = undefined
  @State busy: boolean = false
  @State message: string = ''
  @State lastCheck: string = ''
  @State student: string = ''
  @State confirm: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account
    this.restore()
  }

  aboutToDisappear(): void {
    this.owner = undefined
    this.student = ''
    this.status = undefined
    this.avatar = ''
    this.nickname = ''
  }

  active(): boolean {
    return !!this.owner && this.owner === this.s.account && this.s.signedIn && !this.s.demo
  }

  restore(): void {
    if (!this.active() || this.selecting) return
    const data = restoreAppearance(this.s.readLocal('appearance'))
    this.valid = data.valid
    this.nickname = data.nickname
    this.avatar = data.avatar
  }

  fallback(): string {
    return this.owner?.schoolLogin ? '教务账号' : this.owner?.username ?? ''
  }

  async choose(): Promise<void> {
    if (!this.active() || this.selecting || !this.valid) return
    this.selecting = true
    try {
      const avatar = await pickAvatar()
      if (this.active() && avatar) this.avatar = avatar
    } catch {
      if (this.active()) this.s.notify('无法读取这张图片，请重新选择')
    } finally {
      this.selecting = false
    }
  }

  save(): void {
    if (!this.active() || this.selecting || !this.valid) return
    let value: string
    try {
      value = encodeAppearance(this.nickname, this.avatar)
    } catch {
      this.s.notify('昵称需为 20 字以内的单行文本，头像请通过相册选择')
      return
    }
    if (!this.s.saveLocal('appearance', value)) return
    this.nickname = this.nickname.trim()
    this.s.name = this.nickname || this.fallback()
    this.s.profileAvatar = this.avatar
    this.s.notify('已保存到本机')
  }

  async refreshAccount(): Promise<void> {
    if (!this.active() || this.busy) return
    this.busy = true
    try {
      const data = JSON.parse(await this.s.api('me')) as Account
      if (!this.active()) return
      if (data.username !== this.owner?.username) throw new Error('Account mismatch')
      this.lastCheck = '账号验证通过 · ' + new Date().toLocaleString()
    } catch {
      if (this.active()) this.lastCheck = '未能确认当前账号，请检查连接或重新登录'
    } finally {
      this.busy = false
    }
  }

  async verify(allow?: boolean): Promise<void> {
    const owner = this.owner
    if (!owner || !this.active() || this.busy) return
    if (allow === true && (this.confirm !== 'grant' || !this.status?.bound || this.status.pending)) return
    if (allow === false && (this.confirm !== 'revoke' || !this.status?.authorized)) return
    this.busy = true
    try {
      const body = allow === undefined ? '' : verificationBody(allow, owner.schoolLogin, this.student, owner.deviceKey)
      this.confirm = ''
      this.student = ''
      this.status = undefined
      this.message = ''
      const raw = await this.s.api('school/profile/verification', allow === undefined ? 'GET' : 'PUT', body)
      if (!this.active()) return
      const state = parseVerification(raw)
      this.status = state
      const gender = state.gender === 'female' ? ' · 女' : state.gender === 'male' ? ' · 男' : ''
      this.message = allow === false && !state.authorized ? '已撤销授权并清除核验结果' :
        !state.bound ? '未关联有效的学校身份，请使用本校教务账号登录' :
        state.pending ? '等待核验，请稍后查看状态。若教务会话已失效，请恢复登录' :
        state.authorized && state.verified ? '已核验本校在读' + gender :
        state.authorized ? '暂无有效的在读核验结果，请检查教务连接和在读状态' : '已关联学校身份，尚未授权在读核验'
    } catch (e) {
      if (!this.active()) return
      this.message = (e as Error).message === 'Student' ? '请输入本人的 4～32 位数字学号' :
        (e as Error).message === 'HTTP 403' ? '学校身份或已有教务会话无法确认，请核对后重试' :
          '未能确认核验结果，请检查连接后重新查看状态'
    } finally {
      this.busy = false
    }
  }

  @Builder
  editor() {
    Column({ space: 12 }) {
      Text('头像和昵称').profileHeading()
      if (!this.valid) {
        Text('本机资料读取失败，暂时无法覆盖。').profileHint()
        Button('重新读取').onClick(() => this.restore())
      } else {
        Row({ space: 16 }) {
          if (this.avatar) {
            Image(this.avatar).width(72).height(72).borderRadius(36).objectFit(ImageFit.Cover).accessibilityText('头像预览')
          } else if (this.nickname.trim()) {
            Text(Array.from(this.nickname.trim())[0]).fontSize(30).fontColor($r('app.color.teal'))
              .textAlign(TextAlign.Center).width(72).height(72).borderRadius(36).backgroundColor($r('app.color.foam'))
          } else {
            Image(icon('我的')).padding(16).width(72).height(72).borderRadius(36).backgroundColor($r('app.color.foam'))
          }
          Column({ space: 5 }) {
            Button(this.selecting ? '读取中…' : this.avatar ? '更换头像' : '选择头像').fontSize(15)
              .fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam')).onClick(() => this.choose())
            if (this.avatar) {
              Button('恢复默认头像').fontSize(14).backgroundColor(Color.Transparent)
                .fontColor($r('app.color.teal')).onClick(() => this.avatar = '')
            }
          }
        }
        TextInput({ text: this.nickname, placeholder: this.fallback() }).maxLength(20)
          .onChange((v: string) => this.nickname = v)
        Text('昵称最多 20 个字，留空使用默认名称。头像会居中裁剪。资料仅保存在本机当前账号下，不会自动公开到交友卡或集市。').profileHint()
        Row({ space: 12 }) {
          Button('取消修改').fontSize(15).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
            .onClick(() => this.restore())
          Button('保存到本机').fontSize(15).backgroundColor('#005E70').fontColor(Color.White)
            .onClick(() => this.save())
        }
      }
    }.width('100%').padding(16).alignItems(HorizontalAlign.Start).borderRadius(20)
      .backgroundColor($r('app.color.paper')).enabled(!this.selecting)
  }

  @Builder
  consent() {
    Text('仅本次允许教务服务在 15 分钟内核对学号，保存性别、在读状态、年级和学院用于本校交友核验。结果最长有效 180 天，可随时撤销。临时组队仅使用在读状态、年级和学院。').profileHint()
    Text('报名后，匹配对象将看到教务性别和在读认证。性别不可修改，年级与学院可自行选择是否展示。').profileHint()
    if (this.s.school) {
      Text('仅使用本人学号与设备密钥定位已有教务会话。本次输入的学号不在本机保存。补验无需密码，不会重新登录或同步课表。').profileHint()
      TextInput({ text: this.student, placeholder: '本人教务学号' }).type(InputType.Number).enableAutoFill(false).maxLength(32)
        .onChange((v: string) => this.student = v)
    } else {
      Text('需已绑定本人教务账号，由已启用的教务服务使用现有会话补验。').profileHint()
    }
  }

  @Builder
  identity() {
    Column({ space: 12 }) {
      Text('学校身份 · 在读核验').profileHeading()
      Text(this.message || '查看核验状态仅查询已保存的结果，不会登录教务或授权补验。').profileHint()
      if (this.busy) {
        LoadingProgress().width(30).height(30).color($r('app.color.teal'))
      } else if (this.confirm) {
        if (this.confirm === 'grant') {
          this.consent()
        } else {
          Text('撤销将清除在读核验结果，可能影响本校交友资格。').profileHint().fontColor('#C44531')
        }
        Row({ space: 10 }) {
          Button('取消').fontSize(15).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
            .onClick(() => { this.student = ''; this.confirm = '' })
          Button(this.confirm === 'grant' ? '授权并核验一次' : '确认撤销并清除').fontSize(15)
            .fontColor(Color.White).backgroundColor(this.confirm === 'grant' ? '#005E70' : '#C44531')
            .onClick(() => this.verify(this.confirm === 'grant'))
        }
      } else {
        Button('查看核验状态').fontSize(15).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .onClick(() => this.verify())
        if (this.status?.bound && !this.status?.pending) {
          Button('申请在读核验').fontSize(15).backgroundColor('#005E70').fontColor(Color.White)
            .onClick(() => this.confirm = 'grant')
        }
        if (this.status?.authorized) {
          Button('撤销并清除核验结果').fontSize(15).fontColor('#C44531').backgroundColor(Color.Transparent)
            .onClick(() => this.confirm = 'revoke')
        }
      }
    }.width('100%').padding(16).alignItems(HorizontalAlign.Start).borderRadius(20).backgroundColor($r('app.color.paper'))
  }

  build() {
    Column({ space: 14 }) {
      if (this.active()) {
        this.editor()
        Column({ space: 10 }) {
          Text(this.s.school ? '教务账号' : '问小懂账号').profileHeading()
          Text(this.lastCheck || '可联网确认当前登录状态').profileHint()
          Row({ space: 8 }) {
            Button('刷新账号信息').fontSize(15).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
              .onClick(() => this.refreshAccount())
            Button('切换账号').fontSize(15).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
              .onClick(() => this.s.open('账号登录'))
          }
        }.width('100%').padding(16).alignItems(HorizontalAlign.Start).borderRadius(20)
          .backgroundColor($r('app.color.paper')).enabled(!this.busy && !this.selecting && !this.confirm)
        this.identity()
      } else {
        Text('请先登录后管理账号资料').profileHint()
        Button('账号登录').onClick(() => this.s.open('账号登录'))
      }
    }.width('100%')
  }
}
