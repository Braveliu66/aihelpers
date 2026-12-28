import { LengthMetrics } from '@kit.ArkUI'
import { common } from '@kit.AbilityKit'
import { util } from '@kit.ArkTS'
import { Account } from './Account'
import { Session, icon } from './Session'
import { Frog } from './Frog'
import { DeskCard, DeskVersion, deskKey, draftText, loadDesk, practice, replaceCard, revise,
  saveDesk, searchDesk, unsupportedSkill } from './AssistantDeskData'
import { selectSkill } from './AssistantDeskFiles'

@Extend(Text)
function deskHint() {
  .fontSize(13).lineHeight(20).fontColor($r('app.color.muted'))
}

@Extend(Text)
function deskTitle() {
  .fontSize(18).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
}

@Component
export struct AssistantDesk {
  @ObjectLink s: Session
  page: string = ''
  private owner: Account | undefined = undefined
  private visible: boolean = false
  private raw: string = ''
  @State opened: boolean = false
  @State busy: boolean = false
  @State items: DeskCard[] = []
  @State selected: DeskCard | undefined = undefined
  @State editing: boolean = false
  @State title: string = ''
  @State body: string = ''
  @State warning: string = ''
  @State query: string = ''
  @State history: boolean = false
  @State practicing: boolean = false
  @State checked: number[] = []
  @State limit: number = 20
  @State greeting: boolean = false

  aboutToAppear(): void {
    this.visible = true
    this.owner = this.s.account
    if (!this.owner && this.page === '技能库') this.openLibrary()
  }

  aboutToDisappear(): void {
    this.visible = false
  }

  private memory(): boolean {
    return this.page === '记忆管理'
  }

  private active(): boolean {
    return this.visible && !this.s.demo && this.s.account === this.owner && (!this.owner || this.s.signedIn)
  }

  private current(): boolean {
    return this.active() && (!this.owner || this.raw === this.s.readLocal(deskKey(this.memory())))
  }

  private openLibrary(): void {
    if (!this.active()) return
    try {
      this.raw = this.owner ? this.s.readLocal(deskKey(this.memory())) : ''
      this.items = loadDesk(this.raw, this.memory())
      this.opened = true
    } catch {
      this.s.notify('无法读取本机记录，请稍后重试')
    }
  }

  private show(card?: DeskCard): void {
    this.selected = card
    this.editing = false
    this.history = false
    this.practicing = false
    this.checked = []
    this.warning = ''
    this.title = ''
    this.body = ''
    this.limit = 20
  }

  private edit(card?: DeskVersion, warning: string = ''): void {
    this.editing = true
    this.title = card?.title || ''
    this.body = card?.body || ''
    this.warning = warning
  }

  private commit(id: string, card?: DeskCard): void {
    if (!this.active() || this.busy) return
    const next = replaceCard(this.items, id, card)
    try {
      if (this.owner) this.raw = saveDesk(this.s, this.owner, this.memory(), this.raw, next)
      this.items = next
      this.show(card)
      this.query = ''
      this.s.notify(!card ? '已删除' : this.owner ? '已保存到本机' : '仅在本页保留')
    } catch (e) {
      this.s.notify((e as Error).message)
    }
  }

  private save(): void {
    if (this.warning && !this.selected && unsupportedSkill(this.body)) {
      this.s.notify('请先移除脚本、工具调用等不支持的步骤')
      return
    }
    try {
      const id = this.selected?.id || util.generateRandomUUID()
      this.commit(id, revise(this.selected, id, this.title, this.body, this.memory()))
    } catch (e) {
      this.s.notify((e as Error).message)
    }
  }

  private toggle(card: DeskCard, lock: boolean): void {
    const next: DeskCard = { id: card.id, title: card.title, body: card.body, history: card.history,
      enabled: lock ? card.enabled : !card.enabled, locked: lock ? !card.locked : card.locked }
    this.commit(card.id, next)
  }

  private remove(card: DeskCard): void {
    this.getUIContext().showAlertDialog({
      title: '删除「' + card.title + '」？', message: '将删除本机记录及相关版本，无法撤销。',
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '删除', action: () => this.commit(card.id) }
    })
  }

  private async importSkill(): Promise<void> {
    if (this.busy || this.memory() || !this.current()) return
    this.busy = true
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      const preview = await selectSkill(context, () => this.active())
      if (preview && this.current()) this.edit(preview, preview.warning)
    } catch {
      if (this.active()) this.s.notify('请选择 64 KiB 以内的 UTF-8 SKILL.md，检查文件头和正文')
    } finally {
      this.busy = false
    }
  }

  private draft(card: DeskCard): void {
    if (!this.current()) {
      this.s.notify('账号或内容已变化，请重新打开')
      return
    }
    this.s.open('聊一聊', draftText(card, this.memory()))
  }

  @Builder
  action(label: string, main: boolean, run: () => void) {
    Button(label).fontSize(14).fontColor(main ? Color.White : $r('app.color.teal'))
      .backgroundColor(main ? '#005E70' : $r('app.color.foam')).enabled(!this.busy).onClick(run)
  }

  @Builder
  links(title: string, pages: string[]) {
    Text(title).deskTitle()
    ForEach(pages, (name: string) => {
      Row({ space: 10 }) {
        Image(icon(name)).width(32).height(32).padding(6).borderRadius(10).backgroundColor($r('app.color.foam'))
        Text(name).fontSize(16).fontColor($r('app.color.ink')).layoutWeight(1)
        Text('›').fontSize(22).fontColor($r('app.color.muted'))
      }.width('100%').height(46).onClick(() => this.s.open(name))
    })
  }

  @Builder
  hub() {
    Row({ space: 14 }) {
      Frog({ value: this.s.frog, side: 76 }).onClick(() => {
        this.greeting = !this.greeting
        this.s.pulse()
      })
      Column({ space: 6 }) {
        Text(this.greeting ? '嗨，我是奶蛙！' : '奶蛙').deskTitle()
        Text('一起拆解学习目标，或选个方法练一练。').deskHint()
      }.layoutWeight(1).alignItems(HorizontalAlign.Start)
    }.width('100%').padding(12).borderRadius(18).backgroundColor($r('app.color.foam'))
    Row({ space: 8 }) {
      this.action('聊一聊', true, () => this.s.open('聊一聊'))
      this.action('装扮奶蛙', false, () => this.s.open('奶蛙装扮'))
    }
    if (this.page === '我的 AI 伙伴') {
      this.links('了解我的奶蛙', ['奶蛙工作台', '记忆管理', '技能库', '管理关注'])
    } else {
      this.links('安排学习', ['目标与规划', '复习试排', '管理关注'])
      this.links('了解我的奶蛙', ['记忆管理', '技能库'])
    }
    this.links('使用记录与设置', ['模型与 API', '模型与费用'])
  }

  @Builder
  editor() {
    Text(this.memory() ? '确认记忆' : '预览与编辑技能').deskTitle()
    if (this.warning) {
      Text(this.warning).deskHint()
      if (!this.selected && unsupportedSkill(this.body)) {
        Text('检测到脚本或工具依赖，请删去相关步骤后再保存。').deskHint()
      }
    }
    TextInput({ text: this.title, placeholder: this.memory() ? '简短标题' : '技能名' })
      .onChange((v: string) => this.title = v)
    TextArea({ text: this.body, placeholder: this.memory() ? '偏好或学习方法' : '描述要怎么做，每行一步' })
      .height(240).onChange((v: string) => this.body = v)
    Text(this.memory() ? '更正后仅保留新内容。不会自动读取日记或聊天。' : '可在本机按步骤练习。只有你主动选择时才会带入聊天草稿。').deskHint()
    Row({ space: 8 }) {
      this.action(this.memory() ? '确认记住' : this.selected ? '保存为新版本' : '确认保存技能', true, () => this.save())
      this.action('取消', false, () => this.show(this.selected))
    }
  }

  @Builder
  practiceList(steps: string[]) {
    Text('已完成 ' + this.checked.length + ' / ' + steps.length + ' · 退出本次练习后清空').deskHint()
    ForEach(steps.slice(0, this.limit), (line: string, i: number) => {
      Row({ space: 8 }) {
        Checkbox().select(this.checked.includes(i)).selectedColor('#007786')
          .onChange((on: boolean) => {
            if (on !== this.checked.includes(i)) {
              this.checked = on ? this.checked.concat([i]) : this.checked.filter((n: number) => n !== i)
            }
          })
        Text(line).fontSize(16).fontColor($r('app.color.ink')).layoutWeight(1)
      }.width('100%')
    }, (line: string, i: number) => i.toString())
    if (steps.length > this.limit) {
      this.action('更多步骤', false, () => this.limit += 20)
    }
  }

  @Builder
  details(card: DeskCard) {
    this.action('返回列表', false, () => this.show())
    Text(card.title).deskTitle()
    Text((card.enabled ? '手动使用' : '已暂停') + (card.locked ? ' · 版本已锁定' : '')).deskHint()
    if (this.practicing) {
      this.practiceList(practice(card))
    } else {
      Text(card.body).fontColor($r('app.color.ink')).fontSize(16).lineHeight(26).copyOption(CopyOptions.InApp)
    }
    if (card.enabled) {
      if (!this.memory()) {
        this.action(this.practicing ? '结束练习' : '本机练习 · 逐步核对', true, () => {
          this.practicing = !this.practicing
          this.checked = []
        })
      }
      Text('只把这条内容带入聊天输入框，发送前可继续编辑。').deskHint()
      this.action('带入聊天草稿', this.memory(), () => this.draft(card))
    }
    Flex({ wrap: FlexWrap.Wrap, space: { main: LengthMetrics.vp(6), cross: LengthMetrics.vp(6) } }) {
      if (!card.locked) {
        this.action('编辑', false, () => this.edit(card))
      }
      this.action(card.enabled ? '暂停' : '恢复使用', false, () => this.toggle(card, false))
      if (!this.memory()) {
        this.action(card.locked ? '解锁' : '锁定版本', false, () => this.toggle(card, true))
      }
      this.action('删除', false, () => this.remove(card))
    }
    if (card.history.length) {
      this.action(this.history ? '收起旧版本' : '查看旧版本 · ' + card.history.length, false, () => this.history = !this.history)
      if (this.history) {
        ForEach(card.history, (version: DeskVersion, i: number) => {
          Divider()
          Text('版本 ' + (card.history.length - i) + ' · ' + version.title).deskTitle()
          Text(version.body).deskHint()
          if (!card.locked) {
            this.action('预览恢复', false, () => this.edit(version, '确认后会新增版本，保留当前版本。'))
          }
        }, (version: DeskVersion, i: number) => i.toString())
      }
    }
  }

  @Builder
  list(cards: DeskCard[]) {
    Text(this.memory() ? '我的手动记忆' : '本机技能库').deskTitle()
    Text(this.owner ? '按当前账号加密保存在本机，不自动上传。' : '访客体验仅在本页保留。').deskHint()
    Row({ space: 8 }) {
      this.action(this.memory() ? '新增记忆' : '新建技能', true, () => this.edit())
      if (!this.memory()) {
        this.action('导入 SKILL.md', false, () => this.importSkill())
      }
    }
    Search({ value: this.query, placeholder: '搜索标题和内容' })
      .onChange((v: string) => { this.query = v; this.limit = 20 })
    if (!cards.length) {
      Text(this.query ? '没有符合条件的记录' : this.memory() ? '暂无手动记忆' : '暂无技能').deskHint()
    }
    ForEach(cards.slice(0, this.limit), (card: DeskCard) => {
      Column({ space: 5 }) {
        Text(card.title + (card.enabled ? '' : ' · 已暂停')).fontColor($r('app.color.ink')).fontWeight(FontWeight.Medium)
        Text(card.body).deskHint().maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
      }.width('100%').padding(12).backgroundColor($r('app.color.foam')).borderRadius(14)
        .alignItems(HorizontalAlign.Start).onClick(() => this.show(card))
    })
    if (cards.length > this.limit) {
      this.action('加载更多', false, () => this.limit += 20)
    }
  }

  build() {
    Column({ space: 14 }) {
      if (!this.active()) {
        Text('账号已切换，请重新打开。').deskHint()
      } else if (this.page === '奶蛙工作台' || this.page === '我的 AI 伙伴') {
        this.hub()
      } else if (!this.opened) {
        Text(this.memory() ? '手动保存学习偏好，随时更正、暂停或删除。' : '按步骤练习 8 个内置方法，也可以自己编写或导入。').deskTitle()
        Text(this.owner ? '打开后读取当前账号的本机记录，不调用模型。' : '访客体验仅在本页保留，登录后可按账号加密保存。').deskHint()
        this.action(this.memory() ? '打开我的记忆' : '打开本机技能库', true, () => this.openLibrary())
      } else if (this.busy) {
        LoadingProgress().width(36).height(36)
      } else if (this.editing) {
        this.editor()
      } else if (this.selected) {
        this.details(this.selected)
      } else {
        this.list(searchDesk(this.items, this.query))
      }
    }.width('100%').alignItems(HorizontalAlign.Start).padding(16).backgroundColor($r('app.color.paper')).borderRadius(20)
  }
}
