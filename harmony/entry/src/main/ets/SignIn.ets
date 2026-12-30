import { Account, newDeviceKey, parseAccount, revokeAccount, saveAccount, logoutAccount } from './Account'
import { Session } from './Session'
import { probe, request } from './Transport'
import { trackSchoolCompletion } from './SchoolCompletion'

interface SchoolState {
  collecting?: string
  state: string
  hint?: string
  reason?: string
  position?: number
  identityVerified?: boolean
}

interface Ticket {
  token: string
}

@CustomDialog
export struct Verification {
  syncing: boolean = false
  controller: CustomDialogController
  stage: string = ''
  hint: string = ''
  rejected: boolean = false
  done: (action: string, code: string) => void = () => {}
  @State code: string = ''

  finish(action: string): void {
    this.done(action, this.code)
    this.code = ''
    this.controller.close()
  }

  build() {
    Column({ space: 14 }) {
      Text(this.stage === 'password' ? '本次同步需要教务密码' : this.stage === 'choose' ? '选择验证方式' : this.stage === 'selected' ? '核对用户名' : '填写验证码')
        .fontSize(20).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      if (this.hint) {
        Text('校方用户名  ' + this.hint).fontColor($r('app.color.ink'))
      }
      if (this.stage === 'password') {
        Text('仅用于本次教务验证，不保存在手机上。').fontColor($r('app.color.muted'))
        TextInput({ text: this.code, placeholder: '教务密码' }).type(InputType.Password)
          .showPasswordIcon(false).enableAutoFill(false).onChange((v: string) => this.code = v)
        Button('验证并同步').width('100%').backgroundColor('#005E70').fontColor(Color.White)
          .enabled(this.code.length > 0).onClick(() => this.finish('password'))
      } else if (this.stage === 'choose') {
        Text('选择后先核对校方回显的用户名，再获取验证码。').fontColor($r('app.color.muted'))
        Button('短信验证码').width('100%').backgroundColor($r('app.color.teal')).onClick(() => this.finish('sms'))
        Button('哈工大 App 验证码').width('100%').backgroundColor($r('app.color.teal')).onClick(() => this.finish('app'))
      } else if (this.stage === 'selected') {
        Button('获取验证码').width('100%').backgroundColor($r('app.color.teal')).onClick(() => this.finish('send'))
      } else {
        if (this.rejected) {
          Text('校方提示验证码错误，请核对最新验证码。').fontColor($r('app.color.amber'))
          Button('倒计时结束后重新获取').onClick(() => this.finish('send'))
        }
        TextInput({ text: this.code, placeholder: '6 位验证码' }).type(InputType.NUMBER_PASSWORD)
          .showPasswordIcon(false).enableAutoFill(false).maxLength(6).onChange((v: string) => { this.code = v })
        Button(this.syncing ? '验证并同步' : '验证并登录').width('100%').backgroundColor($r('app.color.teal'))
          .enabled(/^[0-9]{6}$/.test(this.code)).onClick(() => this.finish('submit'))
      }
      Button(this.syncing ? '取消同步' : '取消登录').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal')).onClick(() => this.finish(''))
    }.padding(22)
  }
}

function loginError(message: string, school: boolean): string {
  if (school && ['login_page_timeout', 'login_controls_timeout', 'login_unconfirmed'].includes(message)) {
    return '教务登录超时。请在自己的电脑上重新登录学校教务处网站。如出现滑块验证码，请完成验证。登录成功后回到 App 重试。'
  }
  switch (message) {
    case 'HTTP 400': return '请核对输入的账号、密码或验证码。'
    case 'HTTP 401': return school ? '本次教务验证已失效，请重新登录。' : '用户名或密码错误。'
    case 'HTTP 409': return school ? '验证阶段已变化，请重新登录。' : '用户名已注册。'
    case 'HTTP 429': return '请求过于频繁，请稍后重试。'
    case 'HTTP 503': return '服务暂未开放，请稍后重试。'
    case 'storage': return '无法安全保存会话，请解锁设备后重试。'
    case 'school': return '未完成校方身份验证，请核对账号后重试。'
    case 'identity_unavailable': return '暂时无法确认门户登录，请稍后重试。'
    case 'identity_inactive': return '当前教务身份已停用，无法同步个人资料。'
    case 'identity_mismatch': return '校方资料中的学号与登录学号不一致，请核对账号。'
    case 'login_form_unavailable':
    case 'browser_closed': return '校方登录页异常，请重新登录。'
    case 'school_tls_error': return '校方网站安全连接异常，已停止登录。'
    case 'school_network_timeout':
    case 'school_proxy_error':
    case 'school_dns_error': return '服务器暂时无法连接校方网站，请稍后重试。'
    default: return '连接失败，请检查网络后重试。'
  }
}

@Component
export struct SignIn {
  @ObjectLink s: Session
  page: string = ''
  afterLogin: string = ''
  @State school: boolean = false
  @State register: boolean = false
  @State name: string = ''
  @State password: string = ''
  @State confirmation: string = ''
  @State consent: boolean = false
  @State busy: boolean = false
  @State message: string = ''
  @State connection: string = '正在检查服务器连接…'
  private stopped: boolean = false
  private ticket: string = ''
  private collecting: boolean = false
  private dialog?: CustomDialogController
  private resolve?: (body: string) => void

  aboutToAppear(): void {
    this.school = this.page === '教务处登录'
    this.register = this.page === '账号注册'
    if (!this.s.account) {
      probe().then((ok: boolean) => {
        this.connection = ok ? '服务器已连接' : '暂时无法连接'
      }).catch(() => { this.connection = '暂时无法连接' })
    }
  }

  aboutToDisappear(): void {
    this.cancel()
  }

  change(school: boolean, register: boolean): void {
    if (this.school !== school) this.name = ''
    this.school = school
    this.register = register
    this.password = ''
    this.confirmation = ''
    this.consent = false
    this.message = ''
  }

  cancel(): void {
    this.stopped = true
    this.password = ''
    this.confirmation = ''
    this.message = ''
    if (this.resolve) this.resolve('')
    if (this.dialog) this.dialog.close()
    if (this.ticket) {
      request('auth/logout', 'POST', '{}', this.ticket).catch(() => {})
      this.ticket = ''
    }
  }

  verify(state: SchoolState): Promise<string> {
    return new Promise<string>((resolve) => {
      this.resolve = resolve
      this.dialog = new CustomDialogController({
        builder: Verification({
          stage: state.state, hint: state.hint ?? '', rejected: state.reason === 'code_rejected',
          done: (action: string, code: string) => {
            resolve(action === '' ? '' : action === 'submit' ? JSON.stringify({ action: action, code: code }) :
              JSON.stringify({ action: action }))
          }
        }),
        autoCancel: false,
        cancel: () => resolve('')
      })
      this.dialog.open()
    })
  }

  async schoolAccount(): Promise<Account | undefined> {
    const key = newDeviceKey()
    const input = JSON.stringify({ student: this.name.trim(), deviceKey: key })
    const ticket = JSON.parse(await request('school/login', 'POST', input)) as Ticket
    if (!/^[0-9a-f]{64}$/.test(ticket.token)) throw new Error('school')
    this.ticket = ticket.token
    while (!this.stopped) {
      const status = JSON.parse(await request('school/login', 'GET', '', ticket.token)) as SchoolState
      if (this.stopped) return undefined
      const stage = status.state
      if (stage === 'failed' || status.reason === 'identity_mismatch' || status.reason === 'identity_inactive') {
        throw new Error(status.reason || 'school')
      }
      if (status.identityVerified === true && ['portal','ready','schedule_failed'].includes(stage)) {
        this.collecting = stage === 'portal' || (stage === 'ready' && !!status.collecting)
        return parseAccount(await request('auth/school-session', 'POST', '{}', ticket.token), key)
      }
      if (stage === 'schedule_failed' || stage === 'ready') throw new Error('identity_unavailable')
      if (stage === 'selected' && !status.hint?.trim()) throw new Error('school')
      if (stage === 'password') {
        if (!this.password) throw new Error('school')
        const body = JSON.stringify({ action: 'password', password: this.password })
        this.password = ''
        await request('school/login/verify', 'POST', body, ticket.token)
      } else if (stage === 'choose' || stage === 'selected' || stage === 'code') {
        this.password = ''
        const body = await this.verify(status)
        this.resolve = undefined
        this.dialog = undefined
        if (!body || this.stopped) return undefined
        await request('school/login/verify', 'POST', body, ticket.token)
      } else if (!['login', 'queued', 'working', 'opening', 'portal'].includes(stage)) {
        throw new Error('school')
      }
      this.message = stage === 'queued' ? '教务排队中 · 第 ' + status.position + ' 位' : '正在验证教务身份…'
      await new Promise<void>((resolve) => setTimeout(resolve, stage === 'queued' ? 3000 : 800))
    }
    return undefined
  }

  validate(): string {
    const name = this.name.trim()
    if (this.school) {
      if (!this.consent) return '请先阅读并确认教务登录和同步说明。'
      return /^[0-9]{4,32}$/.test(name) && this.password.trim() ? '' : '请填写学号和教务密码。'
    }
    if (!/^[\p{L}\p{N}_-]{3,32}$/u.test(name.toLowerCase())) return '用户名需 3–32 个字符，仅限汉字、字母、数字、下划线和短横线。'
    if (!this.password.trim() || !/^.{8,128}$/u.test(this.password)) return '请输入 8–128 个字符的密码，不能全是空格。'
    return this.register && this.password !== this.confirmation ? '两次输入的密码不一致。' : ''
  }

  async submit(): Promise<void> {
    if (this.busy || this.s.busy || this.s.account) return
    this.message = this.validate()
    if (this.message) return
    this.busy = true
    this.stopped = false
    this.confirmation = ''
    try {
      const account = this.school ? await this.schoolAccount() :
        parseAccount(await request(this.register ? 'auth/register' : 'auth/login', 'POST',
          JSON.stringify({ username: this.name.trim(), password: this.password })), '')
      if (!account) return
      if (this.stopped) {
        await revokeAccount(account)
        return
      }
      try {
        await saveAccount(account)
      } catch {
        revokeAccount(account).catch(() => {})
        throw new Error('storage')
      }
      const pending = this.collecting ? this.ticket : ''
      this.ticket = ''
      if (this.stopped) await logoutAccount(account)
      else {
        this.s.accept(account, account.schoolLogin && !pending)
        if (pending) trackSchoolCompletion(this.s, pending).catch(() => {})
        if (this.afterLogin === '问题反馈') this.s.open('问题反馈')
      }
    } catch (e) {
      if (!this.stopped) this.message = loginError((e as Error).message, this.school)
    } finally {
      const message = this.message
      this.cancel()
      this.message = message
      this.busy = false
    }
  }

  build() {
    Column({ space: 12 }) {
      Row({ space: 10 }) {
        Image($r('app.media.app_icon')).width(48).height(48).borderRadius(14)
        Text('问小懂').fontSize(21).fontWeight(FontWeight.Bold).fontColor('#143D44')
      }.width('100%').padding(14).height(118).borderRadius(18).clip(true)
        .backgroundImage($r('app.media.mint_coast')).backgroundImageSize(ImageSize.Cover).backgroundImagePosition(Alignment.End)
      Column({ space: 10 }) {
        if (this.s.account) {
          Text('已登录，切换账号前请先退出。').fontColor($r('app.color.ink'))
          Button('退出登录').onClick(() => this.s.logout())
        } else {
          Row() {
            Button('账号登录').layoutWeight(1).borderRadius(14).backgroundColor(this.school ? Color.Transparent : $r('app.color.paper'))
              .fontSize(16).fontColor(this.school ? $r('app.color.muted') : $r('app.color.teal')).onClick(() => this.change(false, false))
            Button('教务处登录').layoutWeight(1).borderRadius(14).backgroundColor(!this.school ? Color.Transparent : $r('app.color.paper'))
              .fontSize(16).fontColor(!this.school ? $r('app.color.muted') : $r('app.color.teal')).onClick(() => this.change(true, false))
          }.width('100%').enabled(!this.busy).padding(4).borderRadius(17).backgroundColor($r('app.color.rule'))
          Row({ space: 6 }) {
            if (this.school) {
              Image($r('app.media.mint_landmark')).width(17).height(17)
              Text('哈尔滨工业大学（威海）').fontSize(14).fontColor($r('app.color.ink'))
            }
            Blank()
            Text(this.connection).fontSize(12).fontColor($r('app.color.muted'))
          }.width('100%')
          Row() {
            Image($r('app.media.mint_user_round')).width(20).height(20)
            TextInput({ text: this.name, placeholder: this.school ? '教务处账号（学号）' : '用户名（3–32 个字符）' })
              .type(this.school ? InputType.Number : InputType.Normal).enabled(!this.busy).enableAutoFill(false)
              .backgroundColor(Color.Transparent).layoutWeight(1).fontSize(16).fontColor($r('app.color.ink'))
              .onChange((v: string) => { this.name = v })
          }.width('100%').padding({ left: 12 }).height(51).backgroundColor($r('app.color.canvas')).borderRadius(15)
          Row() {
            Image($r('app.media.mint_shield_check')).width(20).height(20)
            TextInput({ text: this.password, placeholder: this.school ? '教务处密码' : '密码（8–128 个字符）' })
              .backgroundColor(Color.Transparent).layoutWeight(1).fontSize(16).fontColor($r('app.color.ink'))
              .type(InputType.Password).enabled(!this.busy).enableAutoFill(false).onChange((v: string) => { this.password = v })
          }.width('100%').padding({ left: 12 }).height(51).backgroundColor($r('app.color.canvas')).borderRadius(15)
          if (this.register) {
            TextInput({ text: this.confirmation, placeholder: '再次输入密码' }).type(InputType.Password)
              .enabled(!this.busy).enableAutoFill(false).onChange((v: string) => { this.confirmation = v })
          }
          if (this.school) {
            Text('学生自建服务，非学校官方应用。学号、密码和验证码通过 HTTPS 发送。Cloudflare 会解密请求，再加密转发给开发者的个人服务器代为登录。请仅使用本人账号。')
              .fontSize(13).lineHeight(18).fontColor($r('app.color.ink'))
            Text('服务器保存校方会话，自动同步并保存个人资料、课表、考试、学分绩、成绩、学习进度、四六级和创新学分。退出手机不会删除服务器上的资料。AI 读取需另行授权。本机不保存密码和验证码。')
              .fontSize(13).lineHeight(18).fontColor($r('app.color.muted'))
            Row() {
              Checkbox().select(this.consent).selectedColor($r('app.color.teal')).enabled(!this.busy)
                .onChange((on: boolean) => { this.consent = on })
              Text('我同意代为登录并同步以上资料').layoutWeight(1).fontSize(14).fontColor($r('app.color.ink'))
            }.width('100%')
          }
          if (this.message) {
            Text(this.message).fontColor($r('app.color.amber')).fontSize(14)
          }
          Button(this.busy ? '正在连接…' : this.school ? '教务处登录' : this.register ? '注册并登录' : '登录')
            .width('100%').height(48).borderRadius(16).fontColor(Color.White).backgroundColor('#005E70').enabled(!this.busy && !this.s.busy).onClick(() => this.submit())
          if (this.busy) {
            Button('取消登录').onClick(() => this.cancel())
          } else {
            if (!this.school) {
              Button(this.register ? '已有账号？去登录' : '还没有账号？注册账号')
                .fontColor($r('app.color.teal')).backgroundColor(Color.Transparent).onClick(() => this.change(false, !this.register))
            }
            Button('先体验一下').width('100%').borderRadius(16).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
              .enabled(!this.s.busy).onClick(() => this.s.enterDemo())
          }
        }
      }.width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(22)
    }.width('100%')
  }
}
