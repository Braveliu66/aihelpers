import { Session } from './Session'
import { EventPrefs, EventGoal, kinds, benefits, options } from './EventData'
import { eventPreferences, loadEventCard } from './EventService'

@Component
export struct EventSettings {
  @ObjectLink s: Session
  @State prefs: EventPrefs = new EventPrefs()

  aboutToAppear(): void {
    this.prefs = eventPreferences(this.s)
  }

  save(): void {
    if (!this.s.account || this.s.demo || !this.s.signedIn) return
    if (this.prefs.goals.some((g: EventGoal) => !g.unit.trim() || !Number.isFinite(Number(g.amount)) || Number(g.amount) <= 0)) {
      this.s.notify('请输入正数和单位')
      return
    }
    if (!this.s.saveLocal('event-preferences', JSON.stringify(this.prefs))) {
      this.s.notify('本机保存失败，请重试')
      return
    }
    this.s.replace('event-preferences', [JSON.stringify(this.prefs)])
    loadEventCard(this.s)
    this.s.nav.pop()
  }

  toggle(type: string, enabled: boolean): void {
    const goals = this.prefs.goals.filter((g: EventGoal) => g.type !== type)
    if (enabled) goals.push({ type: type, amount: '', unit: type === 'culture' ? '次' : type === 'volunteer' ? '小时' : '学分' })
    this.prefs.goals = goals
  }

  @Builder
  chip(label: string, selected: boolean, run: () => void) {
    Button(label).height(35).fontSize(14).margin(3).fontColor(selected ? Color.White : $r('app.color.teal'))
      .backgroundColor(selected ? '#005E70' : $r('app.color.foam')).onClick(run)
  }

  build() {
    Column({ space: 12 }) {
      Text('我还需要').fontWeight(FontWeight.Bold)
      Text('手动填写还差的数量。只匹配相同单位，组织声明仍需核实，未核实的个人投稿不作补分依据。')
        .fontSize(14).lineHeight(21).fontColor($r('app.color.muted'))
      ForEach(Object.keys(benefits), (type: string) => {
        Row() {
          Text(benefits[type]).layoutWeight(1)
          Toggle({ type: ToggleType.Switch, isOn: this.prefs.goals.some((g: EventGoal) => g.type === type) })
            .onChange((on: boolean) => this.toggle(type, on))
        }.width('100%')
        ForEach(this.prefs.goals.filter((g: EventGoal) => g.type === type), (goal: EventGoal) => {
          Row({ space: 8 }) {
            TextInput({ text: goal.amount, placeholder: '还差' }).maxLength(12).layoutWeight(1)
              .onChange((v: string) => goal.amount = v.trim())
            TextInput({ text: goal.unit, placeholder: '单位' }).maxLength(12).layoutWeight(1)
              .onChange((v: string) => goal.unit = v.trim())
          }
        }, (g: EventGoal) => g.type)
      })
      Text('感兴趣的活动').fontWeight(FontWeight.Bold)
      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(kinds.slice(1), (kind: string) => {
          this.chip(kind, this.prefs.interests.includes(kind), () => {
            const old = this.prefs.interests
            this.prefs.interests = old.includes(kind) ? old.filter((v: string) => v !== kind) : old.concat([kind])
          })
        })
      }
      Text('偏好时段').fontWeight(FontWeight.Bold)
      Flex({ wrap: FlexWrap.Wrap }) {
        ForEach(options[4], (period: string) => {
          this.chip(period, this.prefs.period === period, () => this.prefs.period = period)
        })
      }
      Text('本机授权').fontWeight(FontWeight.Bold)
      Text('默认关闭。只用当前账号已有的本机记录，不上传日程和个人目标。').fontSize(14).fontColor($r('app.color.muted'))
      Row() {
        Text('叠加课表和考试，检查冲突').layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: !!this.prefs.school }).enabled(this.s.school || !!this.prefs.school)
          .onChange((v: boolean) => this.prefs.school = v)
      }.width('100%')
      if (!this.s.school) {
        Text('教务登录后可用课表和考试安排。').fontSize(14).fontColor($r('app.color.muted'))
      }
      Row() {
        Text('检查已排时间的待办').layoutWeight(1)
        Toggle({ type: ToggleType.Switch, isOn: this.prefs.tasks }).onChange((v: boolean) => this.prefs.tasks = v)
      }.width('100%')
      Button('保存偏好').backgroundColor('#005E70').width('100%').onClick(() => this.save())
    }.width('100%').padding(16).alignItems(HorizontalAlign.Start).backgroundColor($r('app.color.paper')).borderRadius(20)
  }
}
