import { isLive } from './shared'
import { type LiveHost } from './client'
import { CampusResults } from './LiveCampus'
import { useAcademicSearch } from './Planner'
import { useEffect, useState, useLayoutEffect, useRef } from 'react'
import { ChevronRight, Search, X, Download } from 'lucide-react'
import {
  useLocal,
  account,
  storageKey,
  type Host,
  type Category,
  type LinkItem,
  openLink,
  day,
} from './shared'
import { allowed } from './Home'
import { articles } from './Campus'
import { usePlannerSearch } from './Planner'
import { demos, seedNotes } from './libraryData'
import { useLibrarySearch } from './Library'

export const features: Record<string, string[]> = {
  校园: ['通知公告', '学术讲座', '留学咨询', '信息公开', '校招信息', 'AI 日报', '校园知识库'],
  教务: ['课程表', '考试安排', '成绩', '学分绩与排名', '空闲教室', '教务个人数据', '同步管理'],
  学习规划: ['日历', '待办清单', '目标与规划', '番茄专注', '每日复盘', '学习统计'],
  资料库: ['全部资料', '课程资料', '文件夹', '笔记', '批注', '标签', '集合', '收件箱', '回收站'],
  校园生活: ['闲置集市', ...(isLive ? ['临时组队'] : []), '好物与美食', '经验分享与求助', '同频交友'],
  奶蛙助手: ['新对话', '历史对话', '独立对话', '记忆', '技能', '关注', '计划草案', '模型与费用'],
  个人设置: ['账号与身份', '设备', '消息订阅', '隐私授权', '数据同步', '缓存', '导出', '外观'],
}
export function Finder({ h }: { h: Host }) {
  const [scope, setScope] = useLocal('search-scope', '校园信息')
  const [q, setQ] = useLocal('search-text', '')
  const ref = useRef<HTMLDivElement>(null)
  const [term, debounce] = useState('')
  useEffect(() => {
    const timer = setTimeout(() => debounce(q.trim()), 300)
    return () => clearTimeout(timer)
  }, [q])
  const library = useLibrarySearch(scope === '个人资料' || scope === '全部'),
    planner = isLive
      ? useAcademicSearch({
          ...h,
          verified: h.verified && (scope === '全部' || scope === '课表与待办'),
        } as LiveHost)
      : usePlannerSearch(h.verified)
  const groups: Record<string, LinkItem[]> = {
    校园信息: isLive
      ? []
      : articles
          .filter((x) => x.sub !== 'AI 日报' && allowed(h, x))
          .map((x) => ({ ...x, detail: x.unit + ' ' + x.body })),
    个人资料: library,
    课表与待办: [
      ...planner,
      ...h.tasks.map((x) => ({
        page: '学习规划',
        sub: '待办清单',
        title: x.title,
        id: x.id,
        detail: x.date,
      })),
    ],
    功能: Object.entries(features).flatMap(([page, subs]) =>
      subs.map((sub) => ({
        page,
        title: sub,
        sub,
        detail:
          page +
          (sub === '空闲教室' ? ' 空教室' : sub === '成绩' ? ' 查成绩' : sub === '课程表' ? ' 课表' : ''),
      }))
    ),
  }
  const key = 'searchScroll:' + h.account
  useLayoutEffect(() => {
    if (ref.current) ref.current.scrollTop = Number(sessionStorage.getItem(key))
  }, [])
  const query = q.trim().toLowerCase()
  return (
    <>
      <h2>搜索</h2>
      <div className="finder">
        <Search size={18} />
        <input
          autoFocus
          aria-label="搜索"
          value={q}
          placeholder="输入关键词或功能名称"
          onKeyDown={(e) => {
            if (e.nativeEvent.isComposing) return
            const first = ref.current?.querySelector<HTMLButtonElement>('.link-line')
            if (e.key === 'Enter') first?.click()
            if (e.key === 'ArrowDown') {
              e.preventDefault()
              first?.focus()
            }
          }}
          onChange={(e) => {
            setQ(e.target.value)
            ref.current?.scrollTo(0, 0)
          }}
        />
        {q && (
          <button aria-label="清空搜索" onClick={() => setQ('')}>
            <X size={16} />
          </button>
        )}
      </div>
      <div className="tabs">
        {['校园信息', '个人资料', '课表与待办', '全部', '功能'].map((s) => (
          <button
            key={s}
            className={s === scope ? 'active' : ''}
            onClick={() => {
              setScope(s)
              ref.current?.scrollTo(0, 0)
            }}
          >
            {s}
          </button>
        ))}
      </div>
      <div
        className="find-results"
        ref={ref}
        onKeyDown={(e) => {
          if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return
          const buttons = [...e.currentTarget.querySelectorAll<HTMLButtonElement>('.link-line')]
          const next = buttons.indexOf(e.target as HTMLButtonElement) + (e.key === 'ArrowDown' ? 1 : -1)
          e.preventDefault()
          if (next < 0)
            e.currentTarget.parentElement?.querySelector<HTMLInputElement>('.finder input')?.focus()
          else buttons[next]?.focus()
        }}
        onScroll={(e) => sessionStorage.setItem(key, String(e.currentTarget.scrollTop))}
      >
        {Object.entries(groups)
          .filter(([k]) => k === scope || (scope === '全部' && k !== '功能'))
          .map(([k, list]) => {
            if (isLive && k === '校园信息')
              return (
                <div key={k}>
                  <h4>校园信息</h4>
                  {!h.verified ? (
                    <p className="muted">
                      {!h.online ? '请联网后搜索校园信息' : h.identityState || '请先核验本校学生身份'}
                    </p>
                  ) : !query ? (
                    <p className="muted">查找校园通知、讲座或招聘信息</p>
                  ) : term !== q.trim() ? (
                    <p className="muted">正在搜索…</p>
                  ) : (
                    <CampusResults host={h as LiveHost} query={term} />
                  )}
                </div>
              )
            const result = list.filter((x) =>
              (x.title + ' ' + (x.detail || '') + ' ' + x.sub).toLowerCase().includes(query)
            )
            return (
              <div key={k}>
                <h4>
                  {k} · {result.length}
                </h4>
                {!result.length && (
                  <p className="muted">
                    {k === '校园信息' && (!h.online || !h.verified)
                      ? '联网并核验本校身份后可搜索校园内容'
                      : '未找到匹配的结果'}
                  </p>
                )}
                {result.map((x, i) => (
                  <button key={i} className="link-line" onClick={() => openLink(h, x)}>
                    <span>{x.title}</span>
                    <small>{k === '功能' ? x.page : x.sub}</small>
                    <ChevronRight size={15} />
                  </button>
                ))}
              </div>
            )
          })}
      </div>
      {query && (
        <footer>
          <button className="btn" onClick={() => h.ask(q)}>
            让奶蛙分析关键词
          </button>
        </footer>
      )}
    </>
  )
}
export function Saved({ h }: { h: Host }) {
  const [recent, save] = useLocal<LinkItem[]>('history', [])
  const [kind, choose] = useState('全部')
  const stars = h.page === '我的收藏'
  const list = (stars ? h.stars : recent).filter((x) => allowed(h, x))
  const visible = list.filter((x) => kind === '全部' || kind === (x.sub || x.page))
  return (
    <div className="page">
      <h1 className="page-title">{h.page}</h1>
      {isLive && stars && (
        <button className="btn" onClick={() => h.go('校园', 'AI 日报', 'favorites')}>
          查看日报云端收藏
        </button>
      )}
      <div className="tabs">
        {['全部', ...new Set(list.map((x) => x.sub || x.page))].map((s) => (
          <button key={s} className={s === kind ? 'active' : ''} onClick={() => choose(s)}>
            {s}
          </button>
        ))}
      </div>
      <div className="card padded">
        {visible.map((x, i) => (
          <div key={i} className="saved-line">
            <button className="link-line" onClick={() => openLink(h, x)}>
              <span>{x.title}</span>
              <small>{x.sub || x.page}</small>
              <ChevronRight size={15} />
            </button>
            {stars && (
              <button className="ghost" onClick={() => h.star(x)}>
                取消收藏
              </button>
            )}
          </div>
        ))}
        {!visible.length && <p className="muted">暂无可显示的记录</p>}
      </div>
      {!stars && list.length > 0 && (
        <button
          className="btn"
          onClick={() => {
            save([])
            choose('全部')
          }}
        >
          清空最近打开
        </button>
      )}
    </div>
  )
}
const categories: Category[] = ['日程', '待办', '文字笔记', '阅读位置']
type Sync = { enabled: Category[]; pending: Category[]; conflict: boolean; done: boolean }
export function useSync(online: boolean) {
  const [sync, set] = useLocal<Sync>('sync', { enabled: [], pending: [], conflict: false, done: false })
  const state = !online
    ? '离线'
    : sync.conflict
      ? '存在冲突'
      : sync.pending.length
        ? '待同步 ' + sync.pending.length + ' 项'
        : sync.enabled.length && sync.done
          ? '已同步 · 演示'
          : '仅存本机'
  const dirty = (kind: Category) =>
    set((s) => (s.enabled.includes(kind) ? { ...s, pending: [...new Set([...s.pending, kind])] } : s))
  return { sync, set, state, dirty }
}
function Switch({ checked, label, change }: { checked: boolean; label: string; change: () => void }) {
  return (
    <label className="setting-row">
      {label}
      <input type="checkbox" role="switch" checked={checked} onChange={change} />
    </label>
  )
}
export function exportCopy(h: Host) {
  if (!h.board.ready) return h.toast('请等待本机待办加载完成后再导出')
  const pairs = Object.keys(localStorage)
      .filter((k) => k.startsWith(storageKey('')) && k !== storageKey('delivered-alerts'))
    .map((k) => [k.slice(storageKey('').length), JSON.parse(localStorage.getItem(k)!)])
  const link = document.createElement('a')
  link.href = URL.createObjectURL(
    new Blob([JSON.stringify({...Object.fromEntries(pairs),tasks:h.tasks,'planner-trash':h.board.all.filter(t=>t.removed),'folders':h.board.all.filter(t=>t.kind&&!t.removed)}, null, 2)], { type: 'application/json' })
  )
  link.download = (isLive ? '问小懂-本机记录-' : '问小懂-演示记录-') + day() + '.json'
  link.click()
  window.setTimeout(() => URL.revokeObjectURL(link.href), 3000)
}
export function Settings({ h, durable, store }: { h: Host; durable: boolean; store: (ok: boolean) => void }) {
  const tab = h.sub || '账号与身份'
  const { state, sync, set } = useSync(h.online)
  const [offline, simulate] = useLocal('offline', false),
    [, bind] = useLocal('verified', account === '1')
  const [theme, appearance] = useLocal('theme', '跟随系统')
  const [daily, toggleDaily] = useLocal('daily-subscribed', false)
  const [prefs, change] = useLocal<string[]>('preferences', ['考试', '待办'])
  const [transfer, confirm] = useLocal('file-received', false)
  const [review, show] = useState(false)
  const [decision, resolve] = useLocal('decision', '')
  const [snapshot, savePreview] = useLocal<Partial<Record<Category, string[]>>>('phone-preview', {})
  const [events] = useLocal<{ date: string; time: string; title: string }[]>('events', [])
  const [notes] = useLocal('lib-notes', seedNotes)
  const [docs] = useLocal('lib-docs', demos)
  function simulateSync() {
    const preview: Partial<Record<Category, string[]>> = {}
    for (const k of sync.enabled) {
      if (k === '待办')
        preview[k] = h.tasks.map((t) => (t.done ? '已完成 · ' : '') + t.title + ' · ' + t.date)
      if (k === '日程')
        preview[k] = events
          .map((x) => x.title + ' · ' + x.date + ' ' + x.time)
          .concat(decision ? ['复习高数 · ' + decision] : [])
      if (k === '文字笔记')
        preview[k] = notes
          .filter((n) => !n.bin)
          .map((n) => n.title + ' · ' + n.body.replace(/!\[.*?\]\(data:.*?\)/g, '[本机图片]').slice(0, 64))
      if (k === '阅读位置')
        preview[k] = docs
          .filter((d) => !d.bin && localStorage.getItem(storageKey('lib-location:' + d.id)) !== null)
          .map(
            (d) =>
              d.title +
              ' · 第 ' +
              (1 + Number(localStorage.getItem(storageKey('lib-location:' + d.id)))) +
              ' 页'
          )
    }
    savePreview(preview)
    set({ ...sync, done: true, pending: [] })
    h.toast('模拟手机已接续所选分类')
  }
  const [, clear] = useLocal<string[]>('read', [])
  const toggles = (items: string[]) =>
    items.map((x) => (
      <Switch
        key={x}
        label={x}
        checked={prefs.includes(x)}
        change={() => change(prefs.includes(x) ? prefs.filter((y) => x !== y) : [...prefs, x])}
      />
    ))
  const switchUser = () => {
    localStorage.setItem('wxd:demo', account === '1' ? '2' : '1')
    history.replaceState(null, '', routeHome())
    location.reload()
  }
  function routeHome() {
    const url = new URL(location.href)
    url.hash = ''
    return url.href
  }
  return (
    <div className="page">
      <h1 className="page-title">个人设置</h1>
      <div className="tabs">
        {features.个人设置.map((s) => (
          <button key={s} className={tab === s ? 'active' : ''} onClick={() => h.go('个人设置', s)}>
            {s}
          </button>
        ))}
      </div>
      <div className="card padded settings">
        <h2>{tab}</h2>
        {tab === '账号与身份' && (
          <>
            <p>
              {account === '1' ? '林同学' : '陈同学'} · 演示账号 {account}
            </p>
            <p>{h.verified ? '哈尔滨工业大学（威海） · 已核验（模拟）' : '未关联教务身份'}</p>
            <button className="btn" disabled={!h.online} onClick={() => bind(!h.verified)}>
              {h.verified ? '解除关联' : '模拟核验本校身份'}
            </button>
            <button className="btn" onClick={switchUser}>
              切换演示账号
            </button>
            <p className="muted">两个演示空间分别保存。请使用虚构内容，不要输入真实个人信息。</p>
          </>
        )}
        {tab === '设备' && (
          <>
            <p>当前设备 · 自用电脑</p>
            <p>手机 · 模拟接续设备</p>
            <button className="btn" onClick={() => h.go('个人设置', '数据同步')}>
              管理跨端接续
            </button>
          </>
        )}
        {tab === '消息订阅' && (
          <>
            {toggles([
              '考试',
              '待办',
              '课程',
              '成绩',
              '校园资讯',
              '校招信息',
              '经验与求助',
              '集市',
              '交友',
              '专注时免打扰',
            ])}
            <Switch label="AI 日报" checked={daily} change={() => toggleDaily(!daily)} />
            <p>仅保存演示偏好，不发送系统通知。</p>
          </>
        )}
        {tab === '隐私授权' && (
          <>
            <p>授权按用途区分，仅在此原型记录选择。模型外发及付费均关闭。</p>
            {toggles(['允许助手查询本机课程', '允许助手查询本机待办', '允许复盘引用专注数据'])}
          </>
        )}
        {tab === '数据同步' && (
          <>
            <p>
              <b>{state}</b> · 本机模拟，不连接真实手机或服务器。
            </p>
            {!durable && (
              <p className="conflict">
                未获得持久存储许可，数据仅存此浏览器。
                <button onClick={() => h.go('个人设置', '导出')}>导出记录</button> ·{' '}
                <button onClick={() => h.go('个人设置', '缓存')}>管理存储</button>
              </p>
            )}
            <Switch label="模拟断网" checked={offline} change={() => simulate(!offline)} />
            {categories.map((k) => (
              <Switch
                key={k}
                label={k + (sync.pending.includes(k) ? ' · 待同步' : '')}
                checked={sync.enabled.includes(k)}
                change={() => {
                  if (sync.enabled.includes(k)) {
                    const copy = { ...snapshot }
                    delete copy[k]
                    savePreview(copy)
                  }
                  set((s) =>
                    s.enabled.includes(k)
                      ? {
                          ...s,
                          enabled: s.enabled.filter((x) => x !== k),
                          pending: s.pending.filter((x) => x !== k),
                          conflict: k === '日程' ? false : s.conflict,
                        }
                      : { ...s, enabled: [...s.enabled, k], pending: [...s.pending, k] }
                  )
                }}
              />
            ))}
            <p>
              <button
                className="btn primary"
                disabled={!h.online || !sync.pending.length || sync.conflict}
                onClick={simulateSync}
              >
                模拟同步
              </button>
              <button
                className="btn"
                disabled={!h.online || !sync.enabled.includes('日程')}
                onClick={() => {
                  resolve('')
                  set({ ...sync, conflict: true })
                }}
              >
                模拟日程冲突
              </button>
            </p>
            {sync.conflict && (
              <div className="conflict">
                <b>复习高数 · 两端时间不一致</b>
                <p>确认前保留两份，临时按较早时间提醒。</p>
                {['电脑 18:00', '手机 19:00', '保留两份'].map((x) => (
                  <button
                    key={x}
                    className="btn"
                    onClick={() => {
                      resolve(x)
                      set({
                        ...sync,
                        conflict: false,
                        pending: [...new Set<Category>([...sync.pending, '日程'])],
                      })
                    }}
                  >
                    {x}
                  </button>
                ))}
              </div>
            )}
            {decision && <p>冲突处理结果 · {decision}</p>}
            {sync.enabled.some((k) => snapshot[k]) && (
              <div className="padded card">
                <h4>手机接续预览 · 上次模拟同步</h4>
                {sync.enabled.map(
                  (k) =>
                    snapshot[k] && (
                      <details key={k} open>
                        <summary>
                          {k} · {snapshot[k]?.length}
                        </summary>
                        {snapshot[k]?.map((x, i) => (
                          <div className="muted" key={i}>
                            {x}
                          </div>
                        ))}
                      </details>
                    )
                )}
              </div>
            )}
            <h3>临时中转文件</h3>
            <p>实验讲义.pdf · {transfer ? '中转已清除' : '按需领取（演示）'}</p>
            {!transfer && !review && (
              <button disabled={!h.online} className="btn" onClick={() => show(true)}>
                确认已保留或导出
              </button>
            )}
            {review && !transfer && (
              <div className="conflict">
                <p>确认后中转件将清除，手机无法再领取这一版本。</p>
                <button className="btn" onClick={() => show(false)}>
                  取消
                </button>
                <button disabled={!h.online} className="btn primary" onClick={() => confirm(true)}>
                  已保留，清除中转件
                </button>
              </div>
            )}
          </>
        )}
        {tab === '缓存' && (
          <>
            <p>演示资料仅存此浏览器。清理浏览器数据可能丢失未导出的编辑。</p>
            <button
              className="btn"
              onClick={() => {
                clear([])
                h.toast('已清除本机资讯已读标记')
              }}
            >
              清除资讯已读标记
            </button>
            <button
              className="btn"
              onClick={async () => {
                const ok = await navigator.storage?.persist?.().catch(() => false)
                store(!!ok)
                h.toast(ok ? '已获得持久存储许可' : '未获持久存储许可，请定期导出')
              }}
            >
              {durable ? '已允许持久存储' : '申请持久存储'}
            </button>
          </>
        )}
        {tab === '导出' && (
          <>
            <p>导出此演示账号的本机文字记录及设置，包括笔记和对话。文件为明文，不含导入的 PDF 原件。</p>
            <button className="btn" onClick={()=>exportCopy(h)}>
              <Download size={16} />
              导出 JSON
            </button>
          </>
        )}
        {tab === '外观' &&
          ['跟随系统', '浅色', '深色'].map((x) => (
            <button key={x} className={'btn ' + (theme === x ? 'primary' : '')} onClick={() => appearance(x)}>
              {x}
            </button>
          ))}
      </div>
    </div>
  )
}
export const messages: LinkItem[] = [
  { page: '教务', sub: '考试安排', title: '高等数学考试还有 5 天', detail: '系统提醒' },
  { page: '校园', sub: 'AI 日报', title: '今天的 AI 日报已更新', detail: '订阅消息' },
  { page: '校园生活', sub: '经验分享与求助', id: 'post1', title: '实验报告指南有新回复', detail: '互动通知' },
]
export function Messages({ h }: { h: Host }) {
  const [read, mark] = useLocal<string[]>('notifications', [])
  const [hidden, hide] = useLocal<string[]>('dismissed', [])
  return (
    <>
      <h2>消息中心</h2>
      {messages
        .filter((x) => allowed(h, x) && !hidden.includes(x.title))
        .map((x) => (
          <div className="setting-row" key={x.title}>
            <button
              onClick={() => {
                mark([...read, x.title])
                openLink(h, x)
              }}
            >
              <small>
                {read.includes(x.title) ? '已读' : '未读'} · {x.detail}
              </small>
              <br />
              {x.title}
            </button>
            <button title="删除消息" onClick={() => hide([...hidden, x.title])}>
              <X size={15} />
            </button>
          </div>
        ))}
      <footer>
        <button className="btn" onClick={() => h.go('个人设置', '消息订阅')}>
          消息订阅
        </button>
        <button
          className="btn"
          onClick={() => mark(messages.filter((x) => allowed(h, x)).map((x) => x.title))}
        >
          全部标为已读
        </button>
      </footer>
    </>
  )
}
