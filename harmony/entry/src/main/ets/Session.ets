import { HomePlan, decodeLayout, Highlight } from './HomeLayout'
import { systemDateTime } from '@kit.BasicServicesKit'
import { util } from '@kit.ArkTS'
import { TaskDoc, TaskFinish, taskHistory, legacyTask, taskRow, copyTask, taskCycle, taskError, taskFilter, taskFinish } from './TaskData'
import { restoreAppearance } from './ProfileData'
import { ContentCache, CacheEntry, cacheModule, schoolResult, snapshotTag, changeTag } from './ContentCache'
import { endpoint } from './Gateway'
import { preferences, relationalStore } from '@kit.ArkData'
import { Account, restoreAccount, refreshAccount, logoutAccount } from './Account'
import { LocalStore } from './FocusLogic'
import { request, getPhoto, libraryFile } from './Transport'
import { vibrator } from '@kit.SensorServiceKit'
import { cards, groups, recordKey, DataSource, PreviewSource } from './Preview'

export const frogs: Resource[] = [
  $r('app.media.frog_0'), $r('app.media.frog_1'), $r('app.media.frog_2'),
  $r('app.media.frog_3'), $r('app.media.frog_4'), $r('app.media.frog_5')
]
const icons: Record<string, Resource> = {
  '首页': $r('app.media.mint_house'), '功能': $r('app.media.mint_layout_grid'), '我的': $r('app.media.mint_user_round'),
  '课程表': $r('app.media.mint_calendar_days'), '考试安排': $r('app.media.mint_clock_3'),
  '查成绩': $r('app.media.mint_graduation_cap'), '空闲教室': $r('app.media.mint_landmark'),
  '教务个人数据': $r('app.media.mint_circle_user_round'), '待办清单': $r('app.media.mint_list_checks'),
  '每日复盘': $r('app.media.mint_notebook_pen'), '目标与规划': $r('app.media.mint_target'),
  '复习试排': $r('app.media.mint_book_open_check'), '消息中心': $r('app.media.mint_bell'),
  '数据统计': $r('app.media.mint_chart_column'), '校园资讯': $r('app.media.mint_megaphone'),
  '校招信息': $r('app.media.mint_briefcase_business'), '奶蛙工作台': $r('app.media.mint_sparkles'),
  '闲置集市': $r('app.media.mint_shopping_bag'), '好物分享': $r('app.media.mint_gift'),
  '经验分享': $r('app.media.mint_message_circle'), '同频交友': $r('app.media.mint_heart'),
  '临时组队': $r('app.media.mint_users_round'), '番茄专注': $r('app.media.mint_timer'),
  '个人知识库': $r('app.media.mint_folder_open'), '校园知识库': $r('app.media.mint_book_open'),
  '活动日历': $r('app.media.mint_calendar_days'), 'AI 日报': $r('app.media.mint_newspaper'),
  '重要事情': $r('app.media.mint_star'), '聊一聊': $r('app.media.mint_messages_square'),
  '学分绩': $r('app.media.mint_chart_spline'), '学习进度': $r('app.media.mint_chart_no_axes_combined'),
  '创新学分': $r('app.media.mint_badge_check'), '首页卡片': $r('app.media.mint_panels_top_left'),
  '数据与同步': $r('app.media.mint_cloud'), '隐私与安全': $r('app.media.mint_shield_check'),
  '账号登录': $r('app.media.mint_user_round'), '学校身份': $r('app.media.mint_badge_check'),
  '组织认证': $r('app.media.mint_badge_check'), '问题反馈': $r('app.media.mint_messages_square'),
  '外观与动效': $r('app.media.mint_eye'), '我的 AI 伙伴': $r('app.media.mint_sparkles'),
  '记忆管理': $r('app.media.mint_bookmark'), '管理关注': $r('app.media.mint_heart'),
  '联合规划': $r('app.media.mint_layout_grid'), '技能库': $r('app.media.mint_book_open'),
  '奶蛙装扮': $r('app.media.mint_gift'), '模型与费用': $r('app.media.mint_chart_column'),
  '交易消息': $r('app.media.mint_messages_square'), '我的活动': $r('app.media.mint_star'),
  '消息通知': $r('app.media.mint_bell'), '设置': $r('app.media.mint_settings')
}
export function icon(name: string): Resource {
  return icons[name] ?? $r('app.media.mint_sliders_horizontal')
}

@Observed
export class Session implements LocalStore {
  source: DataSource = new PreviewSource()
  nav: NavPathStack = new NavPathStack()
  layout: string[] = cards.slice()
  small: string[] = []
  manualHome:boolean = false
  links: string[] = []
  weekNumber: number = 0
  homeRevision: number = 0
  homeHighlights: Highlight[] = []
  homeHidden: string[] = []
  homeEvent:string = ''
  identityRevision:number = 0
  modelRevision: number = 0
  libraryRevision: number = 0
  runAllowed?: () => boolean
  homeEditing: boolean = false
  homePicker: boolean = false
  motion: boolean = true
  pins: string[] = groups[0].slice(0, 4)
  done: string[] = []
  private failedReads: Set<string> = new Set()
  taskDocs: TaskDoc[] = []
  taskEpoch: number = 0
  marked: string[] = []
  switches: string[] = ['触觉反馈']
  changes: Record<string, string[]> = {}
  messages: string[] = []
  name: string = ''
  profileAvatar: string = ''
  profileReview: string = ''
  profileRequest: number = 0
  signedIn: boolean = false
  school: boolean = false
  demo: boolean = false
  busy: boolean = true
  cache: ContentCache = new ContentCache()
  gradesHidden: boolean = false
  inboxUnread: number = 0
  inboxEpoch: number = 0
  backgroundChecking: boolean = false
  onTaskChange: () => void = () => {}
  onTaskEdit: () => void = () => {}
  onForgetSchool: () => void = () => {}
  schoolRevision: number = 0
  schoolUpdate: number = 0
  offlineSchedule: boolean = false
  scheduleReady: boolean = false
  lessons: string[] = []
  account: Account | undefined = undefined
  prefs?: preferences.Preferences
  private store?: relationalStore.RdbStore
  refreshSchedule: (force?:boolean) => void = () => {}
  onIdentity: () => void = () => {}
  browseCampus: () => void = () => {}
  onLogin: () => void = () => {}
  notify: (message: string) => void = () => {}
  state: number = 0
  frog: string = ''
  look: number = 0
  avatar: number = 0
  focusSession: string = util.generateRandomUUID()
  uptime: () => number = () => systemDateTime.getUptime(systemDateTime.TimeType.STARTUP)
  remaining: number = 1500
  deadline: number = 0

  open(name: string, param: string = ''): void {
    if (!this.demo && name === '学校身份') name = this.account ? '账号资料' : '教务处登录'
    if (!this.demo && name === '账号资料' && !this.account) name = '账号登录'
    if (!this.demo && name === '校园知识库') {
      this.browseCampus()
      return
    }
    this.nav.pushPath({ name: name, param: param })
  }

  openRow(owner: string, row: string): void {
    this.open('内容详情', recordKey(owner, row))
  }

  async restore(): Promise<void> {
    try {
      const account = await restoreAccount()
      if (account) this.accept(account)
      else this.reset(false)
    } catch (e) {
      this.reset(false)
      this.notify((e as Error).message === 'Gateway changed' ? '服务地址已更新，请重新登录' : '无法恢复登录，请解锁设备后重试')
    } finally {
      this.busy = false
    }
  }

  homeLinks(): string[] {
    return groups.reduce((all:string[],g:string[]) => all.concat(g),new Array<string>())
      .concat(['目标与规划','聊一聊','消息通知'])
  }

  saveHome(order:string[], small:string[], links:string[]):boolean {
    const next:HomePlan = {order:order,small:small,links:links}
    const plan = decodeLayout(JSON.stringify(next),this.homeLinks())
    if (!this.demo && !this.saveLocal('home.layout',JSON.stringify(plan))) return false
    const added = plan.order.some((k:string) => !this.layout.includes(k) &&
      ['今日课程','重要事情','奶蛙','AI 日报','考试倒计时'].includes(k))
    this.manualHome = true
    this.layout = plan.order
    this.small = plan.small
    this.links = plan.links
    this.homeRevision++
    if (added && this.account) this.refreshSchedule()
    return true
  }

  loadPreferences(): void {
    if (this.demo) return
    try {
      const raw = this.readLocal('home.layout')
      if (raw) {
        const plan = decodeLayout(raw,this.homeLinks())
        this.manualHome = true
        this.layout = plan.order
        this.small = plan.small
        this.links = plan.links
      }
      const pins = this.readLocal('features.pins')
      if (pins) this.pins = this.validPins(JSON.parse(pins) as string[])
      if (!this.prefs) return
      if (!raw) {
        // 0.0.7 的全机偏好只含卡片名称。首次保存后按当前账号独立读取。
        this.layout = (this.prefs.getSync('layout', this.layout) as string[]).filter((v: string) => cards.includes(v))
        this.small = this.prefs.getSync('small', []) as string[]
        this.manualHome = this.small.length > 0
      }
      this.motion = this.prefs.getSync('motion',true) === true
      this.switches = this.prefs.getSync('feedback', true) ? ['触觉反馈'] : []
    } catch {
      this.notify('无法读取本机布局')
    }
  }

  private validPins(items:string[]):string[] {
    return items.filter((v:string,i:number) => groups.some((g:string[]) => g.includes(v)) && items.indexOf(v) === i).slice(0,4)
  }

  savePins(items:string[]):boolean {
    const next = this.validPins(items)
    if (!this.demo && !this.saveLocal('features.pins',JSON.stringify(next))) return false
    this.pins = next
    return true
  }

  savePreferences(): void {
    if (this.demo) return
    if (!this.prefs) { this.notify('本次布局仅在当前会话有效'); return }
    try {
      this.prefs.putSync('motion',this.motion)
      this.prefs.putSync('feedback', this.switches.includes('触觉反馈'))
      this.prefs.flush().catch(() => this.notify('布局保存失败'))
    } catch {
      this.notify('布局保存失败')
    }
  }

  setGradesHidden(hidden: boolean): void {
    if (!this.account || !this.saveLocal('grades.hidden', hidden ? '1' : '0')) return
    if (this.gradesHidden !== hidden) this.modelRevision++
    this.gradesHidden = hidden
    if (hidden) this.replace('重要事情', [])
  }

  async prepareSchool(force:boolean = false): Promise<void> {
    const owner = this.account
    const revision = this.schoolRevision
    const update = this.schoolUpdate
    for (const section of ['exams', 'scores', 'gpa', 'profile', 'progress', 'cet', 'innovation', 'rooms', 'jobs']) {
      if (!owner || owner !== this.account || !this.school || revision !== this.schoolRevision || update !== this.schoolUpdate) return
      if (this.gradesHidden && ['scores', 'gpa', 'cet'].includes(section)) continue
      const path = 'school/' + section
      if (!force && this.cache.currentDay(path)) continue
      try {
        await this.api(path)
        if (section === 'exams' && owner === this.account && revision === this.schoolRevision) this.homeRevision++
      } catch (e) {
        if (['HTTP 401', 'HTTP 403', 'HTTP 429', 'Network unavailable'].includes((e as Error).message)) return
      }
    }
  }

  schoolCopy(path: string): string {
    if (!this.account || this.demo || cacheModule(path) !== 'school') return ''
    return this.cache.read(path).body
  }

  clearCache(module: string = ''): boolean {
    this.modelRevision++
    if (module === 'school') {
      this.schoolRevision++
      this.onForgetSchool()
      this.lessons = []
      this.scheduleReady = false
      this.offlineSchedule = false
      this.replace('重要事情', [])
    }
    return this.cache.clear(module)
  }

  async api(path: string, method: string = 'GET', body: string = '', active?: () => boolean): Promise<string> {
    const owner = this.account
    const module = method === 'GET' ? cacheModule(path) : ''
    const school = module === 'school'
    const epoch = school ? this.cache.schoolEpoch : this.cache.epoch
    const check = module ? this.cache.read(path) : new CacheEntry()
    const version = path === 'school/schedule/snapshot' ? snapshotTag(check.body) : ''
    const route = path + (version ? '?version=' + version : '')
    try {
      const raw = await this.withToken<string>((token: string) =>
        request(route, method, body, token, module && !school ? check : undefined), active)
      if (this.account !== owner || (active && !active())) throw new Error('Session changed')
      if (school) {
        if (epoch !== this.cache.schoolEpoch) throw new Error('Session changed')
        const data = schoolResult(path, raw, check.body)
        if (data !== 'null' && (path !== 'school/schedule/snapshot' || snapshotTag(data))) {
          if (!this.cache.write(path, data, changeTag(path, check, data))) this.notify('本次教务记录未能保存到手机')
          else if (path === 'school/schedule/snapshot' || path === 'school/exams') this.onTaskChange()
        }
        return data
      }
      if (method === 'PUT' && path === 'school/profile/verification') this.clearCache()
      if (!this.runAllowed && method === 'GET') {
        const opened = path === 'friendship/status' ? 'friendship.opened' :
          path === 'experiences/me' || path.split('?')[0] === 'experiences' ? 'experience.opened' : ''
        if (opened && this.readLocal(opened) !== '1') this.saveLocal(opened,'1')
      }
      if (module && epoch === this.cache.epoch) {
        this.cache.authorize(path, raw)
        if (check.received) this.cache.write(path, raw, check.received)
      } else if (method !== 'GET' && ['shares','experiences','market','ai-daily'].includes(path.split('/')[0])) {
        this.cache.changed(path.split('/')[0])
      }
      return raw
    } catch (e) {
      const reason = (e as Error).message
      if (owner && this.account === owner && reason === 'Network unavailable') this.cache.disconnected()
      if (this.account === owner && owner && (reason === 'HTTP 403' || reason === 'HTTP 404')) {
        if (path === 'friendship/status' || path.startsWith('friendship/sync?')) this.saveLocal('friendship.opened','')
        if (path === 'experiences/me') this.saveLocal('experience.opened','')
        if (path === 'market/inbox') this.saveLocal('market.opened','')
        if ((school || /^school\/[a-z]+\/refresh$/.test(path)) && reason === 'HTTP 403') {
          this.school = false
          this.clearCache('school')
          this.clearCache()
        } else if (module && !school) this.clearCache(module)
      }
      throw new Error(reason)
    }
  }

  async photo(path: string): Promise<ArrayBuffer> {
    const owner = this.account
    const epoch = this.cache.epoch
    const cached = this.cache.read(path, true).photo
    if (cached) return cached.slice().buffer as ArrayBuffer
    try {
      const buffer = await this.withToken<ArrayBuffer>((token: string) => getPhoto(path, token))
      if (owner !== this.account) throw new Error('Session changed')
      if (epoch === this.cache.epoch && this.cache.allows(path)) this.cache.write(path, '', '', new Uint8Array(buffer))
      return buffer
    } catch (e) {
      const reason = (e as Error).message
      if (owner === this.account && ['HTTP 403','HTTP 404'].includes(reason)) this.clearCache(path.split('/')[0])
      throw new Error(reason)
    }
  }

  async libraryUpload(id: string, base: number, bytes: ArrayBuffer, active?: () => boolean): Promise<string> {
    return await this.withToken<string | ArrayBuffer>((token: string) => libraryFile(id,token,base,bytes),active) as string
  }

  async libraryDownload(id: string, active?: () => boolean): Promise<ArrayBuffer> {
    return await this.withToken<string | ArrayBuffer>((token: string) => libraryFile(id,token),active) as ArrayBuffer
  }

  private async withToken<T>(send: (token: string) => Promise<T>, active?: () => boolean): Promise<T> {
    const account = this.account
    if (!account || this.demo) throw new Error('HTTP 401')
    const current = (): boolean => this.account === account && (!active || active()) && (!this.runAllowed || this.runAllowed())
    if (!current()) throw new Error('Session changed')
    const token = account.token
    let result: T
    try {
      result = await send(token)
    } catch (e) {
      // 后台扩展运行在独立进程，不能与前台竞争轮换一次性续期凭据。
      if (this.runAllowed || !current() || (e as Error).message !== 'HTTP 401') throw new Error((e as Error).message)
      try {
        if (account.token === token) {
          const next = await refreshAccount(account)
          if (this.account !== account) throw new Error('Session changed')
          account.token = next.token
          account.refreshToken = next.refreshToken
          account.authenticated = next.authenticated
          account.profileVersion = next.profileVersion
        }
        if (!current()) throw new Error('Session changed')
        result = await send(account.token)
      } catch (error) {
        if (this.account === account && (error as Error).message === 'HTTP 401') {
          this.logout()
          this.notify('登录已过期，请重新登录')
        }
        throw new Error((error as Error).message)
      }
    }
    if (!current()) throw new Error('Session changed')
    return result
  }

  accept(account: Account, forceSchool:boolean = false): void {
    this.reset(false, account)
    this.onLogin()
    this.refreshSchedule(forceSchool)
  }

  enterDemo(): void {
    if (!this.account && !this.busy) this.reset(true)
  }

  logout(): void {
    const account = this.account
    this.reset(false)
    if (account) {
      this.busy = true
      logoutAccount(account).catch(() => this.notify('退出未完全确认，请检查网络和设备解锁状态'))
        .finally(() => { this.busy = false })
    }
  }

  switchIdentity(signedIn: boolean): void {
    if (!this.demo) return
    this.reset(true)
    this.signedIn = signedIn
  }

  private reset(demo: boolean, account?: Account): void {
    this.nav.clear()
    if (this.account) { this.clearCache(); this.clearCache('school') }
    this.account = account
    this.cache.select(account ? this.owner() : '')
    this.demo = demo
    this.signedIn = demo || account !== undefined
    this.school = account?.schoolLogin ?? false
    this.lessons = []
    this.scheduleReady = false
    this.state = 0
    this.changes = {}
    this.messages = []
    this.marked = []
    this.done = []
    this.taskDocs = []
    this.taskEpoch++
    this.failedReads.clear()
    this.layout = cards.slice()
    this.manualHome = false
    this.small = []
    this.links = []
    this.identityRevision++
    this.modelRevision++
    this.profileReview = ''
    this.profileRequest++
    this.homeHighlights = []
    this.homeHidden = []
    this.homeEvent = ''
    this.homeEditing = false
    this.homePicker = false
    this.homeRevision++
    this.weekNumber = 0
    this.pins = groups[0].slice(0, 4)
    this.switches = ['触觉反馈']
    this.avatar = 0
    this.look = 0
    this.frog = this.account ? this.readLocal('frog') : ''
    this.name = demo ? '小满' : (this.school ? '教务账号' : (account?.username ?? ''))
    const appearance = restoreAppearance(this.account ? this.readLocal('appearance') : '')
    this.gradesHidden = !!account && this.readLocal('grades.hidden') === '1'
    this.profileAvatar = appearance.avatar
    this.name = appearance.nickname || this.name
    this.loadPreferences()
    this.loadTasks()
    this.onIdentity()
    this.deadline = 0
    this.remaining = 1500
  }

  rows(name: string): string[] {
    return this.changes[name] ?? (this.demo ? this.source.page(name).rows : [])
  }

  replace(name: string, rows: string[]): void {
    if (name === '活动日历' && !rows.length) this.homeEvent = ''
    if (name === '重要事情' && !rows.length) this.homeHighlights = []
    const next: Record<string, string[]> = {}
    Object.keys(this.changes).forEach((key: string) => { next[key] = this.changes[key] })
    next[name] = rows
    this.changes = next
  }

  pulse(): void {
    if (!this.switches.includes('触觉反馈')) return
    try {
      vibrator.startVibration({ type: 'time', duration: 12 }, { usage: 'touch' }).catch(() => {})
    } catch {
      // Haptics are optional on devices without a vibrator.
    }
  }

  attachStore(store: relationalStore.RdbStore): void {
    try {
      store.executeSync('CREATE TABLE IF NOT EXISTS tasks (owner TEXT, body TEXT, done INTEGER, PRIMARY KEY(owner,body))')
      const columns = store.querySqlSync('PRAGMA table_info(tasks)')
      let timed = false
      let identified = false
      let details = false
      try {
        while (columns.goToNextRow()) {
          if (columns.getString(1) === 'finished_ms') timed = true
          if (columns.getString(1) === 'details') details = true
          if (columns.getString(1) === 'task_id') identified = true
        }
      } finally {
        columns.close()
      }
      if (!timed) store.executeSync('ALTER TABLE tasks ADD COLUMN finished_ms INTEGER NOT NULL DEFAULT 0')
      if (!identified) store.executeSync('ALTER TABLE tasks ADD COLUMN task_id TEXT')
      store.executeSync('UPDATE tasks SET task_id=lower(hex(randomblob(16))) WHERE task_id IS NULL')
      if (!details) store.executeSync("ALTER TABLE tasks ADD COLUMN details TEXT NOT NULL DEFAULT ''")
      store.executeSync('CREATE UNIQUE INDEX IF NOT EXISTS task_identity ON tasks(owner,task_id)')
      store.executeSync('CREATE TABLE IF NOT EXISTS local_data (owner TEXT, name TEXT, body TEXT, PRIMARY KEY(owner,name))')
      this.store = store
      this.cache.attach(store)
    } catch {
      this.notify('无法创建本机待办')
    }
  }

  private owner(): string {
    return this.account ? endpoint + '/' + this.account.username : 'guest'
  }

  readLocal(key: string): string {
    if (!this.store || this.demo) return ''
    try {
      const result = this.store.querySqlSync('SELECT body FROM local_data WHERE owner=? AND name=?', [this.owner(), key])
      try {
        const value = result.goToNextRow() ? result.getString(0) : ''
        this.failedReads.delete(key)
        return value
      } finally {
        result.close()
      }
    } catch {
      this.failedReads.add(key)
      this.notify('无法读取本机记录')
      return ''
    }
  }

  readRequired(key: string): string {
    if (!this.store || this.demo) throw new Error('Storage')
    const value = this.readLocal(key)
    if (this.failedReads.has(key)) throw new Error('Storage')
    return value
  }

  saveLocal(key: string, value: string, secondKey: string = '', secondValue: string = ''): boolean {
    const changes = new Map<string,string>()
    changes.set(key,value)
    if (secondKey) changes.set(secondKey,secondValue)
    return this.saveLocalBatch(changes)
  }

  saveLocalBatch(changes: Map<string,string>): boolean {
    if (this.demo) return false
    if (this.runAllowed && !this.runAllowed()) return false
    if (!this.store) { this.notify('本机存储暂不可用'); return false }
    if (!changes.size) return true
    const values: string[] = []
    const owner = this.owner()
    for (const key of changes.keys()) {
      if (this.failedReads.has(key)) {
        this.notify('读取失败，请重新打开页面再保存')
        return false
      }
      values.push(owner,key,changes.get(key) ?? '')
    }
    try {
      this.store.executeSync('INSERT OR REPLACE INTO local_data(owner,name,body) VALUES' +
        '(?,?,?),'.repeat(changes.size).slice(0,-1), values)
    } catch {
      this.notify('本机保存失败，请重试')
      return false
    }
    if (changes.has('class-times') || changes.has('focusTimer')) this.onTaskChange()
    if (changes.has('library.sync.v1') || changes.has('library.index.v1')) this.libraryRevision++
    return true
  }

  taskId(row: string): string {
    return this.findTask(row)?.id ?? ''
  }

  findTask(row: string): TaskDoc | undefined {
    return this.taskDocs.find((d:TaskDoc) => !d.removed && d.kind !== 'folder' && taskRow(d) === row)
  }

  finishedAt(row: string): number {
    return this.findTask(row)?.finished ?? 0
  }

  taskFinishes(): TaskFinish[] {
    return taskHistory(this.taskDocs)
  }

  nextTasks(): string[] {
    if (this.demo) return this.rows('待办清单').filter((v:string) => !this.done.includes(v))
    return taskFilter(this.taskDocs,'接下来','','',Date.now(),false).map(taskRow)
  }

  private publishTasks(docs: TaskDoc[]): void {
    this.taskEpoch++
    this.taskDocs = docs
    const items = docs.filter((d:TaskDoc) => d.kind !== 'folder' && !d.removed && !d.abandoned)
    this.replace('待办清单',items.map(taskRow))
    this.done = items.filter((d:TaskDoc) => d.done).map(taskRow)
  }

  private loadTasks(): void {
    if (this.demo || !this.store) return
    const docs: TaskDoc[] = []
    try {
      const result = this.store.querySqlSync('SELECT body,done,finished_ms,task_id,details FROM tasks WHERE owner=? ORDER BY rowid DESC', [this.owner()])
      try {
        while (result.goToNextRow()) {
          const details = result.getString(4)
          const d = details ? JSON.parse(details) as TaskDoc :
            legacyTask(result.getString(0),result.getString(3),!!result.getLong(1),result.getLong(2))
          if (d.id !== result.getString(3) || !Array.isArray(d.history) || !Array.isArray(d.parents)) throw new Error('task')
          docs.push(d)
        }
      } finally {
        result.close()
      }
      this.publishTasks(docs.sort((a:TaskDoc,b:TaskDoc) => a.order-b.order))
    } catch {
      this.failedReads.add('tasks')
      this.notify('本机待办加载失败')
    }
  }

  saveTasks(changes: TaskDoc[], epoch: number = this.taskEpoch): boolean {
    return this.writeTasks(changes,[],epoch)
  }

  purgeTasks(ids: string[], epoch: number): boolean {
    return this.writeTasks([],ids,epoch)
  }

  tasksReady(): boolean {
    return !!this.store && !this.failedReads.has('tasks')
  }

  get remindersAvailable(): boolean {
    return this.tasksReady() && !this.failedReads.has('messages.options') && !this.failedReads.has('class-times') &&
      !this.failedReads.has('focusTimer')
  }

  commitTaskSync(changes: TaskDoc[], remove: string[], epoch: number, state: string): boolean {
    if (!this.account || !state || this.failedReads.has('task.sync')) return false
    return this.writeTasks(changes,remove,epoch,state)
  }

  private attachmentHashes(docs: TaskDoc[]): Set<string> {
    const hashes = new Set<string>()
    for (const d of docs) {
      if (d.attachments) for (const item of d.attachments) hashes.add(item.hash)
    }
    return hashes
  }

  dropTaskBytes(hash: string): void {
    if (!this.tasksReady() || this.demo || !/^[a-f0-9]{64}$/.test(hash) || this.attachmentHashes(this.taskDocs).has(hash)) return
    this.store?.executeSync('DELETE FROM local_data WHERE owner=? AND name LIKE ?',[this.owner(),'task.bytes.'+hash+'.%'])
  }

  private writeTasks(changes: TaskDoc[], remove: string[], epoch: number, state: string = ''): boolean {
    const db = this.store
    if (!db || this.demo || this.failedReads.has('tasks')) { this.notify('本机存储暂不可用'); return false }
    if (epoch !== this.taskEpoch) { this.notify('待办已有变化，请重新打开'); return false }
    const updates = new Map<string,TaskDoc>()
    const docs: TaskDoc[] = []
    for (const d of changes) {
      const error = taskError(d)
      if (error || !d.id || updates.has(d.id)) { this.notify(error || '请检查重复事项'); return false }
      updates.set(d.id,d)
    }
    for (const d of this.taskDocs) {
      if (!remove.includes(d.id)) docs.push(updates.get(d.id) ?? d)
      updates.delete(d.id)
    }
    const next = Array.from(updates.values()).concat(docs)
    if (taskCycle(next)) { this.notify('这次调整会形成循环，请检查前置事项或上级文件夹。'); return false }
    const owner = this.owner()
    try {
      db.beginTransaction()
      try {
        for (const id of remove) db.executeSync('DELETE FROM tasks WHERE owner=? AND task_id=?',[owner,id])
        for (const d of changes) {
          const row = d.removed || d.kind === 'folder' ? 'task:'+d.id : taskRow(d)
          db.executeSync('INSERT INTO tasks(owner,body,done,finished_ms,task_id,details) VALUES(?,?,?,?,?,?) ' +
            'ON CONFLICT(owner,task_id) DO UPDATE SET body=excluded.body,done=excluded.done,finished_ms=excluded.finished_ms,details=excluded.details',
            [owner,row,d.done ? 1 : 0,d.finished,d.id,JSON.stringify(d)])
        }
        const kept = this.attachmentHashes(next)
        for (const hash of this.attachmentHashes(this.taskDocs)) {
          if (!kept.has(hash) && /^[a-f0-9]{64}$/.test(hash)) {
            db.executeSync('DELETE FROM local_data WHERE owner=? AND name LIKE ?',[owner,'task.bytes.'+hash+'.%'])
          }
        }
        if (state) db.executeSync('INSERT OR REPLACE INTO local_data(owner,name,body) VALUES(?,?,?)',[owner,'task.sync',state])
        db.commit()
      } catch (err) {
        db.rollBack()
        throw new Error('write tasks')
      }
    } catch {
      this.notify('待办保存失败，请重试')
      return false
    }
    this.publishTasks(next)
    this.onTaskChange()
    if (!state) this.onTaskEdit()
    return true
  }

  addTask(row: string, origin: string = ''): boolean {
    if (this.rows('待办清单').includes(row)) return false
    if (this.demo) { this.replace('待办清单',[row].concat(this.rows('待办清单'))); return true }
    const doc = legacyTask(row,util.generateRandomUUID(),false,0)
    doc.origin = origin
    return this.saveTasks([doc])
  }

  editTask(row: string, updated: string): boolean {
    const old = this.findTask(row)
    if (!old) return false
    if (row === updated) return true
    if (this.findTask(updated)) { this.notify('已有相同待办'); return false }
    const d = copyTask(old)
    d.title = updated.split('|')[0]
    d.legacy = updated
    return this.saveTasks([d])
  }

  deleteTask(row: string): boolean {
    const old = this.findTask(row)
    if (!old) return false
    const d = copyTask(old)
    d.removed = Date.now()
    return this.saveTasks([d])
  }

  check(row: string): void {
    if (this.demo) this.done = toggle(this.done,row)
    else {
      const d = this.findTask(row)
      if (!d) return
      try {
        if (!this.saveTasks([taskFinish(d,false,Date.now())])) return
      } catch { this.notify('请核对重复日期'); return }
    }
    this.pulse()
  }
}

export function toggle(items: string[], value: string): string[] {
  return items.includes(value) ? items.filter((v: string) => v !== value) : items.concat([value])
}
