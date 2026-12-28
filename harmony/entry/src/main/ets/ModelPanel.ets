import { Session } from './Session'
import { Account } from './Account'
import { ModelInfo, Preset, presets, ModelUsage, ModelAnswer, modelInfo, recordCall, reportUsage } from './ModelData'
import { ModelRequest, loadModel, saveModel, removeModel } from './ModelService'

@Extend(Text)
function modelHint() {
  .fontSize(14).lineHeight(22).fontColor($r('app.color.muted'))
}

@Extend(Text)
function modelTitle() {
  .fontSize(17).lineHeight(24).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
}

@Component
export struct ModelPanel {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  private owner: Account | undefined = undefined
  private request: ModelRequest | undefined = undefined
  @State info: ModelInfo | undefined = undefined
  @State base: string = presets[0].base
  @State model: string = presets[0].model
  @State apiKey: string = ''
  @State input: string = ''
  @State output: string = ''
  @State busy: boolean = false
  @State removing: boolean = false
  @State message: string = ''
  @State question: string = ''
  @State consent: boolean = false
  @State turns: string[] = []
  @State period: string = '今日'
  @State usage: ModelUsage[] = []

  async aboutToAppear(): Promise<void> {
    this.owner = this.s.account
    if (!this.active()) return
    if (this.page === '模型与费用') this.summary(this.period)
    else {
      if (this.page === '聊一聊') this.question = this.param
      await this.reload()
    }
  }

  aboutToDisappear(): void {
    this.owner = undefined
    this.request?.cancel()
    this.apiKey = ''
    this.question = ''
    this.turns = []
    this.consent = false
  }

  active(): boolean {
    return !!this.owner && this.owner === this.s.account && !this.s.demo && this.s.signedIn
  }

  async reload(): Promise<void> {
    const owner = this.owner
    if (!owner || !this.active() || this.busy) return
    this.busy = true
    this.consent = false
    this.apiKey = ''
    this.message = ''
    this.info = undefined
    try {
      const saved = await loadModel(owner)
      if (!this.active() || !saved) return
      const info = saved.info
      this.info = info
      this.base = info.endpoint
      this.model = info.model
      this.input = info.input
      this.output = info.output
    } catch {
      if (this.active()) this.message = '无法读取模型配置，请解锁设备后重试'
    } finally {
      this.busy = false
    }
  }

  choose(preset: Preset): void {
    this.base = preset.base
    this.model = preset.model
    this.apiKey = ''
    this.input = ''
    this.output = ''
  }

  async save(): Promise<void> {
    const owner = this.owner
    if (!this.active() || !owner || this.busy) return
    this.busy = true
    this.message = ''
    try {
      if (this.removing) {
        await removeModel(owner)
        if (!this.active()) return
        this.info = undefined
        this.choose(presets[0])
        this.message = '已删除本机模型配置和密钥，历史用量已保留'
      } else {
        const info = modelInfo(this.base, this.model, this.input, this.output)
        await saveModel(owner, info, this.apiKey)
        if (!this.active()) return
        this.info = info
        this.message = '已保存到本机，未发起模型调用'
      }
    } catch (e) {
      const code = (e as Error).message
      if (this.active()) this.message = code === 'Endpoint' ? '请填写有效的 HTTPS 地址，不能包含账号、参数或片段' :
        code === 'Model' ? '请填写模型标识，使用字母、数字、点、斜杠、下划线、冒号或短横线' :
        code === 'Rates' ? '单价需同时留空或填写正数，最多 6 位小数且不超过 10 万元' :
        code === 'Key' ? '请输入有效密钥，切换服务地址后需重新输入' : '未能更新安全存储，请解锁设备后重试'
    } finally {
      this.removing = false
      this.apiKey = ''
      this.busy = false
    }
  }

  summary(period: string): void {
    if (!this.active()) return
    this.period = period
    this.message = ''
    try {
      this.usage = reportUsage(this.s.readLocal('model-usage'), period)
    } catch {
      this.usage = []
      this.message = '无法读取本机用量记录'
    }
  }

  async send(): Promise<void> {
    const owner = this.owner
    const info = this.info
    const question = this.question.trim()
    if (!this.active() || !owner || !info || this.busy || !this.consent || !question || this.page !== '聊一聊') return
    this.consent = false
    this.busy = true
    this.message = ''
    const client = new ModelRequest()
    this.request = client
    let answer: ModelAnswer | undefined = undefined
    try {
      const stored = await loadModel(owner)
      if (!this.active()) return
      if (!stored || JSON.stringify(stored.info) !== JSON.stringify(info)) {
        this.message = '模型配置已变化，请刷新后确认'
        return
      }
      answer = await client.send(stored, question)
      if (!this.active()) return
      this.turns = this.turns.concat([question, answer.text])
      this.question = ''
    } catch (e) {
      if (!this.active()) return
      const code = (e as Error).message
      this.message = code === 'Redirect' ? '服务要求跳转，已停止。请填写最终 HTTPS 地址' :
        code === 'Access' ? '请核对密钥和模型访问权限' : code === 'Limit' ? '请核对调用限额与账户余额' :
        code === 'Question' ? '请检查问题长度，不要输入密钥' :
        client.started ? '未取得完整回复，可能已计费。请核对服务商账单，不会自动重发' : '读取密钥失败，请重新确认配置'
    } finally {
      if (this.active() && client.started) {
        try {
          const log = recordCall(this.s.readLocal('model-usage'), info, answer)
          if (!this.s.saveLocal('model-usage', log)) this.s.notify('本次用量未保存')
        } catch {
          this.s.notify('用量记录异常，本次未保存')
        }
      }
      this.request = undefined
      this.busy = false
    }
  }

  @Builder
  settings() {
    Text('模型服务').modelTitle()
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(presets, (p: Preset) => {
        Button(p.name).height(34).fontSize(14).margin(3).fontColor($r('app.color.teal'))
          .backgroundColor($r('app.color.foam')).onClick(() => this.choose(p))
      })
    }
    TextInput({ text: this.base, placeholder: 'HTTPS 地址 · Chat Completions' }).enableAutoFill(false).maxLength(512)
      .onChange((v: string) => { this.base = v; this.apiKey = ''; this.input = ''; this.output = '' })
    TextInput({ text: this.model, placeholder: '模型名' }).maxLength(128)
      .onChange((v: string) => { this.model = v; this.input = ''; this.output = '' })
    TextInput({ text: this.apiKey, placeholder: this.info ? 'API Key · 地址不变时可留空沿用' : 'API Key' })
      .type(InputType.Password).enableAutoFill(false).showPasswordIcon(false).maxLength(2048)
      .onChange((v: string) => this.apiKey = v)
    Text('仅向你指定的服务发送密钥，请确认域名可信。密钥按账号保存在本机安全存储中，不同步。').modelHint()
    Text('预估单价 · 元 / 百万 Token').modelTitle()
    Row({ space: 8 }) {
      TextInput({ text: this.input, placeholder: '输入单价' }).type(InputType.NUMBER_DECIMAL).layoutWeight(1)
        .onChange((v: string) => this.input = v)
      TextInput({ text: this.output, placeholder: '输出单价' }).type(InputType.NUMBER_DECIMAL).layoutWeight(1)
        .onChange((v: string) => this.output = v)
    }
    Text('可同时留空。仅用于后续调用的费用估算，实收以服务商账单为准。').modelHint()
    if (this.removing) {
      Text('确认删除本机当前账号的模型配置和密钥？').modelHint()
      Row({ space: 8 }) {
        Button('取消').onClick(() => this.removing = false)
        Button('确认删除').backgroundColor('#C44531').onClick(() => this.save())
      }
    } else {
      Row({ space: 8 }) {
        Button('保存配置').backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.save())
        if (this.info) {
          Button('删除配置').backgroundColor(Color.Transparent).fontColor('#C44531').onClick(() => this.removing = true)
        }
      }
    }
  }

  @Builder
  chat() {
    ForEach(this.turns, (turn: string, i: number) => {
      Text(i % 2 === 0 ? '我' : '奶蛙').modelTitle()
      Text(turn).fontSize(16).lineHeight(25).fontColor($r('app.color.ink')).copyOption(CopyOptions.LocalDevice)
    })
    if (this.info) {
      Text(this.info.host + ' · ' + this.info.model).modelTitle()
      Text('每次只发送本次输入的文字，不带历史消息、课表或其他个人资料。离开后不保留对话。').modelHint()
      TextArea({ text: this.question, placeholder: '请输入问题，请勿填写密钥或敏感资料' }).height(145)
        .maxLength(20000).onChange((v: string) => { this.question = v; this.consent = false })
      Row({ space: 6 }) {
        Checkbox().select(this.consent).onChange((v: boolean) => this.consent = v)
        Text('我同意将本次文字发送给 ' + this.info.host + '，并承担该服务可能收取的费用。')
          .modelHint().layoutWeight(1)
      }.width('100%')
      Button('发送').backgroundColor('#005E70').fontColor(Color.White).width('100%')
        .enabled(this.consent && !!this.question.trim()).onClick(() => this.send())
    } else if (!this.busy) {
      Text('请先保存模型服务和 API Key。').modelHint()
    }
    Button('刷新本机配置').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
      .onClick(() => this.reload())
  }

  @Builder
  costs() {
    Text('本机文字对话 · 北京时间').modelTitle()
    Row({ space: 8 }) {
      ForEach(['今日', '本月', '累计'], (period: string) => {
        Button(period).fontSize(15).fontColor(this.period === period ? Color.White : $r('app.color.teal'))
          .backgroundColor(this.period === period ? '#005E70' : $r('app.color.foam')).onClick(() => this.summary(period))
      })
    }
    ForEach(this.usage, (row: ModelUsage) => {
      Text(row.name + ' · ' + row.calls + ' 次').modelTitle()
      Text(row.tokens + ' Token · 输入 ' + row.input + ' · 输出 ' + row.output +
        ' · 未拆分 ' + (row.tokens - row.input - row.output)).modelHint()
      if (row.calls > row.unknown) {
        Text('可估算部分 ¥' + (row.cost / 1000000).toFixed(6)).modelHint()
      }
      if (row.missing || row.unknown) {
        Text('缺少可靠用量 ' + row.missing + ' 次 · 无法估价 ' + row.unknown + ' 次').modelHint()
      }
    })
    if (!this.usage.length && !this.message) {
      Text('所选期间暂无本机调用记录').modelHint()
    }
    Text('按模型名合并，失败调用可能计费。缺少单价或输入输出明细时无法估算，实收以服务商账单为准。').modelHint()
  }

  build() {
    Column({ space: 12 }) {
      if (this.active()) {
        Column({ space: 12 }) {
          if (this.page === '模型与 API') {
            this.settings()
          } else if (this.page === '模型与费用') {
            this.costs()
          } else {
            this.chat()
          }
        }.width('100%').alignItems(HorizontalAlign.Start).enabled(!this.busy)
        if (this.busy) {
          LoadingProgress().width(32).height(32).color($r('app.color.teal'))
        }
        if (this.message) {
          Text(this.message).modelHint()
        }
        if (this.page !== '模型与 API') {
          Button('模型与 API').fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
            .enabled(!this.busy).onClick(() => { this.consent = false; this.s.open('模型与 API') })
        } else if (this.info) {
          Button('聊一聊').fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
            .enabled(!this.busy).onClick(() => { this.apiKey = ''; this.s.open('聊一聊') })
        }
      } else {
        Text('请先登录后使用自己的模型服务').modelHint()
        Button('账号登录').onClick(() => this.s.open('账号登录'))
      }
    }.width('100%').padding(16).borderRadius(20).backgroundColor($r('app.color.paper')).alignItems(HorizontalAlign.Start)
  }
}
