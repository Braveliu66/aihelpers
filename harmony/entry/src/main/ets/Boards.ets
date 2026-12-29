import { Session } from './Session'
import { RemotePhoto } from './RemotePhoto'
import { ProfileAvatar } from './ProfileAvatar'
import { Publisher, PublisherChoice } from './Publisher'
import { Account } from './Account'
import { pickJpeg } from './BoardPhoto'
import { BoardCall, BoardDraft, BoardFilter, BoardPost, Comment, boardPage, detailPost, postPath } from './BoardData'

interface Published {
  state: string
}

interface BoardCollege {
  id: string
  name: string
}

interface BoardProfile {
  colleges: BoardCollege[]
  orgs: Publisher[]
}

@Extend(Text)
function boardHint() {
  .fontSize(13).lineHeight(20).fontColor($r('app.color.muted'))
}

@Extend(Text)
function boardTitle() {
  .fontSize(17).lineHeight(24).fontColor($r('app.color.ink')).fontWeight(FontWeight.Bold)
}

@Component
export struct Boards {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  @State form: BoardFilter = new BoardFilter()
  @State items: BoardPost[] = []
  @State more: boolean = false
  @State loading: boolean = false
  @State issue: string = ''
  @State expanded: boolean = false
  @State draft: BoardDraft = new BoardDraft('好物')
  @State colleges: BoardCollege[] = []
  @State orgs: Publisher[] = []
  @State writing: boolean = false
  @State mode: string = ''
  @State target: string = ''
  @State note: string = ''
  private owner: Account | undefined = undefined
  private detail: boolean = false
  private experience: boolean = false
  private generation: number = 0
  private pageOffset: number = 0
  private applied: string = ''

  aboutToAppear(): void {
    this.owner = this.s.account
    this.detail = this.page === '好物详情' || this.page === '经验详情'
    this.experience = this.page === '经验分享' || this.page === '经验详情'
    this.form = new BoardFilter(this.experience ? '看经验' : '好物')
    this.load()
  }

  aboutToDisappear(): void {
    this.owner = undefined
    this.generation++
  }

  async load(append: boolean = false): Promise<void> {
    const owner = this.s.account
    if (!owner || this.s.demo || !this.s.signedIn) return
    const seq = ++this.generation
    this.issue = ''
    this.loading = true
    if (!append) {
      this.items = []
      this.pageOffset = 0
      this.more = false
    }
    try {
      if (!append) {
        this.applied = this.detail ? postPath(this.experience, this.param) : this.form.path(0)
        this.expanded = false
      }
      const path = append ? this.applied.replace('offset=0', 'offset=' + this.pageOffset) : this.applied
      const saved = !append ? this.s.cache.preview(path) : ''
      if (saved) {
        try {
          this.items = this.detail ? [detailPost(saved, this.experience, this.param)] :
            boardPage(saved, this.experience, [], 0).items
        } catch { this.items = [] }
      }
      const raw = await this.s.api(path)
      if (owner !== this.s.account || this.generation !== seq || this.s.demo) return
      if (this.detail) {
        this.items = [detailPost(raw, this.experience, this.param)]
      } else {
        const result = boardPage(raw, this.experience, append ? this.items : [], this.pageOffset)
        this.items = result.items
        this.more = result.more
        this.pageOffset = result.offset
      }
    } catch (error) {
      if (owner !== this.s.account || this.generation !== seq) return
      if (!append) this.items = []
      this.issue = (error as Error).message || 'Unavailable'
      if (this.issue === 'HTTP 401' || this.issue === 'HTTP 403' || this.issue === 'HTTP 404') {
        this.items = []
        this.more = false
      }
    } finally {
      if (seq === this.generation) this.loading = false
    }
  }

  current(): boolean {
    return !!this.owner && this.owner === this.s.account && this.s.signedIn && !this.s.demo
  }

  begin(mode: string, target: string = ''): void {
    if (!this.current() || this.writing || this.loading) return
    this.mode = mode
    this.target = target
    this.note = ''
    this.draft = new BoardDraft(this.form.tab, mode === 'edit' ? this.items[0] : undefined)
    if (mode === 'new' && this.experience) this.loadColleges()
    if (mode === 'like' || mode === 'favorite' || mode === 'solve') this.commit()
  }

  async loadColleges(): Promise<void> {
    const seq = this.generation
    this.orgs = []
    this.colleges = []
    try {
      const data = JSON.parse(await this.s.api('experiences/me')) as BoardProfile
      if (this.current() && seq === this.generation) {
        this.colleges = data.colleges ?? []
        this.orgs = data.orgs ?? []
      }
    } catch {
      if (this.current() && seq === this.generation) this.s.notify('未能读取学院和组织，当前仅可用个人身份投全校稿件')
    }
  }

  async addPhoto(): Promise<void> {
    if (!this.current() || this.writing || this.draft.photos.length >= 9) return
    this.writing = true
    try {
      const jpeg = await pickJpeg()
      if (this.current() && jpeg) this.draft.photos = this.draft.photos.concat([jpeg])
    } catch {
      if (this.current()) this.s.notify('无法处理图片，请重新选择')
    } finally {
      this.writing = false
    }
  }

  async commit(): Promise<void> {
    if (!this.current() || this.writing || this.loading || !this.mode) return
    const mode = this.mode
    const publish = mode === 'new' || mode === 'edit'
    if (mode === 'like' || mode === 'favorite' || mode === 'solve') this.mode = ''
    let call: BoardCall
    try {
      call = publish ? this.draft.publish() : this.items[0].action(mode, this.note, this.target)
    } catch (e) {
      const msg = (e as Error).message
      this.s.notify(msg === 'Price' ? '价格最多 7 位整数、2 位小数' : msg)
      return
    }
    this.writing = true
    const seq = this.generation
    try {
      const reply = await this.s.api(call.path, call.method, call.body)
      if (!this.current() || seq !== this.generation) return
      const direct = publish && this.experience && this.draft.orgId &&
        (JSON.parse(reply) as Published).state === 'published'
      this.mode = ''
      this.note = ''
      this.draft = new BoardDraft(this.form.tab)
      if (mode === 'withdraw') {
        this.s.notify(this.experience ? '帖子已撤下' : '分享已删除')
        this.items = []
        this.s.nav.pop()
        return
      }
      if (publish) {
        this.s.notify(direct ? '已用组织身份发布' : this.experience ? '已送审，可在我的发帖与审核查看' : '分享已保存')
        if (!this.detail) this.form.mine = this.experience ? '我的发帖与审核' : '我的分享'
      } else if (mode === 'report') {
        this.s.notify('已提交举报')
        return
      } else if (mode === 'reply') this.s.notify('已发送')
      await this.load()
    } catch (e) {
      if (!this.current() || seq !== this.generation) return
      const error = (e as Error).message
      if (error === 'HTTP 403' && publish && this.draft.orgId && mode === 'new') {
        this.s.notify('组织发布权限已变化，请重新选择身份后再提交')
        return
      }
      if (error === 'HTTP 401' || error === 'HTTP 403' || error === 'HTTP 404') {
        this.issue = error
        this.items = []
        this.mode = ''
        this.note = ''
        this.draft = new BoardDraft(this.form.tab)
      }
      this.s.notify(error === 'HTTP 409' ? '审核或版本已变化，请刷新后重试' :
        error === 'HTTP 400' ? '内容无效，请检查后重试' : error.startsWith('HTTP 4') ? '内容或权限已变化' :
          '提交结果未确认，请刷新核对后再试')
    } finally {
      this.writing = false
    }
  }

  selected(group: string, name: string): boolean {
    switch (group) {
      case 'draft': return this.draft.categories.includes(name)
      case 'tabs': return name === (this.form.mine ? '我的' : this.form.tab)
      case 'mine': return this.form.mine === name
      case 'scope': return this.form.scope === name
      case 'order': return this.form.order === name
      case 'period': return this.form.period === name
      case 'price': return this.form.price === name
      case 'status': return this.form.status === name
      default: return this.form.categories.includes(name)
    }
  }

  pick(group: string, name: string): void {
    switch (group) {
      case 'draft':
        this.draft.categories = this.draft.categories.includes(name) ?
          this.draft.categories.filter((v: string) => v !== name) : this.experience ? this.draft.categories.concat([name]) : [name]
        break
      case 'tabs':
        this.form = new BoardFilter(name === '我的' ? this.form.tab : name)
        if (name === '我的') this.form.mine = this.experience ? '我的发帖与审核' : '我的分享'
        this.load()
        break
      case 'mine': this.form.mine = name; this.load(); break
      case 'scope': this.form.scope = name; break
      case 'order': this.form.order = name; break
      case 'period': this.form.period = name; break
      case 'price': this.form.price = name; break
      case 'status': this.form.status = name; break
      default:
        this.form.categories = this.form.categories.includes(name) ?
          this.form.categories.filter((v: string) => v !== name) : this.experience ? this.form.categories.concat([name]) : [name]
    }
  }

  @Styles
  panel() {
    .width('100%').padding(15).backgroundColor($r('app.color.paper')).borderRadius(20)
  }

  @Builder
  choices(group: string, values: string[]) {
    Scroll() {
      Row({ space: 7 }) {
        ForEach(values, (name: string) => {
          Button(name).fontSize(14).height(36).padding({ left: 14, right: 14 })
            .backgroundColor(this.selected(group, name) ? '#005E70' : $r('app.color.paper'))
            .fontColor(this.selected(group, name) ? Color.White : $r('app.color.ink'))
            .onClick(() => this.pick(group, name))
        }, (name: string) => group + name)
      }
    }.width('100%').align(Alignment.Start).scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
  }

  @Builder
  filters() {
    this.choices('tabs', this.experience ? ['看经验', '求助', '我的'] : ['好物', '美食', '我的'])
    if (this.form.mine) {
      this.choices('mine', this.experience ? ['我的发帖与审核', '我的回答', '我的收藏'] : ['我的分享', '我的收藏', '我的点赞'])
    } else {
      Row({ space: 8 }) {
        Search({ value: this.form.query, placeholder: this.experience ? '搜索标题或正文' : '搜索名称、位置或推荐理由' })
          .height(44).layoutWeight(1).backgroundColor($r('app.color.paper')).maxLength(this.experience ? 128 : 80)
          .onChange((text: string) => this.form.query = text).onSubmit(() => this.load()).searchButton('搜索')
        Image($r('app.media.mint_sliders_horizontal')).width(42).height(42).padding(10).borderRadius(21)
          .backgroundColor(this.expanded ? $r('app.color.foam') : $r('app.color.paper'))
          .accessibilityText('筛选与排序').onClick(() => this.expanded = !this.expanded)
      }.width('100%')
      if (this.expanded) {
        Text(this.experience ? '分类 · 可多选' : '分类').boardHint().width('100%')
        this.choices('categories', this.form.options())
        if (this.experience) {
          this.choices('scope', ['全部范围', '全校帖', '学院帖'])
          if (this.form.tab === '求助') {
            this.choices('status', ['全部状态', '待解决', '已解决'])
          } else {
            this.choices('order', ['最新分享', '最多点赞', '最多收藏'])
          }
        } else {
          this.choices('order', ['最新分享', '最多点赞', '最多收藏', '价格从低到高', '价格从高到低'])
          this.choices('period', ['全部时间', '最近一个月', '最近三个月', '最近一年'])
          if (this.form.tab === '美食') {
            this.choices('price', ['不限价格类型', '单品价', '人均价'])
          }
          Row({ space: 8 }) {
            TextInput({ text: this.form.low, placeholder: '最低价（元）' }).layoutWeight(1).type(InputType.NUMBER_DECIMAL)
              .backgroundColor($r('app.color.paper')).onChange((v: string) => this.form.low = v)
            TextInput({ text: this.form.high, placeholder: '最高价（元）' }).layoutWeight(1).type(InputType.NUMBER_DECIMAL)
              .backgroundColor($r('app.color.paper')).onChange((v: string) => this.form.high = v)
          }.width('100%')
          Row() {
            Checkbox().select(this.form.tried).onChange((on: boolean) => this.form.tried = on)
            Text('只看亲测').boardHint()
          }.width('100%')
        }
        Row({ space: 8 }) {
          Button('重置').layoutWeight(1).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => { this.form = new BoardFilter(this.form.tab); this.load() })
          Button('应用筛选').layoutWeight(1.4).backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.load())
        }.width('100%')
      }
    }
  }

  @Builder
  author(post: BoardPost) {
    Row({ space: 6 }) {
      ProfileAvatar({s:this.s,version:post.row.byline?.avatarVersion ?? '',name:post.author,side:24})
      Text(post.author).boardHint().layoutWeight(1).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
      if (post.row.byline?.orgId) {
        Text(post.row.byline?.orgVerified ? '认证组织' : '发布时已认证').boardHint()
      }
      if (this.detail || this.experience) {
        Text(post.date).boardHint().fontSize(12)
      }
    }.width('100%')
  }

  @Builder
  listCard(post: BoardPost) {
    Column({ space: 7 }) {
      if (!this.experience && post.photos.length) {
        RemotePhoto({ s: this.s, path: post.photos[0], photoHeight: 142 }).hitTestBehavior(HitTestMode.None)
      }
      Text(post.label).boardHint().fontColor($r('app.color.teal'))
      Text(post.title).boardTitle().maxLines(this.experience ? 3 : 2).textOverflow({ overflow: TextOverflow.Ellipsis })
      if (this.experience) {
        Text(post.body).boardHint().fontSize(15).lineHeight(22).maxLines(3).textOverflow({ overflow: TextOverflow.Ellipsis })
      } else {
        Text(post.price).boardTitle().fontColor($r('app.color.amber'))
      }
      this.author(post)
      Text(post.stats).boardHint().fontSize(12)
    }.panel().padding(this.experience ? 15 : 10).alignItems(HorizontalAlign.Start)
      .width(this.experience ? '100%' : '48.5%').margin({ bottom: 12 })
      .onClick(() => this.s.open(this.experience ? '经验详情' : '好物详情', (post.draft ? 'draft:' : '') + post.id))
  }

  @Builder
  editor() {
    Column({ space: 10 }) {
      Text((this.mode === 'edit' ? '编辑' : '发布') + (this.draft.tab === '看经验' ? '经验' : this.draft.tab)).boardTitle()
      if (this.mode === 'new') {
        PublisherChoice({s:this.s, selected:this.draft.orgId, provided:this.experience ? this.orgs : undefined,
          change:(id:string) => this.draft.orgId = id})
      } else if (this.draft.orgId) {
        Text('保留原组织署名 · ' + this.items[0].author).boardHint()
      }
      TextInput({ text: this.draft.title, placeholder: this.experience ? '标题' : '名称' })
        .maxLength(this.experience ? 120 : 80).onChange((v: string) => this.draft.title = v)
      Text(this.experience ? '分类 · 可多选' : '分类').boardHint()
      this.choices('draft', new BoardFilter(this.draft.tab).options())
      if (this.experience) {
        Text((this.draft.colleges.length ? '指定学院可见 · ' + this.draft.colleges.length + ' 个学院' : '全校可见') +
          ' · 提交后范围固定').boardHint()
        if (this.mode === 'new') {
          Scroll() {
            Row({ space: 6 }) {
              ForEach(this.colleges, (c: BoardCollege) => {
                Button(c.name).height(34).fontSize(14)
                  .backgroundColor(this.draft.colleges.includes(c.id) ? '#005E70' : $r('app.color.foam'))
                  .fontColor(this.draft.colleges.includes(c.id) ? Color.White : $r('app.color.teal'))
                  .onClick(() => {
                    this.draft.colleges = this.draft.colleges.includes(c.id) ?
                      this.draft.colleges.filter((id: string) => id !== c.id) : this.draft.colleges.concat([c.id])
                  })
              }, (c: BoardCollege) => c.id)
            }
          }.width('100%').align(Alignment.Start).scrollable(ScrollDirection.Horizontal)
        }
      } else {
        Row() {
          TextInput({ text: this.draft.price, placeholder: '价格（元）' }).type(InputType.NUMBER_DECIMAL)
            .layoutWeight(1).onChange((v: string) => this.draft.price = v)
          if (this.draft.tab === '美食') {
            Checkbox().select(this.draft.person).onChange((v: boolean) => this.draft.person = v)
            Text('人均价').boardHint()
          }
          Checkbox().select(this.draft.tried).onChange((v: boolean) => this.draft.tried = v)
          Text('亲测').boardHint()
        }.width('100%')
        if (this.draft.tab === '美食') {
          TextInput({ text: this.draft.place, placeholder: '位置（与链接至少填一项）' }).maxLength(160)
            .onChange((v: string) => this.draft.place = v)
        }
        TextInput({ text: this.draft.link, placeholder: '商品链接 · http 或 https' }).maxLength(2048)
          .onChange((v: string) => this.draft.link = v)
      }
      TextArea({ text: this.draft.body, placeholder: this.experience ? '正文' : '推荐理由（亲测必填）' })
        .height(145).maxLength(this.experience ? 20000 : 2000).onChange((v: string) => this.draft.body = v)
      Text(this.experience ? '配图可选' : '至少一张，首张作为封面').boardHint()
      ForEach(this.draft.photos, (photo: string, index: number) => {
        Row({ space: 10 }) {
          Column() {
            if (photo.length === 36) {
              RemotePhoto({ s: this.s, path: (this.experience ? 'experiences' : 'shares') + '/photos/' + photo, photoHeight: 90 })
            } else {
              Image('data:image/jpeg;base64,' + photo).width('100%').height(90).objectFit(ImageFit.Contain)
            }
          }.layoutWeight(1)
          Button('移除').fontSize(14).backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
            .onClick(() => this.draft.photos = this.draft.photos.filter((v: string, i: number) => i !== index))
        }.width('100%')
      }, (photo: string, index: number) => index + '-' + photo.length + '-' + photo.slice(-40))
      if (this.draft.photos.length < 9) {
        Button('添加配图 · ' + this.draft.photos.length + '/9').onClick(() => this.addPhoto())
          .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
      }
      this.confirm(this.experience ? (this.draft.orgId ? '直接发布' : '提交审核') : this.mode === 'edit' ? '保存修改' : '发布分享')
    }.panel().alignItems(HorizontalAlign.Start).enabled(!this.writing)
  }

  @Builder
  confirm(label: string) {
    Row({ space: 10 }) {
      Button('取消').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
        .onClick(() => this.begin(''))
      Button(this.writing ? '处理中…' : label).backgroundColor('#005E70').fontColor(Color.White)
        .onClick(() => this.commit())
    }.width('100%').enabled(!this.writing)
  }

  @Builder
  actionButton(label: string, op: string, id: string = '') {
    Button(label).fontSize(14).height(34).margin(3).backgroundColor($r('app.color.foam'))
      .fontColor($r('app.color.teal')).enabled(!this.writing && !this.loading && !this.mode).onClick(() => this.begin(op, id))
  }

  @Builder
  promptForAction(id: string) {
    if (this.target === id && (this.mode === 'report' || this.mode === 'reply')) {
      TextArea({ text: this.note, placeholder: this.mode === 'report' ? '举报原因' : '写下你的回复' })
        .height(96).maxLength(this.experience && this.mode === 'reply' ? 5000 : 500)
        .enabled(!this.writing).onChange((v: string) => this.note = v)
      this.confirm(this.mode === 'report' ? '提交举报' : '发送')
    } else if (this.target === id && (this.mode === 'withdraw' || this.mode === 'remove')) {
      Text(this.mode === 'remove' ? '确定删除这条发言？' : '确定删除整篇帖子及所有讨论？此操作无法撤销。').boardHint()
      this.confirm('确认删除')
    }
  }

  @Builder
  article(post: BoardPost) {
    Column({ space: 12 }) {
      this.author(post)
      Text(post.title).boardTitle().fontSize(22).lineHeight(30)
      Text(post.label).boardHint().fontColor($r('app.color.teal'))
      if (post.reason) {
        Text('退回原因 · ' + post.reason).boardHint().fontColor($r('app.color.amber'))
      }
      if (post.price) {
        Text(post.price).boardTitle().fontColor($r('app.color.amber'))
      }
      if (post.place) {
        Text(post.place).boardHint()
      }
      if (post.body) {
        Text(post.body).fontColor($r('app.color.ink')).fontSize(16).lineHeight(26)
      }
      ForEach(post.photos, (path: string) => {
        RemotePhoto({ s: this.s, path: path })
      }, (path: string) => path)
      if (post.link) {
        Text(post.link).boardHint().fontColor($r('app.color.teal')).copyOption(CopyOptions.LocalDevice)
      }
      if (post.publicVersion) {
        Button('查看已公开版本').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.s.open('经验详情', post.id))
      }
      Text(post.stats).boardHint()
      Flex({ wrap: FlexWrap.Wrap }) {
        if (!post.draft) {
          if (!post.help) {
            this.actionButton(post.row.liked ? '取消赞' : '点赞', 'like')
          }
          this.actionButton(post.row.favorited ? '取消收藏' : '收藏', 'favorite')
          this.actionButton(post.help ? '写回答' : '写评论', 'reply')
          if (!post.row.owned) {
            this.actionButton('举报', 'report')
          } else if (post.help) {
            this.actionButton(post.row.solved ? '重新打开问题' : '标记已解决', 'solve')
          }
        }
        if (post.editable) {
          this.actionButton('编辑', 'edit')
        }
        if (post.row.owned) {
          this.actionButton(this.experience ? '撤下' : '删除', 'withdraw')
        }
      }.width('100%')
      this.promptForAction('')
    }.panel().alignItems(HorizontalAlign.Start)
    if (!post.draft) {
      Column({ space: 11 }) {
        Text((post.help ? '回答与追问' : '评论') + ' · ' + post.comments.length).boardTitle()
        ForEach(post.comments, (reply: Comment) => {
          Divider().color($r('app.color.rule'))
          Text(reply.author + (reply.replyTo ? '  回复  ' + reply.replyTo : '') + (reply.accepted ? ' · 已采纳' : ''))
            .fontSize(15).fontColor($r('app.color.teal')).fontWeight(FontWeight.Bold)
          Text(reply.body).fontColor($r('app.color.ink')).fontSize(15).lineHeight(23)
          Text(reply.date).boardHint().fontSize(12)
          Flex({ wrap: FlexWrap.Wrap }) {
            this.actionButton('回复', 'reply', reply.id)
            if (post.help && !reply.replyTo) {
              this.actionButton((reply.liked ? '已赞 ' : '赞 ') + reply.likes, 'like', reply.id)
              if (post.row.owned) {
                this.actionButton(reply.accepted ? '取消采纳' : post.row.accepted ? '改采纳' : '采纳', 'solve', reply.id)
              }
            }
            if (this.experience) {
              this.actionButton(reply.owned ? '删除' : '举报', reply.owned ? 'remove' : 'report', reply.id)
            }
          }.width('100%')
          this.promptForAction(reply.id)
        })
        if (!post.comments.length) {
          Text('暂无讨论').boardHint()
        }
      }.panel().alignItems(HorizontalAlign.Start)
    }
  }

  build() {
    Column({ space: 12 }) {
      if (!this.current() || this.issue === 'HTTP 401' || this.issue === 'HTTP 403') {
        Text(this.issue === 'HTTP 403' ? '当前账号没有该板块的访问权限' : '登录后可查看本校分享').boardHint()
        Button('教务处登录').backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.s.open('教务处登录'))
        Button('账号登录').backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => this.s.open('账号登录'))
      } else if (this.mode === 'new' || this.mode === 'edit') {
        this.editor()
      } else {
        if (!this.detail) {
          this.filters()
          Row() {
            Text(this.form.mine || this.form.tab).boardTitle().layoutWeight(1)
            if (!this.form.mine) {
              this.actionButton(this.form.tab === '看经验' ? '写经验' : this.form.tab === '求助' ? '发求助' :
                '分享' + this.form.tab, 'new')
            }
            Button('刷新').height(34).fontSize(14).fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
              .enabled(!this.loading).onClick(() => this.load())
          }.width('100%')
        }
        if (this.detail && this.items.length) {
          Column() {
            this.article(this.items[0])
          }.width('100%').enabled(!this.loading)
        } else if (this.items.length) {
          Flex({ wrap: FlexWrap.Wrap, justifyContent: FlexAlign.SpaceBetween }) {
            ForEach(this.items, (post: BoardPost) => {
              this.listCard(post)
            }, (post: BoardPost) => JSON.stringify(post))
          }.width('100%').enabled(!this.loading)
        }
        if (this.loading && !this.items.length) {
          LoadingProgress().width(32).height(32).color($r('app.color.teal'))
        } else if (this.issue) {
          Text(this.issue === 'Price' ? '价格最多 7 位整数、2 位小数，最低价不得超过最高价' :
            this.issue === 'HTTP 404' ? '帖子已下线或不可见' : this.issue === 'HTTP 400' ? '请检查筛选条件' : '暂时无法读取，请稍后重试')
            .boardHint()
          if (this.issue !== 'Price') {
            Button('重试').onClick(() => this.load(this.more))
          }
        } else if (this.more) {
          Button('加载更多').fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam')).onClick(() => this.load(true))
        } else if (!this.items.length && !this.loading) {
          Text('暂无匹配的帖子').boardHint().padding(16)
        }
      }
    }.width('100%')
  }
}
