import { util } from '@kit.ArkTS'
import { common } from '@kit.AbilityKit'
import { image } from '@kit.ImageKit'
import { importFile, exportFile, renderPdf, LibraryProblem } from './LibraryFiles'
import { Account } from './Account'
import { Session } from './Session'
import { LibraryItem, libraryText, loadLibrary, modifyItem, normalise, saveItem, searchLibrary, snippet } from './LibraryData'
import { attachLibraryFile, configureLibrary, conflictCopy, downloadLibrary, LibraryStatus, libraryStatus, pairLibrary,
  pendingLibraryStop, revokeLibrary, sameContent, siteName, syncLibrary } from './LibrarySync'

function itemType(item: LibraryItem): string {
  if (item.sync?.conflict) return '待确认副本'
  if (item.file?.local === false) return item.sync?.hasFile ? '可下载原件' : '仅文件信息'
  return item.file ? '文件' : item.kind === 'link' ? '链接' : '笔记'
}

function syncMessage(error: Error): string {
  if (error instanceof LibraryProblem) return error.message
  const reason = error.message
  if (reason === 'Network unavailable') return '网络不可用，本机资料已保留。联网后可重新同步。'
  if (reason === 'HTTP 507') return '云端空间已满，原件仍在本机。可关闭原件上传继续同步目录。'
  if (reason === 'HTTP 409') return '另一台设备刚刚修改了资料，请核对待确认副本后重新同步。'
  if (reason === 'HTTP 429') return '请求频繁，请稍后重试。'
  if (reason === 'HTTP 413') return '文件超过 32 MiB 上限。'
  if (reason === 'HTTP 404') return '未找到原件或服务尚未开放此功能。'
  if (reason === 'HTTP 401' || reason === 'HTTP 403') return '登录已失效，请重新登录。'
  if (['HTTP 400','HTTP 415','HTTP 422'].includes(reason)) return '资料格式不符合要求，请检查后重试。'
  return '操作未完成，请稍后重试。'
}

function lastSync(time: number): string {
  if (!time) return '尚未完成'
  const d = new Date(time)
  return (d.getMonth() + 1) + '月' + d.getDate() + '日 ' + d.getHours().toString().padStart(2,'0') +
    ':' + d.getMinutes().toString().padStart(2,'0')
}

function blankItem(kind: string): LibraryItem {
  return { id: '', kind: kind, title: '', tags: '', note: '', url: '', favorite: false, deleted: false }
}

@Extend(Text)
function libraryHint() {
  .fontSize(13).fontColor($r('app.color.muted')).lineHeight(19)
}

@Component
export struct Library {
  @ObjectLink s: Session
  page: string = ''
  param: string = ''
  private owner: Account | undefined = undefined
  private visible: boolean = false
  @StorageProp('appForeground') @Watch('visibilityChanged') foreground: boolean = true
  private clock: number = -1
  private expiry: number = -1
  private epoch: number = 0
  private again: boolean = false
  @State settings: boolean = false
  @State status: LibraryStatus = new LibraryStatus()
  @State syncing: boolean = false
  @State syncError: string = ''
  @State stopping: string = ''
  @State code: string = ''
  @State busy: boolean = false
  @State pdfPage: number = 0
  @State preview: image.PixelMap | undefined = undefined
  @State textPage: number = 0
  @State items: LibraryItem[] = []
  @State revision: number = 0
  @State failed: boolean = false
  @State query: string = ''
  @State category: string = '全部'
  @State limit: number = 25
  @State sheet: boolean = false
  @State editing: boolean = false
  @State current: LibraryItem = blankItem('note')
  @State name: string = ''
  @State address: string = ''
  @State tags: string = ''
  @State note: string = ''

  aboutToAppear(): void {
    this.visible = true
    this.owner = this.s.account
    this.load()
    if (this.param === '同步与电脑配对' && !this.failed) this.openSettings()
    if (this.owner) {
      this.clock = setInterval(() => this.sync(), 60000)
      this.sync()
    }
  }

  aboutToDisappear(): void {
    this.visible = false
    clearInterval(this.clock)
    this.clearCode()
    this.clearPreview()
  }

  private visibilityChanged(): void {
    if (this.foreground) this.sync(true)
    else {
      this.epoch++
      this.clearCode()
    }
  }

  private clearCode(): void {
    clearTimeout(this.expiry)
    this.code = ''
  }

  private openSettings(): void {
    this.settings = true
    this.editing = false
    this.sheet = true
  }

  private async sync(changed: boolean = false): Promise<void> {
    if (!this.owner || !this.active() || !this.foreground || !this.status.enabled || this.failed || this.stopping) return
    if (this.syncing) {
      if (changed) this.again = true
      return
    }
    if (this.busy || this.editing) return
    this.syncing = true
    const epoch = this.epoch
    const active = (): boolean => this.active() && this.foreground && this.epoch === epoch
    try {
      await syncLibrary(this.s,active)
      if (active()) this.syncError = ''
    } catch (e) {
      if (active()) this.syncError = syncMessage(e as Error)
    } finally {
      this.syncing = false
      if (this.active()) this.load()
      if (this.again) {
        this.again = false
        this.sync()
      }
    }
  }

  private confirm(message: string, action: () => void): void {
    this.getUIContext().showAlertDialog({
      message: message,
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '确认', action: () => { if (this.active()) action() } }
    })
  }

  private configure(enabled: boolean, originals: boolean): void {
    if (!this.owner || !this.active() || this.busy) return
    this.epoch++
    this.again = false
    this.clearCode()
    try {
      configureLibrary(this.s,enabled,originals,this.status.originals && !originals)
      this.syncError = ''
      this.load()
      this.sync(true)
    } catch (e) {
      this.stopping = pendingLibraryStop(this.s)
      this.s.notify(this.stopping ? '同步已暂停，请在退出应用前重试保存设置' : syncMessage(e as Error))
    }
  }

  private async computer(revoke: boolean): Promise<void> {
    if (this.busy || !this.owner || !this.active()) return
    const epoch = this.epoch
    const active = (): boolean => this.active() && this.foreground && this.sheet && this.settings && this.epoch === epoch
    this.busy = true
    this.clearCode()
    try {
      if (revoke) {
        await revokeLibrary(this.s,active)
        if (active()) this.s.notify('已撤销全部电脑授权')
      } else {
        const start = Date.now()
        const code = await pairLibrary(this.s,active)
        const remaining = 300000 - Math.max(0,Date.now() - start)
        if (!active() || remaining <= 0) return
        this.code = code.slice(0,4) + ' ' + code.slice(4,8) + ' ' + code.slice(8)
        this.expiry = setTimeout(() => this.clearCode(),remaining)
      }
    } catch (e) {
      if (active()) this.s.notify((revoke ? '未确认撤销。' : '') + syncMessage(e as Error))
    } finally {
      this.busy = false
    }
  }

  private clearPreview(): void {
    this.preview?.release()
    this.preview = undefined
  }

  private active(): boolean {
    return this.visible && !this.s.demo && this.owner === this.s.account
  }

  private async fileAction(action: string, page: number = 0): Promise<void> {
    if (this.busy || !this.active() || this.failed) return
    const context = this.getUIContext().getHostContext() as common.UIAbilityContext
    const current = this.current
    const active = (): boolean => this.active() && (action === 'import' ||
      (this.sheet && current.id === this.current.id && !this.current.deleted))
    this.busy = true
    try {
      if (action === 'import') {
        const hashes = this.items.filter((v: LibraryItem) => !v.deleted && v.file && v.file.local !== false)
          .map((v: LibraryItem) => v.file?.hash || '')
        const file = await importFile(context, this.s, active, hashes)
        if (!file || !active()) return
        const existing = this.items.find((v: LibraryItem) => !v.deleted && v.file?.hash === file.hash)
        if (existing) {
          attachLibraryFile(this.s,existing.id,file)
          this.load()
          this.s.notify('已补入本机原件')
          return
        }
        const item = blankItem('file')
        item.id = util.generateRandomUUID()
        item.file = file
        if (this.commit(normalise(item, siteName))) {
          this.query = ''
          this.category = '全部'
          this.s.notify('已导入本机知识库')
        }
      } else if (current.file && active()) {
        if (action === 'download') {
          const epoch = this.epoch
          await downloadLibrary(context,this.s,current.id,() => active() && this.foreground && this.epoch === epoch)
          if (!active()) return
          this.load()
          this.s.notify('已下载到本机，可离线阅读')
        } else if (action === 'export') {
          if (await exportFile(context, this.s, current.file, active) && active()) this.s.notify('已导出原件')
        } else {
          const bitmap = await renderPdf(context, this.s, current.file, active, page)
          if (!active()) {
            bitmap?.release()
            return
          }
          this.clearPreview()
          this.preview = bitmap
          this.pdfPage = page
        }
      }
    } catch (e) {
      if (active()) this.s.notify(action === 'download' ? syncMessage(e as Error) :
        e instanceof LibraryProblem ? e.message : '文件操作未完成，请重试')
    } finally {
      this.busy = false
      if (action === 'import') this.sync(true)
    }
  }

  private load(): void {
    if (!this.active()) return
    try {
      const read = (key: string): string => this.s.readRequired(key)
      this.stopping = pendingLibraryStop(this.s)
      this.items = loadLibrary(read)
      this.status = libraryStatus(read,this.items)
      this.revision++
      if (this.sheet && !this.editing && !this.settings) {
        const row = this.items.find((v: LibraryItem) => v.id === this.current.id)
        if (row && JSON.stringify(row) !== JSON.stringify(this.current)) this.show(row)
      }
      this.failed = false
    } catch {
      this.failed = true
    }
  }

  private show(item: LibraryItem): void {
    if (this.busy && !this.sheet) return
    this.settings = false
    this.textPage = 0
    this.pdfPage = 0
    const body = item.file?.text || ''
    if (body && this.query.trim()) {
      const lower = body.toLowerCase()
      const term = this.query.trim().toLowerCase().split(/\s+/).find((word: string) => lower.includes(word))
      if (term) {
        const index = lower.indexOf(term)
        this.textPage = Math.floor(index / 4000)
        if (item.file?.pages) this.pdfPage = body.slice(0, index).split('\f').length - 1
      }
    }
    this.current = item
    this.name = item.title
    this.address = item.url
    this.tags = item.tags
    this.note = item.note
    this.editing = !item.id
    this.sheet = true
  }

  private close(action: DismissSheetAction): void {
    if (!this.active() || !this.editing || (this.current.title === this.name && this.current.url === this.address &&
      this.current.tags === this.tags && this.current.note === this.note)) {
      action.dismiss()
      return
    }
    this.getUIContext().showAlertDialog({
      title: '放弃本次编辑？', message: '未保存的内容会丢失。',
      primaryButton: { value: '继续编辑', action: () => {} },
      secondaryButton: { value: '放弃', action: () => action.dismiss() }
    })
  }

  private commit(item: LibraryItem, acceptCopy: boolean = false): boolean {
    if (!this.active() || this.failed) return false
    try {
      const read = (key: string): string => this.s.readRequired(key)
      const items = loadLibrary(read)
      const original = this.sheet && this.current.id === item.id ? this.current : this.items.find((v: LibraryItem) => v.id === item.id)
      const latest = items.find((v: LibraryItem) => v.id === item.id)
      if (original && (!latest || !sameContent(original,latest))) {
        if (this.editing) {
          this.confirm('另一台设备更新了这份资料。将你的编辑另存为本机副本，稍后再确认同步？', () => {
            if (this.commit(conflictCopy(item))) {
              this.editing = false
              this.sheet = false
              this.category = '待确认'
              this.query = ''
            }
          })
        } else {
          this.load()
          this.s.notify('资料已更新，请核对后再操作')
        }
        return false
      }
      if (latest?.file) item.file = latest.file
      this.items = saveItem(items, item, read,
        (key: string, value: string, secondKey: string, secondValue: string) =>
          this.s.saveLocal(key, value, secondKey, secondValue), acceptCopy)
      this.status = libraryStatus(read,this.items)
      this.revision++
      if (this.sheet) this.current = item
      if (!this.editing && !this.busy) this.sync(true)
      return true
    } catch (e) {
      this.s.notify((e as Error).message)
      return false
    }
  }

  private save(acceptCopy: boolean = false): void {
    if (this.current.sync?.conflict && !acceptCopy) {
      this.confirm('保留这份副本？开启同步后会作为新资料上传，另一端的版本仍然保留。', () => this.save(true))
      return
    }
    try {
      const item = normalise({ id: this.current.id || util.generateRandomUUID(), kind: this.current.kind,
        title: this.name, url: this.address, note: this.note, tags: this.tags, favorite: this.current.favorite,
        deleted: false, file: this.current.file }, siteName)
      if (this.commit(item,acceptCopy)) {
        this.editing = false
        this.sheet = false
        this.category = '全部'
        this.query = ''
        this.s.notify('已保存到本机知识库')
        this.sync(true)
      }
    } catch (e) {
      this.s.notify((e as Error).message)
    }
  }

  private remove(): void {
    const item = this.current
    this.getUIContext().showAlertDialog({
      title: '移入回收站？', message: item.sync?.conflict ? '此副本只在本机，不影响另一端的版本。' :
        this.owner ? '资料会从普通搜索和收藏中隐藏，可在回收站恢复。开启同步后，其他设备也会收到变更。' :
          '资料会从普通搜索和收藏中隐藏，可在回收站恢复。',
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '移入回收站', action: () => {
        if (!this.active() || !this.sheet || item.id !== this.current.id) return
        if (!sameContent(item,this.current)) {
          this.s.notify('资料已更新，请核对后再操作')
          return
        }
        if (this.commit(modifyItem(item, 'trash'))) this.sheet = false
      } }
    })
  }

  private async visit(): Promise<void> {
    if (!this.active() || this.current.deleted || this.current.kind !== 'link') return
    try {
      const item = normalise(this.current, siteName)
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      await context.openLink(item.url)
    } catch {
      if (this.active()) this.s.notify('无法打开链接，请检查网址或浏览器')
    }
  }

  @Builder
  chip(label: string, selected: boolean, action: () => void) {
    Text(label).fontSize(14).fontColor(selected ? Color.White : $r('app.color.teal'))
      .padding({ left: 13, right: 13, top: 9, bottom: 9 }).borderRadius(14)
      .backgroundColor(selected ? '#005E70' : $r('app.color.foam')).onClick(action)
  }

  @Builder
  settingsPanel() {
    Text('同步与电脑配对').fontSize(21).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    if (!this.owner) {
      Text('访客资料仅保存在本机。登录后可在自己的知识库开启同步，访客资料不会自动上传。').libraryHint()
    } else {
      if (this.stopping) {
        Text('同步已暂停。' + (this.stopping === 'all' ? '关闭同步' : '停止上传原件') +
          '的设置未能保存，重启应用后可能恢复传输。请在退出前重试。').fontSize(14).fontColor($r('app.color.amber'))
        Button('重试保存设置').enabled(!this.busy).onClick(() => this.configure(this.stopping === 'originals',false))
      }
      Row({ space: 8 }) {
        Text('目录、链接与笔记').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
        Button(this.status.enabled ? '关闭同步' : '开启同步').fontSize(14).enabled(!this.busy && this.stopping !== 'all')
          .backgroundColor(this.status.enabled ? $r('app.color.foam') : '#005E70')
          .fontColor(this.status.enabled ? $r('app.color.teal') : Color.White)
          .onClick(() => {
            const enabled = !this.status.enabled
            this.confirm(enabled ? '将本账号已有及新增的笔记、网址、标签、收藏、备注、文件名、大小、摘要和删除记录同步到自有服务器。确认开启？' :
              '停止本机后续同步和原件上传？已发出的请求可能生效，云端副本和其他设备的设置仍会保留。', () => this.configure(enabled,false))
          })
      }.width('100%')
      Text('开启后，进入知识库、返回前台和保存资料时自动同步。正文提取结果和搜索索引仅留在本机。').libraryHint()
      Divider().color($r('app.color.rule'))
      Row({ space: 8 }) {
        Text('上传文件原件').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink')).layoutWeight(1)
        Button(this.status.originals ? '停止上传' : '开启上传').fontSize(14).enabled(!this.busy && this.status.enabled && !this.stopping)
          .backgroundColor($r('app.color.foam')).fontColor($r('app.color.teal'))
          .onClick(() => {
            if (this.status.originals) this.configure(true,false)
            else this.confirm('将本账号已有和今后导入的文件原件上传到自有服务器，其他设备和已配对的电脑可按需下载。确认开启？',
              () => this.configure(true,true))
          })
      }.width('100%')
      Text('每个账号 256 MiB，回收站原件仍占用容量。关闭上传后，已有云端副本保留。').libraryHint()
      if (this.status.limitBytes > 0) {
        Progress({value:this.status.usedBytes,total:this.status.limitBytes,type:ProgressType.Linear})
          .color($r('app.color.teal')).width('100%')
        Text('云端已用 ' + (this.status.usedBytes / 1048576).toFixed(2) + ' / ' +
          (this.status.limitBytes / 1048576).toFixed(0) + ' MiB').libraryHint()
      }
      if (this.status.enabled) {
        if (this.syncError) {
          Text(this.syncError).fontColor($r('app.color.amber')).fontSize(14)
        }
        Row({space:8}) {
          Text('上次同步 ' + lastSync(this.status.lastSync) + '\n待同步 ' + this.status.pending + ' 项 · 待确认 ' +
            this.status.conflicts + ' 项').libraryHint().layoutWeight(1)
          Button(this.syncing ? '同步中' : '立即同步').fontSize(14).backgroundColor('#005E70').fontColor(Color.White)
            .enabled(!this.syncing && !this.busy && !this.stopping).onClick(() => this.sync())
        }.width('100%')
      }
      Divider().color($r('app.color.rule'))
      Text('连接电脑').fontSize(17).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
      Text('手机之间直接同步。电脑配对需向管理员获取同一服务的 /library/ 私有入口，公网不提供电脑页面。').libraryHint()
      Text('仅在自己的电脑输入配对码，授权该电脑在 12 小时内读写本账号的知识库。请勿分享配对码。').libraryHint()
      if (this.code && this.foreground) {
        Column({space:8}) {
          Text(this.code).fontFamily('monospace').fontSize(26).fontWeight(FontWeight.Bold).fontColor($r('app.color.teal'))
          Text('5 分钟内有效，只能使用一次').libraryHint()
        }.width('100%').backgroundColor($r('app.color.foam')).padding(14).borderRadius(16)
      } else {
        Button(this.status.enabled ? '生成配对码' : '先开启目录同步').enabled(this.status.enabled && !this.busy && !this.stopping)
          .width('100%').backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.computer(false))
      }
      Button('撤销全部电脑授权').width('100%').enabled(!this.busy).backgroundColor($r('app.color.foam'))
        .fontColor($r('app.color.amber')).onClick(() => this.confirm('撤销全部电脑授权和未使用的配对码？电脑上已保存的副本仍会保留。',
          () => this.computer(true)))
    }
  }

  @Builder
  editor() {
    Row({ space: 12 }) {
      Text(this.current.sync?.conflict ? '检查本机副本' : this.current.id ? '编辑资料' : this.current.kind === 'link' ? '保存链接' : '新建笔记')
        .fontColor($r('app.color.ink')).fontSize(20).fontWeight(FontWeight.Bold).layoutWeight(1)
      this.chip('保存', true, () => this.save())
    }.width('100%').padding({ right: 40 })
    if (this.current.kind === 'link') {
      Text('网址').libraryHint()
      TextInput({ text: this.address, placeholder: 'https://' }).maxLength(4096)
        .onChange((v: string) => this.address = libraryText(v,2048))
    }
    Text('标题').libraryHint()
    TextInput({ text: this.name, placeholder: this.current.file?.name || (this.current.kind === 'link' ? '默认使用网站名' : '默认使用首行文字') })
      .maxLength(400).onChange((v: string) => this.name = libraryText(v,200))
    Text('标签').libraryHint()
    TextInput({ text: this.tags, placeholder: '如 高数 期中复习，空格分隔' }).maxLength(600)
      .onChange((v: string) => this.tags = libraryText(v,300))
    Text(this.current.kind === 'note' ? '笔记正文' : '备注').libraryHint()
    TextArea({ text: this.note, placeholder: '在这里记录…' }).maxLength(64000)
      .height(this.current.kind === 'link' ? 150 : 260).onChange((v: string) => this.note = libraryText(v,32000))
    Text(Array.from(this.note).length + ' / 32000').libraryHint()
  }

  @Builder
  fileReader() {
    if (this.current.file) {
      Text(this.current.file.name + ' · ' + Math.ceil(this.current.file.size / 1024) + ' KiB').libraryHint()
      if (this.busy) {
        Text('正在处理文件…').libraryHint()
      } else if (this.current.file.local === false) {
        if (!this.current.sync?.hasFile) {
          Text('目前只有文件信息。可在原设备开启原件上传，或在本机导入相同的原件。').libraryHint()
        } else if (!this.status.enabled) {
          Text('开启目录同步后可下载此原件。').libraryHint()
        } else {
          this.chip('下载到本机', true, () => this.fileAction('download'))
        }
      } else {
        this.chip('导出原件', true, () => this.fileAction('export'))
      }
      if (this.current.file.pages > 0) {
        if (this.preview) {
          Image(this.preview).width('100%').objectFit(ImageFit.Contain).autoResize(true)
          Row({ space: 8 }) {
            if (this.pdfPage > 0) {
              this.chip('上一页', false, () => this.fileAction('pdf', this.pdfPage - 1))
            }
            Text((this.pdfPage + 1) + ' / ' + this.current.file.pages).libraryHint()
            if (this.pdfPage + 1 < this.current.file.pages) {
              this.chip('下一页', false, () => this.fileAction('pdf', this.pdfPage + 1))
            }
          }
        } else {
          this.chip('预览 PDF 第 ' + (this.pdfPage + 1) + ' 页', false, () => this.fileAction('pdf', this.pdfPage))
        }
      }
      if (this.current.file.text) {
        Divider().color($r('app.color.rule'))
        Text('文件正文' + (this.current.file.text.length === 262144 ? ' · 已截取开头部分' : '')).libraryHint()
        if (this.current.file.text.length > 4000) {
          Row({ space: 8 }) {
            if (this.textPage > 0) {
              this.chip('上一段', false, () => this.textPage--)
            }
            Text((this.textPage + 1) + ' / ' + Math.ceil(this.current.file.text.length / 4000)).libraryHint()
            if ((this.textPage + 1) * 4000 < this.current.file.text.length) {
              this.chip('下一段', false, () => this.textPage++)
            }
          }
        }
        Text(this.current.file.text.slice(this.textPage * 4000, (this.textPage + 1) * 4000))
          .fontColor($r('app.color.ink')).fontSize(16).lineHeight(26).copyOption(CopyOptions.InApp)
      } else if (!this.current.file.pages && this.current.file.local !== false) {
        Text('没有可预览的正文，可导出原件阅读。').libraryHint()
      }
    }
  }

  @Builder
  details() {
    Text(itemType(this.current)).libraryHint()
    Text(this.current.title).fontSize(22).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
    if (this.current.tags) {
      Text(this.current.tags).fontSize(14).fontColor($r('app.color.teal'))
    }
    if (this.current.sync?.conflict) {
      Text('另一端已有更新。这份副本只在本机，检查并保存后才会同步。').fontSize(14).fontColor($r('app.color.amber'))
    }
    if (this.current.deleted) {
      this.chip('恢复资料', true, () => {
        if (this.commit(modifyItem(this.current, 'restore'))) {
          this.sheet = false
          this.s.notify('已恢复到知识库')
        }
      })
    } else {
      Row({ space: 8 }) {
        this.chip(this.current.sync?.conflict ? '检查副本' : '编辑', true, () => this.editing = true)
        if (!this.current.sync?.conflict) {
          this.chip(this.current.favorite ? '取消收藏' : '收藏', false, () => this.commit(modifyItem(this.current, 'favorite')))
        }
        this.chip('移入回收站', false, () => this.remove())
      }
    }
    Divider().color($r('app.color.rule'))
    if (this.current.url) {
      Text(this.current.url).fontColor($r('app.color.teal')).copyOption(CopyOptions.InApp)
      if (!this.current.deleted) {
        this.chip('打开链接', false, () => this.visit())
      }
    }
    if (this.current.file && !this.current.deleted) {
      this.fileReader()
    }
    Text(this.current.note).fontColor($r('app.color.ink')).fontSize(16).lineHeight(27).copyOption(CopyOptions.InApp)
  }

  @Builder
  reader() {
    Scroll() {
      Column({ space: 12 }) {
        if (this.active()) {
          if (this.settings) {
            this.settingsPanel()
          } else if (this.editing) {
            this.editor()
          } else {
            this.details()
          }
        }
      }.padding({ left: 20, right: 20, top: 18, bottom: 56 }).width('100%').alignItems(HorizontalAlign.Start)
    }.width('100%').align(Alignment.Top)
  }

  @Builder
  list(entries: LibraryItem[]) {
    if (!entries.length) {
      Column({ space: 10 }) {
        Image($r('app.media.mint_folder_open')).width(40).height(40)
        Text(this.query ? '没有符合条件的资料' : this.category === '回收站' ? '回收站为空' :
          this.category === '全部' ? '还没有资料' : '暂无' + this.category).fontColor($r('app.color.ink'))
        if (this.query || this.category !== '全部') {
          this.chip('查看全部', false, () => { this.category = '全部'; this.query = '' })
        } else {
          Text('导入课件、收藏链接，或记下学习心得。').libraryHint()
        }
      }.width('100%').padding(32)
    }
    ForEach(entries.slice(0, this.limit), (item: LibraryItem) => {
      Row({ space: 10 }) {
        Row({ space: 12 }) {
          Image(item.file ? $r('app.media.mint_folder_open') : item.kind === 'link' ? $r('app.media.mint_bookmark') : $r('app.media.mint_notebook_pen'))
            .width(39).height(39).padding(9).borderRadius(12)
            .backgroundColor(item.kind === 'link' ? $r('app.color.lilac') : $r('app.color.foam'))
          Column({ space: 5 }) {
            Text(item.title).fontWeight(FontWeight.Bold).fontSize(16).fontColor($r('app.color.ink'))
              .maxLines(2).textOverflow({ overflow: TextOverflow.Ellipsis })
            if (item.note || item.url || item.file) {
              Text(snippet(item, this.query)).libraryHint().maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
            }
            Text(itemType(item) + (item.tags ? ' · ' + item.tags : ''))
              .fontSize(12).fontColor($r('app.color.teal')).maxLines(1).textOverflow({ overflow: TextOverflow.Ellipsis })
          }.layoutWeight(1).alignItems(HorizontalAlign.Start)
        }.layoutWeight(1).onClick(() => this.show(item))
        if (!item.deleted && !item.sync?.conflict) {
          Image($r('app.media.mint_heart')).width(42).height(42).padding(10)
            .fillColor(item.favorite ? '#CE455D' : $r('app.color.muted'))
            .accessibilityText(item.favorite ? '取消收藏' : '收藏')
            .onClick(() => this.commit(modifyItem(item, 'favorite')))
        }
      }.width('100%').padding(14).borderRadius(18).backgroundColor($r('app.color.paper'))
    }, (item: LibraryItem) => item.id + ':' + this.revision)
    if (entries.length > this.limit) {
      this.chip('加载更多', false, () => this.limit += 25)
    }
  }

  build() {
    Column({ space: 12 }) {
      if (!this.active()) {
        Text('账号已切换，请重新打开知识库').libraryHint()
      } else if (this.failed) {
        Text('无法读取本机资料，已暂停写入。').libraryHint()
        this.chip('重试', false, () => this.load())
      } else {
        Row({space:8}) {
          Text(this.owner ? this.status.enabled ? this.syncing ? '同步中…' : '待同步 ' + this.status.pending + ' 项' :
            '仅本机 · 未开启同步' : '访客资料仅保存在本机，登录后单独存放。').libraryHint().layoutWeight(1)
          this.chip('同步与电脑配对', false, () => this.openSettings())
        }.width('100%').enabled(!this.busy)
        if (this.stopping) {
          Text('同步已暂停，请点此重试保存设置。').fontSize(14).fontColor($r('app.color.amber')).onClick(() => this.openSettings())
        } else if (this.syncError && this.status.enabled) {
          Text(this.syncError).fontSize(14).fontColor($r('app.color.amber')).onClick(() => this.openSettings())
        }
        Search({ value: this.query, placeholder: '搜索标题、标签或正文' }).maxLength(200)
          .backgroundColor($r('app.color.paper')).onChange((value: string) => { this.query = value; this.limit = 25 })
        Row({ space: 10 }) {
          Button(this.busy ? '处理中…' : '导入文件').layoutWeight(1).fontSize(14).enabled(!this.busy)
            .backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.fileAction('import'))
          Button('写笔记').fontSize(14).layoutWeight(1).backgroundColor('#005E70').fontColor(Color.White)
            .onClick(() => this.show(blankItem('note')))
          Button('存链接').layoutWeight(1).backgroundColor($r('app.color.paper')).fontColor($r('app.color.teal'))
            .onClick(() => this.show(blankItem('link')))
        }.width('100%')
        Text('导入时保留源文件，每份最多 32 MiB。').libraryHint()
        Scroll() {
          Row({ space: 5 }) {
            if (this.status.conflicts || this.category === '待确认') {
              this.chip('待确认 ' + this.status.conflicts, this.category === '待确认', () => { this.category = '待确认'; this.limit = 25 })
            }
            ForEach(['全部', '收藏', '文件', '笔记', '链接', '回收站'], (tab: string) => {
              this.chip(tab, this.category === tab, () => { this.category = tab; this.limit = 25 })
            })
          }
        }.scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
        this.list(searchLibrary(this.items, this.query, this.category))
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
      .bindSheet(this.sheet, this.reader(), { backgroundColor: $r('app.color.paper'),
        onWillDismiss: (action: DismissSheetAction) => this.close(action),
        onDisappear: () => {
          this.sheet = false
          this.editing = false
          this.settings = false
          this.clearCode()
          this.clearPreview()
        } })
  }
}
