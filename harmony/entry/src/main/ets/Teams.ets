import { util } from '@kit.ArkTS'
import { Session, icon } from './Session'
import { Account } from './Account'
import { usage } from './StatsUsage'
import { forgetTeamAlerts } from './InboxService'
import { ProfileAvatar } from './ProfileAvatar'
import { TeamForm } from './TeamForm'
import { TeamLive, appLive } from './TeamLive'
import { TeamCommand, TeamData, TeamDetail, TeamFilter, TeamInfo, TeamList, TeamMember, TeamName, TeamPost,
  TeamRow, TeamSetup, TeamApplication, mergePosts, teamError, teamLabels, teamMessage, teamNow, teamStatus,
  teamTime, teamTitle } from './TeamData'

const types: string[] = ['全部'].concat(Object.keys(teamLabels))
const states: Record<string,string> = { 'pending':'待审批', 'waiting':'候补', 'accepted':'已通过',
  'rejected':'未通过', 'withdrawn':'已撤回', 'expired':'已截止' }
const tabs: string[] = ['留言板','群聊','成员','审批']
const views: string[] = ['board','chat','members','requests']

@Extend(Text)
function teamHint() {
  .fontSize(14).lineHeight(21).fontColor($r('app.color.muted'))
}

@Extend(Text)
function teamHeading() {
  .fontSize(18).lineHeight(26).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
}

@Component
export struct Teams {
  @ObjectLink s: Session
  param: string = ''
  private owner?: Account
  @StorageProp('appForeground') @Watch('visibilityChanged') foreground: boolean = true
  private live: TeamLive = appLive
  private quietRead: number = -1
  @State present: boolean = false
  private clock: number = -1
  private searchTimer: number = -1
  private revision: number = 0
  private from: string = '大厅'
  private stamp: number = 0
  private teamId: string = ''
  private requestOffset: number = 0
  private pageSize: number = 0
  private nonce: string = ''
  private body: string = ''
  private scroll: Scroller = new Scroller()
  @State now: number = teamNow()
  @State page: string = '大厅'
  @State busy: boolean = false
  @State sending: boolean = false
  @State issue: string = ''
  @State filter: TeamFilter = new TeamFilter()
  @State refine: boolean = false
  @State setup?: TeamSetup = undefined
  @State list?: TeamList = undefined
  @State mineTab: number = 0
  @State history: boolean = false
  @State detail?: TeamDetail = undefined
  @State tab: number = 0
  @State apply: boolean = false
  @State role: string = ''
  @State experience: string = '第一次参加'
  @State note: string = ''
  @State consent: boolean = false
  @State text: string = ''
  @State quote?: TeamPost = undefined
  @State pin: boolean = false
  @State report?: TeamCommand = undefined
  @State reason: string = ''

  private active(): boolean {
    return this.present && !!this.owner && this.s.account === this.owner && this.s.signedIn && !this.s.demo && this.owner.expiresAt > teamNow()
  }

  private shown(): void {
    usage.page('临时组队')
    this.owner = this.s.account
    this.present = true
    this.now = teamNow()
    if (!this.active()) return
    this.open(this.param ? '队伍详情' : '大厅', this.param)
    clearInterval(this.clock)
    this.clock = setInterval(() => this.tick(teamNow()), 1000)
  }

  private tick(now: number): void {
    this.now = now
    if (!this.active()) { this.hidden(); return }
    if (!this.foreground || this.editing() || ['HTTP 401','HTTP 403','HTTP 404'].includes(this.issue)) {
      this.live.dirty = false
      return
    }
    if (this.sending || this.busy || this.quietRead === this.revision) return
    if (this.live.dirty && !this.issue) {
      this.live.dirty = false
      this.load(false,true)
      return
    }
    if (this.page !== '队伍详情') return
    if (this.detail && this.detail.team.finish + 604800 <= now) { this.open('大厅'); return }
    const retry = ['Network unavailable','HTTP 408','HTTP 429','HTTP 500','HTTP 502','HTTP 503','HTTP 504'].includes(this.issue)
    if (now >= this.stamp + 15 && (retry || (!this.issue && this.detail))) {
      this.live.dirty = false
      this.load(false,true)
    }
  }

  private visibilityChanged(): void {
    if (!this.foreground) {
      this.live.dirty = false
      if (!this.sending) {
        this.revision++
        this.busy = false
        clearTimeout(this.searchTimer)
      }
      if (this.page === '队伍详情') {
        this.detail = undefined
        this.clearDraft()
      }
    } else if (this.active() && !this.editing() && !this.sending &&
      !['HTTP 401','HTTP 403','HTTP 404'].includes(this.issue)) {
      this.load(false,true)
    }
  }

  private canEdit(t: TeamRow): boolean {
    return t.leader && (!t.byline?.orgId || !!t.byline.orgVerified)
  }

  private bylineText(name: TeamName): string {
    return name.nickname + (name.orgVerified ? ' · 认证组织' : name.orgId ? ' · 发布时已认证' : '')
  }

  private hidden(): void {
    this.live.dirty = false
    this.present = false
    this.owner = undefined
    this.revision++
    clearInterval(this.clock)
    clearTimeout(this.searchTimer)
    this.setup = undefined
    this.list = undefined
    this.detail = undefined
    this.busy = false
    this.sending = false
    this.clearDraft()
  }

  aboutToDisappear(): void { this.hidden() }

  private clearDraft(): void {
    this.apply = false
    this.consent = false
    this.role = ''
    this.experience = '第一次参加'
    this.note = ''
    this.text = ''
    this.body = ''
    this.nonce = ''
    this.quote = undefined
    this.pin = false
    this.report = undefined
    this.reason = ''
  }

  private editing(): boolean { return this.page === '发起组队' || this.page === '修改招募' }

  private open(page: string, id: string = ''): void {
    if (this.sending) return
    if (page === '队伍详情' && !this.editing() && this.page !== '队伍详情') this.from = this.page
    this.revision++
    clearTimeout(this.searchTimer)
    this.page = page
    this.teamId = id
    this.busy = false
    this.issue = ''
    this.tab = 0
    this.requestOffset = 0
    this.list = undefined
    if (page !== '修改招募') this.detail = undefined
    this.clearDraft()
    if (this.setup || this.detail) this.scroll.scrollEdge(Edge.Top)
    if (!this.editing() || !this.setup) this.load()
  }

  private back(): boolean {
    if (this.sending) return true
    if (this.report) this.report = undefined
    else if (this.apply) this.apply = false
    else if (this.page === '修改招募') this.open('队伍详情',this.teamId)
    else if (this.page === '队伍详情') this.open(this.from)
    else if (this.page !== '大厅') this.open('大厅')
    else return false
    return true
  }

  private failed(reason: string): void {
    this.issue = reason
    if (['HTTP 401','HTTP 403','HTTP 404'].includes(reason)) this.live.dirty = false
    if (this.page === '队伍详情') {
      this.detail = undefined
      this.stamp = teamNow()
    }
    if (reason === 'HTTP 403' || reason === 'HTTP 404') forgetTeamAlerts(this.s, reason === 'HTTP 404' ? this.teamId : '')
    if (['HTTP 401','HTTP 403','HTTP 404','HTTP 409'].includes(reason)) {
      this.setup = undefined
      this.list = undefined
      this.detail = undefined
      this.clearDraft()
      if (this.editing()) this.page = this.teamId ? '队伍详情' : '大厅'
    }
  }

  private async load(append: boolean = false, quiet: boolean = false): Promise<void> {
    if (!this.foreground || !this.active() || this.sending) return
    const rev = ++this.revision
    const current = (): boolean => this.active() && rev === this.revision
    const data = new TeamData(this.s,current)
    if (!quiet) this.busy = true
    else this.quietRead = rev
    this.issue = ''
    try {
      if (this.page === '队伍详情') {
        this.stamp = Number.POSITIVE_INFINITY
        const old = this.detail
        const before = append ? old?.posts[0]?.seq ?? 0 : 0
        // 补读时多读一条旧消息。退队后重新加入时，服务不会返回上次入队的群聊。
        const last = quiet && this.tab < 2 && old?.posts?.length ? old.posts[old.posts.length - 1].seq : 0
        let after = Math.max(0,last - 1)
        let packet = await data.detail(this.teamId, views[this.tab], this.requestOffset, before, after)
        if (!current()) return
        if (last === 1 && this.tab === 1 && packet.posts[0]?.seq !== last) this.clearDraft()
        if (after && old) {
          let posts = old.posts
          while (packet.team.joined && packet.team.leader === old.team.leader) {
            if (packet.posts[0]?.seq !== after + 1) {
              this.clearDraft()
              packet = await data.detail(this.teamId, views[this.tab])
              if (!current()) return
              break
            }
            posts = mergePosts(posts, packet.posts)
            if (!packet.more) {
              packet.posts = posts
              packet.more = old.more
              break
            }
            const next = posts[posts.length - 1].seq - 1
            if (next <= after) throw new Error('Network unavailable')
            after = next
            packet = await data.detail(this.teamId, views[this.tab], 0, 0, after)
            if (!current()) return
          }
        }
        const t = packet.team
        if (!t.joined || (old && old.team.leader !== t.leader)) {
          if (old?.team.joined || this.tab || this.text || this.pin || this.quote || t.requested) this.clearDraft()
          this.tab = 0
          if (t.joined) {
            this.detail = undefined
            await this.load()
            return
          }
        } else if (append && old) {
          packet.posts = mergePosts(old.posts,packet.posts)
        }
        if (this.tab === 3 && this.requestOffset && this.requestOffset >= t.waiting) {
          this.requestOffset = 0
          await this.load()
          return
        }
        if ((t.joined && this.apply) || (!t.leader && this.pin)) this.clearDraft()
        if (!t.leader && this.tab === 3) { this.changeTab(0); return }
        this.detail = packet
        this.stamp = teamNow()
        if (this.tab === 1 && t.joined && t.unread && packet.posts.length && !append && !quiet) {
          await data.send({op:'seen', id:t.id, seq:packet.posts[packet.posts.length - 1].seq})
        }
      } else if (this.editing()) {
        const setup = await data.list('teams?view=setup')
        if (current()) this.setup = setup
      } else if (this.page === '我的队伍') {
        const mine = await data.list('teams?view=mine')
        if (current()) this.list = mine
      } else {
        const offset = append ? this.pageSize : 0
        const packet = await data.list(this.filter.path(offset,teamNow()))
        if (!current()) return
        if (quiet && this.list && this.pageSize > packet.items.length && packet.more) {
          this.list.mine = packet.mine
          this.setup = {templates:packet.templates, colleges:packet.colleges, organizations:packet.organizations}
          return
        }
        this.pageSize = offset + packet.items.length
        if (append && this.list) {
          const ids = new Set(this.list.items.map((t: TeamRow) => t.id))
          this.list.items = this.list.items.concat(packet.items.filter((t: TeamRow) => !ids.has(t.id)))
          this.list.more = packet.more
        } else {
          this.setup = {templates:packet.templates, colleges:packet.colleges, organizations:packet.organizations}
          this.list = packet
        }
      }
    } catch (e) {
      if (current()) this.failed((e as Error).message)
    } finally {
      if (this.quietRead === rev) this.quietRead = -1
      if (current()) this.busy = false
    }
  }

  private async send(command: TeamCommand, task?: TeamRow, epoch: number = -1): Promise<void> {
    if (this.busy || this.sending || !this.active() || (this.page === '队伍详情' && !this.detail)) return
    const rev = ++this.revision
    const current = (): boolean => this.active() && rev === this.revision
    const data = new TeamData(this.s,current)
    this.sending = true
    this.issue = ''
    try {
      if (task) {
        const saved = await data.addTask(task,epoch,util.generateRandomUUID(),teamNow())
        if (current()) this.s.notify(saved ? '已加入待办' : '已添加过，请在待办中核对时间')
        return
      }
      const result = await data.send(command)
      if (!current()) return
      this.sending = false
      this.clearDraft()
      if (command.op === 'create' || command.op === 'edit') {
        this.s.notify(result.pending ? '已提交审核' : '已发布')
        this.open('队伍详情',result.id)
      } else if (['leave','end','cancelDraft'].includes(command.op)) {
        this.open('我的队伍')
      } else {
        if (command.op === 'report') this.s.notify('举报已提交')
        this.load()
      }
    } catch (e) {
      if (current()) this.failed((e as Error).message)
    } finally {
      if (current()) this.sending = false
    }
  }

  private confirm(title: string, command: TeamCommand, task?: TeamRow): void {
    const epoch = this.s.taskEpoch
    const owner = this.owner
    this.getUIContext().showAlertDialog({message:title, primaryButton:{value:'取消',action:() => {}},
      secondaryButton:{value:'确认',action:() => {
        if (this.owner === owner && this.teamId === command.id) this.send(command,task,epoch)
      }}})
  }

  private sendText(): void {
    const op = this.tab === 1 ? 'chat' : this.pin ? 'pin' : 'board'
    const key = JSON.stringify([op,this.text.trim(),String(this.quote?.seq ?? 0)])
    if (key !== this.body) {
      this.body = key
      this.nonce = util.generateRandomUUID()
    }
    this.send(teamMessage(this.teamId,op,this.text,this.nonce,this.quote?.seq ?? 0))
  }

  private search(): void {
    this.revision++
    this.list = undefined
    this.busy = true
    clearTimeout(this.searchTimer)
    this.searchTimer = setTimeout(() => this.load(),280)
  }

  private changeTab(index: number, offset: number = 0): void {
    this.tab = index
    this.requestOffset = offset
    this.detail = undefined
    this.clearDraft()
    this.load()
  }

  @Styles
  panel() {
    .width('100%').padding(15).backgroundColor($r('app.color.paper')).borderRadius(19)
  }

  @Builder
  chip(label: string, action: () => void, selected: boolean = false) {
    Button(label).height(36).fontSize(14).margin(3).fontColor(selected ? Color.White : $r('app.color.teal'))
      .backgroundColor(selected ? '#005E70' : $r('app.color.foam')).onClick(action)
  }

  @Builder
  choices(labels: string[], index: number, select: (i: number) => void) {
    Scroll() {
      Row() {
        ForEach(labels, (v: string, i: number) => {
          this.chip(v, () => select(i), i === index)
        })
      }
    }.width('100%').scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off).align(Alignment.Start)
  }

  @Builder
  byline(name: TeamName) {
    Row({space:8}) {
      ProfileAvatar({s:this.s, version:name.avatarVersion ?? '', name:name.nickname})
      Text(this.bylineText(name)).teamHint().layoutWeight(1)
    }.width('100%')
  }

  @Builder
  card(t: TeamRow, info: TeamInfo) {
    Row() {
      Text(info.kind + ' · ' + t.count + '/' + info.capacity + ' 人').teamHint().layoutWeight(1)
      Text(teamStatus(t,this.now)).fontSize(14).fontColor($r('app.color.teal'))
    }.width('100%')
    Text(t.title || teamTitle(info)).teamHeading()
    if (t.byline) {
      this.byline(t.byline)
    } else {
      Text(t.captain).teamHint()
    }
    Text(teamTime(info.start) + ' — ' + teamTime(info.end).slice(5)).fontSize(15).fontColor($r('app.color.ink'))
    Text(info.fields.join(' · ')).teamHint()
    Text(teamTime(info.deadline) + ' 截止申请 · ' + (t.colleges.join('、') || '全校')).teamHint()
    if (t.draft && t.title) {
      Text(t.pending ? '修改待审核 · ' + teamTitle(t.draft) : '已退回 · ' + t.noteAdmin).teamHint()
    } else if (t.draft && !t.pending) {
      Text(t.noteAdmin).teamHint()
    }
  }

  @Builder
  cards(items: TeamRow[]) {
    ForEach(items, (t: TeamRow) => {
      Column({space:8}) {
        this.card(t, t.title ? t : t.draft ?? t)
        Row({space:10}) {
          Progress({value:t.count,total:t.capacity ?? t.draft?.capacity ?? 1}).layoutWeight(1).color($r('app.color.teal'))
          this.chip(t.waiting ? '待审批 ' + t.waiting : t.unread ? '未读 ' + t.unread : '查看详情',
            () => this.open('队伍详情',t.id),true)
        }.width('100%')
      }.panel().alignItems(HorizontalAlign.Start)
    })
  }

  @Builder
  filters() {
    Column({space:6}) {
      Search({value:this.filter.query,placeholder:'搜索比赛、课程、运动、目的地'}).maxLength(70)
        .onChange((v: string) => { this.filter.query = v; this.search() })
      this.choices(types,types.indexOf(this.filter.kind || '全部'), (i: number) => {
        this.filter.kind = i ? types[i] : ''
        this.search()
      })
      Row() {
        this.chip(this.refine ? '收起筛选' : '排序和筛选',() => this.refine = !this.refine)
        Blank()
        Text('仅看缺人').teamHint()
        Checkbox().select(!this.filter.full).selectedColor($r('app.color.teal')).onChange((on: boolean) => {
          if (this.filter.full === on) { this.filter.full = !on; this.search() }
        })
      }.width('100%')
      if (this.refine) {
        this.choices(['即将截止','最新发布','即将开始'],['','new','start'].indexOf(this.filter.sort),(i: number) => {
          this.filter.sort = ['','new','start'][i]
          this.search()
        })
        this.choices(['不限时间','24 小时内','3 天内','7 天内'],[0,24,72,168].indexOf(this.filter.hours),(i: number) => {
          this.filter.hours = [0,24,72,168][i]
          this.search()
        })
        this.choices(['不限学院'].concat(this.setup?.colleges ?? []),
          (this.setup?.colleges ?? []).indexOf(this.filter.college) + 1,(i: number) => {
            this.filter.college = i && this.setup ? this.setup.colleges[i-1] : ''
            this.search()
          })
      }
    }.panel()
    if (this.list) {
      if (!this.list.items.length) {
        Text('暂无符合条件的队伍，换个条件或发起一支新队伍。').teamHint()
      }
      this.cards(this.list.items)
      if (this.list.more) {
        Button('加载更多').backgroundColor('#005E70').enabled(!this.busy).onClick(() => this.load(true))
      }
    }
  }

  @Builder
  teamsByRole(rows: TeamRow[]) {
    if (!rows.length) {
      Text('这里还没有队伍，可直接发起组队。').teamHint()
    }
    this.cards(rows.filter((t: TeamRow) => t.finish > this.now))
    if (rows.some((t: TeamRow) => t.finish <= this.now)) {
      this.chip(this.history ? '收起历史队伍' : '历史队伍 · 仅保留七天', () => this.history = !this.history)
      if (this.history) {
        this.cards(rows.filter((t: TeamRow) => t.finish <= this.now && t.finish + 604800 > this.now))
      }
    }
  }

  @Builder
  mine(list: TeamList) {
    this.choices(['我发起的','我加入的','申请记录'],this.mineTab, (i: number) => this.mineTab = i)
    if (this.mineTab === 2) {
      if (!list.requests.length) {
        Text('还没有入队申请').teamHint()
      }
      ForEach(list.requests,(a: TeamApplication) => {
        Column({space:8}) {
          Text(a.title).teamHeading()
          Text((states[a.state] || a.state) + (a.reason ? ' · ' + a.reason : '')).teamHint()
          if (a.state === 'pending' || a.state === 'waiting') {
            this.chip('撤回申请', () => this.send({op:'withdraw',id:a.room,target:a.id}))
          }
        }.panel().alignItems(HorizontalAlign.Start)
      })
    } else {
      this.teamsByRole(list.items.filter((t: TeamRow) => t.leader === (this.mineTab === 0)))
    }
  }

  @Builder
  flag(label: string, target: string = '', seq: number = 0) {
    this.chip(label, () => {
      const cmd: TeamCommand = {op:'report',id:this.teamId}
      if (target) cmd.target = target
      if (seq) cmd.seq = seq
      this.report = cmd
      this.reason = ''
      this.scroll.scrollEdge(Edge.Top)
    })
  }

  @Builder
  reportForm(cmd: TeamCommand) {
    Column({space:10}) {
      Text('提交举报').teamHeading()
      Text('相关内容会一并交给管理员核实。').teamHint()
      TextArea({text:this.reason,placeholder:'请说明原因'}).height(100).maxLength(150)
        .onChange((v: string) => this.reason = v)
      Row() {
        this.chip('取消',() => this.report = undefined)
        Button('提交').backgroundColor('#005E70').enabled(!!this.reason.trim()).onClick(() => {
          cmd.reason = this.reason.trim()
          this.send(cmd)
        })
      }
    }.panel()
  }

  @Builder
  application(d: TeamDetail) {
    Column({space:10}) {
      Text('申请加入 · ' + d.team.title).teamHeading()
      Text('使用「我的」中已通过的头像和昵称。').teamHint()
      Text((d.college || '学院未核验') + ' · ' + (d.grade || '年级未核验')).teamHint()
      TextInput({text:this.role,placeholder:'角色或技能（选填）'}).maxLength(80).onChange((v: string) => this.role = v)
      this.choices(['第一次参加','有相关经验'],this.experience === '第一次参加' ? 0 : 1,
        (i: number) => this.experience = i ? '有相关经验' : '第一次参加')
      TextArea({text:this.note,placeholder:'给队长的话（选填）'}).height(80).maxLength(200).onChange((v: string) => this.note = v)
      Row() {
        Checkbox().select(this.consent).selectedColor($r('app.color.teal')).onChange((v: boolean) => this.consent = v)
        Text('同意仅向队长展示学院、年级、角色、经验和申请说明').teamHint().layoutWeight(1)
      }.width('100%')
      Row() {
        this.chip('取消',() => this.clearDraft())
        Button('提交申请').backgroundColor('#005E70').enabled(this.consent).onClick(() =>
          this.send({op:'apply',id:this.teamId,role:this.role,experience:this.experience,note:this.note,consent:this.consent}))
      }
    }.panel().alignItems(HorizontalAlign.Start)
  }

  @Builder
  controls(t: TeamRow) {
    if (t.finish <= this.now) {
      Text('只读回顾 · ' + teamTime(t.finish + 604800) + ' 后清理').teamHint()
    } else if (!t.joined) {
      Flex({wrap: FlexWrap.Wrap}) {
        if (!t.closed && t.deadline > this.now) {
          if (t.requested) {
            this.chip(t.count >= t.capacity ? '候补中 · 撤回' : '待审批 · 撤回', () =>
              this.send({op:'withdraw',id:t.id,target:t.requested}))
          } else if (t.count < t.capacity) {
            this.chip('申请加入', () => { this.apply = true; this.scroll.scrollEdge(Edge.Top) },true)
          }
        }
        this.flag('举报队伍')
      }
    } else {
      Flex({wrap: FlexWrap.Wrap}) {
        if (t.leader) {
          if (this.canEdit(t)) {
            this.chip('修改招募', () => this.open('修改招募', t.id))
          }
          if (t.draft) {
            this.chip('撤回修改', () => this.confirm(t.title ? '撤回待审修改？' : '撤回后将删除此队伍，确认撤回？',
              {op:'cancelDraft',id:t.id}))
          }
          if (t.title && !t.closed && t.deadline > this.now) {
            this.chip('停止招募', () => this.confirm('停止招募并关闭未处理申请？',{op:'stop',id:t.id}))
          }
          this.chip('解散', () => this.confirm('解散队伍并进入七天只读期？',{op:'end',id:t.id}))
        } else {
          if (t.offered) {
            this.chip('接任队长', () => this.confirm('确认接任队长？',{op:'handover',id:t.id}))
          }
          this.chip('退出队伍', () => this.confirm('退出后无法查看队内信息，确认退出？',{op:'leave',id:t.id}))
          this.flag('举报队伍')
        }
        if (t.title) {
          this.chip('加入我的安排', () => this.confirm('将「' + t.title + '」加入 ' + teamTime(t.start) + ' 的待办？',
            {op:'task',id:t.id},t))
        }
      }
    }
  }

  @Builder
  members(d: TeamDetail) {
    ForEach(d.team.members,(m: TeamMember) => {
      Column({space:6}) {
        this.byline(m)
        if (m.leader || m.confirmed) {
          Text((m.leader ? '队长 ' : '') + (m.confirmed ? '已确认公告' : '')).teamHint()
        }
        if (d.team.finish > this.now && m.id !== d.me) {
          Flex({wrap:FlexWrap.Wrap}) {
            if (d.team.leader) {
              this.chip('转让队长',() => this.confirm('邀请 ' + m.nickname + ' 接任队长？',{op:'transfer',id:this.teamId,target:m.id}))
              this.chip('移除',() => this.confirm('移除 ' + m.nickname + '？',{op:'remove',id:this.teamId,target:m.id}))
            }
            this.flag('举报',m.id)
          }
        }
      }.panel().alignItems(HorizontalAlign.Start)
    })
  }

  @Builder
  approvals(t: TeamRow) {
    if (!t.waiting || t.deadline <= this.now) {
      Text('暂无待审批申请').teamHint()
    } else {
      if (t.waiting > 20) {
        Row() {
          if (this.requestOffset > 0) {
            this.chip('上一页',() => this.changeTab(3,this.requestOffset - 20))
          }
          Text('第 ' + (this.requestOffset / 20 + 1) + ' 页 · 共 ' + t.waiting + ' 人').teamHint()
          if (this.requestOffset + 20 < t.waiting) {
            this.chip('下一页',() => this.changeTab(3,this.requestOffset + 20))
          }
        }
      }
      ForEach(t.requests, (a: TeamMember) => {
        Column({space:8}) {
          this.byline(a)
          Text((a.college || '学院未核验') + ' · ' + (a.grade || '年级未核验')).teamHint()
          Text([a.role,a.experience,a.note].filter((v: string) => !!v).join(' · ')).fontColor($r('app.color.ink'))
          Row() {
            if (t.count < t.capacity) {
              this.chip('同意',() => this.send({op:'accept',id:t.id,target:a.id}),true)
            } else {
              Text('满员候补中').teamHint()
            }
            this.chip('拒绝',() => this.reject(t.id,a))
            this.flag('举报',a.id)
          }
        }.panel().alignItems(HorizontalAlign.Start)
      })
    }
  }

  private reject(id: string, a: TeamMember): void {
    this.getUIContext().getPromptAction().showActionMenu({
      title:'拒绝 ' + a.nickname + ' 的申请',
      buttons:[{text:'分工不符',color:'#005E70'},{text:'时间不合适',color:'#005E70'},{text:'暂不合适',color:'#005E70'}]
    }).then((r) => {
      if (this.active() && this.teamId === id && this.tab === 3 && r.index >= 0 && r.index < 3) {
        this.send({op:'reject',id:id,target:a.id,reason:['分工不符','时间不合适','暂不合适'][r.index]})
      }
    }).catch(() => {})
  }

  @Builder
  announcement(pin: TeamPost, t: TeamRow) {
    Column({space:6}) {
      Text('置顶公告').teamHeading()
      Text(pin.body).fontColor($r('app.color.ink'))
      Text('已确认 ' + t.members.filter((m: TeamMember) => m.confirmed).length + '/' + t.members.length).teamHint()
      if (t.finish > this.now) {
        Row() {
          if (!t.confirmed) {
            this.chip('我知道了',() => this.send({op:'confirm',id:t.id,seq:pin.seq}),true)
          }
          this.flag('举报','',pin.seq)
        }
      }
    }.panel().alignItems(HorizontalAlign.Start)
  }

  @Builder
  conversation(d: TeamDetail) {
    if (this.tab === 1) {
      Text('只能看到本次入队后的消息').teamHint()
      if (d.team.finish > this.now) {
        this.chip(d.team.muted ? '恢复群聊提醒' : '群聊免打扰',() => this.send({op:'mute',id:this.teamId}))
      }
    } else {
      Text('分工和集合安排留在这里，新成员也能回看。').teamHint()
    }
    if (d.more) {
      this.chip('更早的内容',() => this.load(true))
    }
    ForEach(d.posts, (p: TeamPost) => {
      Column({space:6}) {
        if (p.byline) {
          this.byline(p.byline)
        } else {
          Text(p.name).teamHint()
        }
        Text(teamTime(p.created)).teamHint()
        if (p.reply) {
          Text('引用 · ' + (d.posts.find((q: TeamPost) => q.seq === p.reply)?.body.slice(0,48) || '较早的内容')).teamHint()
        }
        Text(p.body).fontColor($r('app.color.ink')).padding(12).borderRadius(14)
          .backgroundColor(p.own ? $r('app.color.foam') : $r('app.color.canvas'))
        if (d.team.finish > this.now) {
          Row() {
            this.chip('回复',() => { this.pin = false; this.quote = p; this.scroll.scrollEdge(Edge.Bottom) })
            if (!p.own) {
              this.flag('举报','',p.seq)
            }
          }
        }
      }.panel().alignItems(p.own ? HorizontalAlign.End : HorizontalAlign.Start)
    })
    if (d.team.finish > this.now) {
      Column({space:8}) {
        if (this.quote) {
          this.chip('取消引用 · ' + this.quote.body.slice(0,24),() => this.quote = undefined)
        }
        if (this.tab === 0 && d.team.leader) {
          Row() {
            Checkbox().select(this.pin).selectedColor($r('app.color.teal')).onChange((v: boolean) => {
              this.pin = v
              if (v) this.quote = undefined
            })
            Text('发布为置顶公告，重新收集确认').teamHint()
          }
        }
        TextArea({text:this.text,placeholder:this.tab === 1 ? '发消息' : '写留言'}).maxLength(1200)
          .height(88).onChange((v: string) => this.text = v)
        Button('发送').backgroundColor('#005E70').enabled(!!this.text.trim()).onClick(() => this.sendText())
      }.panel().alignItems(HorizontalAlign.Start)
    }
  }

  @Builder
  room(d: TeamDetail) {
    if (this.report) {
      this.reportForm(this.report)
    } else if (this.apply && !d.team.joined) {
      this.application(d)
    } else {
      Column({space:8}) {
        this.card(d.team,d.team.title ? d.team : d.team.draft ?? d.team)
        if (d.team.note || (!d.team.title && d.team.draft?.note)) {
          Text(d.team.note || d.team.draft?.note).fontColor($r('app.color.ink'))
        }
        this.controls(d.team)
      }.panel().alignItems(HorizontalAlign.Start)
      if (d.team.joined) {
        this.choices([tabs[0],tabs[1] + (d.team.unread ? ' ' + d.team.unread : ''),tabs[2],
          tabs[3] + (d.team.waiting ? ' ' + d.team.waiting : '')].slice(0,d.team.leader && d.team.finish > this.now ? 4 : 3),
          this.tab, (i: number) => { if (i !== this.tab) this.changeTab(i) })
        if (d.pin) {
          this.announcement(d.pin,d.team)
        }
        if (this.tab === 3 && d.team.leader && d.team.finish > this.now) {
          this.approvals(d.team)
        } else if (this.tab === 2) {
          this.members(d)
        } else if (this.tab < 2) {
          this.conversation(d)
        }
      }
    }
  }

  @Builder
  header() {
    Row({space:10}) {
      Image($r('app.media.mint_chevron_left')).width(40).height(40).padding(9).borderRadius(20)
        .backgroundColor($r('app.color.paper')).accessibilityText('返回').onClick(() => { if (!this.back()) this.s.nav.pop() })
      Text(this.page === '大厅' ? '临时组队' : this.page).teamHeading().layoutWeight(1)
      if (this.page === '大厅' && this.setup) {
        this.chip('我的队伍', () => this.open('我的队伍'))
      }
      if (this.active() && (!this.editing() || !this.setup)) {
        Text('刷新').fontSize(15).fontColor($r('app.color.teal')).padding(6)
          .enabled(!this.sending && !this.busy).onClick(() => this.load())
      }
    }.height(56).width('100%')
  }

  build() {
    NavDestination() {
      Column({space:8}) {
        this.header()
        if (!this.active() || this.issue === 'HTTP 403' || this.issue === 'HTTP 401') {
          Column({space:14}) {
            Image(icon('临时组队')).width(68).height(68).padding(18).backgroundColor($r('app.color.foam')).borderRadius(34)
            Text(this.active() ? teamError(this.issue,false) : '教务登录或绑定后，可浏览招募、发起组队和申请加入。').teamHint()
            Button('教务处登录').backgroundColor('#005E70').onClick(() => this.s.open('教务处登录'))
            if (!this.s.signedIn) {
              this.chip('账号登录',() => this.s.open('账号登录'))
            }
          }.layoutWeight(1).width('100%').justifyContent(FlexAlign.Center)
        } else {
          if (this.busy || this.sending) {
            Progress({value:0,type:ProgressType.Linear}).width('100%').height(3).style({enableScanEffect:true})
          }
          if (this.issue) {
            Text(teamError(this.issue,!!this.teamId)).teamHint()
          }
          if ((this.page === '大厅' || this.page === '我的队伍') && this.setup) {
            Button('＋  发起组队').width('100%').backgroundColor('#005E70').enabled(!this.sending)
              .onClick(() => this.open('发起组队'))
          }
          Scroll(this.scroll) {
            Column({space:12}) {
              if (this.page === '大厅' && this.setup) {
                if (this.list?.mine?.waiting || this.list?.mine?.unread) {
                  Text('待审批 ' + this.list?.mine?.waiting + ' · 未读 ' + this.list?.mine?.unread + '  ›')
                    .fontColor($r('app.color.teal')).onClick(() => this.open('我的队伍'))
                }
                this.filters()
              } else if (this.page === '我的队伍' && this.list) {
                this.mine(this.list)
              } else if (this.editing() && this.setup) {
                TeamForm({setup:this.setup,row:this.detail?.team,submit:(cmd: TeamCommand) => this.send(cmd)})
              } else if (this.page === '队伍详情' && this.detail) {
                this.room(this.detail)
              }
            }.width('100%').padding({top:4,bottom:36}).enabled(!this.sending)
          }.width('100%').layoutWeight(1).align(Alignment.Top).scrollBar(BarState.Off)
        }
      }.width('100%').height('100%').constraintSize({maxWidth:660}).padding({left:14,right:14})
    }.hideTitleBar(true).backgroundColor($r('app.color.canvas')).onShown(() => this.shown())
      .onHidden(() => this.hidden()).onBackPressed(() => this.back())
  }
}
