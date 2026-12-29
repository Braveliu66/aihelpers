import { bundleManager } from '@kit.AbilityKit'
import { util } from '@kit.ArkTS'
import { Account } from './Account'
import { Session } from './Session'

interface Receipt {
  id: string
}

const kinds: Record<string, string> = { 'bug': '功能异常', 'suggestion': '改进建议', 'other': '其他' }

@Component
export struct Feedback {
  @ObjectLink s: Session
  @State category: string = 'bug'
  @State content: string = ''
  @State busy: boolean = false
  @State error: string = ''
  @State sent: boolean = false
  private owner?: Account
  private version: string = bundleManager.getBundleInfoForSelfSync(bundleManager.BundleFlag.GET_BUNDLE_INFO_DEFAULT).versionName
  private pending: string = ''
  private requestId: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account
  }

  aboutToDisappear(): void {
    this.owner = undefined
    this.pending = ''
    this.content = ''
  }

  async submit(): Promise<void> {
    if (this.busy || this.sent || this.s.demo || !this.owner || this.owner !== this.s.account) return
    const content = this.content.trim()
    if (!content || content.length > 1000 || !kinds[this.category]) return
    this.busy = true
    this.error = ''
    try {
      const draft = this.category + '/' + content
      if (draft !== this.pending) {
        this.requestId = util.generateRandomUUID()
        this.pending = draft
      }
      const body = JSON.stringify({requestId:this.requestId, category:this.category, content:content,
        version:this.version, platform:'harmony'})
      const receipt = JSON.parse(await this.s.api('feedback', 'POST', body)) as Receipt
      if (!this.owner || this.owner !== this.s.account) return
      if (!/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(receipt.id)) throw new Error('receipt')
      this.pending = ''
      this.content = ''
      this.sent = true
    } catch (e) {
      if (!this.owner || this.owner !== this.s.account) return
      const reason = (e as Error).message
      this.error = reason === 'HTTP 429' ? '每个账号每小时可提交 5 条反馈，请稍后再试。' :
        reason === 'HTTP 404' ? '服务暂未开放，内容仍在此页。' :
        reason === 'HTTP 400' ? '请检查内容和应用版本后重试。' : '未能确认提交结果，可用原内容重试。'
    } finally {
      this.busy = false
    }
  }

  build() {
    Column({space:14}) {
      if (this.sent) {
        Text('反馈已收到').fontSize(22).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Text('感谢你帮助我们改进问小懂。').fontColor($r('app.color.muted'))
        Button('完成').width('100%').backgroundColor('#005E70').onClick(() => this.s.nav.pop())
      } else {
        Text('反馈类型').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
        Row({space:8}) {
          ForEach(Object.keys(kinds), (key:string) => {
            Button(kinds[key]).layoutWeight(1).fontSize(14).padding({left:4,right:4})
              .backgroundColor(this.category === key ? '#005E70' : $r('app.color.foam'))
              .fontColor(this.category === key ? Color.White : $r('app.color.teal'))
              .onClick(() => { this.category = key; this.error = '' })
          })
        }.width('100%').enabled(!this.busy)
        TextArea({ text:this.content, placeholder:this.category === 'bug' ?
          '哪个页面出了问题？请写下操作步骤和实际结果。' : '你希望我们改进什么？' })
          .height(172).maxLength(1000).fontSize(16).backgroundColor($r('app.color.canvas'))
          .fontColor($r('app.color.ink')).enabled(!this.busy && !!this.s.account && !this.s.demo)
          .onChange((v:string) => { this.content = v; this.error = '' })
        Text(this.content.length + ' / 1000').width('100%').textAlign(TextAlign.End).fontSize(13).fontColor($r('app.color.muted'))
        Text('仅管理员可见。提交时附带鸿蒙版本 ' + this.version +
          '，账号用于限次和去重。请勿填写密码、验证码、学号等个人信息。')
          .fontSize(14).lineHeight(21).fontColor($r('app.color.muted'))
        if (this.error) {
          Text(this.error).fontColor($r('app.color.amber')).fontSize(14)
        }
        if (this.s.account && !this.s.demo) {
          Button(this.busy ? '正在提交…' : '提交反馈').width('100%').backgroundColor('#005E70')
            .enabled(!this.busy && this.content.trim().length > 0).onClick(() => this.submit())
        } else {
          Text('登录后即可填写并提交反馈。').fontSize(14).fontColor($r('app.color.muted'))
          Button('登录问小懂').width('100%').backgroundColor('#005E70').onClick(() => this.s.open('账号登录','问题反馈'))
        }
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(18).backgroundColor($r('app.color.paper')).borderRadius(20)
  }
}
