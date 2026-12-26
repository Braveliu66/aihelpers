import { createContext, useContext, useEffect, useRef, useState, type FormEvent } from 'react'
import {
  ArrowLeft,
  ChevronLeft,
  ChevronRight,
  Heart,
  ImageOff,
  MessageCircle,
  Package,
  Plus,
  RefreshCw,
  Search,
  Send,
  Star,
  Users,
  X,
} from 'lucide-react'
import { imageUrl, request, useQuery, type LiveHost } from './client'
import {
  type Person,
  type Thread,
  type Message,
  useMarket,
  openChat,
  attention,
  isRequest,
  isChat,
} from './MarketFeed'
import './live-life.css'

const market = '闲置集市'
const shares = '好物与美食'
const experience = '经验分享与求助'
const friends = '同频交友'
const tabs = [market, shares, experience, friends]
const goods = ['宿舍神器', '数码电子', '学习用品', '服饰穿搭', '生活日用', '运动户外', '其他']
const food = ['校内食堂', '校园周边', '外卖推荐', '奶茶甜品', '零食饮料', '聚餐探店', '其他']
const topics = ['选课学习', '考试考证', '竞赛科研', '升学', '实习就业', '校园办事', '校园生活', '其他']
const marketAction = '/market/action'
const yuan = (value: number) => '¥' + Number((value / 100).toFixed(2))
const dateText = (ms: number) =>
  new Date(ms).toLocaleString('zh-CN', {
    timeZone: 'Asia/Shanghai',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  })
type Page<T> = { items: T[]; more?: boolean; hasMore?: boolean }
type Query = { loading: boolean; error: string; reload: () => void }
type Action = (
  path: string,
  body: object,
  done?: (result: { thread?: string; id?: string; at?: number }) => void,
  method?: string
) => Promise<void>
type Item = {
  id: string
  title: string
  price: number
  category: string
  condition: string
  place: string
  description: string
  seller: Person
  photo: boolean
  favorite: boolean
  reserved: boolean
  reservedForMe: boolean
  createdAt: number
}
type Reply = {
  id: string
  author: string
  body: string
  parent?: string
  created?: number
  likes?: number
  liked?: boolean
  replyTo?: string
  createdAt?: number
}
type Common = {
  id: string
  title: string
  body: string
  author: string
  owned: boolean
  liked: boolean
  likes: number
  favorited: boolean
  favorites: number
  photos: string[]
}
type Story = Common & {
  kind: 'story' | 'help'
  state: string
  created: number
  reason: string
  categories: string[]
  colleges: string[]
  solved: boolean
  accepted: string | null
  count: number
  replies: Reply[]
}
type Share = Common & {
  createdAt: number
  tab: 'goods' | 'food'
  category: string
  cents: number
  priceType: string
  tried: boolean
  place: string
  link: string
  comments: Reply[]
}

const revokeContext = createContext<() => void>(() => {})
function useAction(host: LiveHost) {
  const revoke = useContext(revokeContext)
  const [busy, lock] = useState(false)
  const current = useRef(false)
  const act: Action = async (path, body, done, method = 'POST') => {
    if (current.current || !host.online) return
    current.current = true
    lock(true)
    try {
      const result = await request<{ thread?: string; id?: string; at?: number }>(path, {
        method,
        body: JSON.stringify(body),
      })
      done?.(result)
    } catch (err) {
      const code = (err as { status?: number })?.status
      if (code === 401 || code === 403) revoke()
      host.toast(code && code < 500 && err instanceof Error ? err.message : '提交结果未知，请先刷新核对')
    } finally {
      current.current = false
      lock(false)
    }
  }
  return { busy, act }
}
function State({ query }: { query: Query }) {
  return (
    <div className="ll-state" role="status">
      {query.error || '正在加载…'}
      {query.error && (
        <button className="btn" onClick={query.reload}>
          <RefreshCw size={14} />
          重试
        </button>
      )}
    </div>
  )
}

function Photo({ path, alt }: { path: string; alt: string }) {
  const [photo, set] = useState(''),
    [failed, fail] = useState(false)
  const revoke = useContext(revokeContext)
  useEffect(() => {
    let closed = false,
      url = ''
    set('')
    fail(false)
    imageUrl(path)
      .then((src) => {
        url = src
        if (closed) URL.revokeObjectURL(src)
        else set(src)
      })
      .catch((err) => {
        if (closed) return
        if (err?.status === 403 || err?.status === 401) revoke()
        fail(true)
      })
    return () => {
      closed = true
      if (url) URL.revokeObjectURL(url)
    }
  }, [path, revoke])
  return photo && !failed ? (
    <img alt={alt} src={photo} onError={() => fail(true)} />
  ) : (
    <span className="ll-photo-state">
      {failed ? (
        <>
          <ImageOff size={20} />
          图片不可用
        </>
      ) : (
        '加载图片…'
      )}
    </span>
  )
}

function Gallery({ paths, title }: { paths: string[]; title: string }) {
  const [index, pick] = useState(0)
  if (!paths.length) return null
  const i = Math.min(index, paths.length - 1)
  return (
    <div className="ll-gallery">
      <Photo key={paths[i]} path={paths[i]} alt={title} />
      {paths.length > 1 && (
        <div className="ll-actions">
          <button className="btn" aria-label="上一张" disabled={!i} onClick={() => pick(i - 1)}>
            <ChevronLeft size={16} />
          </button>
          {i + 1} / {paths.length}
          <button
            className="btn"
            aria-label="下一张"
            disabled={i + 1 === paths.length}
            onClick={() => pick(i + 1)}
          >
            <ChevronRight size={16} />
          </button>
        </div>
      )}
    </div>
  )
}

function useRecent(host: LiveHost, tab: string, visible: boolean) {
  const { visit, id } = host
  const previous = useRef('')
  useEffect(() => {
    // 本地历史只留导航入口，正文、昵称、图片每次均由权限接口返回。
    if (!id) previous.current = ''
    if (visible && id && previous.current !== id) {
      previous.current = id
      visit({ page: '校园生活', sub: tab, id, title: tab + '详情' })
    }
  }, [id, tab, visit, visible])
}

export function ExperienceDigest({ host }: { host: LiveHost }) {
  const q = useQuery<Page<Story>>(host.online ? '/experiences' : null)
  if (!host.online) return <p className="muted">联网后查看校园经验</p>
  if (q.loading || q.error || !q.data) return <State query={q} />
  if (!q.data.items.length) return <p className="muted">暂时没有公开帖子</p>
  return (
    <>
      {q.data.items.slice(0, 5).map((x) => (
        <button
          key={x.id}
          className="headline"
          title={x.title}
          onClick={() => host.go('校园生活', experience, x.id)}
        >
          <i />
          <span>{x.title}</span>
          <time>{x.author}</time>
        </button>
      ))}
    </>
  )
}

function Back({ close }: { close: () => void }) {
  return (
    <button type="button" className="btn" onClick={close}>
      <ArrowLeft size={15} />
      返回列表
    </button>
  )
}
function Author({ name, ms }: { name: string; ms: number }) {
  return (
    <div className="ll-author">
      <b>{name.slice(0, 1)}</b>
      {name}
      <time>{dateText(ms)}</time>
    </div>
  )
}
function Pager({ offset, more, set }: { offset: number; more: boolean; set: (n: number) => void }) {
  if (!more && !offset) return null
  return (
    <div className="ll-actions ll-pager">
      <button className="btn" disabled={!offset} onClick={() => set(offset - 20)}>
        上一页
      </button>
      第 {offset / 20 + 1} 页
      <button className="btn" disabled={!more} onClick={() => set(offset + 20)}>
        下一页
      </button>
    </div>
  )
}

type ChatProps = {
  host: LiveHost
  thread?: Thread
  item?: Item
}

function MarketChat({ host, thread, item }: ChatProps) {
  const inbox = useMarket()
  const { sent, remember } = inbox
  const [text, write] = useState('')
  const { busy, act } = useAction(host)
  const attempt = useRef({ text: '', clientId: '' })
  const log = useRef<HTMLDivElement>(null)
  const [received, receive] = useState<Message[]>([])
  const [hint, show] = useState('')
  const [retry, bump] = useState(0)
  const threadId = thread?.id
  const last = thread?.lastId
  const unread = thread?.unread || 0
  const reload = inbox.reload
  useEffect(() => {
    if (!threadId) return
    let active = true
    const load = async () => {
      if (document.hidden) return
      try {
        const batch = await request<{ messages: Message[]; partial: boolean }>('/market/pending')
        if (!active) return
        const rows = batch.messages.filter((m) => m.thread === threadId)
        receive(rows)
        show(batch.partial ? '部分消息暂时无法获取' : '')
        // 已读不代表已收妥。只标记实际展示到的消息，保留手机的领取机会。
        if (unread && last && !document.hidden && !batch.partial && rows.some((m) => m.id === last)) {
          await request('/market/action', {
            method: 'POST',
            body: JSON.stringify({ op: 'read', thread: threadId, lastId: last }),
          })
          reload()
        }
      } catch (e) {
        if (!active) return
        if ([401, 403].includes((e as { status?: number }).status || 0)) receive([])
        show((e as Error).message)
      }
    }
    void load()
    document.addEventListener('visibilitychange', load)
    return () => {
      active = false
      document.removeEventListener('visibilitychange', load)
    }
  }, [threadId, last, unread, retry, reload])
  const messages = [...received, ...sent.filter((m) => m.thread === threadId)].sort((a, b) => a.at - b.at)
  useEffect(() => {
    const el = log.current
    if (el) el.scrollTop = el.scrollHeight
  }, [messages.length, threadId])

  function send(e: FormEvent) {
    e.preventDefault()
    const body = text.trim()
    if (!body || busy || (!thread && !item)) return
    if (attempt.current.text !== body) attempt.current = { text: body, clientId: crypto.randomUUID() }
    const clientId = attempt.current.clientId
    const destination = thread ? { op: 'send', thread: thread.id } : { op: 'ask', item: item!.id }
    void act(marketAction, { ...destination, clientId, text: body }, (result) => {
      const id = result.thread || threadId
      if (id && result.id)
        remember({ thread: id, id: result.id, at: result.at || Date.now(), text: body, mine: true })
      write('')
      attempt.current = { text: '', clientId: '' }
      reload()
      if (!thread && id) {
        host.toast(result.id ? '联系申请已发送' : '已有会话')
        openChat(host, id)
      }
    })
  }
  function reply(op: 'accept' | 'ignore') {
    if (!thread) return
    void act(marketAction, { op, thread: thread.id }, () => {
      reload()
      if (op === 'ignore') openChat(host)
      host.toast(op === 'accept' ? '已同意联系，可以开始聊天' : '已忽略申请')
    })
  }
  const composer = (
    <form className="ll-write" onSubmit={send}>
      <textarea
        disabled={busy}
        required
        maxLength={1000}
        aria-label="联系内容"
        rows={3}
        placeholder={thread ? '输入消息…' : '向卖家介绍你的需求，同意后即可聊天。'}
        onKeyDown={(e) => {
          if ((e.ctrlKey || e.metaKey) && e.key === 'Enter' && !e.nativeEvent.isComposing)
            e.currentTarget.form?.requestSubmit()
        }}
        value={text}
        onChange={(e) => write(e.target.value)}
      />
      <footer>
        <small>Ctrl + Enter 发送</small>
        <button className="btn primary" disabled={busy || !text.trim()}>
          <Send size={15} />
          {thread ? '发送' : '发送联系申请'}
        </button>
      </footer>
    </form>
  )
  if (!thread)
    return (
      <section className="card ll-block market-ask">
        <h3>联系卖家</h3>
        {item?.reserved ? <p>商品已预留，暂时不能发起新申请。</p> : composer}
      </section>
    )
  return (
    <section className="market-chat">
      <header>
        <div>
          <h2>{thread.peer.name}</h2>
          <small>
            {thread.title || '历史商品'} ·{' '}
            {thread.ended === 'sold'
              ? '已售出'
              : thread.ended
                ? '已下架'
                : thread.selling
                  ? '我卖出的'
                  : '我买入的'}
          </small>
        </div>
        <button
          className="icon"
          title="刷新对话"
          onClick={() => {
            reload()
            bump((n) => n + 1)
          }}
        >
          <RefreshCw />
        </button>
      </header>
      <small className="market-retention">
        仅显示待接收和本页发出的消息，手机仍可领取。关闭页面后不保留本机副本。
      </small>
      <div className="ll-log" role="log" ref={log}>
        {hint && <small role="status">{hint}</small>}
        {!messages.length && !hint && <small>暂无可显示的消息</small>}
        {messages.map((m) => (
          <p key={m.id} className={m.mine ? 'mine' : ''}>
            {m.text}
            <time>{dateText(m.at)}</time>
          </p>
        ))}
      </div>
      {thread.state === 'accepted' ? (
        composer
      ) : (
        <div className="market-decision">
          {thread.selling ? (
            <>
              <span>对方申请与你沟通</span>
              <button className="btn" disabled={busy} onClick={() => reply('ignore')}>
                忽略申请
              </button>
              <button className="btn primary" disabled={busy} onClick={() => reply('accept')}>
                同意联系
              </button>
            </>
          ) : (
            <span>已发送联系申请，等待卖家同意</span>
          )}
        </div>
      )}
    </section>
  )
}

function ChatPage({ host }: ChatProps) {
  const inbox = useMarket()
  const threads = inbox.data?.threads || []
  const id = host.id.split(':')[1]
  const thread = threads.find((t) => t.id === id)
  const requests = threads.filter(isRequest)
  return (
    <div className="market-desk">
      <div className="market-title">
        <button className="btn" onClick={() => host.go('校园生活', market)}>
          <ArrowLeft size={15} />
          返回集市
        </button>
        <h1>集市聊天</h1>
        <button className="icon" title="刷新会话" onClick={inbox.reload}>
          <RefreshCw />
        </button>
      </div>
      {inbox.error && <p role="status">{inbox.error}</p>}
      <div className="card market-layout">
        <aside className="market-threads" aria-label="交易会话">
          {!threads.length && <p className="muted">还没有会话</p>}
          {[requests, threads.filter((t) => !isRequest(t))].map(
            (rows, i) =>
              rows.length > 0 && (
                <section key={i}>
                  <h3>
                    {i ? '我的会话' : '联系申请'} · {rows.length}
                  </h3>
                  {rows.map((t) => (
                    <button
                      key={t.id}
                      aria-current={id === t.id ? 'true' : undefined}
                      onClick={() => openChat(host, t.id)}
                    >
                      <b>{t.peer.name.slice(0, 1)}</b>
                      <span>
                        <strong>{t.peer.name}</strong>
                        <small>{t.title || '历史商品'}</small>
                      </span>
                      <span>
                        <time>{t.lastAt ? dateText(t.lastAt).slice(-5) : ''}</time>
                        {isRequest(t) ? (
                          <em>待处理</em>
                        ) : t.unread ? (
                          <em>{t.unread}</em>
                        ) : t.state === 'pending' ? (
                          <small>已申请</small>
                        ) : null}
                      </span>
                    </button>
                  ))}
                </section>
              )
          )}
        </aside>
        {thread ? (
          <MarketChat key={thread.id} host={host} thread={thread} />
        ) : (
          <div className="market-placeholder">
            <MessageCircle size={36} />
            {id ? '会话暂不可用，请刷新列表' : '选择左侧的联系申请或会话'}
          </div>
        )}
      </div>
    </div>
  )
}

function Market({ host }: { host: LiveHost }) {
  const inbox = useMarket()
  const [choice, choose] = useState('')
  const [category, filter] = useState('')
  const [search, find] = useState(host.query)
  const [create, open] = useState(false)
  const { busy, act } = useAction(host)
  const scopes = [
    ['campus', '校内'],
    ['city', '同城'],
    ['favorites', '我的收藏'],
    ['mine', '我的发布'],
  ]
  const [prefix, suffix] = host.id.split(':')
  const scope =
    (suffix && scopes.some(([s]) => s === prefix) ? prefix : choice) ||
    (inbox.data?.me.student ? 'campus' : 'city')
  const q = useQuery<Page<Item>>(inbox.data && !isChat(host.id) ? '/market/items?scope=' + scope : null)
  const items = q.data?.items || []
  const item = items.find((x) => x.id === (suffix || prefix))
  useRecent(host, market, !!item && !inbox.error && !inbox.loading && !q.error && !q.loading)
  const back = () => host.go('校园生活', market)
  if (inbox.loading || !inbox.data) return <State query={inbox} />
  const box = inbox.data
  const visible = box.threads
  if (isChat(host.id)) return <ChatPage host={host} />
  if (create && box.me.student)
    return (
      <Editor
        host={host}
        tab={market}
        close={() => open(false)}
        saved={() => {
          open(false)
          choose('mine')
          find('')
          filter('')
          q.reload()
        }}
      />
    )
  if (host.id) {
    if (q.error || q.loading || !q.data)
      return (
        <>
          <Back close={back} />
          <State query={q} />
        </>
      )
    if (!item)
      return (
        <>
          <Back close={back} />
          <p>当前范围没有这件商品，可能已售出或下架。</p>
        </>
      )
    const contacts = visible.filter((t) => t.item === item.id)
    return (
      <>
        <Back close={back} />
        <div className="ll-columns">
          <article className="card ll-block">
            {item.photo && <Gallery paths={['/market/photo/' + item.id]} title={item.title} />}
            <Author name={item.seller.name} ms={item.createdAt} />
            <h2>{item.title}</h2>
            <strong>{yuan(item.price)}</strong>
            <p>
              {[
                item.condition,
                item.category,
                item.reservedForMe ? '已为我预留' : item.reserved ? '已预留' : '在售',
              ].join(' · ')}
            </p>
            <p>{item.description}</p>
            <p>面交地点 · {item.place}</p>
            <div className="ll-actions">
              <button
                className="btn"
                disabled={busy}
                onClick={() =>
                  void act(
                    marketAction,
                    { op: 'favorite', item: item.id, favorite: !item.favorite },
                    q.reload
                  )
                }
              >
                <Star size={16} fill={item.favorite ? 'currentColor' : 'none'} />
                {item.favorite ? '已收藏' : '收藏'}
              </button>
            </div>
          </article>
          {contacts.length || item.seller.id === box.me.id ? (
            <section className="card ll-block">
              <h3>{item.seller.id === box.me.id ? '买家会话' : '联系卖家'}</h3>
              {!contacts.length && <p>还没有买家联系你。</p>}
              {contacts.map((t) => (
                <button key={t.id} className="btn primary" onClick={() => openChat(host, t.id)}>
                  <MessageCircle size={16} />
                  {t.peer.name} · {isRequest(t) ? '查看联系申请' : '进入聊天'}
                </button>
              ))}
            </section>
          ) : (
            <MarketChat key={item.id} host={host} item={item} />
          )}
        </div>
      </>
    )
  }
  const results = items.filter(
    (i) =>
      (!category || i.category === category) &&
      [i.title, i.description, i.place].join(' ').toLowerCase().includes(search.trim().toLowerCase())
  )
  return (
    <>
      <div className="ll-actions">
        <select
          aria-label="交易范围"
          value={scope}
          onChange={(e) => {
            choose(e.target.value)
            filter('')
          }}
        >
          {scopes
            .filter(([s]) => s !== 'campus' || box.me.student)
            .map(([k, v]) => (
              <option key={k} value={k}>
                {v}
              </option>
            ))}
        </select>
        <input
          placeholder="搜索商品、描述或地点"
          value={search}
          type="search"
          onChange={(e) => find(e.target.value)}
        />
        <select aria-label="商品分类" value={category} onChange={(e) => filter(e.target.value)}>
          <option value="">全部分类</option>
          {!q.error && [...new Set(items.map((x) => x.category))].map((v) => <option key={v}>{v}</option>)}
        </select>
        <button className="btn" onClick={q.reload}>
          刷新
        </button>
        <button className="btn" onClick={() => host.go('校园生活', market, 'messages')}>
          <MessageCircle size={15} />
          集市消息 {visible.reduce((n, t) => n + attention(t), 0) || ''}
        </button>
        {box.me.student && (
          <button className="btn primary" onClick={() => open(true)}>
            <Plus size={16} />
            发布闲置
          </button>
        )}
      </div>
      {!box.me.student && <p className="muted">未认证本校身份，可浏览同城商品。发布需要有效的本校权限。</p>}
      {q.loading || q.error || !q.data ? (
        <State query={q} />
      ) : !results.length ? (
        <p>暂无符合条件的商品</p>
      ) : (
        <div className="ll-grid">
          {results.map((it) => {
            const unread = visible.filter((t) => t.item === it.id).reduce((n, t) => n + attention(t), 0)
            return (
              <button
                className="card ll-product"
                key={it.id}
                onClick={() => host.go('校园生活', market, scope + ':' + it.id)}
              >
                <div>
                  {it.photo ? (
                    <Photo path={'/market/photo/' + it.id} alt={it.title} />
                  ) : (
                    <span className="ll-photo-state">
                      <Package size={34} />
                      {it.category}
                    </span>
                  )}
                </div>
                <span>{it.title}</span>
                <small>
                  {it.condition} · {it.place}
                </small>
                <footer>
                  <strong>{yuan(it.price)}</strong>
                  {unread > 0 ? unread + ' 条待处理' : it.reserved ? '已预留' : it.seller.name}
                </footer>
              </button>
            )
          })}
        </div>
      )}
    </>
  )
}

function Filters({ tab, query, onApply }: { tab: string; query: string; onApply: (s: string) => void }) {
  const isShare = tab === shares
  const initial = new URLSearchParams(query)
  const [group, choose] = useState(initial.get(isShare ? 'tab' : 'kind') || '')
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const params = new URLSearchParams()
    form.forEach((value, key) => {
      const text = String(value).trim()
      if (text) params.set(key, key.endsWith('Cents') ? String(Math.round(Number(text) * 100)) : text)
    })
    onApply(params.toString())
  }
  return (
    <form
      className="ll-actions"
      onSubmit={submit}
      onReset={() => {
        choose('')
        onApply('')
      }}
    >
      <input
        type="search"
        name="q"
        placeholder={isShare ? '搜索好物或美食' : '搜索标题或正文'}
        maxLength={80}
        defaultValue={initial.get('q') || ''}
      />
      <select
        name={isShare ? 'tab' : 'kind'}
        aria-label="内容类型"
        value={group}
        onChange={(e) => choose(e.target.value)}
      >
        <option value="">全部类型</option>
        {isShare ? (
          <>
            <option value="goods">好物</option>
            <option value="food">美食</option>
          </>
        ) : (
          <>
            <option value="story">经验</option>
            <option value="help">求助</option>
          </>
        )}
      </select>
      <select key={group} name={isShare ? 'category' : 'categories'} aria-label="分类">
        <option value="">全部分类</option>
        {(isShare
          ? group === 'goods'
            ? goods
            : group === 'food'
              ? food
              : [...new Set([...goods, ...food])]
          : topics
        ).map((c) => (
          <option key={c}>{c}</option>
        ))}
      </select>
      <select name="mine" aria-label="我的内容" defaultValue={initial.get('mine') || ''}>
        <option value="">全部可见</option>
        <option value="posts">我的发布</option>
        <option value="favorites">我的收藏</option>
        {isShare ? <option value="likes">我的点赞</option> : <option value="answers">我的回答</option>}
      </select>
      <select name="sort" aria-label="排序">
        <option value="">最新发布</option>
        <option value="likes">最多点赞</option>
        <option value="favorites">最多收藏</option>
        {isShare && (
          <>
            <option value="asc">价格从低到高</option>
            <option value="desc">价格从高到低</option>
          </>
        )}
      </select>
      {isShare ? (
        <>
          <input type="number" min="0" max="9999999.99" step=".01" name="minCents" placeholder="最低价 ¥" />
          <input type="number" min="0" max="9999999.99" step=".01" name="maxCents" placeholder="最高价 ¥" />
          <select name="months" aria-label="发布时间">
            <option value="">所有时间</option>
            <option value="1">近一个月</option>
            <option value="3">近三个月</option>
            <option value="12">近一年</option>
          </select>
          <select name="priceType" aria-label="价格口径">
            <option value="">所有价格</option>
            <option value="item">单品价</option>
            <option value="person">人均价</option>
          </select>
          <label>
            <input name="tried" type="checkbox" value="true" /> 仅亲测
          </label>
        </>
      ) : (
        <>
          <select name="status" aria-label="求助状态">
            <option value="">全部状态</option>
            <option value="open">未解决</option>
            <option value="solved">已解决</option>
          </select>
          <select name="scope" aria-label="发布范围">
            <option value="">所有范围</option>
            <option value="school">全校</option>
            <option value="college">学院</option>
          </select>
        </>
      )}
      <button className="btn primary">
        <Search size={14} />
        筛选
      </button>
      <button type="reset" className="btn">
        重置
      </button>
    </form>
  )
}
const statusName = (p: Story) =>
  p.state === 'published'
    ? p.kind === 'story'
      ? '经验'
      : p.solved
        ? '已解决'
        : '求助'
    : p.state === 'pending'
      ? '待审核'
      : p.state === 'returned'
        ? '已退回'
        : '待归档'
const photoPath = (p: Story | Share, id: string) =>
  ('kind' in p ? '/experiences' : '/shares') + '/photos/' + encodeURIComponent(id)
const sharePrice = (p: Share) => yuan(p.cents) + (p.priceType === 'person' ? ' / 人' : '')

function Board({ host, tab }: { host: LiveHost; tab: string }) {
  const [params, setParams] = useState(() => (host.query ? 'q=' + encodeURIComponent(host.query) : ''))
  const [offset, setOffset] = useState(0)
  const [editor, open] = useState<'new' | Story | Share | null>(null)
  const listPath =
    (tab === shares ? '/shares' : '/experiences') + '?' + (params ? params + '&' : '') + 'offset=' + offset
  const list = useQuery<Page<Story | Share>>(host.id ? null : listPath)
  const back = () => {
    open(null)
    host.go('校园生活', tab)
  }
  function apply(s: string) {
    if (s === params && offset === 0) list.reload()
    setOffset(0)
    setParams(s)
  }
  if (editor)
    return (
      <Editor
        tab={tab}
        host={host}
        original={editor === 'new' ? undefined : editor}
        close={() => open(null)}
        saved={() => {
          apply('mine=posts')
          back()
        }}
      />
    )
  return (
    <>
      <div hidden={!!host.id}>
        <div className="ll-actions">
          <button className="btn primary" onClick={() => open('new')} disabled={!list.data || !!list.error}>
            <Plus size={15} />
            {tab === shares ? '发布分享' : '发布经验或求助'}
          </button>
          <button className="btn" onClick={list.reload}>
            <RefreshCw size={15} />
            刷新
          </button>
        </div>
        <Filters tab={tab} query={params} onApply={apply} />
        {list.error || list.loading ? (
          <State query={list} />
        ) : (
          list.data && (
            <>
              {!list.data.items.length && <p className="muted">暂无符合条件的内容</p>}
              <div className={tab === shares ? 'll-grid' : 'll-feed'}>
                {list.data.items.map((p) => {
                  const visit = () =>
                    host.go('校园生活', tab, ('kind' in p && p.state !== 'published' ? 'draft:' : '') + p.id)
                  return 'kind' in p ? (
                    <button key={p.id} className="card ll-post" onClick={visit}>
                      <div>
                        <b>{statusName(p)}</b>
                        {p.title}
                      </div>
                      <p>{p.body}</p>
                      <small>
                        {p.author} · {dateText(p.created * 1000)} · {p.categories.join(' / ')} · {p.count}{' '}
                        条讨论
                      </small>
                    </button>
                  ) : (
                    <button key={p.id} className="card ll-product" onClick={visit}>
                      <div>
                        <Photo path={photoPath(p, p.photos[0])} alt={p.title} />
                      </div>
                      <span>{p.title}</span>
                      <small>
                        {p.author} · {p.category}
                        {p.tried ? ' · 亲测' : ''}
                      </small>
                      <footer>
                        <strong>{sharePrice(p)}</strong>
                        <Heart size={14} />
                        {p.likes}
                        <Star size={14} />
                        {p.favorites}
                      </footer>
                    </button>
                  )
                })}
              </div>
              <Pager offset={offset} more={!!(list.data.more || list.data.hasMore)} set={setOffset} />
            </>
          )
        )}
      </div>
      {host.id && <Detail key={host.id} host={host} tab={tab} back={back} edit={open} />}
    </>
  )
}

function webLink(s: string) {
  try {
    const u = new URL(s)
    if (['http:', 'https:'].includes(u.protocol) && !u.username && !u.password) return u.href
  } catch {}
  return ''
}
function Detail({
  host,
  tab,
  back,
  edit,
}: {
  host: LiveHost
  tab: string
  back: () => void
  edit: (p: Story | Share) => void
}) {
  const { busy, act } = useAction(host)
  const [reply, target] = useState('')
  const [message, set] = useState('')
  const [report, reporting] = useState(false)
  const draft = host.id.startsWith('draft:')
  const id = encodeURIComponent(draft ? host.id.slice(6) : host.id)
  const path = tab === shares ? '/shares/' + id : '/experiences?id=' + id + (draft ? '&mine=draft' : '')
  const validId = /^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i.test(id)
  const q = useQuery<Share | Page<Story>>(validId ? path : null)
  const p = q.data && ('items' in q.data ? q.data.items[0] : q.data)
  useRecent(host, tab, !!p && !q.loading && !q.error)
  if (!validId)
    return (
      <>
        <Back close={back} />
        <p>无效的内容链接。</p>
      </>
    )
  if (q.loading || q.error || !p)
    return (
      <>
        <Back close={back} />
        <State query={q} />
      </>
    )
  const story = 'kind' in p
  const active = !story || p.state === 'published'
  const help = story && p.kind === 'help'
  const posts = story ? p.replies : p.comments
  const interaction = (op: 'like' | 'favorite' | 'solve', enabled: boolean, rid?: string) => {
    if (story) void act('/experiences', { id: p.id, op, enabled, reply: rid }, q.reload)
    else void act(path + '/' + op, { enabled }, q.reload, 'PUT')
  }
  function comment() {
    const body = message.trim()
    if (!body) return
    const done = () => {
      set('')
      target('')
      reporting(false)
      q.reload()
      host.toast(report ? '举报已提交' : '已发布')
    }
    if (story)
      void act(
        '/experiences',
        { id: host.id, op: report ? 'report' : 'reply', reply: reply || undefined, body },
        done
      )
    else if (report) void act(path + '/reports', { body }, done)
    else void act(path + '/comments', { body, replyTo: reply || undefined }, done)
  }
  const url = !story && webLink(p.link)
  return (
    <>
      <div className="ll-actions">
        <Back close={back} />
        {p.owned && (!story || p.state === 'published' || p.state === 'returned') && (
          <button className="btn" onClick={() => edit(p)}>
            编辑
          </button>
        )}
        <button className="btn" onClick={q.reload}>
          刷新
        </button>
      </div>
      <div className="ll-columns">
        <article className="card ll-block">
          <Author name={p.author} ms={(story ? p.created : p.createdAt) * 1000} />
          <h2>{p.title}</h2>
          {story ? (
            <>
              <small>
                {statusName(p)} · {p.categories.join(' / ')}
              </small>
              {p.reason && <p>审核说明 · {p.reason}</p>}
            </>
          ) : (
            <>
              <strong>{sharePrice(p)}</strong>
              <small>
                {p.category}
                {p.tried ? ' · 亲测' : ''}
              </small>
            </>
          )}
          <Gallery paths={p.photos.map((pic) => photoPath(p, pic))} title={p.title} />
          <p>{p.body}</p>
          {!story && p.place && <p>位置 · {p.place}</p>}
          {url && (
            <a className="btn" href={url} target="_blank" rel="noopener noreferrer">
              前往 {new URL(url).hostname}
            </a>
          )}
          {active && (
            <div className="ll-actions">
              {!help && (
                <button className="btn" disabled={busy} onClick={() => interaction('like', !p.liked)}>
                  <Heart size={15} fill={p.liked ? 'currentColor' : 'none'} />
                  {p.liked ? '已赞' : '点赞'} {p.likes}
                </button>
              )}
              <button className="btn" disabled={busy} onClick={() => interaction('favorite', !p.favorited)}>
                <Star size={15} fill={p.favorited ? 'currentColor' : 'none'} />
                {p.favorited ? '已收藏' : '收藏'} {p.favorites}
              </button>
              {help && p.owned && (
                <button className="btn" disabled={busy} onClick={() => interaction('solve', !p.solved)}>
                  {p.solved ? '重新开放求助' : '标记解决'}
                </button>
              )}
              {!p.owned && (
                <button
                  className="btn"
                  onClick={() => {
                    target('')
                    reporting(true)
                    set('')
                  }}
                >
                  举报
                </button>
              )}
            </div>
          )}
        </article>
        {active && (
          <section className="card ll-block">
            <h3>
              {help ? '回答' : '评论'} · {posts.length}
            </h3>
            <form
              className="ll-write"
              onSubmit={(e) => {
                e.preventDefault()
                comment()
              }}
            >
              {(report || reply) && (
                <button
                  className="btn"
                  type="button"
                  onClick={() => {
                    target('')
                    set('')
                    reporting(false)
                  }}
                >
                  {report ? '举报' : '回复'} {posts.find((x) => x.id === reply)?.author}
                  <X size={14} />
                </button>
              )}
              <textarea
                required
                maxLength={story && !report ? 5000 : 500}
                placeholder={report ? '请描述举报理由' : help ? '写下你的回答…' : '发表评论…'}
                rows={3}
                value={message}
                onChange={(e) => set(e.target.value)}
              />
              <button className="btn primary" disabled={busy || !message.trim()}>
                <Send size={15} />
                {report ? '提交举报' : reply ? '发送回复' : help ? '发布回答' : '发表评论'}
              </button>
            </form>
            {posts.map((r) => {
              const parent = posts.find((x) => x.id === (r.parent || r.replyTo))
              return (
                <div key={r.id} className="ll-comment">
                  <Author name={r.author} ms={Number(r.created || r.createdAt) * 1000} />
                  {parent && (
                    <small>
                      回复 {parent.author} · {parent.body.slice(0, 40)}
                    </small>
                  )}
                  <p>{r.body}</p>
                  <div className="ll-actions">
                    <button
                      className="btn"
                      onClick={() => {
                        target(r.id)
                        reporting(false)
                        set('')
                      }}
                    >
                      回复
                    </button>
                    {help && !r.parent && (
                      <>
                        <button
                          disabled={busy}
                          className="btn"
                          onClick={() => interaction('like', !r.liked, r.id)}
                        >
                          {r.liked ? '已赞' : '赞'} {r.likes}
                        </button>
                        {p.accepted === r.id ? (
                          <strong>已采纳</strong>
                        ) : (
                          p.owned && (
                            <button
                              disabled={busy}
                              className="btn"
                              onClick={() => interaction('solve', true, r.id)}
                            >
                              采纳
                            </button>
                          )
                        )}
                      </>
                    )}
                    {story && (
                      <button
                        className="btn"
                        onClick={() => {
                          target(r.id)
                          reporting(true)
                          set('')
                        }}
                      >
                        举报
                      </button>
                    )}
                  </div>
                </div>
              )
            })}
          </section>
        )}
      </div>
    </>
  )
}

// Match the three services' 512 KiB JPEG limit. Drawing on canvas removes original metadata.
async function jpeg(file: File) {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type))
    throw Error('仅支持 JPG、PNG 和 WebP 图片')
  const img = await createImageBitmap(file)
  try {
    const canvas = document.createElement('canvas')
    for (const max of [1440, 1024, 720]) {
      const scale = Math.min(1, max / Math.max(img.width, img.height))
      canvas.width = Math.max(1, Math.round(img.width * scale))
      canvas.height = Math.max(1, Math.round(img.height * scale))
      const ctx = canvas.getContext('2d')
      if (!ctx) break
      ctx.fillStyle = '#ffffff'
      ctx.fillRect(0, 0, canvas.width, canvas.height)
      ctx.drawImage(img, 0, 0, canvas.width, canvas.height)
      const result = canvas.toDataURL('image/jpeg', 0.84).split(',')[1]
      if (result && result.length <= 699048) return result
    }
    throw Error('图片过大，请换一张图片')
  } finally {
    img.close()
  }
}

type EditorProps = {
  tab: string
  host: LiveHost
  original?: Share | Story
  close: () => void
  saved: () => void
}
function Editor({ tab, host, original, close, saved }: EditorProps) {
  const shop = tab === market,
    forum = tab === experience
  const oldShare = original && 'tab' in original ? original : undefined
  const oldStory = original && 'kind' in original ? original : undefined
  const me = useQuery<{ alias: string; colleges: { id: string; name: string }[] }>(
    forum ? '/experiences/me' : null
  )
  const [kind, choose] = useState<string>(oldShare?.tab || oldStory?.kind || (forum ? 'story' : 'goods'))
  const [tried, check] = useState(oldShare?.tried || false)
  const [photos, load] = useState(original?.photos || [])
  const [converting, convert] = useState(false)
  const [error, problem] = useState('')
  const { busy, act } = useAction(host)
  const limit = shop ? 1 : 9
  const locked = busy || converting
  async function addImages(files: File[]) {
    if (photos.length + files.length > limit) return problem('最多选择 ' + limit + ' 张图片')
    convert(true)
    problem('')
    try {
      const result = []
      for (const file of files) result.push(await jpeg(file))
      load([...photos, ...result])
    } catch {
      problem('无法处理图片，请选择较小的 JPG、PNG 或 WebP 图片。')
    } finally {
      convert(false)
    }
  }
  function send(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    if (locked) return
    const form = new FormData(e.currentTarget)
    const field = (name: string) => String(form.get(name) || '').trim()
    const title = field('title'),
      body = field('body'),
      category = field('category'),
      place = field('place')
    const cents = Math.round(Number(field('price')) * 100)
    const done = () => {
      host.toast(forum ? '已提交审核，可在我的发布中查看进度' : '已保存发布内容')
      saved()
    }
    if (!title) return problem('请填写标题')
    if (forum) {
      const categories = form.getAll('categories')
      if (!categories.length || !body) return problem('请选择分类并填写正文')
      const colleges = oldStory?.colleges || form.getAll('colleges')
      const scope = colleges.length ? '选定学院' : '全校'
      if (!window.confirm('审核通过后向' + scope + '公开，发布范围不可修改。确认提交审核？')) return
      void act(
        '/experiences',
        { op: 'submit', kind, title, body, categories, colleges, photos, id: oldStory?.id },
        done
      )
    } else if (shop) {
      const scope = field('scope'),
        condition = field('condition')
      if (!category || !condition || !place) return problem('请补全分类、成色和面交地点')
      if (!window.confirm('确认向' + (scope === 'city' ? '同城' : '本校') + '发布这件闲置？')) return
      void act(
        marketAction,
        {
          op: 'publish',
          scope,
          condition,
          title,
          price: cents,
          category,
          description: body,
          place,
          photo: photos[0],
        },
        done
      )
    } else {
      const link = field('link')
      if (!photos.length) return problem('请添加至少一张照片')
      if (link && !webLink(link)) return problem('请填写有效的 HTTP 或 HTTPS 链接')
      if (!link && (kind === 'goods' || !place)) return problem('好物请附购买链接，美食可填写店铺位置')
      if (tried && !body) return problem('亲测分享请附上实际体验')
      if (!window.confirm('确认向本校同学公开这条分享？')) return
      void act(
        oldShare ? '/shares/' + oldShare.id : '/shares',
        {
          tab: kind,
          category,
          title,
          cents,
          priceType: field('priceType') || 'item',
          link,
          place,
          body,
          tried,
          photos,
        },
        done,
        oldShare ? 'PUT' : 'POST'
      )
    }
  }
  if (forum && (me.loading || me.error || !me.data))
    return (
      <>
        <Back close={close} />
        <State query={me} />
      </>
    )
  return (
    <form className="card ll-editor" onSubmit={send}>
      <h2>{original ? '编辑内容' : shop ? '发布闲置' : forum ? '发布经验或求助' : '分享好物与美食'}</h2>
      <fieldset disabled={locked}>
        <div className="ll-actions">
          {shop ? (
            <label>
              可见范围
              <select name="scope">
                <option value="campus">校内</option>
                <option value="city">同城</option>
              </select>
            </label>
          ) : (
            <label>
              类型
              <select disabled={!!oldStory} value={kind} onChange={(e) => choose(e.target.value)}>
                {forum ? (
                  <>
                    <option value="story">经验</option>
                    <option value="help">求助</option>
                  </>
                ) : (
                  <>
                    <option value="goods">好物</option>
                    <option value="food">美食</option>
                  </>
                )}
              </select>
            </label>
          )}
          {forum ? (
            <small>以「{me.data?.alias}」发布，主帖需经审核。</small>
          ) : shop ? (
            <>
              <input name="category" placeholder="分类，如教材" required maxLength={20} />
              <input name="condition" placeholder="成色，如九成新" required maxLength={20} />
            </>
          ) : (
            <label>
              分类
              <select name="category" key={kind} defaultValue={oldShare?.category}>
                {(kind === 'goods' ? goods : food).map((x) => (
                  <option key={x}>{x}</option>
                ))}
              </select>
            </label>
          )}
        </div>
        <input
          required
          name="title"
          placeholder={forum ? '帖子标题' : '名称'}
          defaultValue={original?.title}
          maxLength={shop ? 60 : forum ? 120 : 80}
        />
        {forum ? (
          <>
            <div className="ll-actions">
              {topics.map((t) => (
                <label key={t}>
                  <input
                    type="checkbox"
                    name="categories"
                    value={t}
                    defaultChecked={oldStory?.categories.includes(t)}
                  />
                  {t}
                </label>
              ))}
            </div>
            {oldStory ? (
              <small>沿用原帖可见范围</small>
            ) : (
              <details>
                <summary>可见范围 · 未勾选学院时全校可见</summary>
                <div className="ll-actions">
                  {me.data?.colleges.map((c) => (
                    <label key={c.id}>
                      <input type="checkbox" name="colleges" value={c.id} />
                      {c.name}
                    </label>
                  ))}
                </div>
              </details>
            )}
          </>
        ) : (
          <>
            <div className="ll-actions">
              <input
                type="number"
                required
                name="price"
                min="0"
                step=".01"
                max="9999999.99"
                defaultValue={oldShare && oldShare.cents / 100}
                placeholder="价格（元）"
              />
              {!shop && kind === 'food' && (
                <select name="priceType" defaultValue={oldShare?.priceType}>
                  <option value="item">单品价</option>
                  <option value="person">人均价</option>
                </select>
              )}
              <input
                name="place"
                maxLength={shop ? 80 : 160}
                required={shop}
                defaultValue={oldShare?.place}
                placeholder={shop ? '面交地点' : '购买地点或店铺位置'}
              />
            </div>
            {!shop && (
              <>
                <input
                  type="url"
                  name="link"
                  required={kind === 'goods'}
                  defaultValue={oldShare?.link}
                  maxLength={2048}
                  placeholder="购买链接，填写店铺位置的美食可选填"
                />
                <label>
                  <input type="checkbox" checked={tried} onChange={(e) => check(e.target.checked)} />{' '}
                  我亲自体验过
                </label>
              </>
            )}
          </>
        )}
        <textarea
          name="body"
          rows={forum ? 9 : 5}
          placeholder={shop ? '描述物品的使用情况' : forum ? '写下你的经历或问题…' : '推荐理由与实际体验'}
          maxLength={forum ? 20000 : shop ? 1000 : 2000}
          required={forum || tried}
          defaultValue={original?.body}
        />
        <div className="ll-actions">
          {photos.map((src, i) => (
            <button
              className="ll-image-remove"
              type="button"
              key={i}
              title="移除照片"
              onClick={() => load(photos.filter((_, j) => i !== j))}
            >
              {src.length === 36 && original ? (
                <Photo key={src} path={photoPath(original, src)} alt="原始图片" />
              ) : (
                <img src={'data:image/jpeg;base64,' + src} alt="新图片" />
              )}
              <X size={15} />
            </button>
          ))}
        </div>
        <label>
          照片 {photos.length}/{limit}
          {tab === shares ? '（必填）' : ''}
          <input
            type="file"
            multiple={!shop}
            accept="image/jpeg,image/png,image/webp"
            disabled={photos.length === limit}
            onChange={(e) => {
              void addImages(Array.from(e.target.files || []))
              e.target.value = ''
            }}
          />
        </label>
        {error && <p role="alert">{error}</p>}
        <div className="ll-actions">
          <button className="btn primary">
            {converting ? '处理图片中…' : busy ? '提交中…' : forum ? '提交审核' : '确认发布'}
          </button>
          <button type="button" className="btn" onClick={close}>
            取消
          </button>
        </div>
      </fieldset>
    </form>
  )
}

type FriendStatus = {
  eligible: boolean
  paused: boolean
  registered: boolean
  cutoffAt: number
  revealAt: number
  unread: number
  roundId: string
  resultRoundId: string | null
  resultState: string
}
const results: Record<string, string> = {
  computing: '匹配中',
  empty: '未匹配',
  expired: '已结束',
  matched: '已建立联系',
  ready: '待确认',
  none: '暂无结果',
}
function Friends() {
  const q = useQuery<FriendStatus>('/friendship/status')
  const s = q.data
  if (q.loading || q.error || !s) return <State query={q} />
  return (
    <section className="card ll-block ll-friend">
      <Users size={34} />
      <h2>同频交友</h2>
      <p>报名轮次 · {s.roundId}</p>
      <div className="ll-columns">
        <div>
          <small>报名截止 · 北京时间</small>
          <h3>{dateText(s.cutoffAt)}</h3>
        </div>
        <div>
          <small>结果揭晓 · 北京时间</small>
          <h3>{dateText(s.revealAt)}</h3>
        </div>
      </div>
      <p>
        {!s.eligible
          ? '当前无参与资格，请在手机端单独核验交友身份。'
          : s.paused
            ? '已暂停匹配'
            : s.registered
              ? '本轮已报名'
              : '本轮未报名'}
      </p>
      {s.eligible && (
        <>
          <p>
            最近一次结果　{s.resultRoundId}　{results[s.resultState] || '暂不可用'}
          </p>
          <p>未读消息　{s.unread} 条</p>
        </>
      )}
      <small>报名、查看匹配卡与会话请在手机端继续。</small>
      <div className="ll-actions">
        <button className="btn" onClick={q.reload}>
          <RefreshCw size={15} />
          刷新状态
        </button>
      </div>
    </section>
  )
}

function OnlineTab({ host, tab }: { host: LiveHost; tab: string }) {
  const [locked, lock] = useState(false)
  const revoke = useRef(() => lock(true))
  if (locked)
    return (
      <div className="ll-state">
        访问权限已变化，请重新核验。
        <button className="btn" onClick={() => lock(false)}>
          重新加载
        </button>
      </div>
    )
  return (
    <revokeContext.Provider value={revoke.current}>
      {tab === market ? (
        <Market host={host} />
      ) : tab === friends ? (
        <Friends />
      ) : (
        <Board host={host} tab={tab} />
      )}
    </revokeContext.Provider>
  )
}
export function LiveLife({ host }: { host: LiveHost }) {
  const tab = tabs.includes(host.sub) ? host.sub : market
  const chatting = tab === market && isChat(host.id)
  return (
    <div className="page ll-page">
      {!chatting && (
        <>
          <h1 className="page-title">校园生活</h1>
          <div className="tabs">
            {tabs.map((t) => (
              <button key={t} className={t === tab ? 'active' : ''} onClick={() => host.go('校园生活', t)}>
                {t}
              </button>
            ))}
          </div>
        </>
      )}
      {host.online ? (
        <OnlineTab host={host} tab={tab} key={JSON.stringify([host.account, tab, host.query])} />
      ) : (
        <div className="ll-state">请联网后重新核验校园权限。</div>
      )}
    </div>
  )
}
