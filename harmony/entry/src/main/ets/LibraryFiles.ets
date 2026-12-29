import { util } from '@kit.ArkTS'
import { zlib } from '@kit.BasicServicesKit'
import { common } from '@kit.AbilityKit'
import { fileIo as fs, picker } from '@kit.CoreFileKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { image } from '@kit.ImageKit'
import { pdfService } from '@kit.PDFKit'
import { LibraryFile, checkSource, textLimit } from './LibraryData'
import { Session } from './Session'

const chunk = 384 * 1024

export class LibraryProblem extends Error {}

function checkActive(active: () => boolean): void {
  if (!active()) throw new LibraryProblem('操作已取消')
}

async function digest(bytes: Uint8Array): Promise<string> {
  const md = cryptoFramework.createMd('SHA256')
  await md.update({ data: bytes })
  const value = (await md.digest()).data
  let key = ''
  for (let i = 0; i < value.length; i++) key += value[i].toString(16).padStart(2, '0')
  return key
}

function plainText(name: string, bytes: Uint8Array): string {
  if (!/\.(txt|md|markdown|csv|tsv|json|log|kt|py|java|cpp|c)$/i.test(name)) return ''
  const head = bytes.slice(0, textLimit * 4)
  const encoding = head[0] === 255 && head[1] === 254 ? 'utf-16le' :
    head[0] === 254 && head[1] === 255 ? 'utf-16be' : 'utf-8'
  let text = util.TextDecoder.create(encoding).decodeToString(head)
  if (encoding === 'utf-8' && text.slice(0, textLimit).includes('\ufffd')) {
    text = util.TextDecoder.create('gb18030').decodeToString(head)
  }
  return text.replace(/^\ufeff/, '').slice(0, textLimit).replace(/\u0000/g, ' ')
}

async function inflateXml(input: Uint8Array, size: number): Promise<Uint8Array> {
  const zip = await zlib.createZip()
  const stream: zlib.ZStream = { nextIn: input.buffer, availableIn: input.length,
    nextOut: new ArrayBuffer(size + 1), availableOut: size + 1 }
  await zip.inflateInit2(stream, -15)
  try {
    const status = await zip.inflate(stream, zlib.CompressFlushMode.FINISH)
    if (status !== zlib.ReturnStatus.STREAM_END || !stream.nextOut || stream.totalOut !== size) {
      throw new Error('Invalid compressed document')
    }
    return new Uint8Array(stream.nextOut, 0, size)
  } finally {
    await zip.inflateEnd(stream)
  }
}

// Read only the text-bearing ZIP entries into bounded memory. Never extract paths or resolve XML entities.
async function officeText(bytes: Uint8Array, word: boolean, active: () => boolean): Promise<string> {
  const data = new DataView(bytes.buffer)
  const short = (offset: number): number => data.getUint16(offset, true)
  const long = (offset: number): number => data.getUint32(offset, true)
  const end = bytes.length - 22
  if (end < 0 || long(end) !== 0x06054b50 || short(end + 10) > 2048) return ''
  let pos = long(end + 16)
  let total = 0
  const pages = new Map<number, string>()
  const decoder = util.TextDecoder.create('utf-8')
  for (let i = 0; i < short(end + 10); i++) {
    checkActive(active)
    if (long(pos) !== 0x02014b50) return ''
    const name = decoder.decodeToString(bytes.slice(pos + 46, pos + 46 + short(pos + 28)))
    const slide = /^ppt\/slides\/slide(\d+)\.xml$/.exec(name)
    const page = word ? (name === 'word/document.xml' ? 1 : 0) : (slide ? Number(slide[1]) : 0)
    if (page > 0) {
      const size = long(pos + 24)
      const packed = long(pos + 20)
      const header = long(pos + 42)
      total += size + packed
      if (size > 8 * 1024 * 1024 || total > 32 * 1024 * 1024 || long(header) !== 0x04034b50) return ''
      const start = header + 30 + short(header + 26) + short(header + 28)
      if (start + packed > end || ![0, 8].includes(short(pos + 10))) return ''
      const raw = bytes.slice(start, start + packed)
      const xml = decoder.decodeToString(short(pos + 10) === 8 ? await inflateXml(raw, size) : raw)
      if (/<!DOCTYPE|<!ENTITY/i.test(xml)) return ''
      const tags = /<(?:w|a):t(?:\s[^<>]*)?>([^<]*)<\/(?:w|a):t>|<\/(?:w|a):p>|<(?:w|a):br\s*\/>/g
      let match = tags.exec(xml)
      let text = ''
      while (match && text.length < textLimit) {
        text += match[1] === undefined ? '\n' : match[1]
        match = tags.exec(xml)
      }
      pages.set(page, text.trim().replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"')
        .replace(/&apos;/g, "'").replace(/&amp;/g, '&').slice(0, textLimit))
      if (word) break
    }
    pos += 46 + short(pos + 28) + short(pos + 30) + short(pos + 32)
  }
  return Array.from(pages.keys()).sort((a: number, b: number) => a - b)
    .map((page: number) => pages.get(page) || '').join('\f').slice(0, textLimit)
}

async function writeAll(fd: number, bytes: Uint8Array, active: () => boolean): Promise<void> {
  let offset = 0
  while (offset < bytes.length) {
    checkActive(active)
    const count = await fs.write(fd, bytes.slice(offset, offset + chunk).buffer)
    if (count <= 0) throw new LibraryProblem('文件写入不完整，请重新导出')
    offset += count
  }
}

// PDFKit needs a path. Remove the directory entry before writing any private data.
async function withPdf(context: common.UIAbilityContext, bytes: Uint8Array, active: () => boolean,
  visit: (doc: pdfService.PdfDocument) => Promise<void>): Promise<void> {
  const path = context.cacheDir + '/' + util.generateRandomUUID() + '.pdf'
  const temp = await fs.open(path, fs.OpenMode.READ_WRITE | fs.OpenMode.CREATE | fs.OpenMode.NOFOLLOW)
  try {
    await fs.unlink(path)
    await writeAll(temp.fd, bytes, active)
    checkActive(active)
    const doc = new pdfService.PdfDocument()
    try {
      if (doc.loadDocument('/proc/self/fd/' + temp.fd) !== pdfService.ParseResult.PARSE_SUCCESS) {
        throw new LibraryProblem('无法预览此 PDF，可导出原件阅读')
      }
      await visit(doc)
    } finally {
      doc.releaseDocument()
    }
  } finally {
    await fs.close(temp)
  }
}

interface Selection {
  name: string
  bytes: Uint8Array
}

async function readSource(uri: string, active: () => boolean): Promise<Selection> {
  const source = await fs.open(uri, fs.OpenMode.READ_ONLY)
  try {
    const size = (await fs.stat(source.fd)).size
    try {
      checkSource(source.name, size)
    } catch (e) {
      throw new LibraryProblem((e as Error).message)
    }
    const bytes = new Uint8Array(size)
    const buffer = new ArrayBuffer(chunk)
    let offset = 0
    while (offset < size) {
      checkActive(active)
      const count = await fs.read(source.fd, buffer, { length: Math.min(chunk, size - offset) })
      if (!count) throw new LibraryProblem('文件读取不完整，请重新选择')
      bytes.set(new Uint8Array(buffer, 0, count), offset)
      offset += count
    }
    if (await fs.read(source.fd, buffer)) throw new LibraryProblem('文件已变化，请重新选择')
    return { name: source.name, bytes: bytes }
  } finally {
    await fs.close(source)
  }
}

function part(hash: string, offset: number): string {
  return 'library.bytes.' + hash + '.' + offset
}

export async function importFile(context: common.UIAbilityContext, s: Session, active: () => boolean,
  existing: string[]): Promise<LibraryFile | undefined> {
  const selected = await new picker.DocumentViewPicker(context).select({ maxSelectNumber: 1 })
  if (!selected.length || !active()) return undefined
  const source = await readSource(selected[0], active)
  const bytes = source.bytes
  const hash = await digest(bytes)
  checkActive(active)
  if (existing.includes(hash)) throw new LibraryProblem('资料已在知识库里，可直接搜索打开')
  return await storeFile(context, s, source.name, bytes, hash, active)
}

export async function receiveFile(context: common.UIAbilityContext, s: Session, file: LibraryFile,
  data: ArrayBuffer, active: () => boolean): Promise<LibraryFile> {
  const bytes = new Uint8Array(data)
  if (bytes.length !== file.size || await digest(bytes) !== file.hash) {
    throw new LibraryProblem('下载的原件大小或摘要不符，未保存')
  }
  checkActive(active)
  return await storeFile(context, s, file.name, bytes, file.hash, active)
}

async function storeFile(context: common.UIAbilityContext, s: Session, name: string, bytes: Uint8Array,
  hash: string, active: () => boolean): Promise<LibraryFile> {
  const file: LibraryFile = { name: name, size: bytes.length, hash: hash, text: '', pages: 0 }
  try {
    if (/\.pdf$/i.test(name)) {
      await withPdf(context, bytes, active, async (doc: pdfService.PdfDocument) => {
        file.pages = doc.getPageCount()
        for (let i = 0; i < Math.min(500, file.pages) && file.text.length < textLimit; i++) {
          if (i % 5 === 0) await new Promise<void>((resolve) => setTimeout(resolve, 1))
          checkActive(active)
          const page = doc.getPage(i)
          try {
            file.text = (file.text + (i ? '\f' : '') + page.getTextContent().replace(/\f/g, ' ')).slice(0, textLimit)
          } finally {
            page.release()
          }
        }
      })
    } else {
      file.text = /\.(docx|pptx)$/i.test(name) ? await officeText(bytes, /\.docx$/i.test(name), active) :
        plainText(name, bytes)
    }
  } catch {
    // Unsupported formats and password-protected PDFs can still be exported.
  }
  const codec = new util.Base64Helper()
  for (let offset = 0; offset < bytes.length; offset += chunk) {
    const encoded = await codec.encodeToString(bytes.slice(offset, offset + chunk))
    checkActive(active)
    if (!s.saveLocal(part(hash, offset), encoded)) throw new LibraryProblem('原件保存失败，请重试')
  }
  return file
}

export async function original(s: Session, file: LibraryFile, active: () => boolean): Promise<Uint8Array> {
  const bytes = new Uint8Array(file.size)
  const codec = new util.Base64Helper()
  for (let offset = 0; offset < file.size; offset += chunk) {
    checkActive(active)
    const value = s.readLocal(part(file.hash, offset))
    if (!value) throw new LibraryProblem('本机原件不完整，请重新导入')
    bytes.set(await codec.decode(value), offset)
  }
  if (await digest(bytes) !== file.hash) throw new LibraryProblem('原件校验失败，请重新导入')
  checkActive(active)
  return bytes
}

export async function exportFile(context: common.UIAbilityContext, s: Session, file: LibraryFile,
  active: () => boolean): Promise<boolean> {
  const bytes = await original(s, file, active)
  const targets = await new picker.DocumentViewPicker(context).save({ newFileNames: [file.name] })
  if (!targets.length || !active()) return false
  const dest = await fs.open(targets[0], fs.OpenMode.WRITE_ONLY | fs.OpenMode.TRUNC)
  try {
    await writeAll(dest.fd, bytes, active)
  } finally {
    await fs.close(dest)
  }
  return true
}

export async function renderPdf(context: common.UIAbilityContext, s: Session, file: LibraryFile,
  active: () => boolean, index: number): Promise<image.PixelMap | undefined> {
  const bytes = await original(s, file, active)
  let result: image.PixelMap | undefined = undefined
  await withPdf(context, bytes, active, async (doc: pdfService.PdfDocument) => {
    const page = doc.getPage(index)
    try {
      const matrix = new pdfService.PdfMatrix()
      const scale = 1800 / Math.max(page.getWidth(), page.getHeight())
      matrix.width = Math.max(1, Math.round(page.getWidth() * scale))
      matrix.height = Math.max(1, Math.round(page.getHeight() * scale))
      matrix.x = 0
      matrix.y = 0
      matrix.rotate = 0
      result = page.getCustomPagePixelMap(matrix, false, true)
    } finally {
      page.release()
    }
  })
  return result
}
