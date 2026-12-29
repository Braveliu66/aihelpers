import { FriendCard, FriendDraft, FriendQuestion, FriendActivity, FriendChoice, modes, genders, preferredGender } from './FriendsData'

const titles: Record<string, string> = {
  'profile': '我的交友卡', 'answers': '性格与价值观', 'activities': '搭子需求', 'register': '确认本周意愿',
  'cancel': '取消本周报名', 'exit': '退出并移除交友资料'
}

const warnings: Record<string, string> = {
  'cancel': '只撤回本期报名，保留交友资料。',
  'exit': '将删除交友资料、问答、画像、活动偏好和报名记录，结束匹配及好友关系。防骚扰、举报和周次去重所需关联会保留。此操作无法撤销。'
}

function toggle(values: string[], value: string): string[] {
  return values.includes(value) ? values.filter((v: string) => v !== value) : values.concat([value])
}

@Extend(Text)
function friendNote() {
  .fontSize(15).fontColor($r('app.color.ink')).lineHeight(23)
}

@Component
export struct FriendsEditor {
  @State draft: FriendDraft = new FriendDraft('', '')
  send: (d: FriendDraft) => void = () => {}
  cancel: () => void = () => {}
  @State day: number = 1
  @State selected: number = 0

  @Builder
  chips(labels: string[], marked: (i: number) => boolean, choose: (i: number) => void) {
    Flex({ wrap: FlexWrap.Wrap }) {
      ForEach(labels, (label: string, i: number) => {
        Button(label).fontSize(14).margin({ right: 6, bottom: 6 }).fontColor(marked(i) ? Color.White : $r('app.color.teal'))
          .backgroundColor(marked(i) ? $r('app.color.teal') : $r('app.color.foam')).onClick(() => choose(i))
      })
    }.width('100%')
  }

  @Builder
  flag(label: string, on: boolean, change: (v: boolean) => void) {
    Row({ space: 8 }) {
      Text(label).friendNote().layoutWeight(1)
      Toggle({ type: ToggleType.Switch, isOn: on }).selectedColor($r('app.color.teal')).onChange(change)
    }.width('100%')
  }

  @Builder
  card() {
    Text('匹配卡展示教务性别和认证标识。头像和昵称沿用「我的」已审核资料，自填内容审核后公开。').friendNote()
    if (this.draft.card.review === 'pending' || this.draft.card.review === 'returned') {
      Text(this.draft.card.review === 'pending' ? '内容正在审核' : '资料已退回，请修改后提交').friendNote()
    }
    Row({ space: 12 }) {
      if (this.draft.card.avatar?.startsWith('data:image/jpeg;base64,/9j/')) {
        Image(this.draft.card.avatar).width(48).height(48).borderRadius(24)
      }
      Text(this.draft.card.nickname || '校园同学').friendNote()
    }
    TextArea({ text: this.draft.card.intro, placeholder: '自我介绍' }).maxLength(200)
      .onChange((v: string) => { this.draft.card.intro = v })
    Text('兴趣 · 最多 32 项').friendNote()
    this.chips(this.draft.questions.tags, (i: number) => this.draft.card.interests.includes(this.draft.questions.tags[i]),
      (i: number) => {
        const next = toggle(this.draft.card.interests, this.draft.questions.tags[i])
        if (next.length <= 32) { this.draft.card.interests = next; this.touchCard() }
      })
    this.flag('公开兴趣', this.draft.card.showInterests, (v: boolean) => { this.draft.card.showInterests = v })
    this.flag('公开年级 ' + this.draft.grade, this.draft.card.showGrade, (v: boolean) => { this.draft.card.showGrade = v })
    this.flag('公开学院 ' + this.draft.college, this.draft.card.showCollege, (v: boolean) => { this.draft.card.showCollege = v })
    this.flag('暂停匹配与联系', this.draft.card.paused, (v: boolean) => { this.draft.card.paused = v })
    Text('暂停会撤回未揭晓报名并停止聊天和收信。关闭暂停并保存后可重新报名。').friendNote()
  }

  touchCard(): void {
    this.draft.card = JSON.parse(JSON.stringify(this.draft.card)) as FriendCard
  }

  @Builder
  registration() {
    Text(this.draft.round + ' 期 · ' + (this.draft.card.nickname || '校园同学')).friendNote()
    this.chips(Object.values(modes), (i: number) => this.draft.mode === Object.keys(modes)[i],
      (i: number) => { this.draft.mode = Object.keys(modes)[i]; this.draft.display = false })
    Text('希望匹配').friendNote()
    this.chips(Object.values(genders), (i: number) => (this.draft.choice ||
      preferredGender(this.draft.mode, this.draft.own)) === Object.keys(genders)[i],
      (i: number) => { this.draft.choice = Object.keys(genders)[i] })
    this.flag('双方同意时放宽分数门槛', this.draft.lower, (v: boolean) => { this.draft.lower = v })
    if (this.draft.mode !== 'friendship') {
      Text('使用已保存的全部活动需求 · ' + this.draft.activities.length + ' 项').friendNote()
    }
    Text(this.draft.questions.weeklyQuestion).friendNote()
    this.chips(this.draft.questions.weeklyOptions, (i: number) => this.draft.answer === this.draft.questions.weeklyOptions[i],
      (i: number) => { this.draft.answer = this.draft.questions.weeklyOptions[i] })
    TextArea({ text: this.draft.answer, placeholder: '本周公开回答 · 自填文字审核后展示' }).maxLength(200)
      .onChange((v: string) => { this.draft.answer = v })
    if (this.draft.missing()) {
      Text(this.draft.missing()).friendNote()
    } else {
      Text('双方偏好须相符。综合模式优先综合人选，再按共同意愿推荐。每周可选一人，互选后锁定。').friendNote()
      this.flag('同意向最多 3 位候选人展示交友卡、公开回答、教务性别（' + genders[this.draft.own] +
        '）和教务认证标识', this.draft.display, (v: boolean) => { this.draft.display = v })
    }
  }

  answer(q: FriendQuestion, index: number): void {
    const next: Record<string, number> = {}
    Object.keys(this.draft.answers).forEach((key: string) => {
      if (key !== q.id) next[key] = this.draft.answers[key]
    })
    if (this.draft.answers[q.id] !== index) next[q.id] = index
    this.draft.answers = next
  }

  selectActivity(i: number): void {
    const id = this.draft.questions.activities[i].id
    const index = this.draft.activities.findIndex((a: FriendActivity) => a.id === id)
    if (index >= 0) {
      this.selected = index
    } else if (this.draft.activities.length < 12) {
      const activity: FriendActivity = { id: id, slots: ['any'], level: 2, desiredLevel: 0, frequency: 2,
        goal: this.goals()[0], longTerm: true, note: '' }
      this.draft.activities = this.draft.activities.concat([activity])
      this.selected = this.draft.activities.length - 1
    }
  }

  goals(): string[] {
    return ['享受运动', '轻松娱乐', '共同进步', '长期坚持', '互相监督', '随缘体验']
      .filter((goal: string) => this.draft.questions.tags.includes(goal))
  }

  touchActivity(): void {
    this.draft.activities = this.draft.activities.slice()
  }

  @Builder
  activity(a: FriendActivity) {
    Text(this.draft.questions.activities.find((c: FriendChoice) => c.id === a.id)?.name ?? a.id).friendNote()
    Button('移除此项').onClick(() => {
      this.selected = 0
      this.draft.activities = this.draft.activities.filter((v: FriendActivity) => v.id !== a.id)
    })
    this.flag('长期活动', a.longTerm, (v: boolean) => { a.longTerm = v })
    this.flag('时间灵活', a.slots.includes('any'), (v: boolean) => { a.slots = v ? ['any'] : []; this.touchActivity() })
    if (!a.slots.includes('any')) {
      this.chips(['周一', '周二', '周三', '周四', '周五', '周六', '周日'], (i: number) => this.day === i + 1,
        (i: number) => { this.day = i + 1 })
      this.chips(['上午', '下午', '晚上'], (i: number) => a.slots.includes(this.day + ':' + ['morning','afternoon','evening'][i]),
        (i: number) => { a.slots = toggle(a.slots, this.day + ':' + ['morning','afternoon','evening'][i]); this.touchActivity() })
      Text('已选 ' + a.slots.length + ' 个时段，请至少选择一个。').friendNote()
    }
    Text('自己的水平').friendNote()
    this.chips(['新手','普通','熟练'], (i: number) => a.level === i + 1, (i: number) => { a.level = i + 1; this.touchActivity() })
    Text('期待对方').friendNote()
    this.chips(['不限','新手','普通','熟练'], (i: number) => a.desiredLevel === i, (i: number) => { a.desiredLevel = i; this.touchActivity() })
    this.chips(['偶尔','每周','经常'], (i: number) => a.frequency === i + 1, (i: number) => { a.frequency = i + 1; this.touchActivity() })
    this.chips(this.goals(), (i: number) => a.goal === this.goals()[i], (i: number) => { a.goal = this.goals()[i]; this.touchActivity() })
    TextArea({ text: a.note ?? '', placeholder: '补充说明 · 审核后展示' }).maxLength(200).onChange((v: string) => { a.note = v })
  }

  build() {
    Column({ space: 12 }) {
      Text(titles[this.draft.action]).fontSize(20).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
      if (this.draft.action === 'profile') {
        this.card()
      } else if (this.draft.action === 'register') {
        this.registration()
      } else if (this.draft.action === 'answers') {
        Text('再次点选可跳过，答案不会在交友卡上展示。').friendNote()
        ForEach(this.draft.questions.items, (q: FriendQuestion) => {
          Text(q.text).friendNote()
          this.chips(q.options, (i: number) => this.draft.answers[q.id] === i, (i: number) => this.answer(q, i))
        }, (q: FriendQuestion) => q.id)
      } else if (this.draft.action === 'activities') {
        Text('选择活动后编辑 · 最多 12 项').friendNote()
        this.chips(this.draft.questions.activities.map((c: FriendChoice) => c.name),
          (i: number) => this.draft.activities.some((a: FriendActivity) => a.id === this.draft.questions.activities[i].id),
          (i: number) => this.selectActivity(i))
        if (this.draft.activities[this.selected]) {
          this.activity(this.draft.activities[this.selected])
        }
      } else {
        Text(warnings[this.draft.action]).friendNote()
        this.flag('我已了解并确认', this.draft.confirmed, (v: boolean) => { this.draft.confirmed = v })
      }
      Button(this.draft.action === 'register' ? '确认报名' : warnings[this.draft.action] ? titles[this.draft.action] : '保存')
        .width('100%').backgroundColor($r('app.color.teal'))
        .enabled(this.draft.action === 'register' ? this.draft.display && !this.draft.missing() :
          !warnings[this.draft.action] || this.draft.confirmed)
        .onClick(() => this.send(this.draft))
      Button('返回').onClick(() => this.cancel())
    }.width('100%').padding(16).backgroundColor($r('app.color.paper')).borderRadius(18).alignItems(HorizontalAlign.Start)
  }
}
