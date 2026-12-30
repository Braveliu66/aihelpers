import { useEffect, useState, useRef, useCallback, type ReactNode } from 'react'
import { useTaskBoard } from './taskStore'
import { isLive } from './shared'
import { useQuery, type Identity, type LiveHost, clearResponses } from './client'
import { Access, useSchoolRefresh } from './Access'
import { LiveCampus } from './LiveCampus'
import { LiveLife } from './LiveLife'
import { LiveSettings } from './LiveSettings'
import { MarketButton, MarketProvider } from './MarketFeed'
import { Inbox } from './Inbox'
import { createRoot } from 'react-dom/client'
import {
  House,
  School,
  GraduationCap,
  CalendarCheck2,
  LibraryBig,
  UsersRound,
  Bot,
  Star,
  History,
  Settings as Gear,
  Grid2X2,
  MessageCircle,
  PanelLeft,
  PanelRight,
  Search,
  Bell,
  CloudCheck,
  CloudOff,
  Laptop,
  X,
  CalendarDays,
  Tickets,
  NotebookPen,
} from 'lucide-react'
import logo from '../../Android/app/src/main/res/drawable-nodpi/wenxiaodong.png'
import './base.css'
import { type Host, type Panel, type Task, type LinkItem, account, day, same, useLocal } from './shared'
import { Agenda, Home, Customize, Notice, allowed, names } from './Home'
import { HomePlacement } from './HomePlacement'
import { HomeEventProvider } from './HomeEvents'
import { CalendarProvider } from './CalendarData'
import { CampusCalendar } from './CampusCalendar'
import { Messages, Settings, Finder, Saved, useSync, messages } from './Tools'
import { Campus } from './Campus'
import { Planner, MiniTimer } from './Planner'
import { Library, NotePanel } from './Library'
import { Life } from './Life'
import { Assistant } from './Assistant'
import { FeatureDirectory, MobileBar } from './Appearance'
import { MessageHub, NoticeWatcher } from './MessageHub'
import './glass.css'
const navigation = [
  ['首页', House],
  ['功能', Grid2X2],
  ['校园', School],
  ['活动日历', Tickets],
  ['教务', GraduationCap],
  ['学习规划', CalendarCheck2],
  ['资料库', LibraryBig],
  ['校园生活', UsersRound],
  ['奶蛙助手', Bot],
  ['消息', MessageCircle],
  ['我的收藏', Star],
  ['最近打开', History],
  ['个人设置', Gear],
] as const
const base: Task[] = ['完成大学物理实验报告', '复习高数第六章', '提交英语小组作业'].map((title, i) => ({
  id: 'demo' + i,
  date: day(),
  title,
  done: i === 2,
  deadline: i === 0 ? day() + 'T20:00' : undefined,
}))
const popup = new URLSearchParams(location.search).has('window')
const route = (page: string, sub = '', id = '') => '#' + [page, sub, id].map(encodeURIComponent).join('/')
function current() {
  try {
    const [p, s = '', id = ''] = location.hash.slice(1).split('/').map(decodeURIComponent)
    return { page: navigation.some(([x]) => x === p) ? p : '首页', sub: s, id }
  } catch {
    return { page: '首页', sub: '', id: '' }
  }
}
function Modal({ children, close }: { children: ReactNode; close: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    dialog.current?.showModal()
    dialog.current?.querySelector('input')?.focus()
  }, [])
  return (
    <dialog
      ref={dialog}
      onCancel={close}
      onClick={(e) => {
        if (e.target === dialog.current) close()
      }}
    >
      <div className="dialog-content">
        <button className="cross" aria-label="关闭" onClick={close}>
          <X size={18} />
        </button>
        {children}
      </div>
    </dialog>
  )
}
function App({ user }: { user?: Identity }) {
  const [{ page, sub, id }, navigate] = useState(current)
  // 短暂离开时保留当前会话已挂载的首页查询，返回不重新请求各栏目。
  const [retainHome, retain] = useState(false)
  useEffect(() => {
    if (!isLive) return
    if (page === '首页') { retain(true); return }
    const timer = setTimeout(() => retain(false), 60000)
    return () => clearTimeout(timer)
  }, [page === '首页'])
  const [size, resize] = useState(innerWidth)
  const [compact, collapse] = useLocal('collapsed', false)
  const [panel, setPanel] = useState<Panel>('')
  const [width, setWidth] = useLocal('width', 320)
  const [durable, store] = useState<boolean>()
  const [modal, open] = useState('')
  const [draft, edit] = useState<Task>()
  const [toast, notify] = useState('')
  const [palette] = useLocal('palette','celadon')
  const [count,setCount]=useState(0)
  const [theme] = useLocal('theme', '跟随系统')
  const [network, connect] = useState(navigator.onLine)
  const [offline] = useLocal('offline', false)
  const [simVerified] = useLocal('verified', account === '1')
  const identity = useQuery<{ bound: boolean }>(
    isLive && network && !user?.localOnly ? '/school/profile/verification' : null, true
  )
  const verified = isLive ? !!identity.data?.bound : simVerified
  const online = network && !user?.localOnly && (isLive || !offline)
  const schoolRefresh = useSchoolRefresh(!!user?.schoolRefresh && online)
  const simulated = useSync(online)
  const state = isLive
    ? user?.localOnly
      ? '仅存本机'
      : network
        ? identity.error
          ? '连接异常'
          : user?.isolated
            ? '隔离测试'
            : '学生公网版'
        : '离线'
    : simulated.state
  const dirty = isLive ? () => {} : simulated.dirty
  const board = useTaskBoard(account, online, !isLive && account === '1' ? base : [], notify)
  const tasks = board.all.filter(t => !t.removed && !t.kind && !t.purged)
  const setTasks: Host['setTasks'] = (change) => {
    const list = typeof change === 'function' ? change(tasks) : change
    void board.save(list.filter(t => !tasks.includes(t))).catch(e => notify(e.message))
  }
  const [stars, fav] = useLocal<LinkItem[]>('stars', [])
  const [, recent] = useLocal<LinkItem[]>('history', [])
  const [, quote] = useLocal('assistant-quote', '')
  const [read] = useLocal<string[]>('notifications', [])
  const [dismiss] = useLocal<string[]>('dismissed', [])
  const [hide, setHide] = useLocal('rail-hidden', false)
  const wide = size >= 1220 && !popup
  const collapsed = size < 1000 || compact
  const light = ['首页', '我的收藏', '最近打开', '个人设置'].includes(page)
  const rail = panel || (wide && light && !hide ? '安排' : '')
  const content = useRef<HTMLElement>(null)
  function close() {
    open('')
    edit(undefined)
  }
  const go = useCallback((p: string, s = '', i = '') => {
    close()
    location.hash = route(p, s, i)
  }, [])
  useEffect(() => {
    navigator.storage
      ?.persisted?.()
      .then(store)
      .catch(() => store(false))
    const hash = () => {
      navigate(current())
      close()
    }
    const change = () => resize(innerWidth)
    const signal = () => {
      clearResponses()
      connect(navigator.onLine)
    }
    let hiddenAt = 0
    const visibility = () => {
      if (document.hidden) {
        hiddenAt = Date.now()
        return
      }
      if (isLive && hiddenAt && Date.now() - hiddenAt > 60000) window.dispatchEvent(new Event('refresh-web'))
    }
    document.addEventListener('visibilitychange', visibility)
    const key = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault()
        open('搜索')
      }
      if (e.key === 'Escape' && !document.querySelector('dialog[open],.pl-detail')) {
        setPanel('')
      }
    }
    const err = () => notify('本机空间不足，修改未保存，请先导出记录')
    const switchAccount = (e: StorageEvent) => {
      if (!isLive && e.key === 'wxd:demo') {
        const dest = new URL(location.href)
        dest.hash = ''
        history.replaceState(null, '', dest)
        location.reload()
      }
    }
    window.addEventListener('hashchange', hash)
    window.addEventListener('resize', change)
    window.addEventListener('online', signal)
    window.addEventListener('offline', signal)
    window.addEventListener('keydown', key)
    window.addEventListener('storage-full', err)
    window.addEventListener('storage', switchAccount)
    return () => {
      document.removeEventListener('visibilitychange', visibility)
      window.removeEventListener('hashchange', hash)
      window.removeEventListener('resize', change)
      window.removeEventListener('keydown', key)
      window.removeEventListener('online', signal)
      window.removeEventListener('offline', signal)
      window.removeEventListener('storage-full', err)
      window.removeEventListener('storage', switchAccount)
    }
  }, [])
  useEffect(() => {
    document.title = '问小懂 · ' + (sub || page)
    content.current?.scrollTo(0, 0)
  }, [page, sub])
  useEffect(() => {
    setPanel('')
  }, [page])
  useEffect(() => {
    if (page === '资料库' && sub === '笔记') setPanel('')
  }, [sub])
  useEffect(() => {
    if (toast) {
      const t = setTimeout(() => notify(''), 3000)
      return () => clearTimeout(t)
    }
  }, [toast])
  const safeLink = (x: LinkItem) =>
    isLive && ['校园', '校园生活', '教务'].includes(x.page)
      ? {
          page: x.page,
          sub: x.sub,
          id: x.id,
          title: (x.sub || x.page) + ' · ' + (x.id?.slice(0, 6) || '查看详情'),
        }
      : x
  const visit = useCallback(
    (x: LinkItem) => recent((prev) => [safeLink(x), ...prev.filter((y) => !same(x, y))].slice(0, 30)),
    [recent]
  )
  function show(p: Panel) {
    setPanel(p)
    if (!p && light) setHide(true)
    else if (p && light) setHide(false)
  }
  const h: Host = {
    ...(user
      ? {
          live: true,
          username: user.username,
          query: '',
          schoolRefresh,
          identityState: identity.loading ? '正在核验本校身份…' : identity.error,
        }
      : {}),
    page,
    sub,
    id,
    online,
    account,
    verified,
    popup,
    go,
    dirty,
    panel: show,
    pop: (p, s, i) => {
      const url = new URL(location.href)
      url.search = '?window=1'
      url.hash = route(p, s, i)
      if (!window.open(url.href, '_blank', 'popup,width=950,height=820'))
        notify('浏览器阻止了弹出窗口，请允许后重试')
    },
    ask: (text) => {
      close()
      quote(text)
      if (page === '奶蛙助手') go('奶蛙助手', '新对话')
      else show('奶蛙')
    },
    board,
    tasks,
    setTasks,
    task: (title, source, date) => {
      edit({ id: crypto.randomUUID(), title, source, date: date || day(), done: false })
      open('新建待办')
    },
    stars,
    star: (item) => {
      const on = stars.some((x) => same(x, item))
      fav(on ? stars.filter((x) => !same(x, item)) : [safeLink(item), ...stars])
      notify(on ? '已取消收藏' : '已加入我的收藏')
    },
    visit,
    toast: notify,
  }
  const live = h as LiveHost
  function section() {
    switch (page) {
      case '功能':
        return <FeatureDirectory host={h}/>
      case '消息':
        return isLive ? <MessageHub host={live}/> : <Messages h={h}/>
      case '活动日历':
        return <CampusCalendar host={h}/>
      case '校园':
      case '校园生活':
        if (isLive) return page === '校园' ? <LiveCampus host={live} /> : <LiveLife host={live} />
        return !allowed(h, { page, sub, title: '' }) ? (
          <div className="page">
            <Notice h={h} />
          </div>
        ) : page === '校园' ? (
          <Campus host={h} />
        ) : (
          <Life host={h} />
        )
      case '教务':
      case '学习规划':
        return <Planner host={h} />
      case '资料库':
        return <Library host={h} />
      case '奶蛙助手':
        return <Assistant host={h} />
      case '个人设置':
        if (isLive) return <LiveSettings host={live} durable={!!durable} store={store} />
        return <Settings h={h} durable={!!durable} store={store} />
      default:
        return <Saved key={page} h={h} />
    }
  }
  const drag = (x: number) => setWidth(Math.min(560, innerWidth * 0.45, Math.max(300, innerWidth - x)))
  return (
    <div data-theme={theme} data-palette={palette} data-page={page} className={'app' + (collapsed ? ' mini' : '') + (popup ? ' popup' : '')}>
      <MarketProvider host={live}>
        {isLive && online && <NoticeWatcher host={live} count={setCount}/>}
        <header className="top">
          <button className="brand" onClick={() => go('首页')} title="问小懂首页">
            <img src={logo} alt="" />
            <b>问小懂</b>
          </button>
          {!popup && (
            <button className="icon left-toggle" onClick={() => collapse(!compact)} title="折叠导航">
              <PanelLeft />
            </button>
          )}
          <button className="search" onClick={() => open('搜索')}>
            <Search size={18} />
            <span>搜索校园资讯、校招、课程、资料…</span>
            <kbd>Ctrl K</kbd>
          </button>
          <div className="tools">
            <button
              className="status"
              onClick={() => go('个人设置', '数据同步')}
              title={durable ? '数据同步' : '数据同步 · 仅存此浏览器，请定期导出'}
            >
              {online ? <CloudCheck size={17} /> : <CloudOff size={17} />}
              <span>{state}</span>
            </button>
            {isLive && online && <MarketButton host={live} />}
            <button className="icon" onClick={() => open('消息')} title="消息中心">
              <Bell />
              {isLive
                ? online && count>0 && <i />
                : messages.some(
                    (x) => !dismiss.includes(x.title) && !read.includes(x.title) && allowed(h, x)
                  ) && <i />}
            </button>
            <button className="avatar" onClick={() => go('个人设置', '账号与身份')} title="账号与身份">
              {user ? Array.from(user.username)[0]?.toUpperCase() : account === '1' ? '林' : '陈'}
            </button>
            <button
              className="icon"
              onClick={() => show(rail ? '' : '安排')}
              title={rail ? '收起侧栏' : '展开侧栏'}
            >
              <PanelRight />
            </button>
          </div>
        </header>
        <div className="workspace">
          {!popup && (
            <nav className="left">
              {navigation.filter(([label])=>isLive || !['功能','消息'].includes(label)).map(([label, Icon]) => (
                <div key={label} className={label === '我的收藏' ? 'divider' : label === '个人设置' ? 'nav-foot' : ''}>
                  {label === '个人设置' && (
                    <div className="demo">
                      <Laptop size={15} />
                      <span>{user ? (board.status.enabled ? '待办已开启同步' : '学习记录仅存此电脑') : '本地演示 · 虚构数据'}</span>
                    </div>
                  )}
                  <button
                    aria-label={label}
                    className={page === label ? 'selected' : ''}
                    title={label}
                    onClick={() => go(label)}
                  >
                    <Icon />
                    <span>{isLive && label==='个人设置'?'我的':label}</span>
                    {label==='消息' && count>0 && <b className="nav-count">{count>99?'99+':count}</b>}
                  </button>
                </div>
              ))}
            </nav>
          )}
          <CalendarProvider host={h}>
          <HomeEventProvider host={h} active={page === '首页' || retainHome || rail === '安排'}>
          <HomePlacement names={names} enabled={page === '首页'}>
          <main ref={content}>
            {(page === '首页' || retainHome) &&
              <Home key={h.account} host={h} inlineEvents={rail !== '安排'} customize={() => open('自定义')} />}
            {page !== '首页' && section()}
          </main>
          {rail && (
            <aside
              className={'rail' + (!wide ? ' floating' : '')}
              style={{ width: Math.min(width, innerWidth * 0.85) }}
            >
              <div
                className="grip"
                role="separator"
                aria-label="调整面板宽度"
                tabIndex={0}
                onKeyDown={(e) => {
                  if (e.key === 'ArrowLeft' || e.key === 'ArrowRight')
                    drag(innerWidth - width + (e.key === 'ArrowLeft' ? -20 : 20))
                }}
                onPointerDown={(e) => e.currentTarget.setPointerCapture(e.pointerId)}
                onPointerMove={(e) => {
                  if (e.currentTarget.hasPointerCapture(e.pointerId)) drag(e.clientX)
                }}
              />
              <div className="rail-tabs">
                {(
                  [
                    ['安排', CalendarDays],
                    ['笔记', NotebookPen],
                    ['奶蛙', Bot],
                  ] as const
                ).map(([name, Icon]) => (
                  <button key={name} onClick={() => show(name)} className={rail === name ? 'active' : ''}>
                    <Icon size={16} />
                    {name}
                  </button>
                ))}
                {!wide && (
                  <button title="关闭侧栏" onClick={() => show('')}>
                    <X size={16} />
                  </button>
                )}
              </div>
              <div className="rail-body">
                {rail === '安排' ? (
                  <Agenda host={h} />
                ) : rail === '奶蛙' ? (
                  <Assistant compact host={h} />
                ) : (
                  <NotePanel host={h} />
                )}
              </div>
            </aside>
          )}
          </HomePlacement>
          </HomeEventProvider>
          </CalendarProvider>
        </div>
        {!popup && isLive && !(page==='校园生活' && ((sub==='临时组队' && id) || id.startsWith('messages') || id.startsWith('thread:'))) &&
          <MobileBar host={h} count={online?count:0}/>}
        {!popup && <MiniTimer host={h} />}
        {modal && (
          <Modal key={modal} close={close}>
            {modal === '搜索' ? (
              <Finder h={h} />
            ) : modal === '消息' ? (
              isLive ? (
                <Inbox host={live} />
              ) : (
                <Messages h={h} />
              )
            ) : modal === '自定义' ? (
              <Customize close={close} />
            ) : (
              draft && (
                <form
                  className="new-task"
                  onSubmit={async (e) => {
                    e.preventDefault()
                    if (!draft.title.trim()) return
                    try {
                      await board.save([{ ...draft, title: draft.title.trim() }])
                    } catch (error) {
                      notify(error instanceof Error ? error.message : '保存失败')
                      return
                    }
                    dirty('待办')
                    notify('已添加到待办清单')
                    close()
                  }}
                >
                  <h2>新建待办</h2>
                  <label>
                    标题
                    <input
                      value={draft.title}
                      required
                      onChange={(e) => edit({ ...draft, title: e.target.value })}
                      placeholder="想要完成什么？"
                    />
                  </label>
                  {draft.source && <small>来源 · {draft.source}</small>}
                  <label>
                    计划日期
                    <input
                      type="date"
                      required
                      value={draft.date}
                      onChange={(e) => edit({ ...draft, date: e.target.value })}
                    />
                  </label>
                  <label>
                    截止时间（选填）
                    <input
                      type="datetime-local"
                      value={draft.deadline || ''}
                      onChange={(e) => edit({ ...draft, deadline: e.target.value })}
                    />
                  </label>
                  <footer>
                    <button className="btn" type="button" onClick={close}>
                      取消
                    </button>
                    <button className="btn primary" disabled={!board.ready || !draft.title.trim()}>
                      确认添加
                    </button>
                  </footer>
                </form>
              )
            )}
          </Modal>
        )}
      </MarketProvider>
      {toast && (
        <div className="toast" role="status">
          {toast}
        </div>
      )}
    </div>
  )
}
const icon = document.createElement('link')
icon.rel = 'icon'
icon.href = logo
document.head.appendChild(icon)
createRoot(document.getElementById('root')!).render(
  isLive ? <Access>{(user) => <App key={user.account} user={user} />}</Access> : <App />
)
