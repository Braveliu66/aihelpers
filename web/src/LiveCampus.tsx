import { useEffect, useRef, useState } from 'react'
import {
  Bell,
  BellOff,
  BookOpen,
  Bookmark,
  Check,
  ChevronLeft,
  ChevronRight,
  CirclePlus,
  ExternalLink,
  ListChecks,
  RefreshCw,
  Search,
  SlidersHorizontal,
} from 'lucide-react'
import { request, useQuery, type LiveHost } from './client'
import { day, useLocal } from './shared'
import './campus.css'
import './live-campus.css'

const campus = { notice: '通知公告', lecture: '学术讲座', abroad: '留学咨询', disclosure: '信息公开' }
const employment = { job: '就业信息', fair: '专场招聘', internship: '实习信息', startup: '创新创业' }
const channels: Record<string, string> = { ...campus, ...employment }
const jobs = '校招信息',
  daily = 'AI 日报',
  wiki = '校园知识库'
const tabs = [...Object.values(campus), jobs, daily, wiki]
const dailyTabs = ['头条', '模型发布/更新', '行业动态', '论文研究', '技巧与观点', '快讯']
const fields: Record<string, string> = {
  eventDate: '举办日期',
  eventTime: '时间',
  location: '地点',
  meeting: '线上参会',
  deadline: '截止时间',
  registrationTime: '报名时间',
  startDate: '开始日期',
  speaker: '主讲人',
  affiliation: '所属单位',
  organizer: '主办单位',
  audience: '面向对象',
  project: '项目',
  university: '院校',
  positions: '招聘岗位',
  jobCategories: '岗位类别',
  degrees: '学历',
  majors: '专业',
  requirements: '要求',
  industry: '行业',
}
type Props = { host: LiveHost }
type Version = { id: string; revision: number }
type Article = Version & {
  channel: string
  site: string
  title: string
  publisher: string | null
  publishedAt: string
  verifiedAt?: string
  activeUntil: string | null
  link: string
  summary: string | null
  body?: string | null
  facts: Record<string, string | string[]>
}
type ArticlePage = { items: Article[]; nextCursor: string | null }
type Sources = {
  starts: string
  ends: string
  items: { channel: string; name: string; state: string; checkedAt: string | null }[]
}
type Link = {
  id: string
  title: string
  source: string
  url: string
  original: string
  withdrawn?: boolean
}
type Item = Link & { section: string; summary: string }
type Report = { date: string; title: string; summary: string; url: string; items: Item[]; notice?: unknown }
type Issue = { state: 'ready' | 'pending' | 'disabled' | 'failed'; report: Report | null }
type Reader = { subscribed: boolean; readDate: string | null; ready: boolean; date: string | null }
const dailyState = {
  pending: '本期暂未发布',
  disabled: '日报来源已关闭',
  failed: '本期日报核实失败',
  ready: '暂无可读日报',
}
const sourceState: Record<string, string> = {
  ready: '正常',
  disabled: '已关闭',
  refreshing: '更新中',
  pending: '待更新',
  expired: '已过期',
  failed: '更新失败',
  empty: '暂无内容',
}
const stamp = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
})
const beijing = (value: string) => stamp.format(new Date(value))
const subject = (article: Article) => (article.site === 'employment' ? jobs : channels[article.channel])
const channelFor = (name: string) => Object.keys(campus).find((key) => channels[key] === name)
function query(values: Record<string, string>) {
  return new URLSearchParams(
    Object.entries(values).flatMap(([key, value]) => (value.trim() ? [[key, value.trim()]] : []))
  ).toString()
}

function SourceLink({ url, label, school = false }: { url: string; label: string; school?: boolean }) {
  let source: URL
  try {
    source = new URL(url)
  } catch {
    return null
  }
  if (source.protocol !== 'https:' || source.username || source.password || source.port) return null
  if (school && !['today.hitwh.edu.cn', 'job.hitwh.edu.cn'].includes(source.hostname)) return null
  return (
    <a className="live-source" href={source.href} target="_blank" rel="noopener noreferrer">
      {label}
      <ExternalLink size={13} />
    </a>
  )
}
function Status({ error, loading, reload }: { error: string; loading: boolean; reload: () => void }) {
  return (
    <div className="live-status" role="status">
      {loading ? '正在加载…' : error}
      {!loading && error && (
        <button className="btn" onClick={reload}>
          重试
        </button>
      )}
    </div>
  )
}

// 只记录已读的文章 ID 和版本。不在本机缓存校园文章内容。
function useRead(term?: string) {
  const [stored, save] = useLocal<{ term: string; items: Record<string, number> }>('campus-read', {
    term: '',
    items: {},
  })
  function mark(items: Version[]) {
    save((current) => {
      const versions = term && current.term !== term ? {} : { ...current.items }
      for (const { id, revision } of items) versions[id] = Math.max(revision, versions[id] || 0)
      return { term: term || current.term, items: versions }
    })
  }
  return {
    seen: (item: Version) => (!term || term === stored.term) && (stored.items[item.id] || 0) >= item.revision,
    mark,
  }
}
export function LiveDigest({ host, name }: Props & { name: string }) {
  const channel = channelFor(name)
  const page = useQuery<ArticlePage>(
    host.online && (channel || name === jobs)
      ? '/campus/articles?limit=5&' + (channel ? 'channel=' + channel : 'site=employment&activeOnly=true')
      : null, true
  )
  const issue = useQuery<Issue>(host.online && name === daily ? '/ai-daily/latest' : null, true)
  const { seen } = useRead()
  if (!host.online) return <p className="live-status">联网后查看</p>
  if (name === daily) {
    if (issue.loading || issue.error || !issue.data) return <Status {...issue} />
    const { report, state } = issue.data
    if (!report || state !== 'ready') return <p className="live-status">{dailyState[state]}</p>
    return (
      <>
        {digestItems(report)
          .slice(0, 5)
          .map((x) => (
            <button
              className="headline"
              key={x.id}
              onClick={() => host.go('校园', daily, x.id)}
              title={x.title}
            >
              <i />
              <span>{x.title}</span>
              <time>{report.date.slice(5)}</time>
            </button>
          ))}
      </>
    )
  }
  if (page.loading || page.error || !page.data) return <Status {...page} />
  if (!page.data.items.length) return <p className="live-status">暂无内容，请在栏目内查看来源状态</p>
  return (
    <>
      {page.data.items.map((x) => (
        <button
          className={'headline' + (seen(x) ? ' seen' : '')}
          key={x.id}
          title={x.title}
          onClick={() => host.go('校园', name, x.id)}
        >
          <i />
          <span>{x.title}</span>
          <time>{beijing(x.publishedAt).slice(5, 10)}</time>
        </button>
      ))}
    </>
  )
}

export function CampusResults({ host, query: term }: Props & { query: string }) {
  return <SearchPage key={term} host={host} term={term.trim()} />
}
function SearchPage({ host, term }: Props & { term: string }) {
  const [pages, setPages] = useState<string[]>([])
  const result = useQuery<ArticlePage>(
    host.online && term.length > 0 && term.length <= 128
      ? '/campus/articles?' + query({ q: term, limit: '10', cursor: pages.at(-1) || '' })
      : null
  )
  if (!host.online) return <p className="live-status">校园搜索需联网</p>
  if (!term || term.length > 128) return <p className="live-status">请输入 1 至 128 个字的关键词</p>
  if (result.loading || result.error || !result.data) return <Status {...result} />
  return (
    <>
      {!result.data.items.length && <p className="live-status">未找到相关校园信息</p>}
      {result.data.items.map((x) => (
        <button className="link-line" key={x.id} onClick={() => host.go('校园', subject(x), x.id)}>
          <span>{x.title}</span>
          <small>
            {channels[x.channel]} · {beijing(x.publishedAt).slice(0, 10)}
          </small>
        </button>
      ))}
      <Pages pages={pages} next={result.data.nextCursor} change={setPages} />
    </>
  )
}
function Pages({
  pages,
  next,
  change,
}: {
  pages: string[]
  next: string | null
  change: (p: string[]) => void
}) {
  if (!pages.length && !next) return null
  return (
    <div className="live-pages">
      <button aria-label="上一页" disabled={!pages.length} onClick={() => change(pages.slice(0, -1))}>
        <ChevronLeft size={16} />
        上一页
      </button>
      <span>第 {pages.length + 1} 页</span>
      <button aria-label="下一页" disabled={!next} onClick={() => next && change([...pages, next])}>
        下一页
        <ChevronRight size={16} />
      </button>
    </div>
  )
}

export function LiveCampus({ host }: Props) {
  const sub = tabs.includes(host.sub) ? host.sub : tabs[0]
  return (
    <div className="page campus live-campus">
      <h1 className="page-title">校园</h1>
      <div className="tabs">
        {tabs.map((x) => (
          <button key={x} className={sub === x ? 'active' : ''} onClick={() => host.go('校园', x)}>
            {x}
          </button>
        ))}
      </div>
      {sub === wiki ? (
        <section className="card campWiki">
          <BookOpen size={36} />
          <h2>校园知识库</h2>
          <p>在新标签页查看校园学习与生活指南。仅打开固定网址，不传递个人资料。</p>
          <SourceLink url="https://hitwh.space/" label="前往 hitwh.space" />
        </section>
      ) : !host.online ? (
        <p className="campEmpty">请联网后查看此栏目</p>
      ) : sub === daily ? (
        <Daily key={host.account} host={host} />
      ) : (
        <Feed key={host.account + sub} host={host} sub={sub} />
      )}
    </div>
  )
}

const blank = { q: '', publisher: '', from: '', to: '', degree: '', major: '' }
function Feed({ host, sub }: Props & { sub: string }) {
  const [watches, watch] = useLocal<Record<string,number>>('watched-articles',{})
  const hiring = sub === jobs
  const [filters, setFilters] = useState({ ...blank, q: (host.query || '').trim().slice(0, 128) })
  const [draft, setDraft] = useState(filters)
  const [channel, setChannel] = useState(channelFor(sub) || '')
  const [active, setActive] = useState(true)
  const [expanded, expand] = useState(false)
  const [pages, setPages] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  const list = useRef<HTMLDivElement>(null)

  const params = query({
    ...filters,
    channel,
    site: hiring ? 'employment' : 'today',
    activeOnly: String(hiring && active),
  })
  const cursor = pages.at(-1)
  const feed = useQuery<ArticlePage>(
    '/campus/articles?' + params + '&limit=20' + (cursor ? '&cursor=' + encodeURIComponent(cursor) : '')
  )
  const sources = useQuery<Sources>('/campus/sources')
  const { seen, mark } = useRead(sources.data?.starts)
  const options = useQuery<{ degrees: string[]; majors: string[] }>(
    hiring && expanded ? '/campus/job-options' : null
  )
  const fail = [feed, sources, options].find((item) => /403|身份|无权/.test(item.error))
  const items = !fail && !feed.error && !feed.loading ? feed.data?.items : undefined
  // 只有打开一条时才请求正文，列表、搜索、首页都只用摘要。
  const id = items ? host.id : ''
  const detail = useQuery<Article>(id ? '/campus/articles/' + encodeURIComponent(id) : null)
  const item =
    !detail.loading && !detail.error && detail.data && detail.data.id === id && subject(detail.data) === sub
      ? detail.data
      : undefined
  const denied = fail || (/403|身份|无权/.test(detail.error) ? detail : undefined)
  const checking = feed.checking || detail.checking || sources.checking
  const saved = item && host.stars.some((a) => a.page === '校园' && a.id === item.id)
  const link = (x: Article) => ({ page: '校园', sub, id: x.id, title: x.title })
  useEffect(() => {
    if (!item || denied || checking) return
    if (!seen(item)) mark([item])
    host.visit(link(item))
  }, [item?.id, item?.revision, sources.data?.starts, checking])
  function changePage(next: string[] = []) {
    setPages(next)
    if (list.current) list.current.scrollTop = 0
    if (host.id) host.go('校园', sub)
  }
  function search() {
    if (draft.from && draft.to && draft.from > draft.to) {
      host.toast('起始日期不能晚于结束日期')
      return
    }
    setFilters(draft)
    changePage()
  }
  async function readAll() {
    setBusy(true)
    try {
      const { items } = await request<{ items: Version[] }>('/campus/article-versions?' + params)
      mark(items)
      host.toast('已将当前筛选下的 ' + items.length + ' 条标为已读')
    } catch (e) {
      host.toast(e instanceof Error ? e.message : '标记失败，请重新核验')
      feed.reload()
    } finally {
      setBusy(false)
    }
  }
  function refresh() {
    sources.reload()
    feed.reload()
    if (hiring && expanded) options.reload()
  }
  if (denied) return <Status {...denied} reload={refresh} />
  return (
    <>
      {hiring && (
        <div className="campCats">
          {Object.entries({ '': '全部', ...employment }).map(([key, label]) => (
            <button
              className={channel === key ? 'active' : ''}
              key={key}
              onClick={() => {
                setChannel(key)
                changePage()
              }}
            >
              {label}
            </button>
          ))}
        </div>
      )}
      <form
        onSubmit={(e) => {
          e.preventDefault()
          search()
        }}
      >
        <div className="campTools">
          <label>
            <Search size={16} />
            <input
              type="search"
              aria-label="本栏关键词"
              maxLength={128}
              value={draft.q}
              onChange={(e) => setDraft({ ...draft, q: e.target.value })}
              placeholder={'搜索' + sub}
            />
          </label>
          <button className="btn primary" type="submit">
            搜索
          </button>
          <button className="btn" type="button" onClick={() => expand(!expanded)} aria-expanded={expanded}>
            <SlidersHorizontal size={15} />
            筛选
          </button>
          {hiring && (
            <label>
              <input
                type="checkbox"
                checked={active}
                onChange={(e) => {
                  setActive(e.target.checked)
                  changePage()
                }}
              />
              仅看有效
            </label>
          )}
          <button
            type="button"
            onClick={() => {
              setDraft(blank)
              setFilters(blank)
              changePage()
            }}
          >
            重置
          </button>
          <button type="button" disabled={!items?.length || busy || checking} onClick={readAll}>
            <ListChecks size={16} />
            全部已读
          </button>
        </div>
        {expanded && (
          <div className="campFilters">
            <input
              aria-label="发布单位"
              maxLength={128}
              placeholder="发布单位"
              value={draft.publisher}
              onChange={(e) => setDraft({ ...draft, publisher: e.target.value })}
            />
            <label>
              发布日期
              <input
                type="date"
                aria-label="起始日期"
                value={draft.from}
                onChange={(e) => setDraft({ ...draft, from: e.target.value })}
              />
              至
              <input
                type="date"
                aria-label="结束日期"
                value={draft.to}
                onChange={(e) => setDraft({ ...draft, to: e.target.value })}
              />
            </label>
            {hiring && (
              <>
                <select
                  aria-label="学历"
                  value={draft.degree}
                  onChange={(e) => setDraft({ ...draft, degree: e.target.value })}
                >
                  <option value="">全部学历</option>
                  {options.data?.degrees.map((x) => (
                    <option key={x}>{x}</option>
                  ))}
                </select>
                <input
                  aria-label="专业"
                  list="live-major"
                  placeholder="专业关键词"
                  maxLength={128}
                  value={draft.major}
                  onChange={(e) => setDraft({ ...draft, major: e.target.value })}
                />
                <datalist id="live-major">
                  {options.data?.majors.map((x) => (
                    <option key={x} value={x} />
                  ))}
                </datalist>
                {options.error && <Status {...options} />}
              </>
            )}
            <button type="submit" className="btn">
              应用筛选
            </button>
          </div>
        )}
      </form>
      <div className="live-sources">
        <button onClick={refresh} disabled={feed.loading}>
          <RefreshCw size={14} />
          刷新
        </button>
        {sources.error ? (
          <Status {...sources} />
        ) : (
          sources.data?.items
            ?.filter((s) => (channel ? s.channel === channel : s.channel in employment))
            .map((s) => (
              <span key={s.channel}>
                {channels[s.channel]} · {sourceState[s.state]}
                {s.checkedAt ? ' · ' + beijing(s.checkedAt) + ' 核实' : ''}
              </span>
            ))
        )}
      </div>
      {!items ? (
        <Status {...feed} />
      ) : (
        <div className="card campLayout">
          <div className="campList" ref={list}>
            <Pages pages={pages} change={changePage} next={feed.data!.nextCursor} />
            {items.map((x) => (
              <button
                className={'campRow' + (id === x.id ? ' selected' : '')}
                key={x.id}
                onClick={() => host.go('校园', sub, x.id)}
              >
                <span>
                  {!seen(x) && <i aria-label="未读" />}
                  {x.title}
                </span>
                <small>
                  {x.publisher || channels[x.channel]}
                  <time>{beijing(x.publishedAt).slice(0, 10)}</time>
                </small>
                {x.activeUntil && Date.parse(x.activeUntil) <= Date.now() && (
                  <small>{x.channel === 'fair' ? '已结束' : '已截止'}</small>
                )}
              </button>
            ))}
            {!items.length && <p className="campEmpty">暂无匹配结果，请检查筛选条件和栏目状态</p>}
          </div>
          {!id ? (
            <div className="campEmpty">
              <BookOpen size={32} />
              选择一条内容开始阅读
            </div>
          ) : !item ? (
            detail.loading || detail.error ? (
              <Status {...detail} />
            ) : (
              <p className="campEmpty">该条目不属于当前栏目</p>
            )
          ) : (
            <article className="campReader" key={item.id}>
              <div className="campToolbar">
                <span>{channels[item.channel]}</span>
                <SourceLink url={item.link} label="查看原文" school />
              </div>
              <h2>{item.title}</h2>
              <div className="campMeta">
                {item.publisher}　{beijing(item.publishedAt).slice(0, 10)} 发布
              </div>
              <dl className="live-facts">
                {Object.entries(fields).map(([key, name]) => {
                  const field = item.facts[key]
                  const text = Array.isArray(field) ? field.join('、') : field
                  return text ? (
                    <div key={key}>
                      <dt>{name}</dt>
                      <dd>{text}</dd>
                    </div>
                  ) : null
                })}
              </dl>
              <div className="campText">
                {item.body?.trim() || item.summary?.trim() || '更多信息请查看原文。'}
              </div>
              <div className="campActions" inert={checking}>
                <button className="btn" aria-pressed={item.id in watches} onClick={() => watch(old => {
                  const next = {...old}
                  if (item.id in next) delete next[item.id]
                  else next[item.id] = item.revision
                  return next
                })}>{item.id in watches ? '取消关注' : '帮我盯着'}</button>
                <button className="btn" aria-pressed={saved} onClick={() => host.star(link(item))}>
                  <Bookmark size={16} fill={saved ? 'currentColor' : 'none'} />
                  {saved ? '已收藏' : '收藏'}
                </button>
                <button
                  className="btn primary"
                  onClick={() => host.task(item.title, (item.publisher || sub) + ' · ' + item.title, day())}
                >
                  <CirclePlus size={16} />
                  加入待办
                </button>
              </div>
              {item.verifiedAt && <p className="live-status">{beijing(item.verifiedAt)} 核实 · 北京时间</p>}
            </article>
          )}
        </div>
      )}
    </>
  )
}

function digestItems(report: Report) {
  const lead = report.items.find((x) => x.title === report.title)
  const news: Item[] = []
  if (lead) news.push({ ...lead, summary: report.summary || lead.summary, section: '头条' })
  else if (report.summary || report.title !== daily)
    news.push({
      title: report.title,
      summary: report.summary,
      id: '',
      section: '头条',
      source: 'AIHOT',
      url: report.url,
      original: '',
    })
  news.push(
    ...report.items.filter((x) => x.section === '头条' || !dailyTabs.includes(x.section)),
    ...report.items
  )
  return news.filter((x, i) => news.findIndex((y) => y.id === x.id) === i)
}

function Daily({ host }: Props) {
  const favorites = host.id === 'favorites'
  const issue = useQuery<Issue>(favorites ? null : '/ai-daily/latest')
  const status = useQuery<Reader>('/ai-daily/subscription')
  const saved = useQuery<{ items: Link[] }>('/ai-daily/favorites')
  const [tab, setTab] = useState('头条')
  const [busy, setBusy] = useState(false)
  const report = issue.data?.state === 'ready' ? issue.data.report : null
  const reader = !status.error && !status.loading ? status.data : undefined
  const headlines = report ? digestItems(report) : []
  const target = headlines.find((x) => x.id === host.id)
  const section = target && dailyTabs.includes(target.section) ? target.section : target ? '头条' : tab
  const latest = report?.items.filter((x) => x.section === section) || []
  const entries =
    section === '头条'
      ? headlines.filter((x) => x.section === '头条' || !dailyTabs.includes(x.section))
      : latest.filter((x, i) => latest.findIndex((y) => y.id === x.id) === i)
  const bookmarks = new Set(saved.data?.items.map((x) => x.id))
  const read = reader?.readDate === report?.date
  const checking = issue.checking || saved.checking || status.checking
  const focused = useRef('')
  useEffect(() => {
    if (!host.id) focused.current = ''
  }, [host.id])

  async function write(path: string, body?: object, remove = false) {
    if (busy || checking) return
    setBusy(true)
    try {
      await request('/ai-daily/' + path, {
        method: remove ? 'DELETE' : 'PUT',
        body: body && JSON.stringify(body),
      })
      if (path.startsWith('favorites/')) saved.reload()
      else status.reload()
      host.toast(
        path === 'read'
          ? '本期已看完'
          : path === 'subscription'
            ? '订阅设置已更新'
            : remove
              ? '已取消收藏'
              : '已收藏'
      )
    } catch (e) {
      host.toast(e instanceof Error ? e.message : '操作失败，请重试')
    } finally {
      setBusy(false)
    }
  }

  function article(x: Link, description?: string) {
    const starred = bookmarks.has(x.id)
    return (
      <article
        className="card live-item"
        key={x.id}
        ref={(element) => {
          if (element && host.id && x.id === host.id && focused.current !== host.id) {
            focused.current = host.id
            element.scrollIntoView({ block: 'nearest' })
          }
        }}
      >
        {x.withdrawn ? (
          <h3>此条资讯已撤回</h3>
        ) : (
          <>
            <h3>{x.title}</h3>
            {description && <p>{description}</p>}
          </>
        )}
        <div className="campActions">
          {!x.withdrawn && (
            <>
              <small>{x.source}</small>
              <SourceLink label="查看原文" url={x.original} />
              {x.url !== x.original && <SourceLink label="AIHOT" url={x.url} />}
            </>
          )}
          {x.id && (
            <button
              disabled={busy || checking || saved.loading || !!saved.error}
              className="btn"
              aria-pressed={starred}
              onClick={() => write('favorites/' + encodeURIComponent(x.id), undefined, starred)}
            >
              <Bookmark size={15} fill={starred ? 'currentColor' : 'none'} />
              {starred ? '取消收藏' : '收藏'}
            </button>
          )}
        </div>
      </article>
    )
  }

  return (
    <>
      <div className="live-sources">
        {reader ? (
          <button
            className="btn"
            disabled={busy || checking}
            onClick={() => write('subscription', { subscribed: !reader.subscribed })}
          >
            {reader.subscribed ? <BellOff size={15} /> : <Bell size={15} />}
            {reader.subscribed ? '取消订阅' : '订阅日报'}
          </button>
        ) : (
          <Status {...status} />
        )}
        <button className="btn" onClick={() => host.go('校园', daily, favorites ? '' : 'favorites')}>
          {favorites ? '返回最新一期' : '日报收藏'}
        </button>
        <button
          className="btn"
          onClick={() => {
            if (!favorites) issue.reload()
            status.reload()
            saved.reload()
          }}
        >
          <RefreshCw size={15} />
          刷新
        </button>
      </div>
      {saved.error && <Status {...saved} />}
      {favorites ? (
        <>
          {saved.loading && <Status {...saved} />}
          {!saved.loading &&
            !saved.error &&
            saved.data &&
            (saved.data.items.length ? (
              saved.data.items.map((x) => article(x))
            ) : (
              <p className="campEmpty">还没有收藏的资讯</p>
            ))}
        </>
      ) : issue.loading || issue.error || !issue.data ? (
        <Status {...issue} />
      ) : !report ? (
        <p className="campEmpty">{dailyState[issue.data.state]}</p>
      ) : (
        <>
          <div className="campCats">
            {dailyTabs.map((x) => (
              <button
                key={x}
                className={x === section ? 'active' : ''}
                onClick={() => {
                  setTab(x)
                  if (host.id) host.go('校园', daily)
                }}
              >
                {x}
              </button>
            ))}
          </div>
          <div className="live-sources">
            <span>{report.date} · AIHOT</span>
            <SourceLink url={report.url} label="本期原文" />
          </div>
          {host.id && !target && <p className="live-status">当期未找到此条资讯，可前往日报收藏查找。</p>}
          {entries.length ? (
            entries.map((x) => article(x, x.summary))
          ) : (
            <p className="live-status">本栏暂无资讯</p>
          )}
          {report.notice != null && (
            <p className="live-notice">
              {typeof report.notice === 'string' ? report.notice : JSON.stringify(report.notice)}
            </p>
          )}
          <button
            className="btn primary campFinished"
            disabled={busy || checking || !reader || read}
            onClick={() => write('read', { date: report.date })}
          >
            <Check size={16} />
            {read ? '本期已看完' : '看完本期'}
          </button>
        </>
      )}
    </>
  )
}
