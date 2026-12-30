import { ModelUsageSummary } from './FrogModel'
import { useState, useEffect, useLayoutEffect, useRef } from 'react'
import {
  BookOpen,
  CalendarDays,
  ChevronLeft,
  ChevronRight,
  Clock3,
  Eye,
  EyeOff,
  GripVertical,
  Pause,
  Play,
  Plus,
  Square,
  X,
} from 'lucide-react'
import { useLocal, type Host, type Task, type LinkItem, day, isLive } from './shared'
import './planner.css'
import { TaskBoard, completeTasks } from './TaskBoard'
import { active, dateKey, waitFor } from './taskRules'
import { Academic, LiveCalendarData } from './academic'
import type { Slot } from './academicData'
import type { LiveHost } from './client'
export { LiveAgenda, useAcademicSearch } from './academic'

const school = ['课程表', '考试安排', '成绩', '学分绩与排名', '空闲教室', '教务个人数据', '同步管理']
const study = ['日历', '待办清单', '目标与规划', '番茄专注', '每日复盘', '学习统计']
const weekdays = '一二三四五六日'.split('')
const kinds = ['课程', '考试', '日程', '待办']
const clock = (h: number) => String(h).padStart(2, '0') + ':00'
const parse = (d: string) => new Date(d + 'T12:00:00')
const move = (d: string, n: number) => {
  const date = parse(d)
  date.setDate(date.getDate() + n)
  return local(date)
}
const local = (date: Date) =>
  [
    date.getFullYear(),
    String(date.getMonth() + 1).padStart(2, '0'),
    String(date.getDate()).padStart(2, '0'),
  ].join('-')
const monday = (d: string) => move(d, -((parse(d).getDay() + 6) % 7))
const range = (n: number) => Array.from({ length: n }, (_, i) => i)
const at = (date: string, h: number) => new Date(date + 'T' + clock(h)).getTime()

const classes = [
  ['高等数学', 'A201', 0, 8],
  ['大学物理', 'B302', 0, 10],
  ['数据结构', 'A301', 2, 14],
  ['大学英语', 'B102', 1, 8],
  ['程序设计', 'A102', 4, 10],
  ['线性代数', 'B201', 3, 16],
] as const
function subjects(): Slot[] {
  return classes.map(([title, room, n, h]) => ({
    id: title,
    title,
    room,
    date: move(monday(day()), (((parse(day()).getDay() + 6) % 7) + n) % 7),
    time: clock(h),
    kind: 0,
  }))
}
const exams: Slot[] = [
  { id: 'exam1', title: '高等数学', room: 'A202', date: day(5), time: '09:00', kind: 1 },
  { id: 'exam2', title: '大学物理', room: 'B105', date: day(8), time: '14:00', kind: 1 },
]
const link = (s: Slot): LinkItem => ({
  title: s.title + (s.kind === 1 ? ' · 考试' : ''),
  page: s.kind === 2 ? '学习规划' : '教务',
  sub: ['课程表', '考试安排', '日历'][s.kind],
  id: s.id,
  detail: [s.date, s.time, s.room].join(' '),
})
export function usePlannerSearch(verified = true): LinkItem[] {
  const [items] = useLocal<Slot[]>('events', [])
  return [...(!isLive && verified ? [...subjects(), ...exams] : []), ...items].map(link)
}

const pickDate = (e: Task) => e.start?.slice(0, 10) || e.deadline?.slice(0, 10) || e.date
function Calendar({ host, schoolSlots }: { host: Host; schoolSlots?: Slot[] }) {
  const [personal, save] = useLocal<Slot[]>('events', [])
  const [view, change] = useState('周')
  const fixed = host.live ? schoolSlots || [] : host.verified ? [...subjects(), ...exams] : []
  const todos: Slot[] = host.tasks
    .filter((t) => active(t) && !t.paused)
    .map((t) => ({
      title: t.title,
      id: t.id,
      date: pickDate(t),
      time: (t.start || t.deadline)?.slice(11, 16) || t.time || '',
      end: t.end?.slice(11, 16),
      kind: 3,
    }))
  const arranged = new Set(host.tasks.filter((t) => t.start).map((t) => t.id))
  const all = [
    ...fixed,
    ...personal.filter((p) => !arranged.has(p.id)),
    ...todos.filter((t) => t.time || !personal.some((p) => p.id === t.id)),
  ]
  const fromRoute = all.find((x) => x.id === host.id)
  const [focus, setDate] = useState(fromRoute?.date || day())
  const [chosen, select] = useState<Slot | undefined>(fromRoute)
  const current = host.live && chosen && chosen.kind < 2 ? fixed.find((s) => s.id === chosen.id) : chosen
  useEffect(() => {
    if (host.live && fromRoute && fromRoute.kind < 2) {
      select(fromRoute)
      setDate(fromRoute.date)
    }
  }, [fromRoute?.id])
  const [draft, edit] = useState<Slot>()
  const [visible, toggle] = useState(kinds)
  const [queue, setQueue] = useState('')
  const scroller = useRef<HTMLElement>(null)
  useLayoutEffect(() => {
    const grid = scroller.current
    if (!grid) return
    if (view === '年' || view === '月' || view === '时间轴') {
      grid.scrollTop = 0
      return
    }
    const early = all.filter((s) => s.time && s.date === focus && Number(s.time.slice(0, 2)) < 8)
    const firstHour = Math.min(8, ...early.map((s) => Number(s.time.slice(0, 2))))
    const start = grid.querySelector<HTMLElement>('[data-hour="' + firstHour + '"]')
    const midnight = grid.querySelector<HTMLElement>('[data-hour="0"]')
    if (start && midnight) grid.scrollTop = start.offsetTop - midnight.offsetTop
  }, [view, focus])
  useEffect(() => {
    const escape = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        select(undefined)
        edit(undefined)
        setQueue('')
      }
    }
    window.addEventListener('keydown', escape)
    return () => window.removeEventListener('keydown', escape)
  }, [])
  const first = focus.slice(0, 7) + '-01'
  const cells = range(42).map((i) => move(monday(first), i))
  const dates = view === '月' ? cells : view === '周' ? range(7).map((i) => move(monday(focus), i)) : [focus]
  const entries = all.filter((s) => visible.includes(kinds[s.kind]))
  const shift = (n: number) => {
    if (view === '年') {
      setDate(String(Number(focus.slice(0,4))+n)+focus.slice(4,8)+'01')
    } else if (view === '月') {
      const d = parse(first)
      d.setMonth(d.getMonth() + n)
      setDate(local(d))
    } else setDate(move(focus, n * (view === '周' ? 7 : 1)))
  }
  const overlaps = (s: Slot) => {
    const ts = at(s.date, 0) + Number(s.time.slice(0, 2)) * 3600000 + Number(s.time.slice(3, 5)) * 60000
    return all.some((x) => {
      if (x.kind === 3 && !arranged.has(x.id)) return false
      if (!x.time) return false
      const start = new Date(x.date + 'T' + x.time).getTime()
      const end = x.end ? new Date(x.date + 'T' + x.end).getTime() : start + (x.kind === 2 ? 1 : 2) * 3600000
      return x.id !== s.id && start < ts + 3600000 && ts < end
    })
  }
  const create = (date = focus, time = '14:00') => {
    edit({ date, time, title: '', id: crypto.randomUUID(), kind: 2 })
    select(undefined)
  }
  const drop = async (id: string, date: string, hour: number) => {
    const task = host.tasks.find((t) => t.id === id && active(t) && !t.paused)
    if (!task) return
    const item = { id: task.id, title: task.title, time: clock(hour), date, kind: 2 }
    if (overlaps(item)) return host.toast('该时段已有安排，请选择空闲时间')
    const start = date + 'T' + item.time
    const end = hour === 23 ? move(date, 1) + 'T00:00' : date + 'T' + clock(hour + 1)
    if (task.available && task.available > start) return host.toast('所选时段早于可做时间')
    try {
      await host.board.save([{ ...task, start, end }])
      if (personal.some((x) => x.id === task.id)) save((prev) => prev.filter((x) => x.id !== task.id))
    } catch {
      return host.toast('无法安排时间，请检查本机存储并重试')
    }
    host.dirty('待办')
    host.toast('已安排 ' + date + ' ' + item.time + '，原待办截止时间不变')
    setQueue('')
    toggle((v) => (v.includes('待办') ? v : [...v, '待办']))
  }
  const show = (s: Slot) => {
    if (s.kind === 3) return host.go('学习规划', '待办清单', s.id)
    edit(undefined)
    select(s)
    if (!host.live || s.kind === 2) host.visit(link(s))
  }
  const block = (s: Slot) => (
    <button
      type="button"
      key={s.kind + s.id}
      draggable={s.kind === 3}
      onDragStart={(e) => e.dataTransfer.setData('text/plain', s.id)}
      title={s.title + ' ' + s.time}
      className={'pl-block kind' + s.kind}
      onClick={(e) => {
        e.stopPropagation()
        show(s)
      }}
    >
      <small>
        {s.period ? s.period + ' 节' : s.time}{' '}
        {arranged.has(s.id)
          ? s.end
            ? '– ' + s.end
            : '开始'
          : s.kind === 3 && s.time
            ? '截止'
            : kinds[s.kind]}
      </small>
      <strong>{s.title}</strong>
      {view !== '月' && s.room && <small>{s.room}</small>}
    </button>
  )
  const calendarDate = (date: string) => {
    setDate(date)
    if (view === '月') change('日')
  }
  return (
    <>
      <div className="pl-bar">
        <span className="pl-line">
          <button aria-label="上一期" onClick={() => shift(-1)}>
            <ChevronLeft />
          </button>
          <strong>
            {parse(focus).getFullYear()} 年 {view!=='年' && (parse(focus).getMonth() + 1)+' 月'}
          </strong>
          <button aria-label="下一期" onClick={() => shift(1)}>
            <ChevronRight />
          </button>
          <button className="btn" onClick={() => setDate(day())}>
            今天
          </button>
        </span>
        <div className="pl-line">
          <div className="pl-view">
            {['日', '周', '月', '年', '时间轴'].map((v) => (
              <button className={view === v ? 'on' : ''} key={v} onClick={() => change(v)}>
                {v}
              </button>
            ))}
          </div>
          <button className="btn primary" onClick={() => create()}>
            <Plus />
            新建日程
          </button>
        </div>
      </div>
      <div className="pl-board">
        <div className="pl-aside">
          <div className="pl-mini">
            {weekdays.map((d) => (
              <span key={d}>{d}</span>
            ))}
            {cells.map((d) => (
              <button
                key={d}
                className={
                  d === focus
                    ? 'on'
                    : d === day()
                      ? 'today'
                      : d.slice(0, 7) !== focus.slice(0, 7)
                        ? 'pl-dim'
                        : ''
                }
                onClick={() => calendarDate(d)}
              >
                {Number(d.slice(-2))}
              </button>
            ))}
          </div>
          <div className="pl-types">
            {kinds.map((k, i) => (
              <label key={k} className={'kind' + i}>
                <input
                  type="checkbox"
                  checked={visible.includes(k)}
                  onChange={() => toggle((v) => (v.includes(k) ? v.filter((x) => x !== k) : [...v, k]))}
                />
                {k}
              </label>
            ))}
          </div>
          <h4>
            待安排{' '}
            <button aria-label="添加待办" onClick={() => host.task('')}>
              <Plus />
            </button>
          </h4>
          <small>{queue ? '点击空白时段完成安排' : '拖动或点选，再选择时段'}</small>
          {todos
            .filter((t) => !arranged.has(t.id) && !personal.some((p) => p.id === t.id))
            .map((t) => (
              <button
                key={t.id}
                draggable
                onDragStart={(e) => e.dataTransfer.setData('text/plain', t.id)}
                onClick={() => setQueue(queue === t.id ? '' : t.id)}
                className={'pl-queue ' + (t.id === queue ? 'on' : '')}
              >
                <GripVertical />
                {t.title}
              </button>
            ))}
        </div>
        <section className="pl-gridwrap" ref={scroller}>
          {view === '年' ? (
            <div className="frog-year">{range(12).map(i => {
              const month=focus.slice(0,4)+'-'+String(i+1).padStart(2,'0')
              const items=entries.filter(s=>s.date.startsWith(month))
              return <button key={month} onClick={()=>{setDate(month+'-01');change('月')}}>
                <b>{i+1} 月</b><span>{items.filter(x=>x.kind===3).length} 项待办</span>
                <small>{items.length} 项安排</small>
              </button>
            })}</div>
          ) : view === '时间轴' ? (
            <div className="pl-timeline">
              <h3>{focus}</h3>
              {[-1, ...range(24)].map((h) => (
                <div
                  key={h}
                  className="pl-hour"
                  onDragOver={(e) => e.preventDefault()}
                  onDrop={(e) => {
                    e.preventDefault()
                    if (h >= 0) drop(e.dataTransfer.getData('text/plain'), focus, h)
                  }}
                >
                  <button
                    onClick={() =>
                      h < 0
                        ? host.task('', undefined, focus)
                        : queue
                          ? drop(queue, focus, h)
                          : create(focus, clock(h))
                    }
                  >
                    {h < 0 ? '全天' : clock(h)}
                  </button>
                  {entries
                    .filter((s) => s.date === focus && (s.time ? Number(s.time.slice(0, 2)) : -1) === h)
                    .sort((a, b) => a.time.localeCompare(b.time))
                    .map(block)}
                </div>
              ))}
            </div>
          ) : view === '月' ? (
            <div className="pl-month">
              {weekdays.map((d) => (
                <b key={d}>周{d}</b>
              ))}
              {dates.map((d) => (
                <div
                  key={d}
                  className={d === day() ? 'pl-today' : ''}
                  onDragOver={(e) => e.preventDefault()}
                  onDrop={(e) => {
                    e.preventDefault()
                    const id = e.dataTransfer.getData('text/plain')
                    const task = host.tasks.find((t) => t.id === id)
                    if (task?.start || task?.deadline)
                      drop(id, d, Number((task.start || task.deadline)?.slice(11, 13)) || 9)
                    else if (task) host.board.save([{ ...task, date: d }]).catch(() => host.toast('改期失败'))
                  }}
                >
                  <button
                    className={d.slice(0, 7) !== focus.slice(0, 7) ? 'pl-dim' : ''}
                    onClick={() => calendarDate(d)}
                  >
                    {Number(d.slice(-2))}
                  </button>
                  {entries.filter((s) => s.date === d).map(block)}
                </div>
              ))}
            </div>
          ) : (
            <div
              className="pl-grid"
              style={{ gridTemplateColumns: '49px repeat(' + dates.length + ', minmax(74px, 1fr))' }}
            >
              <b />
              <>
                {dates.map((d, i) => (
                  <button
                    key={d}
                    className={'pl-head ' + (d === day() ? 'pl-today' : '')}
                    onClick={() => {
                      setDate(d)
                      change('日')
                    }}
                  >
                    周{view === '周' ? weekdays[i] : weekdays[(parse(d).getDay() + 6) % 7]}{' '}
                    <strong>{Number(d.slice(-2))}</strong>
                  </button>
                ))}
              </>
              {[-1, ...range(24)].flatMap((h) => [
                <small key={h} data-hour={h} className={h === -1 ? 'pl-allday' : ''}>
                  {h < 0 ? '全天' : clock(h)}
                </small>,
                ...dates.map((d) => {
                  const slots = entries.filter((s) => s.date === d)
                  const here = slots.filter((s) => (s.time ? Number(s.time.slice(0, 2)) : -1) === h)
                  const busy = (time: number) =>
                    slots.some(
                      (s) =>
                        s.kind < 2 &&
                        s.time &&
                        Number(s.time.slice(0, 2)) === time &&
                        (!s.end || Number(s.end.slice(0, 2)) > time + (s.end.endsWith(':00') ? 1 : 0)),
                    )
                  if (h >= 0 && busy(h - 1) && !here.length) return null
                  const span = busy(h) && !slots.some((s) => s.time && Number(s.time.slice(0, 2)) === h + 1)
                  return (
                    <div
                      key={d + h}
                      className={
                        'pl-cell ' + (h === -1 ? 'pl-allday ' : '') + (d === day() ? 'pl-today' : '')
                      }
                      style={{ gridRow: span ? 'span 2' : 'auto' }}
                      data-date={d}
                      data-hour={h}
                      onDragOver={(e) => {
                        if (h >= 0) e.preventDefault()
                      }}
                      onDrop={(e) => {
                        e.preventDefault()
                        if (h >= 0) drop(e.dataTransfer.getData('text/plain'), d, h)
                      }}
                      onClick={() =>
                        h < 0 ? host.task('', undefined, d) : queue ? drop(queue, d, h) : create(d, clock(h))
                      }
                    >
                      {here.map(block)}
                    </div>
                  )
                }),
              ])}
            </div>
          )}
        </section>
      </div>
      {(current || draft) && (
        <div
          className="pl-cover"
          onClick={() => {
            select(undefined)
            edit(undefined)
          }}
        >
          <section
            className="pl-detail"
            onClick={(e) => e.stopPropagation()}
            role="dialog"
            aria-label="日程详情"
          >
            <button
              className="pl-close"
              aria-label="关闭"
              onClick={() => {
                select(undefined)
                edit(undefined)
              }}
            >
              <X />
            </button>
            {draft ? (
              <form
                onSubmit={(e) => {
                  e.preventDefault()
                  if (!draft.title.trim()) return
                  if (overlaps(draft)) return host.toast('该时段已有安排，请调整时间')
                  save((v) => [...v.filter((s) => s.id !== draft.id), draft])
                  host.dirty('日程')
                  setDate(draft.date)
                  edit(undefined)
                  host.toast('已保存日程')
                }}
              >
                <h2>个人日程</h2>
                <input
                  aria-label="日程标题"
                  placeholder="日程标题"
                  required
                  autoFocus
                  value={draft.title}
                  onChange={(e) => edit({ ...draft, title: e.target.value })}
                />
                <input
                  type="date"
                  required
                  value={draft.date}
                  onChange={(e) => edit({ ...draft, date: e.target.value })}
                />
                <input
                  type="time"
                  required
                  value={draft.time}
                  onChange={(e) => edit({ ...draft, time: e.target.value })}
                />
                <small>预计时长 1 小时</small>
                <button className="btn primary">保存日程</button>
              </form>
            ) : (
              current && (
                <>
                  <small>{kinds[current.kind]}</small>
                  <h2>{current.title}</h2>
                  <p>
                    <CalendarDays /> {current.date}　
                    {current.period
                      ? '第 ' + current.period + ' 节'
                      : current.time + (current.end ? ' – ' + current.end : ' 起')}{' '}
                    {current.teacher}
                  </p>
                  {current.room && (
                    <p>
                      {current.kind === 0 ? '上课' : '考试'}地点　{current.room}
                    </p>
                  )}
                  {current.kind === 2 ? (
                    <div className="pl-line">
                      <button className="btn" onClick={() => edit(current)}>
                        修改日程
                      </button>
                      <button
                        className="btn"
                        onClick={() => {
                          save((v) => v.filter((s) => s.id !== current.id))
                          host.dirty('日程')
                          select(undefined)
                        }}
                      >
                        移除日程
                      </button>
                    </div>
                  ) : (
                    <>
                      <button className="btn" onClick={() => host.go('资料库', '课程资料', current.title)}>
                        <BookOpen />
                        课件与课堂笔记
                      </button>
                      <button
                        className="btn"
                        onClick={() =>
                          host.go(
                            '教务',
                            '考试安排',
                            host.live
                              ? current.kind === 1
                                ? current.id
                                : undefined
                              : exams.find((x) => x.title === current.title)?.id,
                          )
                        }
                      >
                        查看考试
                      </button>
                      <h4>相关待办</h4>
                      {host.tasks.some(
                        (t) => t.course === current.title || t.title.includes(current.title),
                      ) ? (
                        host.tasks
                          .filter((t) => t.course === current.title || t.title.includes(current.title))
                          .map((t) => <p key={t.id}>{t.title}</p>)
                      ) : (
                        <small>尚未添加相关待办</small>
                      )}
                      <br />
                      <button
                        className="btn primary"
                        onClick={() => {
                          select(undefined)
                          host.task(current.title + ' · 复习', current.title)
                        }}
                      >
                        添加复习任务
                      </button>
                    </>
                  )}
                </>
              )
            )}
          </section>
        </div>
      )}
    </>
  )
}

function Academics({ host, sub }: { host: Host; sub: string }) {
  const [masked, mask] = useLocal('grade-hidden', false)
  const [term, setTerm] = useState(2)
  const [query, setQuery] = useState('')
  const [building, setBuilding] = useState('A')
  const [chosen, pick] = useState<number[]>([])
  const [date, setDate] = useState(day())
  const [room, setRoom] = useState<number>()
  const [synced, setSynced] = useLocal('school-check', '上次打开时')
  const terms = ['2025 秋季', '2026 春季', '2026 秋季']
  const grades = [
    [87, 91, 84, 90, 85, 89],
    [91, 89, 87, 91, 88, 91],
    [95, 92, 91, 89, 90, 94],
  ]
  const cohorts = [
    ['86.92', 38],
    ['89.22', 25],
    ['91.85', 16],
  ] as const
  const clean = (value: number | string) => (masked ? '•••' : value)
  const scores = sub === '成绩'
  if (sub === '考试安排')
    return (
      <div className="pl-stack">
        {exams
          .slice()
          .sort((a, b) => Number(b.id === host.id) - Number(a.id === host.id))
          .map((s) => (
            <div className="card pl-bar" key={s.id}>
              <div>
                <small>
                  {s.date}　{s.time}–{clock(Number(s.time.slice(0, 2)) + 2)}
                </small>
                <h3>
                  {s.title}　<small>期末考试 · {s.room}</small>
                </h3>
                <span>还有 {Math.round((+parse(s.date) - +parse(day())) / 86400000)} 天</span>
              </div>
              <div className="pl-line">
                <button className="btn" onClick={() => host.go('学习规划', '日历', s.id)}>
                  定位到日历
                </button>
                <button className="btn primary" onClick={() => host.task('复习' + s.title, s.title, s.date)}>
                  添加复习任务
                </button>
              </div>
            </div>
          ))}
      </div>
    )
  if (scores || sub === '学分绩与排名')
    return (
      <>
        <div className="pl-bar">
          <select aria-label="学期" value={term} onChange={(e) => setTerm(+e.target.value)}>
            {terms.map((t, i) => (
              <option key={t} value={i}>
                {t}
              </option>
            ))}
          </select>
          <button className="btn" onClick={() => mask(!masked)}>
            {masked ? <Eye /> : <EyeOff />}
            {masked ? '显示成绩' : '隐藏成绩'}
          </button>
        </div>
        <div className="pl-stats">
          {[
            ['学分绩', cohorts[term][0]],
            ['专业排名', cohorts[term][1] + ' / 156'],
            ['本学期学分', '18.5'],
          ].map(([k, v]) => (
            <article className="card" key={k}>
              <small>{k}</small>
              <strong>{clean(v)}</strong>
            </article>
          ))}
        </div>
        <div className="card">
          <h3>学期对比</h3>
          {terms.map((t, i) => (
            <div className="pl-trend" key={t}>
              <span>{t}</span>
              <div>
                <div style={{ width: masked ? '0%' : +cohorts[i][0] + '%' }} />
              </div>
              <b>{clean(cohorts[i][0])}</b>
              <small>第 {clean(cohorts[i][1])} 名</small>
            </div>
          ))}
        </div>
        <div className="pl-bar">
          <h3>{scores ? '课程成绩' : '学分明细'}</h3>
          <input
            aria-label="课程搜索"
            placeholder="搜索课程"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
        </div>
        <table>
          <thead>
            <tr>
              <th>课程</th>
              <th>类型</th>
              <th>学分</th>
              <th>总评</th>
            </tr>
          </thead>
          <tbody>
            {classes.map(
              ([name], i) =>
                name.includes(query) && (
                  <tr key={name}>
                    <td>{name}</td>
                    <td>考试</td>
                    <td>{[4, 3, 3.5, 2, 3.5, 2.5][i]}</td>
                    <td>
                      <b>{clean(grades[term][i])}</b>
                    </td>
                  </tr>
                ),
            )}
          </tbody>
        </table>
      </>
    )
  if (sub === '空闲教室') {
    const free = (r: number, c: number, d = date) =>
      (r * 13 + c * 29 + parse(d).getDate() + building.charCodeAt(0)) % 7 > 2
    const roomName = (r: number) => building + (Math.floor(r / 4) + 1) + '0' + (1 + (r % 4))
    const rooms = range(12).filter((r) => chosen.every((c) => free(r, c)))
    return (
      <>
        <div className="pl-bar">
          <select aria-label="楼号" value={building} onChange={(e) => setBuilding(e.target.value)}>
            {['A', 'B', 'C'].map((b) => (
              <option key={b} value={b}>
                {b} 楼
              </option>
            ))}
          </select>
          <input type="date" value={date} onChange={(e) => e.target.value && setDate(e.target.value)} />
          <button className="btn" onClick={() => pick([])}>
            清除时段
          </button>
        </div>
        <p className="muted">点击两列节次选择连续空闲时段，结果仅供参考。</p>
        <table>
          <thead>
            <tr>
              <th>教室</th>
              {range(6).map((c) => (
                <th key={c}>
                  <button
                    className={'btn ' + (chosen.includes(c) ? 'primary' : '')}
                    onClick={() => {
                      if (chosen.length !== 1) pick([c])
                      else if (chosen[0] === c) pick([])
                      else pick(range(Math.abs(chosen[0] - c) + 1).map((i) => Math.min(chosen[0], c) + i))
                    }}
                  >
                    第 {c + 1} 节
                  </button>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rooms.map((r) => (
              <tr key={r}>
                <td>
                  <button className="pl-free" onClick={() => setRoom(r)}>
                    {roomName(r)}
                  </button>
                </td>
                {range(6).map((c) => (
                  <td key={c}>{free(r, c) ? <b className="pl-free">✓ 空闲</b> : <small>占用</small>}</td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
        {rooms.length === 0 && <p>所选时段没有连续空闲教室。</p>}
        {room !== undefined && (
          <section className="card">
            <button className="pl-close" aria-label="关闭周表" onClick={() => setRoom(undefined)}>
              <X />
            </button>
            <h3>{roomName(room)} · 本周情况</h3>
            <table>
              <thead>
                <tr>
                  <th>日期</th>
                  {range(6).map((i) => (
                    <th key={i}>第 {i + 1} 节</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {range(7).map((i) => {
                  const d = move(monday(date), i)
                  return (
                    <tr key={d}>
                      <td>{d.slice(5)}</td>
                      {range(6).map((c) => (
                        <td key={c}>
                          {free(room, c, d) ? <b className="pl-free">✓ 空闲</b> : <small>占用</small>}
                        </td>
                      ))}
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </section>
        )}
      </>
    )
  }
  const info = [
    ['个人信息', '示例学生 · 计算机学院'],
    ['课程表', '本周 6 门'],
    ['考试', '待考 2 门'],
    ['学分绩', clean('91.85')],
    ['成绩', clean('6 门')],
    ['学习进度', '已修 54.5 学分'],
    ['四六级', clean('四级 553')],
    ['创新学分', '已认定 1.5 学分'],
  ]
  const sync = sub === '同步管理'
  return (
    <section className="card">
      <div className="pl-bar">
        <h3>哈尔滨工业大学（威海）</h3>
        <button
          className="btn"
          disabled={sync && !host.online}
          onClick={() => {
            if (!sync) return host.go('教务', '同步管理')
            setSynced(new Date().toLocaleString())
            host.toast('模拟核验完成，未访问学校')
          }}
        >
          {sync ? '模拟核验' : '同步管理'}
        </button>
      </div>
      <small>示例数据 · 最近核验 {synced}</small>
      {info.map(([name, value]) => (
        <div className="pl-row" key={name}>
          <span>{name}</span>
          <span>{sync ? (host.online ? '可用本机副本' : '离线 · 上次副本') : value}</span>
        </div>
      ))}
    </section>
  )
}

type Session = {
  minutes: number
  end: number
  left: number
  taskId?: string
  history: { date: string; minutes: number; id: number; partial?: boolean; taskId?: string }[]
}
const init: Session = { minutes: 25, end: 0, left: 0, history: [] }
function Timer({ host, mini = false }: { host: Host; mini?: boolean }) {
  const [session, set] = useLocal<Session>('focus-session', init)
  const { minutes, end, left } = session
  const [now, tick] = useState(Date.now)
  useEffect(() => {
    if (!end) return
    tick(Date.now())
    const tid = window.setInterval(() => tick(Date.now()), 500)
    return () => window.clearInterval(tid)
  }, [end])
  useEffect(() => {
    if (!mini || !end || now < end) return
    set((s) =>
      s.end === end
        ? {
            ...s,
            end: 0,
            left: 0,
            history: [...s.history, { minutes, id: end, date: local(new Date(end)), taskId: s.taskId }],
          }
        : s,
    )
    host.toast('本轮专注结束，休息一下吧')
  }, [mini, end, now])
  const remaining = end ? Math.max(0, Math.ceil((end - now) / 1000)) : left || minutes * 60
  const value =
    String(Math.floor(remaining / 60)).padStart(2, '0') + ':' + String(remaining % 60).padStart(2, '0')
  const control = (
    <button
      className="btn primary"
      aria-label={end ? '暂停专注' : '开始专注'}
      onClick={() => {
        const time = Date.now()
        tick(time)
        set({ ...session, end: end ? 0 : time + remaining * 1000, left: end ? remaining : 0 })
      }}
    >
      {end ? <Pause /> : <Play />}
      {!mini && (end ? '暂停' : left ? '继续' : '开始专注')}
    </button>
  )
  if (mini) {
    if ((!left && !end) || (host.page === '学习规划' && host.sub === '番茄专注')) return null
    return (
      <div className="pl-timer">
        <button onClick={() => host.go('学习规划', '番茄专注')}>
          <Clock3 /> {end ? '专注中' : '已暂停'}　{value}
        </button>
        {control}
      </div>
    )
  }
  return (
    <div className="card pl-focus">
      <small>番茄专注 · {minutes} 分钟</small>
      <p>
        <select
          aria-label="关联待办"
          disabled={!!(end || left)}
          value={session.taskId || ''}
          onChange={(e) => set({ ...session, taskId: e.target.value })}
        >
          <option value="">自由专注</option>
          {host.tasks
            .filter((t) => active(t) && !waitFor(t, host.tasks))
            .map((t) => (
              <option value={t.id} key={t.id}>
                {t.title}
              </option>
            ))}
        </select>
      </p>
      <div
        style={{
          background:
            'conic-gradient(var(--green) ' + (100 - (100 * remaining) / (minutes * 60)) + '%,var(--tint) 0)',
        }}
      >
        <strong>{value}</strong>
      </div>
      <p>
        {control}
        {(end > 0 || left > 0) && (
          <button
            className="btn"
            onClick={() => {
              const actual = Math.floor((minutes * 60 - remaining) / 60)
              const history =
                actual > 0
                  ? [
                      ...session.history,
                      { date: day(), id: Date.now(), minutes: actual, partial: true, taskId: session.taskId },
                    ]
                  : session.history
              set({ ...session, end: 0, left: 0, history })
            }}
          >
            <Square />
            结束本轮
          </button>
        )}
      </p>
      {!end && !left && (
        <label>
          专注时长　
          <select value={minutes} onChange={(e) => set({ ...session, minutes: +e.target.value })}>
            {[1, 15, 25, 45, 60, 90].map((n) => (
              <option value={n} key={n}>
                {n} 分钟
              </option>
            ))}
          </select>
        </label>
      )}
      <p className="muted">
        今天已完成 {session.history.filter((x) => x.date === day() && !x.partial).length} 轮
      </p>
    </div>
  )
}
export function MiniTimer({ host }: { host: Host }) {
  return <Timer host={host} mini />
}

function Plans({ host, sub }: { host: Host; sub: string }) {
  const [goals, save] = useLocal('planner-goals', host.live ? [] : [{ title: '期末高数复习', id: 'g1' }])
  const [title, input] = useState('')
  const [date, setDate] = useState(day())
  const [reviews, log] = useLocal<Record<string, string>>('planner-reflection', {})
  const [usage] = useLocal<Record<string, number>>('na-usage', {})
  const [session] = useLocal<Session>('focus-session', init)
  const tasks = host.tasks
  if (sub === '待办清单') return <TaskBoard key={host.id} host={host} goals={goals} />
  if (sub === '目标与规划')
    return (
      <>
        <form
          className="pl-edit"
          onSubmit={(e) => {
            e.preventDefault()
            if (title.trim()) save([...goals, { title, id: crypto.randomUUID() }])
            input('')
          }}
        >
          <input value={title} placeholder="制定一个新目标" onChange={(e) => input(e.target.value)} />
          <button className="btn primary">
            <Plus />
            新建目标
          </button>
        </form>
        {goals.map((g) => {
          const related = tasks.filter((t) => t.source === g.title || t.goal === g.title)
          return (
            <div className="card" key={g.id}>
              <div className="pl-bar">
                <h3>{g.title}</h3>
                <button className="btn" onClick={() => host.task('', g.title)}>
                  添加阶段任务
                </button>
              </div>
              <small>
                已完成 {related.filter((t) => t.done).length} / {related.length}
              </small>
              {related.map((t) => (
                <label key={t.id} className="pl-row">
                  <input type="checkbox" checked={t.done} onChange={() => completeTasks(host, [t])} />
                  {t.title}
                </label>
              ))}
            </div>
          )
        })}
      </>
    )
  if (sub === '每日复盘')
    return (
      <div className="card">
        <div className="pl-bar">
          <h3>记录这一天</h3>
          <input
            type="date"
            max={day()}
            value={date}
            onChange={(e) => e.target.value && e.target.value <= day() && setDate(e.target.value)}
          />
        </div>
        <textarea
          aria-label="复盘内容"
          placeholder="今天有什么收获？还有哪些困难？明天想先做什么？"
          rows={12}
          value={reviews[date] || ''}
          onChange={(e) => log({ ...reviews, [date]: e.target.value })}
        />
        <div className="pl-bar">
          <small>自动保存在本机</small>
          <button className="btn" onClick={() => host.task('', '每日复盘', move(date, 1))}>
            安排次日待办
          </button>
        </div>
      </div>
    )
  if (sub === '番茄专注') return <Timer host={host} />
  const days = range(7).map((i) => move(date, i - 6))
  const questions = days.map(d => usage[d] || 0)
  const minutes = days.map((d) =>
    session.history.filter((x) => x.date === d).reduce((a, b) => a + b.minutes, 0),
  )
  return (
    <>
      <div className="pl-bar">
        <h3>近七日概览</h3>
        <input
          max={day()}
          type="date"
          value={date}
          onChange={(e) => e.target.value && setDate(e.target.value)}
        />
      </div>
      <div className="pl-stats">
        <article className="card">
          <small>专注分钟</small>
          <strong>{minutes.reduce((a, b) => a + b, 0)}</strong>
        </article>
        <article className="card">
          <small>已完成待办</small>
          <strong>
            {tasks.reduce(
              (total, t) =>
                total +
                (t.history?.length
                  ? t.history.filter((entry) => !entry.skip && days.includes(dateKey(new Date(entry.at))))
                      .length
                  : Number(
                      t.done &&
                        !t.abandoned &&
                        days.includes(t.finished ? dateKey(new Date(t.finished)) : t.date),
                    )),
              0,
            )}
          </strong>
        </article>
        <article className="card">
          <small>复盘天数</small>
          <strong>{days.filter((d) => reviews[d]).length}</strong>
        </article>
      </div>
      {isLive && <article className="card usage-summary">
        <h3>AI 用量与费用</h3>
        <p>近七日本机问答 <strong>{questions.reduce((a, b) => a + b, 0)}</strong> 次</p>
        {days.map((d, i) => (
          <div key={d} className="pl-trend">
            <span>{d}</span>
            <div><div style={{ width: (100 * questions[i]) / Math.max(...questions, 1) + '%' }} /></div>
            <small>{questions[i]} 次</small>
          </div>
        ))}
        <ModelUsageSummary days={days} />
        <p className="muted">本浏览器的问答次数与模型请求分开统计，补查资料可能产生多次请求。预估按调用时单价计算，实际扣款以服务商账单为准。</p>
      </article>}
      <div className="card">
        <h3>每日专注</h3>
        {days.map((d, i) => (
          <div key={d} className="pl-trend">
            <span>{d}</span>
            <div>
              <div style={{ width: (100 * minutes[i]) / Math.max(...minutes, 1) + '%' }} />
            </div>
            <small>{minutes[i]} 分钟</small>
          </div>
        ))}
      </div>
    </>
  )
}

export function Planner({ host }: { host: Host }) {
  const academic = host.page === '教务'
  const tabs = academic ? school : study
  const sub = tabs.includes(host.sub) ? host.sub : tabs[0]
  return (
    <div className="page planner">
      <h1 className="page-title">{host.page}</h1>
      <div className="tabs">
        {tabs.map((t) => (
          <button key={t} className={sub === t ? 'active' : ''} onClick={() => host.go(host.page, t)}>
            {t}
          </button>
        ))}
      </div>
      {academic && !host.verified ? (
        <div className="card">
          <h3>尚未核验教务身份</h3>
          <p>核验后可查看课程、考试和成绩。</p>
          <button className="btn" onClick={() => host.go('个人设置', '账号与身份')}>
            {host.live ? '查看教务身份' : '关联教务身份'}
          </button>
        </div>
      ) : (
        <>
          {academic && !host.live && !host.online && (
            <p className="muted">当前离线，仅展示上次核实的示例副本。</p>
          )}
          {host.live && academic ? (
            <Academic key={sub} host={host as LiveHost} sub={sub} />
          ) : host.live && sub === '日历' ? (
            <LiveCalendarData host={host as LiveHost}>
              {(slots) => <Calendar key={host.id} host={host} schoolSlots={slots} />}
            </LiveCalendarData>
          ) : sub === '课程表' || sub === '日历' ? (
            <Calendar key={host.id} host={host} />
          ) : academic ? (
            <Academics key={sub} host={host} sub={sub} />
          ) : (
            <Plans key={sub} host={host} sub={sub} />
          )}
        </>
      )}
    </div>
  )
}
