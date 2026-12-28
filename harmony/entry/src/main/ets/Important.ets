import { Highlight, visibleHighlights, hiddenKeys } from './HomeLayout'
import { Session } from './Session'
import { cardsFor, SchoolRow } from './Timetable'
import { messageKey } from './ContentKey'

const day = 86400000

interface Bulletin {
  id: string
  title: string
  revision: number
  activeUntil?: string
  publishedAt: string
  publisher?: string
}

interface NoticePage {
  items: Bulletin[]
  nextCursor: string | null
}

class Highlights {
  items: Highlight[] = []
  issue: boolean = false
}

function urgent(title: string, until: number, now: number): boolean {
  return (!until || until > now) && (/重要|紧急|停课|调课/.test(title) || (until > 0 && until - now <= 2 * day))
}

function rank(items: Highlight[], now: number): Highlight[] {
  const bucket = (due: number): number => !due || due - now > 2 * day ? 2 : due - now <= day ? 0 : 1
  return items.sort((a: Highlight, b: Highlight) => bucket(a.due) - bucket(b.due) ||
    b.changed - a.changed || (a.due || Number.MAX_SAFE_INTEGER) - (b.due || Number.MAX_SAFE_INTEGER))
}

function preview(s: Session, items: Highlight[], hidden: string[]): void {
  const active = visibleHighlights(items,hidden,s.school,s.gradesHidden,Date.now())
  s.replace('重要事情',active.map((m:Highlight) => m.title.replace(/\|/g,'｜')+'|'+m.subtitle.replace(/\n/g,' · ')))
  s.homeHighlights = items
  s.homeHidden = hidden
}

export function setHomeHidden(s:Session,id:string,hide:boolean):boolean {
  if (s.demo || !s.account || !s.signedIn || !s.homeHighlights.some((item:Highlight) => item.key === id)) return false
  try {
    const keys = hiddenKeys(JSON.parse(s.readLocal('important.hidden') || '[]') as string[],id,hide)
    if (!s.saveLocal('important.hidden',JSON.stringify(keys))) return false
    preview(s,s.homeHighlights,keys)
    return true
  } catch { s.notify('无法更新重要事情'); return false }
}

let sequence: number = 0

export async function loadImportant(s: Session): Promise<Highlights> {
  const owner = s.account
  const result = new Highlights()
  if (!owner || s.demo || !s.signedIn) return result
  const turn = ++sequence
  const current = (): boolean => turn === sequence && owner === s.account && !s.demo
  const now = Date.now()
  const items: Highlight[] = []
  const revision = s.schoolRevision
  if (owner.schoolLogin || s.school) {
    try {
      const saved = s.schoolCopy('school/exams')
      let raw = saved
      if (!saved || !s.cache.currentDay('school/exams')) {
        try { raw = await s.api('school/exams') } catch (e) {
          if (!saved || revision !== s.schoolRevision || (e as Error).message !== 'Network unavailable') throw new Error('Exams')
          result.issue = true
        }
      }
      if (!current() || revision !== s.schoolRevision) return new Highlights()
      const exams = cardsFor('exams', JSON.parse(raw) as SchoolRow[], now)
      for (const exam of exams) {
        if (exam.group !== '待考试') continue
        items.push({ key: messageKey('exam:' + exam.title + ':' + exam.note), title: exam.title + ' · 考试',
          subtitle: exam.note, page: '考试安排', param: '', due: exam.order, changed: 0 })
      }
    } catch {
      result.issue = true
    }
  }
  if (!current()) return new Highlights()
  try {
    const cursors = new Set<string>()
    let cursor = ''
    do {
      cursors.add(cursor)
      const path = 'campus/articles?site=today&channel=notice&activeOnly=true&limit=100'
      const page = JSON.parse(await s.api(path + (cursor ? '&cursor=' + encodeURIComponent(cursor) : ''))) as NoticePage
      if (!current()) return new Highlights()
      for (const n of page.items) {
        const until = n.activeUntil ? Date.parse(n.activeUntil) : 0
        if (!urgent(n.title, until, now)) continue
        items.push({ key: 'notice:' + n.id + ':' + n.revision, title: n.title,
          subtitle: n.publishedAt.slice(0, 10) + ' · ' + (n.publisher || '校园资讯'),
          page: '资讯正文', param: n.id, due: until, changed: Date.parse(n.publishedAt) })
      }
      cursor = page.nextCursor ?? ''
    } while (cursor && !cursors.has(cursor))
  } catch {
    result.issue = true
  }
  if (!current()) return new Highlights()
  if (revision !== s.schoolRevision) return new Highlights()
  if (s.school) {
    const schedule = s.cache.changeTime('school/schedule/snapshot')
    const grades = s.gradesHidden ? 0 : s.cache.changeTime('school/scores')
    if (schedule) items.push({ key: 'schedule:' + schedule, title: '近期课表有调整', subtitle: '请核对课程时段和上课地点',
      page: '课程表', param: '', due: 0, changed: schedule })
    if (grades) items.push({ key: 'grades:' + grades, title: '成绩有更新', subtitle: '点开查看本人课程成绩',
      page: '查成绩', param: '', due: 0, changed: grades })
  }
  result.items = rank(items, now)
  preview(s, result.items, JSON.parse(s.readLocal('important.hidden') || '[]') as string[])
  return result
}

@Component
export struct Important {
  @ObjectLink s: Session
  @State private highlights: Highlights = new Highlights()
  @State private hidden: string[] = []
  @State private archive: boolean = false
  @State private loading: boolean = false
  @State private last: string = ''

  aboutToAppear(): void {
    this.refresh()
  }

  private async refresh(): Promise<void> {
    if (!this.s.account || this.loading) return
    this.loading = true
    try {
      this.hidden = JSON.parse(this.s.readLocal('important.hidden') || '[]') as string[]
      this.highlights = await loadImportant(this.s)
    } finally {
      this.loading = false
    }
  }

  private change(key: string): void {
    const remove = this.hidden.includes(key)
    const keys = hiddenKeys(this.hidden,key,!remove)
    if (this.s.saveLocal('important.hidden', JSON.stringify(keys))) {
      this.hidden = keys
      this.last = remove ? '' : key
      preview(this.s, this.highlights.items, keys)
    }
  }

  private list(archive: boolean): Highlight[] {
    return this.highlights.items.filter((n: Highlight) => this.hidden.includes(n.key) === archive &&
      (n.page === '资讯正文' || this.s.school && !(this.s.gradesHidden && n.page === '查成绩')))
  }

  build() {
    if (!this.s.signedIn) {
      Text('登录后汇总近期考试和校园重要通知。').fontColor($r('app.color.muted'))
      Button('教务处登录').backgroundColor('#005E70').fontColor(Color.White).onClick(() => this.s.open('教务处登录'))
    } else if (this.loading) {
      LoadingProgress().width(44).height(44)
    } else {
      Row({ space: 8 }) {
        ForEach(['待查看', '已收起'], (label: string, i: number) => {
          Button(label + ' ' + this.list(i === 1).length).fontSize(14)
            .backgroundColor(this.archive === (i === 1) ? '#005E70' : $r('app.color.foam'))
            .fontColor(this.archive === (i === 1) ? Color.White : $r('app.color.teal'))
            .onClick(() => this.archive = i === 1)
        })
        Blank()
        Button('刷新').fontColor($r('app.color.teal')).backgroundColor(Color.Transparent).onClick(() => this.refresh())
      }.width('100%')
      if (this.highlights.issue) {
        Text('部分来源暂时无法核实，请检查学校身份或稍后重试。').fontColor($r('app.color.muted')).fontSize(14)
      }
      if (this.last) {
        Button('已收起 1 条 · 撤销').fontColor($r('app.color.teal')).backgroundColor($r('app.color.foam'))
          .onClick(() => this.change(this.last))
      }
      if (!this.list(this.archive).length) {
        Text(this.archive ? '暂无收起的事项' : '暂无待查看的事项').fontColor($r('app.color.muted')).padding(26)
      }
      ForEach(this.list(this.archive), (n: Highlight) => {
        Row({ space: 8 }) {
          Column({ space: 6 }) {
            Text(n.title).fontWeight(FontWeight.Bold).fontColor($r('app.color.ink'))
            Text(n.subtitle).fontSize(14).fontColor($r('app.color.muted'))
          }.alignItems(HorizontalAlign.Start).layoutWeight(1).onClick(() => this.s.open(n.page, n.param))
          Button(this.archive ? '恢复' : '收起').fontSize(14).backgroundColor($r('app.color.foam'))
            .fontColor($r('app.color.teal')).onClick(() => this.change(n.key))
        }.width('100%').padding(16).borderRadius(20).backgroundColor($r('app.color.paper'))
      }, (n: Highlight) => n.key)
    }
  }
}
