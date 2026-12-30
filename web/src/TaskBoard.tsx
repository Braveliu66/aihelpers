import { useEffect, useRef, useState } from 'react'
import {
  ArrowRight,
  CalendarDays,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Circle,
  Clock3,
  Folder,
  FolderPlus,
  GitBranch,
  GripVertical,
  Inbox,
  List,
  ListChecks,
  Menu,
  MoreHorizontal,
  Plus,
  Search,
  SlidersHorizontal,
  Star,
  Trash2,
  X,
} from 'lucide-react'
import { day, useLocal, type Host, type Task } from './shared'
import { active, cycle, finish, quick, shift, undo, waitFor } from './taskRules'
import { TaskDetails, type Goals } from './TaskDetails'
import { TaskGraph, layout } from './TaskGraph'
import './taskBoard.css'

const filters = [
  ['接下来', ArrowRight],
  ['今天', CalendarDays],
  ['明天', CalendarDays],
  ['未来七天', CalendarDays],
  ['已逾期', Clock3],
  ['等待中', Clock3],
  ['收集箱', Inbox],
  ['已标星', Star],
  ['全部', List],
  ['已完成', CheckCircle2],
  ['回收站', Trash2],
] as const
const due = (t: Task) => t.deadline?.slice(0, 10) || t.date
const overdue = (t: Task) => !t.paused && !!t.deadline && Date.parse(t.deadline) < Date.now()
const order = (a: Task, b: Task) => (a.order || 0) - (b.order || 0)
const parent = (t: Task) => t.folder || ''
function inFolder(t: Task, id: string, all: Map<string, Task>) {
  const visited = new Set<string>()
  let p = t.folder
  while (p && !visited.has(p)) {
    if (p === id) return true
    visited.add(p)
    p = all.get(p)?.folder
  }
  return false
}
function matches(t: Task, filter: string, all: Task[]) {
  if (t.purged) return false
  if (filter === '回收站') return !!t.removed
  if (t.removed || t.kind) return false
  if (filter === '已完成') return t.done || t.abandoned || t.history?.length
  if (!active(t)) return false
  switch (filter) {
    case '接下来':
      return !waitFor(t, all)
    case '等待中':
      return !!waitFor(t, all)
    case '今天':
      return due(t) === day() || overdue(t)
    case '明天':
      return due(t) === day(1)
    case '未来七天':
      return due(t) >= day() && due(t) < day(7)
    case '已逾期':
      return overdue(t)
    case '已标星':
      return t.star
    case '收集箱':
      return !t.folder
    default:
      return true
  }
}
function label(t: Task) {
  if (!t.deadline) return '无截止时间'
  if (overdue(t)) return '已逾期'
  return due(t) === day() ? '今天到期' : due(t) === day(1) ? '明天到期' : due(t)
}
// A completion can be triggered by the agenda, goal page or task details.
const saving = new WeakMap<Host['board'], Set<string>>()
async function save(host: Host, list: Task[]) {
  const pending = saving.get(host.board) ?? new Set<string>()
  if (list.some((t) => pending.has(t.id))) return false
  saving.set(host.board, pending)
  for (const t of list) pending.add(t.id)
  try {
    if (!list.length) return false
    const updates = new Map(list.map((t) => [t.id, t]))
    if (cycle([...host.board.all.filter((t) => !updates.has(t.id)), ...list].filter((t) => !t.purged))) {
      host.toast('不能让事项或文件夹形成循环')
      return false
    }
    await host.board.save(list)
    host.dirty('待办')
    return true
  } catch (e) {
    host.toast(e instanceof Error ? e.message : '待办保存失败')
    return false
  } finally {
    for (const t of list) pending.delete(t.id)
  }
}

export async function completeTasks(host: Host, list: Task[], skip = false) {
  if (
    !skip &&
    list.some((t) => active(t) && waitFor(t, host.tasks)) &&
    !confirm('还有事项在等待中，确认提前完成？')
  )
    return false
  try {
    const updates = list.map((t) => (active(t) ? finish(t, new Date(), skip) : undo(t)))
    const was = host.tasks
    const next = was.map((t) => updates.find((u) => u.id === t.id) || t)
    if (!(await save(host, updates))) return false
    const unlocked = next.filter(
      (t) => active(t) && !waitFor(t, next) && waitFor(t, was) && !updates.some((u) => u.id === t.id),
    )
    host.toast(
      unlocked.length
        ? '已解锁 ' +
            unlocked
              .map((t) => t.title)
              .slice(0, 3)
              .join('、')
        : skip
          ? '已跳过本次'
          : '已更新事项',
    )
    return true
  } catch (e) {
    host.toast(e instanceof Error ? e.message : '无法更新事项')
    return false
  }
}

type Filter = { name: string; keyword: string; page: string; priority: string; tag: string }
export function TaskBoard({ host, goals }: { host: Host; goals: Goals }) {
  const [page, change] = useState(host.id ? '全部' : '接下来')
  const [selected, select] = useState(host.id)
  const [drawer, setDrawer] = useState(false)
  const [graph, setGraph] = useState(false)
  const [group, groupBy] = useState('截止时间')
  const [multi, setMulti] = useState(false)
  const [checked, setChecked] = useState<string[]>([])
  const [input, type] = useState('')
  const [adding, setAdding] = useState(false)
  const [keyword, search] = useState('')
  const [priority, level] = useState('')
  const [tag, setTag] = useState('')
  const [filtering, showFilters] = useState(false)
  const [saved, remember] = useLocal<Filter[]>('planner-filters', [])
  const [folded, fold] = useState<string[]>([])
  const [batchDate, setDate] = useState(day(1))
  const dirty = useRef(false)
  const [now, tick] = useState(Date.now)
  useEffect(() => {
    const t = setInterval(() => tick(Date.now()), 15000)
    return () => clearInterval(t)
  }, [])
  const all = host.board.all.filter((t) => !t.purged)
  const map = new Map(all.map((t) => [t.id, t]))
  const item = map.get(selected)
  const folders = all.filter((t) => t.kind === 'folder' && !t.removed).sort(order)
  const folder = folders.find((t) => t.id === page)
  const current = folder?.title || page
  const bin = page === '回收站'
  const done = page === '已完成'
  const tags = [...new Set(host.tasks.flatMap((t) => t.tags || []))].filter(Boolean)
  let shown = all.filter((t) => {
    if (folder ? t.kind || t.removed || !inFolder(t, folder.id, map) : !matches(t, page, host.tasks))
      return false
    if (tag && !t.tags?.includes(tag)) return false
    if (priority && Number(priority) !== (t.priority ?? 1)) return false
    return [t.title, t.notes, t.goal, t.course, t.tags?.join(' ')]
      .join(' ')
      .toLowerCase()
      .includes(keyword.toLowerCase())
  })
  shown.sort((a, b) => {
    if (bin) return (b.removed || 0) - (a.removed || 0)
    if (done) return (b.finished || b.history?.at(-1)?.at || 0) - (a.finished || a.history?.at(-1)?.at || 0)
    if (folder) return order(a, b)
    return (
      (a.deadline || '9999').localeCompare(b.deadline || '9999') ||
      (b.priority ?? 1) - (a.priority ?? 1) ||
      order(a, b)
    )
  })
  if (folder) shown = layout(shown).order.map((id) => map.get(id)!)
  const groups = new Map<string, Task[]>()
  for (const t of shown) {
    const key =
      folder || bin || done ? '' : group === '文件夹' ? map.get(t.folder || '')?.title || '收集箱' : label(t)
    if (!groups.has(key)) groups.set(key, [])
    groups.get(key)!.push(t)
  }
  const incoming = new Set<string>(),
    outgoing = new Set<string>()
  if (folder) {
    const visible = new Set(shown.map((t) => t.id))
    for (const t of shown)
      for (const p of t.parents || []) {
        if (visible.has(p)) {
          outgoing.add(p)
          incoming.add(t.id)
        }
      }
  }
  const picked = shown.filter((t) => checked.includes(t.id))
  const clear = () => {
    setChecked([])
    setMulti(false)
  }
  const commit = (items: Task[]) => save(host, items)
  function open(t?: Task) {
    if (dirty.current && item && !confirm('有尚未保存的修改，放弃修改？')) return false
    dirty.current = false
    select(t?.id || '')
    return true
  }
  function go(p: string, custom?: Filter) {
    if (!open()) return
    clear()
    change(p)
    setDrawer(false)
    setGraph(false)
    search(custom?.keyword || '')
    level(custom?.priority || '')
    setTag(custom?.tag || '')
    showFilters(!!custom)
  }
  async function add(mode = 'single') {
    if (adding || !input.trim()) return
    const lines = mode === 'single' ? [input] : input.split(/\n/).filter((s) => s.trim())
    const result: Task[] = []
    for (const line of lines) {
      const doc = quick(line, folders, new Date(), folder?.id)
      if (!doc.title) return host.toast('还需要填写事项标题')
      doc.order = result.length - lines.length
      if (mode === 'chain' && result.length) doc.parents = [result.at(-1)!.id]
      if (page === '明天' && doc.date === day() && !doc.deadline) doc.date = day(1)
      if (page === '已标星') doc.star = true
      result.push(doc)
    }
    setAdding(true)
    if (await commit(result)) {
      type('')
      host.toast('已添加 ' + result.length + ' 项')
    }
    setAdding(false)
  }
  async function newFolder() {
    const title = prompt('文件夹名称')?.trim()
    if (!title || !open()) return
    const t: Task = {
      id: crypto.randomUUID(),
      date: day(),
      title,
      kind: 'folder',
      done: false,
      folder: folder?.id,
    }
    if (await commit([t])) {
      go(t.id)
      open(t)
    }
  }
  async function perform(list: Task[], name: string, value = '') {
    if (!list.length) return
    if (dirty.current && item) return host.toast('请先保存正在编辑的内容')
    let items = list
    if (['删除', '恢复删除', '永久删除', '复制'].includes(name) && list.some((t) => t.kind)) {
      const ids = list.filter((t) => t.kind).map((t) => t.id)
      items = all.filter(
        (t) =>
          list.includes(t) || ids.some((id) => inFolder(t, id, map) && !!t.removed === !!list[0].removed),
      )
    }
    if (
      ['删除', '永久删除', '放弃'].includes(name) &&
      !confirm('确定' + name + '这 ' + items.length + ' 项？')
    )
      return
    const at = Date.now()
    const copies = new Map(items.map((t) => [t.id, crypto.randomUUID()]))
    const updates: Task[] = []
    for (const t of items) {
      switch (name) {
        case '复制':
          updates.push({
            ...t,
            id: copies.get(t.id)!,
            title: t.title + (list.includes(t) ? ' · 副本' : ''),
            done: false,
            abandoned: false,
            finished: undefined,
            history: [],
            folder: copies.get(parent(t)) || t.folder,
            parents: (t.parents || []).flatMap((id) => copies.get(id) || []),
          })
          break
        case '删除':
          updates.push({ ...t, removed: at })
          break
        case '恢复删除':
          updates.push({
            ...t,
            removed: undefined,
            folder:
              map.get(parent(t))?.removed && !items.some((x) => x.id === t.folder) ? undefined : t.folder,
          })
          break
        case '永久删除':
          updates.push({ ...t, purged: true })
          break
        case '放弃':
          if (active(t)) updates.push({ ...t, abandoned: true, paused: false, finished: at })
          break
        case '暂停':
        case '恢复':
          if (active(t)) updates.push({ ...t, paused: name === '暂停' })
          break
        case '移动':
          updates.push({ ...t, folder: value || undefined })
          break
        case '撤销':
          updates.push(undo(t))
          break
        case '改期': {
          if (!value) return host.toast('请选择计划日')
          const diff = (Date.parse(value) - Date.parse(t.date)) / 86400000
          const move = (raw?: string) => (raw ? shift(raw.slice(0, 10), diff) + raw.slice(10) : undefined)
          updates.push({
            ...t,
            date: value,
            available: move(t.available),
            start: move(t.start),
            end: move(t.end),
            deadline: move(t.deadline),
          })
        }
      }
    }
    if (name === '完成' && multi) items = items.filter(active)
    const ok =
      name === '完成' || name === '跳过'
        ? await completeTasks(host, items, name === '跳过')
        : await commit(updates)
    if (ok) {
      clear()
      if (items.some((t) => t.id === selected)) open()
      if (folder && items.includes(folder) && name === '删除') go('接下来')
      if (name === '复制') open(updates.find((t) => t.id === copies.get(list[0].id)))
    }
  }
  function drag(id: string, target: Task) {
    const source = map.get(id)
    if (!source || target.removed || source.removed || id === target.id) return
    if (target.kind && !source.kind) return perform([source], '移动', target.id)
    if (target.kind && source.kind && parent(source) !== parent(target))
      return perform([source], '移动', target.id)
    if (source.kind !== target.kind || parent(source) !== parent(target))
      return host.toast('请在同一目录中排序，或拖到左侧目录移动')
    if (!source.kind && !folder && source.deadline !== target.deadline)
      return host.toast('截止时间不同，请进入文件夹排序')
    const list = (source.kind ? folders : shown).filter(
      (t) => t.id !== source.id && parent(t) === parent(target),
    )
    list.splice(list.indexOf(target), 0, source)
    const index = new Map(list.map((t, i) => [t.id, i]))
    if (list.some((t, i) => t.parents?.some((p) => (index.get(p) ?? -1) > i)))
      return host.toast('前置事项需要排在后续事项前面')
    commit(list.map((t, i) => ({ ...t, order: i + 1 })))
  }
  function tree(id: string, depth = 0): React.ReactNode {
    return folders
      .filter((t) => parent(t) === id)
      .map((t) => {
        const sub = folders.some((f) => f.folder === t.id)
        const closed = folded.includes(t.id)
        const tasks = host.tasks.filter((x) => inFolder(x, t.id, map))
        return (
          <div key={t.id}>
            <div
              className={'td-fold' + (page === t.id ? ' on' : '')}
              style={{ paddingLeft: Math.min(50, depth * 12) }}
              onDragOver={(e) => e.preventDefault()}
              onDrop={(e) => {
                e.preventDefault()
                drag(e.dataTransfer.getData('text/plain'), t)
              }}
            >
              {sub ? (
                <button
                  aria-label={closed ? '展开' : '收起'}
                  onClick={() => fold(closed ? folded.filter((f) => f !== t.id) : [...folded, t.id])}
                >
                  {closed ? <ChevronRight /> : <ChevronDown />}
                </button>
              ) : (
                <span />
              )}
              <button
                draggable
                onDragStart={(e) => e.dataTransfer.setData('text/plain', t.id)}
                onClick={() => go(t.id)}
                title={t.title}
              >
                {t.icon || <Folder color={t.color || 'currentColor'} />}
                <span>{t.title}</span>
                <small>
                  {tasks.filter((x) => x.done).length}/{tasks.length}
                </small>
              </button>
            </div>
            {!closed && depth < folders.length && tree(t.id, depth + 1)}
          </div>
        )
      })
  }
  if (!host.board.ready) return <div className="card">{host.board.error || '正在打开本机待办…'}</div>
  const detail = !!item && !item.removed
  const lines = input.split(/\n/).filter((s) => s.trim()).length
  return (
    <div className={'td-shell' + (detail ? ' td-open' : '')}>
      <div className={'td-nav' + (drawer ? ' td-drawer' : '')}>
        <div className="td-pair">
          <h3>待办清单</h3>
          <button className="btn" onClick={() => host.go('学习规划', '日历')}>日历视图</button>
          <button className="td-small" aria-label="收起菜单" onClick={() => setDrawer(false)}>
            <X />
          </button>
        </div>
        {filters.map(([name, Icon]) => (
          <button key={name} className={name === page ? 'on' : ''} onClick={() => go(name)}>
            <Icon />
            {name}
            {name === '接下来' && <small>{all.filter((t) => matches(t, name, host.tasks)).length}</small>}
          </button>
        ))}
        {saved.map((f) => (
          <div key={f.name} className="td-pair">
            <button onClick={() => go(f.page, f)}>
              <SlidersHorizontal /> {f.name}
            </button>
            <button aria-label="移除筛选" onClick={() => remember(saved.filter((x) => x !== f))}>
              <X />
            </button>
          </div>
        ))}
        <div className="td-pair">
          <h4>文件夹</h4>
          <button aria-label="新建文件夹" onClick={newFolder}>
            <FolderPlus />
          </button>
        </div>
        {tree('')}
        {host.live && (
          <button onClick={() => host.go('个人设置', '数据同步')}>
            数据同步 <ArrowRight />
          </button>
        )}
      </div>
      <section className="td-content">
        <div className="td-pair">
          <button className="td-small" aria-label="打开菜单" onClick={() => setDrawer(true)}>
            <Menu />
          </button>
          <h2>{current}</h2>
          <small>{shown.length}</small>
          {folder && (
            <button aria-label="编辑文件夹" onClick={() => open(folder)}>
              <MoreHorizontal />
            </button>
          )}
          <div className="pl-line">
            <button title="筛选" aria-label="筛选" onClick={() => showFilters(!filtering)}>
              <SlidersHorizontal />
            </button>
            {!bin && !done && (
              <button
                aria-label={graph ? '切换列表' : '关系图'}
                title={graph ? '切换列表' : '关系图'}
                onClick={() => {
                  setGraph(!graph)
                  clear()
                }}
              >
                {graph ? <List /> : <GitBranch />}
              </button>
            )}
            {!graph && (
              <button aria-label="多选" title="多选" onClick={() => (multi ? clear() : setMulti(true))}>
                <ListChecks />
              </button>
            )}
          </div>
        </div>
        {folder && (
          <div className="pl-line">
            <button className="btn" onClick={newFolder}>
              <FolderPlus />
              新建子文件夹
            </button>
            <small>
              已完成 {shown.filter((t) => t.done).length} / {shown.length}
            </small>
          </div>
        )}
        {filtering && (
          <div className="pl-line td-filter">
            <Search />
            <input
              placeholder="搜索标题、描述、课程"
              value={keyword}
              onChange={(e) => search(e.target.value)}
            />
            <select aria-label="按优先级" value={priority} onChange={(e) => level(e.target.value)}>
              <option value="">全部优先级</option>
              <option value="2">高</option>
              <option value="1">中</option>
              <option value="0">低</option>
            </select>
            <select aria-label="按标签" value={tag} onChange={(e) => setTag(e.target.value)}>
              <option value="">全部标签</option>
              {tags.map((t) => (
                <option key={t}>{t}</option>
              ))}
            </select>
            {!folder && (
              <select aria-label="分组" value={group} onChange={(e) => groupBy(e.target.value)}>
                <option>截止时间</option>
                <option>文件夹</option>
              </select>
            )}
            <button
              className="btn"
              onClick={() => {
                const name = prompt('保存筛选名称')?.trim()
                if (name)
                  remember([...saved.filter((x) => x.name !== name), { name, keyword, page, priority, tag }])
              }}
            >
              保存筛选
            </button>
            <button onClick={() => go(page)}>重置</button>
          </div>
        )}
        {bin ? (
          <small>移入回收站后保留 30 天</small>
        ) : (
          !done && (
            <>
              <div className="td-add">
                <Plus />
                <textarea
                  rows={Math.min(5, Math.max(1, lines))}
                  value={input}
                  aria-label="快速添加事项"
                  placeholder="添加事项，输入 #标签 或 @文件夹"
                  onKeyDown={(e) => {
                    if (e.key === 'Enter' && !e.nativeEvent.isComposing && !e.shiftKey) {
                      e.preventDefault()
                      add()
                    }
                  }}
                  onChange={(e) => type(e.target.value)}
                />
                <button className="btn primary" disabled={adding || !input.trim()} onClick={() => add()}>
                  添加
                </button>
              </div>
              {lines > 1 && (
                <div className="pl-line">
                  <button className="btn" disabled={adding} onClick={() => add('split')}>
                    拆成 {lines} 项
                  </button>
                  <button className="btn" disabled={adding} onClick={() => add('chain')}>
                    拆分并串联
                  </button>
                </div>
              )}
            </>
          )
        )}
        {multi && (
          <div className="pl-line td-batch">
            <label>
              <input
                type="checkbox"
                checked={!!shown.length && picked.length === shown.length}
                onChange={() => setChecked(picked.length === shown.length ? [] : shown.map((t) => t.id))}
              />
              全选
            </label>
            <small>已选 {picked.length} 项</small>
            {(bin
              ? ['恢复删除', '永久删除']
              : done
                ? ['撤销', '删除']
                : ['完成', '暂停', '恢复', '放弃', '删除']
            ).map((name) => (
              <button key={name} disabled={!picked.length} onClick={() => perform(picked, name)}>
                {name}
              </button>
            ))}
            {!bin && !done && (
              <>
                <input
                  aria-label="批量改期"
                  type="date"
                  value={batchDate}
                  onChange={(e) => setDate(e.target.value)}
                />
                <button disabled={!picked.length} onClick={() => perform(picked, '改期', batchDate)}>
                  改期
                </button>
                <select
                  disabled={!picked.length}
                  value="-"
                  aria-label="批量移动"
                  onChange={(e) => perform(picked, '移动', e.target.value)}
                >
                  <option value="-" disabled>
                    移动到
                  </option>
                  <option value="">收集箱</option>
                  {folders.map((f) => (
                    <option value={f.id} key={f.id}>
                      {f.title}
                    </option>
                  ))}
                </select>
              </>
            )}
            <button aria-label="取消多选" onClick={clear}>
              <X />
            </button>
          </div>
        )}
        {graph ? (
          <TaskGraph
            key={page}
            tasks={folder ? shown : host.tasks}
            all={host.tasks}
            selected={selected}
            open={open}
            commit={commit}
          />
        ) : (
          [...groups.entries()].map(([key, list]) => (
            <div key={key}>
              {key && (
                <h4 className={key === '已逾期' ? 'td-over' : ''}>
                  {key}　<small>{list.length}</small>
                </h4>
              )}
              <div className="td-list">
                {list.map((t) => {
                  const wait = active(t) ? waitFor(t, host.tasks, new Date(now)) : ''
                  return (
                    <div
                      className={'td-row' + (t.id === selected ? ' on' : '') + (wait ? ' td-wait' : '')}
                      key={t.id}
                      onDragOver={(e) => e.preventDefault()}
                      onDrop={(e) => {
                        e.preventDefault()
                        drag(e.dataTransfer.getData('text/plain'), t)
                      }}
                    >
                      {multi ? (
                        <input
                          type="checkbox"
                          checked={checked.includes(t.id)}
                          aria-label={'选择' + t.title}
                          onChange={() =>
                            setChecked(
                              checked.includes(t.id)
                                ? checked.filter((id) => id !== t.id)
                                : [...checked, t.id],
                            )
                          }
                        />
                      ) : (
                        !bin && (
                          <>
                            <span
                              draggable
                              className="td-grip"
                              onDragStart={(e) => e.dataTransfer.setData('text/plain', t.id)}
                            >
                              <GripVertical />
                            </span>
                            <button
                              className={
                                (incoming.has(t.id) ? 'td-in ' : '') + (outgoing.has(t.id) ? 'td-out' : '')
                              }
                              aria-label={(active(t) && !done ? '完成' : '撤销完成') + t.title}
                              onClick={() => perform([t], done ? '撤销' : '完成')}
                            >
                              {active(t) && !done ? <Circle /> : <CheckCircle2 />}
                            </button>
                          </>
                        )
                      )}
                      <button className="td-name" disabled={bin} onClick={() => open(t)}>
                        {t.kind && <Folder />} {t.title}
                        <small>
                          {[
                            t.abandoned ? '已放弃' : t.done ? '已完成' : wait,
                            t.repeat,
                            t.tags
                              ?.filter(Boolean)
                              .map((x) => '#' + x)
                              .join(' '),
                            t.priority === 2 ? '高优先级' : '',
                            t.attachments?.length ? t.attachments.length + ' 个附件' : '',
                          ]
                            .filter(Boolean)
                            .join(' · ')}
                        </small>
                      </button>
                      {bin ? (
                        <>
                          <button onClick={() => perform([t], '恢复删除')}>恢复</button>
                          <button onClick={() => perform([t], '永久删除')}>永久删除</button>
                        </>
                      ) : (
                        <>
                          <small className={active(t) && overdue(t) ? 'td-over' : ''}>
                            {done
                              ? t.history?.length
                                ? '打卡 ' + t.history.filter((x) => !x.skip).length + ' 次'
                                : t.finished
                                  ? dateKeyLabel(t.finished)
                                  : t.date
                              : t.deadline?.replace('T', ' ') || t.date}
                          </small>
                          <button
                            aria-label={t.star ? '取消标星' : '标星'}
                            onClick={() => commit([{ ...t, star: !t.star }])}
                          >
                            <Star fill={t.star ? 'currentColor' : 'none'} />
                          </button>
                        </>
                      )}
                    </div>
                  )
                })}
              </div>
            </div>
          ))
        )}
        {!graph && !shown.length && (
          <div className="td-empty">
            <Check />
            <p>{page === '接下来' ? '现在没有可做的事项' : '暂无事项'}</p>
            {page === '接下来' && (
              <button onClick={() => go('等待中')}>
                查看等待中 <ArrowRight />
              </button>
            )}
          </div>
        )}
      </section>
      {detail && (
        <TaskDetails
          key={item.id}
          item={item}
          goals={goals}
          host={host}
          folders={folders}
          commit={commit}
          open={open}
          action={(t, a) => perform([t], a)}
          dirty={dirty}
        />
      )}
    </div>
  )
}
function dateKeyLabel(at: number) {
  return new Date(at).toLocaleDateString()
}
