import { util, url } from '@kit.ArkTS'
import { common } from '@kit.AbilityKit'
import { image } from '@kit.ImageKit'
import { importFile, exportFile, renderPdf, LibraryProblem } from './LibraryFiles'
import { Account } from './Account'
import { Session } from './Session'
import { LibraryItem, loadLibrary, modifyItem, normalise, saveItem, searchLibrary, snippet } from './LibraryData'

function itemType(item: LibraryItem): string {
  return item.file ? '文件' : item.kind === 'link' ? '链接' : '笔记'
}

function siteName(address: string): string {
  try {
    const site = url.URL.parseURL(address)
    if (site.username || site.password || Number(site.port) > 65535) return ''
    return site.hostname
  } catch {
    return ''
  }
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
  }

  aboutToDisappear(): void {
    this.visible = false
    this.clearPreview()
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
        const hashes = this.items.filter((v: LibraryItem) => !v.deleted && v.kind === 'file')
          .map((v: LibraryItem) => v.file?.hash || '')
        const file = await importFile(context, this.s, active, hashes)
        if (!file || !active()) return
        const item = blankItem('file')
        item.id = util.generateRandomUUID()
        item.file = file
        if (this.commit(normalise(item, siteName))) {
          this.query = ''
          this.category = '全部'
          this.s.notify('已导入本机知识库')
        }
      } else if (current.file && active()) {
        if (action === 'export') {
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
      if (active()) this.s.notify(e instanceof LibraryProblem ? e.message : '文件操作未完成，请重试')
    } finally {
      this.busy = false
    }
  }

  private load(): void {
    if (!this.active()) return
    try {
      this.items = loadLibrary((key: string) => this.s.readLocal(key))
      this.failed = false
    } catch {
      this.failed = true
    }
  }

  private show(item: LibraryItem): void {
    if (this.busy) return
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

  private commit(item: LibraryItem): boolean {
    if (!this.active() || this.failed) return false
    try {
      this.items = saveItem(this.items, item, (key: string) => this.s.readLocal(key),
        (key: string, value: string, secondKey: string, secondValue: string) =>
          this.s.saveLocal(key, value, secondKey, secondValue))
      this.revision++
      if (this.sheet) this.current = item
      return true
    } catch (e) {
      this.s.notify((e as Error).message)
      return false
    }
  }

  private save(): void {
    try {
      const item = normalise({ id: this.current.id || util.generateRandomUUID(), kind: this.current.kind,
        title: this.name, url: this.address, note: this.note, tags: this.tags, favorite: this.current.favorite,
        deleted: false, file: this.current.file }, siteName)
      if (this.commit(item)) {
        this.editing = false
        this.sheet = false
        this.category = '全部'
        this.query = ''
        this.s.notify('已保存到本机知识库')
      }
    } catch (e) {
      this.s.notify((e as Error).message)
    }
  }

  private remove(): void {
    const item = this.current
    this.getUIContext().showAlertDialog({
      title: '移入本机回收站？', message: '资料会从普通搜索和收藏中隐藏，可在回收站恢复。',
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '移入回收站', action: () => {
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
  editor() {
    Row({ space: 12 }) {
      Text(this.current.id ? '编辑资料' : this.current.kind === 'link' ? '保存链接' : '新建笔记')
        .fontColor($r('app.color.ink')).fontSize(20).fontWeight(FontWeight.Bold).layoutWeight(1)
      this.chip('保存', true, () => this.save())
    }.width('100%').padding({ right: 40 })
    if (this.current.kind === 'link') {
      Text('网址').libraryHint()
      TextInput({ text: this.address, placeholder: 'https://' }).maxLength(2048)
        .onChange((v: string) => this.address = v)
    }
    Text('标题').libraryHint()
    TextInput({ text: this.name, placeholder: this.current.file?.name || (this.current.kind === 'link' ? '默认使用网站名' : '默认使用首行文字') })
      .maxLength(200).onChange((v: string) => this.name = v)
    Text('标签').libraryHint()
    TextInput({ text: this.tags, placeholder: '如 高数 期中复习，空格分隔' }).maxLength(300)
      .onChange((v: string) => this.tags = v)
    Text(this.current.kind === 'note' ? '笔记正文' : '备注').libraryHint()
    TextArea({ text: this.note, placeholder: '在这里记录…' }).maxLength(32000)
      .height(this.current.kind === 'link' ? 150 : 260).onChange((v: string) => this.note = v)
    Text(this.note.length + ' / 32000').libraryHint()
  }

  @Builder
  fileReader() {
    if (this.current.file) {
      Text(this.current.file.name + ' · ' + Math.ceil(this.current.file.size / 1024) + ' KiB').libraryHint()
      if (this.busy) {
        Text('正在处理文件…').libraryHint()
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
      } else if (!this.current.file.pages) {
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
    if (this.current.deleted) {
      this.chip('恢复资料', true, () => {
        if (this.commit(modifyItem(this.current, 'restore'))) {
          this.sheet = false
          this.s.notify('已恢复到知识库')
        }
      })
    } else {
      Row({ space: 8 }) {
        this.chip('编辑', true, () => this.editing = true)
        this.chip(this.current.favorite ? '取消收藏' : '收藏', false, () => this.commit(modifyItem(this.current, 'favorite')))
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
          if (this.editing) {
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
        if (!item.deleted) {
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
        Text(this.owner ? '仅本机 · 未开启同步' : '访客资料仅保存在本机，登录后单独存放。').libraryHint()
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
        onDisappear: () => { this.sheet = false; this.clearPreview() } })
  }
}
