import { nextTasks } from './taskRules'
import { completeTasks } from './TaskBoard'
import { isLive } from './shared'
import { type LiveHost } from './client'
import { LiveAgenda } from './Planner'
import { LiveDigest } from './LiveCampus'
import { ExperienceDigest } from './LiveLife'
import { useState } from 'react'
import { HomeTile, personal, useHomePlan } from './HomePlacement'
import {
  ArrowDown,
  ArrowUp,
  ChevronRight,
  SlidersHorizontal,
  Megaphone,
  GraduationCap,
  BriefcaseBusiness,
  Globe2,
  Newspaper,
  MessagesSquare,
  Plus,
  MapPin,
  BookOpen,
  LayoutGrid,
  School,
  Check,
  Timer,
} from 'lucide-react'
import { articles } from './Campus'
import { experiences } from './Life'
import { type Host, type LinkItem, day, useLocal, openLink } from './shared'
import { Coast } from './Coast'
import { HomeEvents } from './HomeEvents'
const sections = [
  ['通知公告', Megaphone, 'green'],
  ['学术讲座', GraduationCap, 'blue'],
  ['校招信息', BriefcaseBusiness, 'amber'],
  ['留学咨询', Globe2, 'purple'],
  ['AI 日报', Newspaper, 'blue'],
  ['经验分享与求助', MessagesSquare, 'green'],
] as const
export const names = sections.map((x) => x[0] as string)
const shortcuts = [
  ['教务', '空闲教室', School],
  ['学习规划', '番茄专注', Timer],
  ['资料库', '全部资料', BookOpen],
  ['学习规划', '学习统计', LayoutGrid],
] as const
export function allowed(h: Host, x: LinkItem) {
  if (isLive && x.page === '校园生活') return h.online
  return x.page === '校园生活' || (x.page === '校园' && x.sub !== 'AI 日报' && x.sub !== '校园知识库')
    ? h.online && h.verified
    : x.page !== '教务' || h.verified || x.sub === '教务个人数据'
}
export function Home({ host: h, customize, inlineEvents }: { host: Host; customize: () => void; inlineEvents:boolean }) {
  const {order,hidden:off} = useHomePlan()
  const [read] = useLocal<string[]>('read', [])
  const [daily] = useLocal('daily-subscribed', false)
  const [finished] = useLocal('daily-finished', '')
  const date = new Date()
  const hr = date.getHours()
  const greeting = hr < 6 ? '夜深了' : hr < 11 ? '早上好' : hr < 14 ? '中午好' : hr < 18 ? '下午好' : '晚上好'
  return (
    <div className="page home" hidden={h.page !== '首页'}>
      <div className="welcome">
        <Coast />
        <div>
          <h1>
            {greeting}，{isLive ? (h as LiveHost).username : h.account === '1' ? '林同学' : '陈同学'}
          </h1>
          <span>
            {date.toLocaleDateString('zh-CN', { month: 'long', day: 'numeric' })}　
            {date.toLocaleDateString('zh-CN', { weekday: 'long' })}
          </span>
          <i />
          哈尔滨工业大学（威海）
        </div>
      </div>
      {inlineEvents && h.page === '首页' && (
        <div className="home-personal">
          {isLive && <LiveAgenda host={h as LiveHost} />}
          <HomeEvents host={h} show={!off.includes('重要事情')}/>
          <TaskTile host={h} inline />
        </div>
      )}
      <div className="home-title">
        <h2>校园速览</h2>
        <button className="ghost" onClick={customize}>
          <SlidersHorizontal size={15} />
          自定义
        </button>
      </div>
      {h.identityState ? (
        <p className="live-status" role="status">
          {h.identityState}
          {h.online && (
            <button className="ghost" onClick={() => h.go('个人设置', '数据同步')}>
              连接状态
            </button>
          )}
        </p>
      ) : (
        (!h.verified || !h.online) && <Notice h={h} />
      )}
      <div className="feed-grid">
        {order
          .filter((name) => !off.includes(name) && !(name === 'AI 日报' && daily && finished === day()))
          .map((name) => {
            const section = sections.find((x) => x[0] === name)!
            const Icon = section[1]
            const life = name === '经验分享与求助',
              page = life ? '校园生活' : '校园'
            const list = isLive ? [] : life ? experiences : articles.filter((a) => a.sub === name)
            if (!allowed(h, { page, sub: name, title: '' })) return null
            return (
              <HomeTile key={name} name={name}><section className="card digest">
                <div className="digest-heading">
                  <span className={'tone ' + section[2]}>
                    <Icon size={18} />
                  </span>
                  <h3>{life ? '校园生活' : name}</h3>
                  <button onClick={() => h.go(page, name)}>
                    更多
                    <ChevronRight size={14} />
                  </button>
                </div>
                {isLive &&
                  (life ? (
                    <ExperienceDigest host={h as LiveHost} />
                  ) : (
                    <LiveDigest host={h as LiveHost} name={name} />
                  ))}
                {list.slice(0, 5).map((x, i) => (
                  <button
                    className={'headline' + (read.includes(x.id!) ? ' seen' : '')}
                    key={x.id}
                    onClick={() => openLink(h, x)}
                    title={x.title}
                  >
                    <i />
                    <span>{x.title}</span>
                    <time>
                      {life ? x.detail : name === 'AI 日报' ? '今日' : day(-i).slice(5).replace('-', '/')}
                    </time>
                  </button>
                ))}
              </section></HomeTile>
            )
          })}
      </div>
      {off.filter((x) => names.includes(x)).length === names.length && (
        <button className="btn" onClick={customize}>
          添加首页栏目
        </button>
      )}
    </div>
  )
}
export function Notice({ h }: { h: Host }) {
  return (
    <section className="card identity">
      <School />
      <div>
        <strong>{!h.online ? '离线中，校园内容暂不可用' : '请先核验本校学生身份'}</strong>
        <p>
          {!h.online
            ? '重新联网后可查看受限内容。已保存的任务和学习资料仍可使用。'
            : '校园资讯与校招需要已核验的本校身份。可先使用个人规划、资料库和日报。'}
        </p>
        <button
          className="btn primary"
          onClick={() => h.go('个人设置', h.online ? '账号与身份' : '数据同步')}
        >
          {h.online ? (isLive ? '查看账号与身份' : '关联教务身份') : '查看连接状态'}
        </button>
        <button className="btn" onClick={() => h.go('校园', '校园知识库')}>
          校园知识库
        </button>
      </div>
    </section>
  )
}
export function Customize({ close }: { close: () => void }) {
  const [order, setOrder] = useLocal('order', names),
    [off, setOff] = useLocal<string[]>('hidden', [])
  const [, setSide] = useLocal('home-side',personal)
  const [, resize] = useLocal<string[]>('home-resized',[])
  const [reset, setReset] = useState(false)
  const [items, reorder] = useState(order),
    [hidden, toggle] = useState(off)
  const move = (i: number, n: number) => {
    const a = items.slice()
    a.splice(i + n, 0, ...a.splice(i, 1))
    reorder(a)
  }
  return (
    <>
      <h2>自定义首页</h2>
      <p className="muted">长按首页卡片可拖动、调整大小或移除。也可在这里勾选栏目。</p>
      {[...items, ...personal].map((x, i) => (
        <div key={x}>
          {i === items.length && <h3>个人安排</h3>}
          <div className="setting-row">
            <label>
              <input
                type="checkbox"
                checked={!hidden.includes(x)}
                onChange={() => toggle(hidden.includes(x) ? hidden.filter((k) => k !== x) : [...hidden, x])}
              />
              {x}
            </label>
            {i < items.length && (
              <span>
                <button disabled={!i} title="上移" onClick={() => move(i, -1)}>
                  <ArrowUp size={16} />
                </button>
                <button disabled={i === items.length - 1} title="下移" onClick={() => move(i, 1)}>
                  <ArrowDown size={16} />
                </button>
              </span>
            )}
          </div>
        </div>
      ))}
      <footer>
        <button
          className="btn"
          onClick={() => {
            setReset(true)
            reorder(names)
            toggle([])
          }}
        >
          恢复默认
        </button>
        <button
          className="btn primary"
          onClick={() => {
            if (reset) {
              setSide(personal)
              resize([])
            }
            setOrder(items)
            setOff(hidden)
            close()
          }}
        >
          保存
        </button>
      </footer>
    </>
  )
}
function TaskTile({ host: h, inline = false }: { host: Host; inline?: boolean }) {
  const { resized } = useHomePlan()
  const limit = resized.includes('今日待办') ? 1 : 3
  const today = nextTasks(h.tasks)
  return (
    <HomeTile name="今日待办"><section className={inline ? 'card' : undefined}>
      <div className="side-title">
        <button onClick={() => h.go('学习规划', '待办清单')}>接下来</button>
        <small>
          {today.length} 项
        </small>
        <button title="添加待办" onClick={() => h.task('')}>
          <Plus />
        </button>
      </div>
      {today.slice(0, limit).map((t) => (
        <div
          className={'side-task' + (t.done ? ' completed' : '')}
          draggable={!t.done}
          onDragStart={(e) => e.dataTransfer.setData('text/plain', t.id)}
          key={t.id}
        >
          <button
            role="checkbox"
            aria-label={'完成' + t.title}
            aria-checked={t.done}
            onClick={() => completeTasks(h, [t])}
          >
            {t.done && <Check size={13} />}
          </button>
          <button onClick={() => h.go('学习规划', '待办清单', t.id)}>{t.title}</button>
          {t.deadline && <time>{t.deadline.slice(-5)}</time>}
        </div>
      ))}
      {(!today.length || today.length > limit) && (
        <button className="ghost" onClick={() => h.go('学习规划', '待办清单')}>
          {today.length ? '查看全部待办' : '暂无可做事项'}
        </button>
      )}
    </section></HomeTile>
  )
}

export function Agenda({ host: h }: { host: Host }) {
  const {hidden} = useHomePlan()
  const [events] = useLocal<{ id: string; date: string; title: string; time: string }[]>('events', [])
  const personal = events.filter((x) => x.date === day()).sort((a, b) => a.time.localeCompare(b.time))
  const show = (s: string) => !hidden.includes(s)
  return (
    <div className="agenda">
      {isLive ? (
        <LiveAgenda host={h as LiveHost} />
      ) : (
        show('今日课表') && (
          <HomeTile name="今日课表"><section>
            <button className="side-title" onClick={() => h.go('教务', '课程表')}>
              今日课表
              <ChevronRight />
            </button>
            {h.verified ? (
              [
                ['08:00', '09:45', '高等数学', 'A201'],
                ['10:00', '11:45', '大学物理', 'B302'],
              ].map(([start, end, name, room], i) => (
                <button key={name} className="course-row" onClick={() => h.go('教务', '课程表', name)}>
                  <div>
                    {start}
                    <small>{end}</small>
                  </div>
                  <i className={i ? 'blue' : 'green'} />
                  <div>
                    {name}
                    <small>
                      <MapPin size={13} />
                      {room}
                    </small>
                  </div>
                </button>
              ))
            ) : (
              <button className="btn" onClick={() => h.go('个人设置')}>
                关联教务身份
              </button>
            )}
          </section></HomeTile>
        )
      )}
      {personal.length > 0 && (
        <HomeTile name="个人日程"><section>
          <button className="side-title" onClick={() => h.go('学习规划', '日历')}>
            个人日程
            <ChevronRight />
          </button>
          {personal.map((x) => (
            <button key={x.id} className="link-line" onClick={() => h.go('学习规划', '日历', x.id)}>
              <small>{x.time}</small>
              <span>{x.title}</span>
            </button>
          ))}
        </section></HomeTile>
      )}
      <HomeEvents host={h} show={show('重要事情')}/>
      <TaskTile host={h} />
      {!isLive && show('考试倒计时') && h.verified && (
        <HomeTile name="考试倒计时"><section>
          <button className="side-title" onClick={() => h.go('教务', '考试安排')}>
            考试倒计时
            <ChevronRight />
          </button>
          <button className="exam-row" onClick={() => h.go('教务', '考试安排')}>
            <div>
              高等数学<small>{day(5).slice(5).replace('-', ' 月 ')} 日</small>
            </div>
            <span>
              <b>5</b> 天
            </span>
          </button>
        </section></HomeTile>
      )}
      {show('快捷入口') && (
        <HomeTile name="快捷入口"><section>
          <div className="side-title">快捷入口</div>
          <div className="quick">
            {shortcuts.map(([page, sub, Icon]) => (
              <button key={sub} onClick={() => h.go(page, sub)}>
                <Icon size={18} />
                {sub === '全部资料' ? '资料库' : sub}
              </button>
            ))}
          </div>
        </section></HomeTile>
      )}
    </div>
  )
}
