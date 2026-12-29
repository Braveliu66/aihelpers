import { TeamCommand, TeamInfo, TeamRow, TeamSetup, teamDraft, teamLabels, teamNow, teamProblem,
  teamSubmit, teamTime, teamTitle } from './TeamData'

@Extend(Text)
function formHint() {
  .fontSize(14).fontColor($r('app.color.muted')).lineHeight(21)
}

@Component
export struct TeamForm {
  setup: TeamSetup = { templates: {}, colleges: [], organizations: {} }
  row?: TeamRow
  submit: (command: TeamCommand) => void = () => {}
  @State draft: TeamInfo = { kind: '比赛', fields: [], custom: '', note: '', deadline: 0, start: 0, end: 0, capacity: 3 }
  @State colleges: string[] = []
  @State limited: boolean = false
  @State org: string = ''

  aboutToAppear(): void {
    this.draft = teamDraft(this.setup, this.row?.draft?.kind ?? this.row?.kind ?? '比赛', teamNow(), this.row)
    this.colleges = this.row?.colleges ?? []
    this.limited = this.colleges.length > 0
    this.org = this.row?.byline?.orgId ?? ''
  }

  private problem(): string {
    if (this.limited && !this.colleges.length) return '请至少选择一个学院'
    if (this.org && (!this.setup.organizations[this.org] || (this.row && !this.row.byline?.orgVerified))) return '当前没有该组织的发布权限'
    return teamProblem(this.draft, teamNow(), this.row)
  }

  private review(): boolean {
    return !this.org && !!(this.draft.custom.trim() || this.draft.note.trim())
  }

  private preview(): void {
    const info = this.draft
    this.getUIContext().showAlertDialog({
      title: '确认招募 · ' + teamTitle(info),
      message: [info.kind + ' · ' + info.capacity + ' 人 · ' + (this.colleges.join('、') || '全校'),
        info.fields.join(' · '), teamTime(info.deadline) + ' 截止申请',
        teamTime(info.start) + ' 至 ' + teamTime(info.end), info.note,
        '发布身份 · ' + (this.org ? this.setup.organizations[this.org] : '个人'),
        '发布者署名、招募安排和补充说明在所选范围公开。请勿填写精确集合点或联系方式。',
        '其他成员资料、公告和留言仅队内可见，群聊从各自入队时开始。'].filter((line: string) => !!line).join('\n'),
      primaryButton: { value: '修改', action: () => {} },
      secondaryButton: { value: this.review() ? '提交审核' : '立即发布', action: () => {
        if (!this.problem()) this.submit(teamSubmit(info, this.colleges, this.org, this.row))
      } }
    })
  }

  private pick(value: number, set: (v: number) => void): void {
    const selected = new Date(teamTime(value).replace(' ', 'T') + ':00')
    this.getUIContext().showDatePickerDialog({
      selected: selected, onDateAccept: (day: Date) => {
        this.getUIContext().showTimePickerDialog({
          selected: selected, useMilitaryTime: true, onAccept: (t: TimePickerResult) =>
            set(Date.UTC(day.getFullYear(),day.getMonth(),day.getDate(),t.hour ?? 0,t.minute ?? 0) / 1000 - 28800)
        })
      }
    })
  }

  @Styles
  panel() {
    .width('100%').padding(15).backgroundColor($r('app.color.paper')).borderRadius(20)
  }

  @Builder
  choice(name: string, selected: boolean, action: () => void) {
    Button(name).height(35).fontSize(14).fontColor(selected ? Color.White : $r('app.color.teal')).margin(3)
      .backgroundColor(selected ? '#005E70' : $r('app.color.foam')).onClick(action)
  }

  @Builder
  picker(label: string, value: number, set: (v: number) => void) {
    Row() {
      Text(label).formHint().layoutWeight(1)
      this.choice(teamTime(value), false, () => this.pick(value, set))
    }.width('100%')
  }

  @Builder
  options(label: string, index: number) {
    Text(label).formHint()
    Flex({wrap: FlexWrap.Wrap}) {
      ForEach(this.setup.templates[this.draft.kind][index], (v: string) => {
        this.choice(v, v === this.draft.fields[index], () => {
          const fields = this.draft.fields.slice()
          fields[index] = v
          this.draft.fields = fields
        })
      })
    }
  }

  @Builder
  scope() {
    Text('可见范围 · 发布后锁定').formHint()
    if (this.row) {
      Text(this.colleges.join('、') || '全校').fontColor($r('app.color.ink'))
    } else {
      Row() {
        this.choice('全校', !this.limited, () => { this.limited = false; this.colleges = [] })
        this.choice('指定学院', this.limited, () => this.limited = true)
      }
      if (this.limited) {
        Flex({wrap: FlexWrap.Wrap}) {
          ForEach(this.setup.colleges, (v: string) => {
            this.choice(v, this.colleges.includes(v), () => {
              this.colleges = this.colleges.includes(v) ? this.colleges.filter((c: string) => c !== v) : this.colleges.concat([v])
            })
          })
        }
      }
      if (Object.keys(this.setup.organizations).length) {
        Text('发布身份').formHint()
        Flex({wrap: FlexWrap.Wrap}) {
          this.choice('个人', !this.org, () => this.org = '')
          ForEach(Object.keys(this.setup.organizations), (id: string) => {
            this.choice(this.setup.organizations[id], this.org === id, () => this.org = id)
          })
        }
      }
    }
    Text(this.org ? '组织署名 · ' + (this.setup.organizations[this.org] || this.row?.byline?.nickname || '') :
      '使用「我的」中已通过的头像和昵称').formHint()
  }

  build() {
    Column({space: 12}) {
      Column({space: 8}) {
        if (!this.row) {
          Flex({wrap: FlexWrap.Wrap}) {
            ForEach(Object.keys(teamLabels), (kind: string) => {
              this.choice(kind, this.draft.kind === kind, () => {
                if (kind !== this.draft.kind) this.draft = teamDraft(this.setup, kind, teamNow())
              })
            })
          }
        }
        ForEach(teamLabels[this.draft.kind], (label: string, index: number) => {
          this.options(label, index)
        }, (label: string) => this.draft.kind + label)
        if (this.draft.kind === '拼车') {
          Text('仅约同行。具体集合点请入队后发布，平台不叫车、不收款。').formHint()
        } else {
          TextInput({text: this.draft.custom, placeholder: '自定义名称（选填，替代预设名称）'})
            .maxLength(60).onChange((v: string) => this.draft.custom = v)
        }
      }.panel().alignItems(HorizontalAlign.Start)
      Column({space: 6}) {
        Row({space: 8}) {
          Text('人数（含队长）').formHint().layoutWeight(1)
          this.choice('−', false, () => {
            if (this.draft.capacity > Math.max(2, this.row?.count ?? 0)) this.draft.capacity--
          })
          Text(String(this.draft.capacity)).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
          this.choice('＋', false, () => { if (this.draft.capacity < 50) this.draft.capacity++ })
        }.width('100%')
        Text('以下均为北京时间').formHint()
        this.picker('招募截止', this.draft.deadline, (v: number) => this.draft.deadline = v)
        this.picker(this.draft.kind === '拼车' ? '出发时间' : '开始时间', this.draft.start, (v: number) => this.draft.start = v)
        this.picker(this.draft.kind === '课设' ? '项目截止' : '结束时间', this.draft.end, (v: number) => this.draft.end = v)
      }.panel().alignItems(HorizontalAlign.Start)
      Column({space: 8}) {
        this.scope()
        TextArea({text: this.draft.note, placeholder: '补充说明 · 请勿填写联系方式和精确地点'})
          .height(90).maxLength(500).onChange((v: string) => this.draft.note = v)
        Text(this.review() ? '公开自填内容需审核，原版本在审核期间保持可见。' : '可以立即发布。').formHint()
        if (this.problem()) {
          Text(this.problem()).fontSize(14).fontColor('#B44738')
        }
        Button('预览并发布').width('100%').backgroundColor('#005E70').enabled(!this.problem()).onClick(() => this.preview())
      }.panel().alignItems(HorizontalAlign.Start)
    }.width('100%')
  }
}
