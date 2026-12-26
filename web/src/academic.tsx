import { useEffect, useState, type ReactNode } from 'react'
import { ChevronRight, MapPin, Eye, EyeOff, X, Info } from 'lucide-react'
import { HomeTile, useHomePlan } from './HomePlacement'
import { useLocal, type LinkItem } from './shared'
import { useQuery, type LiveHost } from './client'
import {
  countdown,
  labels,
  latest,
  obj,
  parseExams,
  parseWeeks,
  periods,
  roomSlots,
  rows,
  stamp,
  termScore,
  text,
  today,
  weekDays,
  weekTitle,
  type Exam,
  type RecordData,
  type SchoolRecord,
  type Slot,
  type Snapshot,
  type Rooms,
  type Week,
} from './academicData'

type State = { loading: boolean; error: string; reload: () => void; canRetry: boolean; preview: boolean }
function useSchool<T>(h: LiveHost, section: string, enabled = true) {
  const active = enabled && h.verified && h.online
  const q = useQuery<T>(active ? '/school/' + section : null)
  return {
    ...q,
    canRetry: active,
    data: active && !q.error && !q.loading ? q.data : undefined,
    error: !enabled
      ? ''
      : !h.online
        ? '当前离线，无法核实教务数据'
        : !h.verified
          ? h.identityState || '请先核验教务身份'
          : q.error,
    loading: active && q.loading,
  }
}
function Status({ q, empty, children }: { q: State; empty?: string; children?: ReactNode }) {
  if (q.error)
    return (
      <div className="pl-status" role="status">
        {q.error}{' '}
        {q.canRetry && (
          <button className="btn" onClick={q.reload}>
            重试
          </button>
        )}
      </div>
    )
  if (q.loading) return <p className="muted">正在读取已保存的记录…</p>
  if (empty) return <p className="muted">{empty}</p>
  return <div style={{ display:'contents' }} inert={q.preview}>{children}</div>
}
function useClock() {
  const [now, set] = useState(Date.now)
  useEffect(() => {
    const id = window.setInterval(() => set(Date.now()), 30000)
    return () => window.clearInterval(id)
  }, [])
  return now
}
const schedulePath = 'schedule/snapshot'
function useSchedule(h: LiveHost, enabled = true) {
  const q = useSchool<Snapshot>(h, schedulePath, enabled)
  const weeks = parseWeeks(q.data)
  return { ...q, weeks, current: weeks.find((w) => w.dates.includes(today())) }
}
function useExams(h: LiveHost, enabled = true) {
  const q = useSchool<SchoolRecord[]>(h, 'exams', enabled)
  return { ...q, exams: parseExams(q.data || []) }
}
function SchoolLinks({ host: s, slot: x }: { host: LiveHost; slot: Slot }) {
  return (
    <div className="pl-line">
      <button className="btn" onClick={() => s.go('资料库', '课程资料', x.title)}>
        课件与课堂笔记
      </button>
      {x.date && (
        <button className="btn" onClick={() => s.go('学习规划', '日历', x.id)}>
          定位到日历
        </button>
      )}
      <button className="btn primary" onClick={() => s.task('复习' + x.title, x.title)}>
        添加复习待办
      </button>
    </div>
  )
}
export function LiveAgenda({ host: h }: { host: LiveHost }) {
  const {hidden} = useHomePlan()
  const lessons = !hidden.includes('今日课表'),
    exams = !hidden.includes('考试倒计时')
  const sq = useSchedule(h, lessons)
  const eq = useExams(h, exams)
  const now = useClock()
  const list = sq.current?.lessons.filter((s) => s.date === today()) || []
  const upcoming = eq.exams.find((s) => s.endAt > now)
  return (
    <>
      {lessons && (
        <HomeTile name="今日课表"><section>
          <button className="side-title" onClick={() => h.go('教务', '课程表')}>
            今日课表
            <ChevronRight />
          </button>
          {!h.verified ? (
            <button className="btn" onClick={() => h.go('个人设置', '账号与身份')}>
              查看教务身份
            </button>
          ) : (
            <Status q={sq} empty={!sq.current ? '尚未核实本周课表' : !list.length ? '今日无课' : ''}>
              {list.map((s, i) => (
                <button className="course-row" key={s.id} onClick={() => h.go('教务', '课程表', s.id)}>
                  <div>
                    {s.period}
                    <small>节</small>
                  </div>
                  <i className={i % 2 ? 'blue' : 'green'} />
                  <div>
                    {s.title}
                    <small>
                      <MapPin size={13} />
                      {s.room || '地点待定'}
                    </small>
                  </div>
                </button>
              ))}
            </Status>
          )}
          {h.verified && h.schoolRefresh && (
            <p className="school-update" role="status">
              <Info aria-hidden="true" />
              <span>
                {h.schoolRefresh}
                {sq.current ? ' · 显示服务器记录' : ''}
              </span>
            </p>
          )}
        </section></HomeTile>
      )}
      {exams && h.verified && (
        <HomeTile name="考试倒计时"><section>
          <button className="side-title" onClick={() => h.go('教务', '考试安排')}>
            考试倒计时
            <ChevronRight />
          </button>
          <Status
            q={eq}
            empty={
              !upcoming ? (eq.exams.some((s) => !s.startAt) ? '有考试时间待定' : '尚无已核实的待考记录') : ''
            }
          >
            {upcoming && (
              <button className="exam-row" onClick={() => h.go('教务', '考试安排', upcoming.id)}>
                <div>
                  {upcoming.title}
                  <small>
                    {upcoming.date} {upcoming.time}
                  </small>
                </div>
                <span>{countdown(upcoming, now)}</span>
              </button>
            )}
          </Status>
        </section></HomeTile>
      )}
    </>
  )
}

export function useAcademicSearch(h: LiveHost): LinkItem[] {
  const [personal] = useLocal<Slot[]>('events', [])
  const { weeks } = useSchedule(h)
  const { exams } = useExams(h)
  return [
    ...weeks.flatMap((w) =>
      w.lessons.map((s) => ({
        page: '教务',
        sub: '课程表',
        title: s.title,
        id: s.id,
        detail: [weekTitle(w), s.period + ' 节', s.room, s.teacher].join(' '),
      }))
    ),
    ...exams.map((e) => ({
      page: '教务',
      sub: '考试安排',
      title: e.title + ' · 考试',
      id: e.id,
      detail: [e.date || '时间待定', e.time, e.room].join(' '),
    })),
    ...personal.map((s) => ({
      page: '学习规划',
      sub: '日历',
      title: s.title,
      id: s.id,
      detail: [s.date, s.time].join(' '),
    })),
  ]
}
export function LiveCalendarData({
  host: h,
  children,
}: {
  host: LiveHost
  children: (slots: Slot[]) => ReactNode
}) {
  const sq = useSchedule(h)
  const eq = useExams(h)
  const lessons = sq.weeks.flatMap((w) => w.lessons).filter((s) => s.date)
  const fixed = [...lessons, ...eq.exams.filter((s) => s.date)]
  return (
    <>
      <p className="muted pl-status">
        {!h.online
          ? '离线，仅显示个人事项'
          : !h.verified
            ? h.identityState || '未核验教务身份，仅显示个人事项'
            : sq.loading || eq.loading
              ? '正在核实课程与考试…'
              : [
                  sq.error ||
                    (!sq.weeks.length
                      ? '暂无周课表'
                      : sq.weeks.some((w) => !w.dates.length)
                        ? '日期待核实的课程请在周课表查看'
                        : ''),
                  eq.error || (!eq.exams.length ? '暂无考试快照' : ''),
                  lessons.length ? '课程按节次展示，排程请自行核对上课时间' : '',
                ]
                  .filter(Boolean)
                  .join(' · ')}
      </p>
      {children(fixed)}
    </>
  )
}
function Schedule({ host: h }: { host: LiveHost }) {
  const q = useSchedule(h)
  const [week, choose] = useState(0)
  const [id, select] = useState(h.id)
  const requested = q.weeks.find((w) => w.lessons.some((s) => s.id === id))
  const w = requested || q.weeks.find((x) => x.number === week) || q.current || q.weeks[0]
  const item = w?.lessons.find((x) => x.id === id)
  function setWeek(n: number) {
    choose(n)
    select('')
  }
  return (
    <Status q={q} empty={!w ? '尚未取得有效周课表，暂时无法判断是否有课。' : ''}>
      {w && (
        <>
          <div className="pl-bar">
            <div className="pl-line">
              <b>{w.term}</b>
              <select aria-label="教学周" value={w.number} onChange={(e) => setWeek(+e.target.value)}>
                {q.weeks.map((x) => (
                  <option key={x.number} value={x.number}>
                    {weekTitle(x)}
                  </option>
                ))}
              </select>
              <button className="btn" disabled={!q.current} onClick={() => setWeek(q.current!.number)}>
                本周
              </button>
            </div>
            <small>最近核实 {stamp(w.checked)}</small>
          </div>
          {!q.current && <p className="pl-status muted">未找到本周记录，正在查看第 {w.number} 周。</p>}
          {item && (
            <section className="card">
              <button className="pl-close" aria-label="关闭课程详情" onClick={() => setWeek(w.number)}>
                <X />
              </button>
              <h3>{item.title}</h3>
              <p className="pl-status">
                {item.date} 周{weekDays[item.weekday]} · 第 {item.period} 节　{item.teacher}　
                {item.room || '地点待定'}
              </p>
              <SchoolLinks host={h} slot={item} />
            </section>
          )}
          <div className="ac-week">
            <b>节次</b>
            {weekDays.map((d, i) => (
              <b className={w.dates[i] === today() ? 'active' : ''} key={d}>
                周{d}
                <small>{w.dates[i]?.slice(5)}</small>
              </b>
            ))}
            {periods.flatMap((p) => [
              <b key={p}>{p}</b>,
              ...weekDays.map((d, i) => (
                <div key={p + d} className={w.dates[i] === today() ? 'active' : ''}>
                  {w.lessons
                    .filter((x) => x.weekday === i && x.period === p)
                    .map((s) => (
                      <button
                        className={'pl-block kind0' + (s.id === id ? ' ac-picked' : '')}
                        onClick={() => select(s.id)}
                        key={s.id}
                      >
                        <strong>{s.title}</strong>
                        <small>{s.room || '地点待定'}</small>
                        <small>{s.teacher}</small>
                      </button>
                    ))}
                </div>
              )),
            ])}
          </div>
          {!w.lessons.length && <p className="muted">本周无课程记录</p>}
        </>
      )}
    </Status>
  )
}
function Exams({ host: h, items }: { host: LiveHost; items: Exam[] }) {
  const now = useClock()
  const groups = ['待考试', '时间待定', '已结束']
  const group = (x: Exam) => (!x.startAt ? 1 : x.endAt <= now ? 2 : 0)
  const target = items.find((x) => x.id === h.id)
  const [tab, set] = useState(target ? group(target) : 0)
  const visible = items.filter((x) => group(x) === tab)
  if (tab === 2) visible.reverse()
  visible.sort((a, b) => Number(b.id === h.id) - Number(a.id === h.id))
  return (
    <>
      <div className="pl-bar">
        <div className="pl-view">
          {groups.map((k, i) => (
            <button className={i === tab ? 'on' : ''} key={k} onClick={() => set(i)}>
              {k} {items.filter((s) => group(s) === i).length}
            </button>
          ))}
        </div>
      </div>
      {!visible.length && <p className="muted">本组暂无考试</p>}
      {visible.map((s) => (
        <section className="card" key={s.id}>
          <div className="pl-bar">
            <h3>
              {s.title} <small>{s.type}</small>
            </h3>
            <b>{countdown(s, now)}</b>
          </div>
          <p className="pl-status">
            {s.startAt ? s.date + ' ' + s.time + ' – ' + s.end : s.raw || '时间待定'}　{s.room || '考场待定'}{' '}
            · 座位 {s.seat || '待定'}
          </p>
          <SchoolLinks host={h} slot={s} />
        </section>
      ))}
    </>
  )
}
function Scores({ data, hidden }: { data: SchoolRecord[]; hidden: boolean }) {
  const courses = data.filter((s) => s.data.course).sort((a, b) => termScore(b.scope) - termScore(a.scope))
  const terms = [...new Set(courses.map((s) => s.scope))]
  const [term, setTerm] = useState(terms[0] || '')
  const [query, setQuery] = useState('')
  const [exams, setExams] = useState(false)
  const visible = courses.filter((s) => {
    const c = obj(s.data.course)
    return (
      (!term || term === s.scope) &&
      text(c.课程名称).toLowerCase().includes(query.toLowerCase().trim()) &&
      (!exams || c.是否考试课 === '是')
    )
  })
  return (
    <>
      <div className="pl-bar">
        <select value={term} aria-label="学期" onChange={(e) => setTerm(e.target.value)}>
          <option value="">全部学期</option>
          {terms.map((k) => (
            <option key={k}>{k}</option>
          ))}
        </select>
        <input
          type="search"
          value={query}
          placeholder="搜索课程"
          onChange={(e) => setQuery(e.target.value)}
        />
        <label>
          <input type="checkbox" checked={exams} onChange={(e) => setExams(e.target.checked)} />
          仅看考试课
        </label>
        <small>{visible.length} 条</small>
      </div>
      {visible.length ? (
        <div className="ac-table">
          <table>
            <thead>
              <tr>
                <th>学期</th>
                <th>课程</th>
                <th>类型</th>
                <th>考试课</th>
                <th>学分</th>
                <th>成绩</th>
              </tr>
            </thead>
            <tbody>
              {visible.map((s, i) => {
                const c = obj(s.data.course)
                return (
                  <tr key={i}>
                    <td>{s.scope}</td>
                    <td>{text(c.课程名称)}</td>
                    <td>
                      {[
                        text(s.data.kind).replace(/成绩查询$/, ''),
                        text(c.补考重修标记),
                        text(c.学生成绩类别),
                      ]
                        .filter(Boolean)
                        .join(' · ')}
                    </td>
                    <td>{text(c.是否考试课) || '未知'}</td>
                    <td>{text(c.学分) || '—'}</td>
                    <td>
                      <b>{hidden ? '•••' : text(c.最终成绩) || text(c.成绩) || text(c.总成绩) || '待公布'}</b>
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      ) : (
        <p>暂无匹配课程</p>
      )}
    </>
  )
}
function rank(d: RecordData) {
  if (!Array.isArray(d.rank)) return '未提供'
  const [a, b] = d.rank
  return Number.isInteger(a) && Number.isInteger(b) && a > 0 && a <= b ? a + ' / ' + b : '未提供'
}
function Fields({ fields, row }: { fields: string[]; row: RecordData }) {
  return (
    <>
      {fields.map(
        (k) =>
          text(row[k]) && (
            <div className="pl-row" key={k}>
              <span>{k.replace('|', ' / ')}</span>
              <strong>{text(row[k])}</strong>
            </div>
          )
      )}
    </>
  )
}
function Gpa({ data, hidden }: { data: SchoolRecord[]; hidden: boolean }) {
  const options = { cumulative: '累计', semester: '分学期', year: '分学年', courses: '课程明细' }
  const [pick, set] = useState('cumulative')
  const order = (d: RecordData) => termScore(text(d.from) || text(d.term))
  const list = data
    .filter((s) => s.scope === pick)
    .map((s) => s.data)
    .sort((a, b) => order(b) - order(a))
  return (
    <>
      <div className="pl-bar">
        <div className="pl-view">
          {Object.entries(options).map(([k, label]) => (
            <button className={pick === k ? 'on' : ''} key={k} onClick={() => set(k)}>
              {label}
            </button>
          ))}
        </div>
      </div>
      {!list.length && <p>暂无该范围的记录</p>}
      {list.map((d, i) => {
        const avg = text(d.average_text) || text(d.average)
        if (pick === 'courses')
          return (
            <section className="card" key={i}>
              <div className="pl-bar">
                <b>{text(d.name)}</b>
                <strong>{hidden ? '•••' : text(d.score) || '未提供'}</strong>
              </div>
              <small>
                {text(d.term)} · {text(d.nature)}　学分 {text(d.credits) || '—'}　学分绩{' '}
                {hidden ? '•••' : text(d.points) || '—'}
              </small>
            </section>
          )
        return (
          <section className="card" key={i}>
            <div className="pl-bar">
              <b>{[...new Set([text(d.from), text(d.to)].filter(Boolean))].join(' – ') || '累计学分绩'}</b>
              <span>专业排名 {hidden ? '•••' : rank(d)}</span>
              <strong>{hidden ? '•••' : avg || '未提供'}</strong>
            </div>
            {pick === 'semester' && !hidden && avg && Number.isFinite(+avg) && (
              <meter min={0} max={100} value={+avg} aria-label="平均学分绩" />
            )}
            {!hidden && (
              <Fields
                fields={['考试课学分绩之和', '考试课学分数之和', '考查课未通过学分', '计算学期数']}
                row={{
                  考试课学分绩之和: d.exam_points,
                  考试课学分数之和: d.exam_credits,
                  考查课未通过学分: d.failed_non_exam_credits,
                  计算学期数: d.calculated_terms,
                }}
              />
            )}
            {d.totalsScopeVerified === false && <small>合计项统计范围待核实。</small>}
          </section>
        )
      })}
    </>
  )
}

const progressGroups = { counts: '门数', credits: '学分', categories: '学分类别', modules: '课程模块' }
function Progress({ report }: { report: RecordData }) {
  const [key, set] = useState('counts')
  const list = rows(report[key])
  return (
    <>
      <div className="pl-bar">
        <div className="pl-view">
          {Object.entries(progressGroups).map(([k, label]) => (
            <button className={k === key ? 'on' : ''} key={k} onClick={() => set(k)}>
              {label}
            </button>
          ))}
        </div>
      </div>
      <p className="muted pl-status">仅供参考，毕业认定以学校审核为准。</p>
      {!list.length && <p>暂无该项记录</p>}
      {list.map((r, i) => (
        <section key={i} className="card">
          <Fields
            fields={[
              '学分类别',
              '模块名称',
              '是否必修',
              '要求门数',
              '已完成门数',
              '未完成门数',
              '要求学分',
              '已完成学分',
              '未完成学分',
              '已完成门数|要求门数',
              '已完成学分|要求学分',
              '已完成模块数|要求模块数',
              '模块是否通过',
            ]}
            row={r}
          />
        </section>
      ))}
    </>
  )
}
function Records({ host: h, section }: { host: LiveHost; section: string }) {
  const q = useSchool<SchoolRecord[]>(h, section)
  const data = q.data || []
  const [hidden, hide] = useLocal('grade-hidden', false)
  return (
    <Status q={q} empty={!data.length ? '暂未获取到完整记录。请在同步管理中查看已有任务的状态。' : ''}>
      <div className="pl-bar">
        <small>最近核实 {stamp(latest(data))}</small>
        {['scores', 'gpa', 'cet'].includes(section) && (
          <button className="btn" onClick={() => hide(!hidden)}>
            {hidden ? <Eye /> : <EyeOff />}
            {hidden ? '显示成绩与排名' : '隐藏成绩与排名'}
          </button>
        )}
      </div>
      {section === 'scores' && <Scores data={data} hidden={hidden} />}
      {section === 'gpa' && <Gpa data={data} hidden={hidden} />}
      {section === 'profile' && (
        <section className="card">
          <small>仅供本人查看</small>
          <Fields
            fields={['姓名', '学号', '性别', '学院', '专业', '班级', '年级', '学校', '校区']}
            row={data[0]?.data || {}}
          />
        </section>
      )}
      {section === 'exams' && <Exams key={h.id} host={h} items={parseExams(data)} />}
      {section === 'progress' && <Progress report={data[0]?.data || {}} />}
      {section === 'cet' &&
        data.map((s) => (
          <section key={s.key} className="card">
            <div className="pl-bar">
              <b>{text(s.data.level)}</b>
              {text(s.data.date)}
              <h3>{hidden ? '•••' : text(s.data.score) || '未公布'}</h3>
            </div>
          </section>
        ))}
      {section === 'innovation' &&
        data.map((s, i) => (
          <section key={i} className="card">
            <h3>{text(s.data.category) || '创新学分'}</h3>
            <Fields
              fields={[
                '课程名称',
                '讲座名称',
                '项目名称',
                '竞赛名称',
                '公司名称',
                '论文名称',
                '专利名称',
                '学分',
                '学年学期',
                '年度',
                '类别',
                '类别名称',
                '项目类型',
                '成立时间',
                '发表时间',
                '出版年份',
                '发表年份',
                '结题状态',
                '审核状态',
              ]}
              row={obj(s.data.detail)}
            />
          </section>
        ))}
    </Status>
  )
}

function RoomTable({ result, weeks }: { result: Rooms; weeks: Week[] }) {
  const current = weeks.find((w) => w.dates.includes(today()))
  const numbers = [...new Set(result.rooms.map((r) => r.week))].sort((a, b) => a - b)
  const [week, select] = useState<number>()
  const n = week ?? (current && numbers.includes(current.number) ? current.number : numbers[0])
  const dates = weeks.find((w) => w.number === n)?.dates || []
  const [index, set] = useState<number>()
  const weekday = index ?? Math.max(0, dates.indexOf(today()))
  const [building, choose] = useState('')
  const [filter, setFilter] = useState('')
  const [floor, changeFloor] = useState('')
  const [selected, highlight] = useState<number[]>([])
  const [detail, open] = useState('')
  const query = filter.trim().toUpperCase()
  const options = result.rooms.filter((r) => r.week === n)
  const buildings = [...new Set(options.map((r) => r.building))]
  const active = buildings.includes(building) ? building : buildings[0]
  const floorOf = (r: string) =>
    r.match(/([一二三四五六七八九1-9])楼/)?.[1] || r.match(/(?:^|\D)([1-9])\d\d(?!\d)/)?.[1]
  const floors = [
    ...new Set(
      options
        .filter((r) => r.building === active)
        .map((r) => floorOf(r.room))
        .filter((s): s is string => !!s)
    ),
  ].sort()
  const filtered = options.filter((r) => {
    const short = r.room.replace(/^([A-Z])楼[-－ ]*/, '$1')
    if (
      query
        ? ![r.room, short, r.building].some((name) => name.toUpperCase().includes(query))
        : r.building !== active || (floor && floorOf(r.room) !== floor)
    )
      return false
    const hours = roomSlots(r, weekday)
    return !selected.length || selected.every((c) => hours?.includes(c))
  })
  const visible = filtered.find((r) => r.building + '-' + r.room === detail)
  function range(n: number) {
    if (selected.length !== 1) highlight([n])
    else if (selected[0] === n) highlight([])
    else
      highlight(
        periods.map((_, i) => i).filter((i) => i >= Math.min(selected[0], n) && i <= Math.max(selected[0], n))
      )
  }
  function cells(hours: number[] | null) {
    return periods.map((p, i) => (
      <td key={p}>
        {!hours ? '—' : hours.includes(i) ? <b className="pl-free">✓ 空闲</b> : <small>占用</small>}
      </td>
    ))
  }
  return (
    <>
      <div className="pl-bar">
        <b>{result.term}</b>
        <small>核实于 {stamp(result.checked_at)} · 请以现场临时占用为准</small>
      </div>
      <div className="pl-bar">
        <div className="pl-line">
          <select
            aria-label="周次"
            value={n}
            onChange={(e) => {
              select(+e.target.value)
              set(undefined)
              changeFloor('')
              open('')
            }}
          >
            {numbers.map((i) => {
              const w = weeks.find((w) => w.number === i)
              return (
                <option key={i} value={i}>
                  {w ? weekTitle(w) : '第' + i + '周 · 日期待核实'}
                </option>
              )
            })}
          </select>
          <select aria-label="星期" value={weekday} onChange={(e) => set(+e.target.value)}>
            {weekDays.map((d, i) => (
              <option value={i} key={d}>
                周{d} {dates[i]}
              </option>
            ))}
          </select>
          <select
            aria-label="楼号"
            disabled={!!query}
            value={active}
            onChange={(e) => {
              choose(e.target.value)
              changeFloor('')
            }}
          >
            {buildings.map((b) => (
              <option key={b}>{b}</option>
            ))}
          </select>
          <select
            aria-label="楼层"
            disabled={!!query}
            value={floor}
            onChange={(e) => changeFloor(e.target.value)}
          >
            <option value="">所有楼层</option>
            {floors.map((f) => (
              <option key={f} value={f}>
                {f}楼
              </option>
            ))}
          </select>
          <input
            type="search"
            value={filter}
            placeholder="跨楼搜索教室"
            onChange={(e) => setFilter(e.target.value)}
          />
        </div>
      </div>
      <div className="pl-bar">
        <small>点击起止节次筛选连续空闲，短线表示数据不完整。</small>
        <button className="btn" onClick={() => highlight([])}>
          清除时段
        </button>
      </div>
      {visible && (
        <section className="card">
          <button className="pl-close" aria-label="关闭教室详情" onClick={() => open('')}>
            <X />
          </button>
          <h3>
            {visible.room} · 第 {n} 周
          </h3>
          <div className="ac-table">
            <table>
              <thead>
                <tr>
                  <th>星期</th>
                  {periods.map((p) => (
                    <th key={p}>{p} 节</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {weekDays.map((d, i) => (
                  <tr key={d}>
                    <td>周{d}</td>
                    {cells(roomSlots(visible, i))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {visible.ambiguous && <small>校方记录存在同名教室，请核对教学楼与原名。</small>}
        </section>
      )}
      <div className="ac-table">
        <table>
          <thead>
            <tr>
              <th>教室</th>
              {periods.map((p, i) => (
                <th key={p}>
                  <button
                    className={'btn ' + (selected.includes(i) ? 'primary' : '')}
                    onClick={() => range(i)}
                  >
                    {p} 节
                  </button>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {filtered.map((r, i) => (
              <tr key={i}>
                <td>
                  <button className="pl-free" onClick={() => open(r.building + '-' + r.room)}>
                    {r.room}
                    {r.ambiguous ? ' *' : ''}
                  </button>
                </td>
                {cells(roomSlots(r, weekday))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {!filtered.length && <p className="muted">没有符合条件的已知空闲教室。</p>}
    </>
  )
}
function RoomsPage({ host: h }: { host: LiveHost }) {
  const q = useSchool<Rooms | null>(h, 'rooms')
  const schedule = useSchedule(h)
  const weeks = schedule.weeks
  return (
    <Status
      q={q}
      empty={
        !q.data?.rooms?.length
          ? '尚未获取空教室数据，请等待专用账号采集。'
          : weeks.length && weeks[0].term !== q.data.term
            ? '空教室快照属于其他学期，请等待本学期更新。'
            : ''
      }
    >
      {schedule.error && <small>周表未能核实，仅按教学周显示。</small>}
      {q.data && <RoomTable result={q.data} weeks={weeks} />}
    </Status>
  )
}
const states = {
  queued: '等待同步',
  running: '同步中',
  verification: '需本人验证',
  partial: '部分完成',
  done: '已完成',
  cancelled: '已取消',
  failed: '未能更新',
}
type Job = {
  id: number
  section: keyof typeof labels
  reason?: string
  state: keyof typeof states
  updatedAt: string
}
function Jobs({ host: h }: { host: LiveHost }) {
  const q = useSchool<Job[]>(h, 'jobs')
  return (
    <>
      <div className="pl-bar">
        <span>只读已保存的同步状态，不会向学校发起查询。</span>
        <button className="btn" onClick={q.reload} disabled={!h.online || q.loading}>
          重新读取列表
        </button>
      </div>
      <Status q={q} empty={!q.data?.length ? '暂无已记录的同步任务' : ''}>
        <div className="card">
          {q.data?.map((j) => (
            <div className="pl-row" key={j.id}>
              <b>{labels[j.section] || '其他栏目'}</b>
              <small>{stamp(j.updatedAt)}</small>
              <span>{j.reason === 'term_not_open' ? '部分学期未开放' : states[j.state] || '状态待核实'}</span>
            </div>
          ))}
        </div>
      </Status>
    </>
  )
}
export function Academic({ host: h, sub }: { host: LiveHost; sub: string }) {
  if (sub === '课程表')
    return (
      <>
        {h.verified && h.schoolRefresh && (
          <p className="school-update" role="status">
            <Info aria-hidden="true" />
            {h.schoolRefresh}
          </p>
        )}
        <Schedule key={h.id} host={h} />
      </>
    )
  if (sub === '空闲教室') return <RoomsPage host={h} />
  if (sub === '同步管理') return <Jobs host={h} />
  if (sub === '教务个人数据') {
    const current = Object.keys(labels).includes(h.id) ? h.id : 'profile'
    return (
      <>
        <div className="pl-bar">
          <div className="pl-view">
            {Object.entries(labels).map(([k, label]) => (
              <button
                className={current === k ? 'on' : ''}
                key={k}
                onClick={() =>
                  ['schedule', 'exams', 'gpa', 'scores'].includes(k)
                    ? h.go('教务', label)
                    : h.go('教务', sub, k)
                }
              >
                {label}
              </button>
            ))}
          </div>
        </div>
        {current === 'schedule' ? (
          <Schedule host={h} />
        ) : (
          <Records host={h} section={current} key={current} />
        )}
      </>
    )
  }
  return <Records host={h} section={sub === '成绩' ? 'scores' : sub === '考试安排' ? 'exams' : 'gpa'} />
}
