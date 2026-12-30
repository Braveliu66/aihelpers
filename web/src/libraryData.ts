import { useEffect, useMemo, useState } from 'react'
import { account, isLive, useLocal, type LinkItem } from './shared'

export type Doc = {
  id: string
  title: string
  ver: number
  course: string
  folder: string
  tags: string
  pages: string[]
  pageCount?: number
  groups?: string
  bin?: boolean
  pdf?: boolean
  linked?: boolean
  hash?: string
}
export type Mark = {
  id: string
  doc: string
  page: number
  quote: string
  comment: string
  start: number
}
export type Note = { id: string; title: string; body: string; refs: Mark[]; course: string; bin?: boolean }

export const demos: Doc[] = isLive
  ? []
  : [
      {
        id: 'math',
        title: '高等数学 · 第六章',
        course: '高等数学',
        folder: '课件',
        tags: '定积分 复习',
        groups: '期末备考',
        ver: 1,
        pages: [
          '定积分的几何意义\n我们熟悉矩形的面积公式。如果边界是一条曲线，又该怎样求出它下方的面积呢？\n把区间分成小段，分别用矩形近似这些细条。分割越细，矩形面积之和就越接近曲边梯形的真实面积。\n定积分是积分和在分割不断细化时的极限。\n思考  如果函数的图像位于横轴下方，积分值还等于几何面积吗？',
          '微积分基本定理\n设函数 f 在闭区间上连续，其原函数为 F。定积分可以通过原函数在区间两端的差求出。\n牛顿与莱布尼茨公式把面积计算转化为原函数的求解。\n练习  计算函数 f(x) = x² 在区间 [0, 3] 上的积分。',
          '分部积分法\n从乘积求导公式出发，对等式两边积分，就能得到分部积分公式。\n先判断哪一部分求导后更简单，再检查另一部分能否方便地求出原函数。\n练习  尝试求出 x·cos(x) 在区间 [0, π] 上的积分。',
        ],
      },
      {
        id: 'physics',
        title: '大学物理 · 波动光学',
        course: '大学物理',
        folder: '课件',
        tags: '物理 光学',
        groups: '期末备考',
        ver: 1,
        pages: [
          '双缝干涉\n来自两个狭缝的相干光在观察屏上叠加，重叠区域出现明暗相间的条纹。\n相邻亮纹的间距与波长成正比，与双缝间距成反比。\n思考  将红光替换成蓝光，条纹间距会怎样改变？',
        ],
      },
      {
        id: 'data',
        title: '数据结构 · 栈与队列',
        course: '数据结构',
        folder: '习题',
        tags: '期末 练习',
        ver: 1,
        pages: [
          '理解栈与队列\n栈是一种只允许在一端进行插入或删除的线性表。栈中的元素遵循后进先出的规律。\n队列在一端插入，在另一端删除，元素遵循先进先出的规律。\n练习  用两个栈模拟一个队列。',
        ],
      },
    ]
export const seedNotes: Note[] = isLive
  ? []
  : [
      {
        id: 'n1',
        title: '第六章课堂笔记',
        course: '高等数学',
        body: '## 一、定积分\n\n分割 → 近似 → 求和 → 取极限\n\n- [ ] 复习牛顿与莱布尼茨公式',
        refs: [],
      },
    ]
export const newId = () => crypto.randomUUID()
export function docLink(d: Doc): LinkItem {
  return { title: d.title, page: '资料库', sub: '阅读', id: d.id }
}
export function noteLink(n: Note): LinkItem {
  return { title: n.title, page: '资料库', sub: '笔记', id: n.id }
}
export function useLibrarySearch(enabled = true): LinkItem[] {
  const [docs] = useLocal('lib-docs', demos)
  const [notes] = useLocal('lib-notes', seedNotes)
  const [marks] = useLocal<Mark[]>('lib-marks', [])
  const [index, setIndex] = useState<Map<string, string>>(new Map())
  useEffect(() => {
    const files = docs.filter((d) => !d.bin && d.pageCount)
    if (!enabled || !files.length) return
    let active = true
    // Load only the searchable text. Files and handles never enter search results.
    withFiles(account, 'readonly', (store) => files.map((d) => store.get('text:' + d.id)))
      .then((results) => {
        if (!active) return
        setIndex(new Map(results.map((r, i) => [files[i].id, r.result || ''])))
      })
      .catch(() => {
        if (active) setIndex(new Map())
      })
    return () => {
      active = false
    }
  }, [enabled, docs, account])
  return useMemo(() => {
    if (!enabled) return []
    const visible = docs.filter((d) => !d.bin)
    const ids = new Set(visible.map((d) => d.id))
    return [
      ...visible.map((d) => ({
        ...docLink(d),
        detail: [d.course, d.tags, d.groups, index.get(d.id) || d.pages.join(' ')].join(' '),
      })),
      ...notes.filter((n) => !n.bin).map((n) => ({ ...noteLink(n), detail: n.body })),
      ...marks
        .filter((m) => ids.has(m.doc))
        .map((m) => ({
          title: m.comment || m.quote || '书签',
          detail: m.quote,
          page: '资料库',
          sub: '阅读',
          id: m.doc + '~' + m.id,
        })),
    ]
  }, [enabled, docs, notes, marks, index])
}

// Versions refer to immutable originals. Never bind an old citation to a changed file.
export async function digest(bytes: ArrayBuffer) {
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))).join('.')
}
export function textPages(bytes: ArrayBuffer) {
  return new TextDecoder().decode(bytes).match(/[\s\S]{1,1800}/gu) || ['']
}
export async function inspect(
  file: File,
  signal: AbortSignal,
  progress: (page: number, count: number) => void
) {
  const pdf = /\.pdf$/i.test(file.name)
  if (!pdf && !/\.(txt|md|markdown)$/i.test(file.name)) throw Error('请选择 PDF、TXT 或 Markdown 文件')
  const bytes = await file.arrayBuffer()
  const hash = await digest(bytes)
  signal.throwIfAborted()
  if (!pdf) return { hash, pdf, pages: textPages(bytes) }
  const { pdfOpen } = await import('./libraryPdf')
  signal.throwIfAborted()
  const task = pdfOpen(bytes)
  try {
    const book = await task.promise
    const pages: string[] = []
    for (let i = 1; i <= book.numPages; i++) {
      signal.throwIfAborted()
      if (i === 1 || i === book.numPages || i % 10 === 0) progress(i, book.numPages)
      const page = await book.getPage(i)
      pages.push((await page.getTextContent()).items.map((it) => ('str' in it ? it.str : '')).join(''))
      page.cleanup()
    }
    return { hash, pdf, pages }
  } finally {
    await task.destroy()
  }
}

// Keep full-text indexes with their originals instead of serializing them into localStorage on every edit.
async function withFiles<T>(owner: string, mode: IDBTransactionMode, run: (store: IDBObjectStore) => T) {
  const name = (isLive ? 'wxd-library:live:' : 'wxd-library:') + owner
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const req = indexedDB.open(name, 1)
    req.onupgradeneeded = () => req.result.createObjectStore('files')
    req.onerror = () => reject(req.error)
    req.onsuccess = () => resolve(req.result)
  })
  try {
    return await new Promise<T>((resolve, reject) => {
      const tx = db.transaction('files', mode)
      const result = run(tx.objectStore('files'))
      tx.oncomplete = () => resolve(result)
      tx.onabort = () => reject(tx.error)
    })
  } finally {
    db.close()
  }
}
export async function clearLibraryFiles(owner: string): Promise<void> {
  await withFiles(owner, 'readwrite', (store) => store.clear())
}
export async function original(
  owner: string,
  id: string,
  value: File | FileSystemFileHandle,
  pages?: string[]
) {
  await withFiles(owner, 'readwrite', (store) => {
    store.put(value, id)
    if (pages) store.put(pages.join(' '), 'text:' + id)
  })
}
export async function discardOriginal(owner: string, id: string) {
  await withFiles(owner, 'readwrite', (store) => {
    store.delete(id)
    store.delete('text:' + id)
  })
}
export async function readBytes(owner: string, doc: Pick<Doc,'id'|'linked'|'hash'>) {
  const req = await withFiles(owner, 'readonly', (store) => store.get(doc.id))
  const source: File | FileSystemFileHandle = req.result
  const bytes = await (source instanceof File ? source : await source.getFile()).arrayBuffer()
  if (doc.linked && (await digest(bytes)) !== doc.hash) throw Error('原文件已变化')
  return bytes
}
