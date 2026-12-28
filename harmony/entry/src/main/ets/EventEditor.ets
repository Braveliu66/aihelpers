import { util } from '@kit.ArkTS'
import { Session } from './Session'
import { Account } from './Account'
import { Activity, EventPage, Slot, Scope, Benefit, Organization, kinds, benefits, scopeLabel, draftProblem } from './EventData'
import { submitEvent, loadEventCard } from './EventService'
import { pickJpeg } from './BoardPhoto'
import { RemotePhoto } from './RemotePhoto'

function emptyScope(): Scope {
  return { colleges: [], grades: [] }
}

function newSlot(day: string): Slot {
  return { id: util.generateRandomUUID(), start: day + 'T18:00', place: '' }
}

function blankDraft(): Activity {
  return { id: '', version: 0, state: '', source: 'student', title: '', kind: kinds[1], nickname: '',
    verified: false, creditVerified: false, visible: emptyScope(), eligible: emptyScope(), sessions: [], benefits: [] }
}

@Extend(Text)
function editLabel() {
  .fontSize(14).fontColor($r('app.color.muted')).lineHeight(21)
}

@Component
export struct EventEditor {
  @ObjectLink s: Session
  page: EventPage = { items: [], me: { college: '', grade: '' }, more: false }
  day: string = ''
  denied: (reason: string) => void = () => {}
  @State draft: Activity = blankDraft()
  @State images: Record<string, string> = {}
  @State busy: boolean = false
  @State errorText: string = ''
  @State expanded: string = ''
  @State confirm: boolean = false
  private owner?: Account

  aboutToAppear(): void {
    this.owner = this.s.account
    if (this.day) this.draft.sessions = [newSlot(this.day)]
    else this.draft = JSON.parse(JSON.stringify(this.page.items[0])) as Activity
  }

  aboutToDisappear(): void {
    this.owner = undefined
  }

  async submit(): Promise<void> {
    if (this.busy || !this.confirm || !this.owner || this.owner !== this.s.account) return
    this.busy = true
    this.confirm = false
    try {
      const state = await submitEvent(this.s, this.draft, this.images)
      if (this.owner !== this.s.account || !this.owner) return
      this.s.notify(state === 'pending' ? '已提交审核，可在我的发布查看' : '活动已发布')
      loadEventCard(this.s)
      this.s.nav.replacePath({ name: '我的活动', param: '发布' })
    } catch (error) {
      const reason = (error as Error).message
      if (['HTTP 401', 'HTTP 403', 'HTTP 404', 'HTTP 409'].includes(reason)) this.denied(reason)
      else this.errorText = reason === 'HTTP 413' ? '图片过大，请更换图片' : '未能确认提交结果，请先核对我的发布'
    } finally {
      this.busy = false
    }
  }

  async pick(key: string): Promise<void> {
    this.busy = true
    try {
      const data = key === 'avatar' ? await pickJpeg(128 * 1024, 400) : await pickJpeg(1024 * 1024)
      if (data && this.owner && this.owner === this.s.account) this.images[key] = data
    } catch {
      this.s.notify('无法读取图片，请选择其他图片')
    } finally {
      this.busy = false
    }
  }

  pickTime(value: string, set: (v: string) => void): void {
    this.getUIContext().showDatePickerDialog({
      selected: new Date(value + ':00'),
      onDateAccept: (date: Date) => {
        const day = date.getFullYear() + '-' + String(date.getMonth() + 1).padStart(2, '0') + '-' + String(date.getDate()).padStart(2, '0')
        this.getUIContext().showTimePickerDialog({
          selected: new Date(value + ':00'), useMilitaryTime: true,
          onAccept: (t: TimePickerResult) => set(day + 'T' + String(t.hour ?? 0).padStart(2, '0') + ':' + String(t.minute ?? 0).padStart(2, '0'))
        })
      }
    })
  }

  @Styles
  panel() {
    .width('100%').padding(15).backgroundColor($r('app.color.paper')).borderRadius(20)
  }

  @Builder
  chip(label: string, active: boolean, run: () => void) {
    Button(label).height(35).fontSize(14).margin(3).fontColor(active ? Color.White : $r('app.color.teal'))
      .backgroundColor(active ? '#005E70' : $r('app.color.foam')).onClick(run)
  }

  @Builder
  field(label: string, value: string, limit: number, set: (v: string) => void, multi: boolean = false) {
    Text(label).editLabel()
    if (multi) {
      TextArea({ text: value, placeholder: label }).maxLength(limit).height(94).onChange(set)
    } else {
      TextInput({ text: value, placeholder: label }).maxLength(limit).onChange(set)
    }
  }

  @Builder
  time(label: string, value: string, fallback: string, set: (v: string) => void) {
    Row() {
      Text(label).editLabel().layoutWeight(1)
      this.chip(value ? value.replace('T', ' ') : '未填写 ›', false, () => this.pickTime(value || fallback, set))
      if (value && label !== '开始') {
        this.chip('清除', false, () => set(''))
      }
    }.width('100%')
  }

  @Builder
  checks(items: string[], chosen: string[], set: (v: string[]) => void) {
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(Array.from(new Set(items.concat(chosen))), (v: string) => {
        this.chip(v, chosen.includes(v), () => set(chosen.includes(v) ? chosen.filter((x: string) => x !== v) : chosen.concat([v])))
      })
    }.width('100%')
    if (!items.length) {
      Text('暂未提供可选范围').editLabel()
    }
  }

  @Builder
  scopePicker(label: string, scope: Scope, set: (value: Scope) => void) {
    Text(label + '  ·  ' + scopeLabel(scope) + ' ›').editLabel().fontColor($r('app.color.teal')).padding(6)
      .onClick(() => this.expanded = this.expanded === label ? '' : label)
    if (this.expanded === label) {
      Text('学院和年级需同时符合。每栏不选代表该栏不限。').editLabel()
      Text('学院').editLabel()
      this.checks(this.page.me.colleges ?? [], scope.colleges, (v: string[]) => set({ colleges: v, grades: scope.grades }))
      Text('年级').editLabel()
      this.checks(this.page.me.grades ?? [], scope.grades, (v: string[]) => set({ colleges: scope.colleges, grades: v }))
    }
  }

  @Builder
  identity() {
    Column({ space: 8 }) {
      Text('发布身份').fontWeight(FontWeight.Bold)
      if (this.draft.id) {
        Text(this.draft.orgId ? this.draft.nickname : '个人').editLabel()
      } else if (this.page.me.orgs?.length) {
        Flex({ wrap: FlexWrap.Wrap }) {
          this.chip('个人', !this.draft.orgId, () => this.asAuthor('', ''))
          ForEach(this.page.me.orgs, (org: Organization) => {
            this.chip(org.name, this.draft.orgId === org.id, () => this.asAuthor(org.id, org.name))
          })
        }
      }
      if (!this.draft.orgId) {
        this.field('公开昵称', this.draft.nickname, 30, (v: string) => this.draft.nickname = v)
        if (this.s.name || this.s.profileAvatar) {
          this.chip('带入本机昵称和头像', false, () => {
            if (this.s.name) this.draft.nickname = this.s.name.slice(0, 30)
            if (this.s.profileAvatar.startsWith('data:image/jpeg;base64,')) this.images['avatar'] = this.s.profileAvatar.split(',')[1]
          })
        }
      }
      Text(this.draft.orgId ? '以认证组织身份直接发布。' : '个人投稿审核后发布。修改待审期间保留原发布版本。').editLabel()
    }.panel().alignItems(HorizontalAlign.Start)
  }

  asAuthor(id: string, name: string): void {
    this.draft.orgId = id
    this.draft.nickname = name
    this.images['avatar'] = ''
  }

  @Builder
  photo(key: string, label: string, original: string) {
    Row() {
      Text(label).editLabel().layoutWeight(1)
      if (this.images[key] ?? original) {
        this.chip('移除', false, () => this.images[key] = '')
      }
      this.chip((this.images[key] ?? original) ? '更换' : '选择', false, () => this.pick(key))
    }.width('100%')
    if (this.images[key]) {
      Image('data:image/jpeg;base64,' + this.images[key]).height(110).width('100%').objectFit(ImageFit.Contain)
    } else if (original && this.images[key] === undefined) {
      RemotePhoto({ s: this.s, path: 'campus/events/photos/' + original, photoHeight: 110 })
    }
  }

  @Builder
  basics() {
    Column({ space: 8 }) {
      Text('基本信息').fontWeight(FontWeight.Bold)
      this.field('标题', this.draft.title, 100, (v: string) => this.draft.title = v)
      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(kinds.slice(1), (kind: string) => {
          this.chip(kind, this.draft.kind === kind, () => this.draft.kind = kind)
        })
      }
      this.field('概述', this.draft.summary ?? '', 3000, (v: string) => this.draft.summary = v, true)
      this.field('主办方', this.draft.host ?? '', 100, (v: string) => this.draft.host = v)
      this.field('活动来源链接', this.draft.link ?? '', 2048, (v: string) => this.draft.link = v.trim())
      this.scopePicker('谁能看到', this.draft.visible, (v: Scope) => this.draft.visible = v)
      this.scopePicker('谁能参加', this.draft.eligible, (v: Scope) => this.draft.eligible = v)
    }.panel().alignItems(HorizontalAlign.Start)
    Column({ space: 6 }) {
      Text('活动图片').fontWeight(FontWeight.Bold)
      Text('只上传所选图片的压缩副本，不保留原图定位信息。').editLabel()
      this.photo('avatar', '头像', this.draft.avatar ?? '')
      this.photo('poster', '海报', this.draft.poster ?? '')
      this.photo('qr', '报名二维码', this.draft.qr ?? '')
    }.panel().alignItems(HorizontalAlign.Start)
  }

  @Builder
  slotForm(slot: Slot, i: number) {
    Column({ space: 6 }) {
      Text('第 ' + (i + 1) + ' 场 · 北京时间').fontWeight(FontWeight.Bold)
      this.time('开始', slot.start, slot.start, (v: string) => { slot.start = v; this.updateSlots() })
      this.time('结束', slot.end ?? '', this.shiftMinute(slot.start, 60), (v: string) => { slot.end = v; this.updateSlots() })
      this.field('地点', slot.place, 500, (v: string) => slot.place = v)
      this.time('开放', slot.opens ?? '', this.shiftMinute(slot.start, -10080), (v: string) => { slot.opens = v; this.updateSlots() })
      this.time('截止', slot.deadline ?? '', slot.start, (v: string) => { slot.deadline = v; this.updateSlots() })
      this.field('报名链接', slot.signup ?? '', 2048, (v: string) => slot.signup = v.trim())
      this.field('报名方式、无需报名或其他说明', slot.instructions ?? '', 1000, (v: string) => slot.instructions = v, true)
      TextInput({ text: slot.limit ? String(slot.limit) : '', placeholder: '限额人数 · 留空为未说明' })
        .type(InputType.Number).maxLength(8).onChange((v: string) => slot.limit = Number(v))
      Row() {
        Checkbox().select(!!slot.full).onChange((v: boolean) => slot.full = v)
        Text('名额已满').editLabel().layoutWeight(1)
        if (this.draft.sessions.length > 1) {
          this.chip('移除此场次', false, () => this.draft.sessions = this.draft.sessions.filter((s: Slot) => s.id !== slot.id))
        }
      }.width('100%')
    }.panel().alignItems(HorizontalAlign.Start)
  }

  updateSlots(): void {
    this.draft.sessions = this.draft.sessions.slice()
  }

  shiftMinute(value: string, minutes: number): string {
    return new Date(Date.parse(value + ':00Z') + minutes * 60000).toISOString().slice(0, 16)
  }

  updateBenefits(): void {
    this.draft.benefits = this.draft.benefits.slice()
  }

  @Builder
  benefitForm(b: Benefit, i: number) {
    Column({ space: 8 }) {
      Text('第 ' + (i + 1) + ' 项认定').fontWeight(FontWeight.Bold)
      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(Object.keys(benefits), (key: string) => {
          this.chip(benefits[key], b.type === key, () => { b.type = key; this.updateBenefits() })
        })
      }
      this.field('数量', b.amount ?? '', 24, (v: string) => b.amount = v)
      this.field('单位', b.unit ?? '', 24, (v: string) => b.unit = v)
      this.field('模块或说明', b.label ?? '', 500, (v: string) => b.label = v)
      this.field('签到、获奖或能否兼得等条件', b.condition ?? '', 500, (v: string) => b.condition = v, true)
      Row() {
        Checkbox().select(!b.scope).onChange((v: boolean) => { b.scope = v ? undefined : this.draft.eligible; this.updateBenefits() })
        Text('跟随参加范围').editLabel()
      }
      if (b.scope) {
        this.scopePicker('第 ' + (i + 1) + ' 项认定范围', b.scope, (v: Scope) => { b.scope = v; this.updateBenefits() })
      }
      this.chip('移除认定', false, () => this.draft.benefits = this.draft.benefits.filter((item: Benefit) => item !== b))
    }.panel().alignItems(HorizontalAlign.Start)
  }

  build() {
    Column({ space: 12 }) {
      Column({ space: 12 }) {
        this.identity()
        this.basics()
        ForEach(this.draft.sessions, (slot: Slot, i: number) => {
          this.slotForm(slot, i)
        }, (slot: Slot, i: number) => [slot.id, String(i), slot.start, slot.end ?? '', slot.opens ?? '', slot.deadline ?? '', String(this.draft.sessions.length)].join('|'))
        if (this.draft.sessions.length < 20) {
          this.chip('＋ 添加场次', false, () => {
            const slots = this.draft.sessions
            const next = newSlot(this.day)
            next.start = this.shiftMinute(slots[slots.length - 1].start, 1440)
            this.draft.sessions = slots.concat([next])
          })
        }
        ForEach(this.draft.benefits, (b: Benefit, i: number) => {
          this.benefitForm(b, i)
        }, (b: Benefit, i: number) => i + ':' + this.draft.benefits.length + ':' + b.type + ':' + JSON.stringify(b.scope))
        if (this.draft.benefits.length < 10) {
          this.chip('＋ 添加认定或收益', false, () => {
            const next: Benefit = { type: 'culture' }
            this.draft.benefits = this.draft.benefits.concat([next])
          })
        }
        Text('请勿推测认定信息。核实标记由管理员设置，编辑后需重新核实。').editLabel()
      }.width('100%').enabled(!this.busy && !this.confirm)
      if (this.errorText) {
        Text(this.errorText).editLabel().fontColor($r('app.color.amber'))
      }
      if (this.confirm) {
        Text('以「' + this.draft.nickname + '」发布《' + this.draft.title + '》共 ' + this.draft.sessions.length +
          ' 个场次。可见范围 · ' + scopeLabel(this.draft.visible) + '。请确认公开内容和图片可分享。').editLabel()
        Row() {
          this.chip('继续编辑', false, () => this.confirm = false)
          this.chip('确认提交', true, () => this.submit())
        }
      } else {
        Button(this.busy ? '处理中…' : this.draft.orgId ? '直接发布' : '提交审核').width('100%')
          .enabled(!this.busy).backgroundColor('#005E70').onClick(() => {
            this.errorText = draftProblem(this.draft)
            this.confirm = !this.errorText
          })
      }
    }.width('100%')
  }
}
