import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import {
  Bell,
  BellOff,
  BookOpen,
  Bookmark,
  Bot,
  Check,
  ChevronLeft,
  ChevronRight,
  CirclePlus,
  ExternalLink,
  ListChecks,
  Search,
  SlidersHorizontal,
  X,
} from 'lucide-react'
import { useLocal, type Host, type LinkItem, day } from './shared'
import './campus.css'

const news = ['通知公告', '学术讲座', '留学咨询', '信息公开']
const jobs = '校招信息'
const daily = 'AI 日报'
const wiki = '校园知识库'
const jobTypes = ['全部', '就业信息', '专场招聘', '实习信息', '创新创业']
const digestTypes = ['头条', '模型发布/更新', '行业动态', '论文研究', '技巧与观点', '快讯']
type Article = LinkItem & {
  id: string
  sub: string
  date: string
  unit: string
  body: string
  category: string
  degree?: string
  major?: string
  deadline?: string
}
type Row = [
  title: string,
  unit: string,
  body: string,
  column?: number,
  degree?: string,
  major?: string,
  expiresIn?: number,
]

// 仅供原型浏览，日期随演示日变化。条目标识不依赖日期，便于从收藏返回。
function section(sub: string, prefix: string, rows: Row[]): Article[] {
  return rows.map(([title, unit, body, column = 0, degree, major, expiresIn], i) => ({
    title,
    unit,
    body,
    sub,
    id: prefix + (i + 1),
    page: '校园',
    date: sub === daily ? day() : day(-i),
    category: sub === jobs ? jobTypes[column] : sub === daily ? digestTypes[column] : sub,
    degree,
    major,
    deadline: expiresIn === undefined ? undefined : day(expiresIn),
    detail: unit + ' · ' + body.replaceAll('\n', ' '),
  }))
}

export const articles = [
  ...section('通知公告', 'notice', [
    [
      '关于期末考试安排的通知',
      '教务处',
      '各位同学，期末考试安排已公布。请在「教务 → 考试安排」核对本人课程、考试时间、考场及座位信息。\n一、考前准备\n请提前 15 分钟到达考场，携带有效证件及课程允许使用的文具。高等数学（高数）考试不允许使用计算器。\n二、信息核对\n如发现考试时间冲突或课程遗漏，请在本周内联系所在学院教务办公室。考场如有变更，请以最新通知为准。',
    ],
    [
      '图书馆期末延长开放时间的通知',
      '图书馆',
      '从本周起，图书馆一至三层自习区延长开放至 23:00，借还书服务时间保持不变。\n请在离开座位时携带个人物品，及时释放不再使用的座位。',
    ],
    [
      '关于寒假留校学生登记工作的通知',
      '学生工作部',
      '有留校需求的同学，请填写留校起止日期、住宿地点和紧急联系人，提交给辅导员。\n已提交登记的同学如需调整时间，请在离校前更新信息。',
    ],
    [
      '大学生创新训练项目申报指南',
      '创新创业学院',
      '本期开放基础研究与工程实践两类项目，支持跨院系组队。每组可邀请一名校内教师担任导师。\n申请材料包括研究计划、预期成果和时间安排。',
    ],
    [
      '校园网核心设备维护及服务调整',
      '网络与信息中心',
      '周日凌晨 02:00 至 04:00 将开展校园网设备维护。部分区域可能出现短时断连。\n请提前保存云端文档，避开维护时段提交重要材料。',
    ],
    [
      '关于开通周末图书馆校车的通知',
      '后勤管理处',
      '每周末在生活区、图书馆和实验楼间试运行校车，首班 08:00，末班 21:30。\n试运行期间将根据乘车需求调整班次。',
    ],
    [
      '本科生课程反馈通道本周开放',
      '教务处',
      '本学期课程反馈现已开放。可从课程内容、作业负担和教学安排三个方面填写建议。',
    ],
  ]),
  ...section('学术讲座', 'talk', [
    [
      '人工智能时代的科学发现与创新',
      '计算机学院',
      '周三 14:00 · 图书馆报告厅\n从分子结构预测到海洋模拟，讲座将通过三个研究案例讨论模型如何生成可验证的科学假设。\n面向全校同学开放，现场预留 20 分钟交流。',
    ],
    [
      '从高等数学到现代密码学',
      '理学院',
      '周四 18:30 · A 楼 203\n通过同余、矩阵和向量空间的例子，介绍数学课程中的概念与日常信息保护的联系。',
    ],
    [
      '海洋机器人与深海探索前沿',
      '海洋工程学院',
      '周五 15:00 · 工程训练中心\n主讲团队将分享深海机器人在复杂海况下的通信与定位经验，现场展示水下观测影像。',
    ],
    [
      '星空下的物理学与宇宙演化',
      '理学院',
      '周五 19:00 · 大学生活动中心\n从一张星光光谱出发，了解如何测量恒星成分、距离与年龄。',
    ],
    [
      '开源社区中的工程协作实践',
      '软件学院',
      '周六 10:00 · B 楼 301\n以开源项目的真实开发流程为例，讲解如何阅读问题记录、提交修改和参与代码审查。',
    ],
    [
      '工程师如何讲好一个设计故事',
      '设计学院',
      '周六 14:00 · 设计工坊\n欢迎携带一页项目简介参与现场交流，学习如何用图表、模型和演示说明设计价值。',
    ],
  ]),
  ...section(jobs, 'job', [
    [
      '海岚科技春季校园招聘正式启动',
      '海岚科技',
      '开放后端开发、前端开发和算法工程师岗位，工作地点为青岛、杭州。\n请准备一页简历和一份能体现个人贡献的项目说明。',
      1,
      '本科、硕士',
      '计算机、软件工程',
      15,
    ],
    [
      '蓝屿智能装备研发专场宣讲会',
      '蓝屿智能',
      '周五 15:00 · 大学生活动中心\n研发团队将介绍机械设计、控制工程岗及入职培训计划。现场可与技术负责人交流。',
      2,
      '本科、硕士',
      '机械、自动化',
      3,
    ],
    [
      '远帆数据开放寒假实习生岗位',
      '远帆数据',
      '数据分析与产品运营岗位，实习周期 6 至 8 周。提供一对一项目指导。\n可提交课程项目或个人作品。',
      3,
      '不限',
      '不限',
      8,
    ],
    [
      '校园创业计划大赛组队报名开启',
      '创新创业学院',
      '本次比赛面向在校生，分创意展示、项目实践两个组别。鼓励多学科交叉组队。',
      4,
      undefined,
      undefined,
      18,
    ],
    [
      '星河研究院信息技术人才计划',
      '星河研究院',
      '面向机器学习、信号处理等方向招募研究助理。\n材料包括个人简历、项目简介和代表性成果。',
      1,
      '硕士、博士',
      '电子信息、计算机',
      22,
    ],
    [
      '云岛网络产品实习生招募计划',
      '云岛网络',
      '参与用户研究、内容策划及数据分析，每周到岗至少三天。接受远程面试。',
      3,
      '本科',
      undefined,
      6,
    ],
    [
      '北岸海工秋季校园招聘宣讲会',
      '北岸海工',
      '本场宣讲已经结束，往期内容可供岗位研究参考。',
      2,
      '本科、硕士',
      '海洋工程',
      -1,
    ],
  ]),
  ...section('留学咨询', 'abroad', [
    [
      '春季学期海外交换项目申请指南',
      '国际合作处',
      '项目面向全校本科生，申请前请核对课程语言、学分转换与学期时间。\n初审材料包括成绩单、语言证明和一页学习计划。',
    ],
    [
      '暑期海外科研实习线上说明会',
      '国际合作处',
      '周二 19:00 线上举行。介绍导师联系、实验室选择和科研计划撰写。',
    ],
    [
      '国际交流专项奖学金申请通知',
      '学生工作部',
      '获得交流项目录取的同学可提交申请。请分别列明交通、住宿及保险费用。',
    ],
    [
      '欧洲合作院校联合培养项目介绍',
      '研究生院',
      '联合培养分为课程学习和研究实践两部分，需提前确认双方导师和学分认定方式。',
    ],
    [
      '英语考试备考与文书写作分享会',
      '外国语学院',
      '周四 16:00 · 语言中心\n交流英语备考方法、个人陈述结构和推荐信准备。',
    ],
    ['交换生返校学分认定办理说明', '教务处', '请携带正式成绩单和课程大纲，与所在学院确认课程对应关系。'],
  ]),
  ...section('信息公开', 'open', [
    ['本科教学质量年度报告发布', '教务处', '本期报告介绍课程建设、实践教学、学生发展及教学质量改进情况。'],
    [
      '图书馆新增数字资源目录公示',
      '图书馆',
      '本学期新增电子教材、学术期刊和外文数据库，读者可提交使用建议。',
    ],
    ['校园公共空间改造意见征集', '后勤管理处', '面向师生征集自习区、休息区及户外照明改造建议。'],
    ['学生社团年度审核结果公示', '团委', '社团负责人可通过学院团委核对审核信息并申请复核。'],
    ['教学实验室开放时段公示', '实验教学中心', '部分实验室试行周末开放，进入前须完成规定的安全培训。'],
    ['校园文化活动经费使用说明', '团委', '本期说明列明了场地、器材及宣传物料等支出类别。'],
  ]),
  ...section(daily, 'digest', [
    [
      '今天的 AI 看点：更好地读懂长文档',
      '问小懂编辑部',
      '今天关注长文档阅读与引用。读课件时，可以先把问题细化，再请助手定位相关段落。\n值得一试\n在资料库中选中一条公式，询问奶蛙每个符号的含义。最后回到原页，逐项核对适用条件。',
      0,
    ],
    [
      '小模型如何在端侧完成文档分类',
      '模型观察',
      '端侧分类可以先按文件名和标题整理候选标签，再由用户确认课程归属。',
      1,
    ],
    [
      '从校园课堂到实验室的 AI 工具',
      '行业观察',
      '比较工具时，除了准确度，还应关注是否保留引用、能否离线使用和资料如何导出。',
      2,
    ],
    [
      '图文检索为何需要页内定位',
      '论文导读',
      '找到了正确的课件，还要定位到正确的页面与图表。比较检索效果时可以分别记录文件和页码的命中情况。',
      3,
    ],
    [
      '用三步提问整理你的课堂笔记',
      '学习方法',
      '先列概念，再找联系，最后标出不确定的地方。把每个结论与课件原页相连，便于考试前核对。',
      4,
    ],
    [
      '一分钟速读：离线推理与多模态',
      '每日速览',
      '本期词条涵盖离线运行、小模型和图文联合检索。可收藏本条，在阅读相关资料时查阅。',
      5,
    ],
  ]),
]

const clean = {
  keyword: '',
  unit: '',
  from: '',
  to: '',
  degree: '',
  major: '',
  active: true,
  category: '全部',
}
const positions = new Map<string, number>()
const nav = [...news, jobs, daily, wiki]

export function Campus({ host }: { host: Host }) {
  const sub = nav.includes(host.sub) ? host.sub : news[0]
  return (
    <div className="page campus">
      <h1 className="page-title">校园</h1>
      <div className="tabs">
        {nav.map((name) => (
          <button key={name} className={sub === name ? 'active' : ''} onClick={() => host.go('校园', name)}>
            {name}
          </button>
        ))}
      </div>
      {sub === wiki ? (
        <section className="card campWiki">
          <BookOpen size={36} />
          <h2>校园知识库</h2>
          <p>在新标签页浏览同学们整理的校园生活与学习指南。仅打开固定网址，不传递个人资料。</p>
          <a className="btn primary" href="https://hitwh.space/" target="_blank" rel="noopener noreferrer">
            前往 hitwh.space <ExternalLink size={16} />
          </a>
        </section>
      ) : sub !== daily && (!host.online || !host.verified) ? (
        <p>请联网并核验本校身份。</p>
      ) : (
        <Feed key={sub} host={host} sub={sub} />
      )}
    </div>
  )
}

function Feed({ host, sub }: { host: Host; sub: string }) {
  const hiring = sub === jobs,
    digest = sub === daily
  const entries = articles.filter((a) => a.sub === sub)
  const [filters, setFilters] = useLocal('filter-' + sub, clean)
  const [read, setRead] = useLocal<string[]>('read', [])
  const [subscribed, subscribe] = useLocal('daily-subscribed', false)
  const [finished, setFinished] = useLocal('daily-finished', '')
  const [order, reorder] = useLocal('campus-order-' + sub, hiring ? jobTypes : digestTypes)
  const [sorting, sort] = useState(false)
  const [more, setMore] = useState(false)
  const list = useRef<HTMLDivElement>(null)
  const reader = useRef<HTMLElement>(null)
  const original = useRef<HTMLDialogElement>(null)
  const matches = (field: string | undefined, term: string) =>
    !term || !field || field === '不限' || field.toLowerCase().includes(term.trim().toLowerCase())
  const results = entries.filter(
    (a) =>
      matches([a.title, a.unit, a.body].join(' '), filters.keyword) &&
      matches(a.unit, filters.unit) &&
      (!filters.from || a.date >= filters.from) &&
      (!filters.to || a.date <= filters.to) &&
      (!hiring ||
        (matches(a.degree, filters.degree) &&
          matches(a.major, filters.major) &&
          (!filters.active || !a.deadline || a.deadline >= day()) &&
          (filters.category === '全部' || a.category === filters.category)))
  )
  // 从搜索结果直接进入时，允许读这篇文章，同时保留之前的列表筛选。
  const requested = entries.find((a) => a.id === host.id)
  const current = requested || results[0]
  const external = requested && !results.includes(requested)
  const index = results.indexOf(current)
  const starred = current && host.stars.some((a) => a.page === '校园' && a.id === current.id)
  const listKey = host.account + ':' + sub
  const detailKey = listKey + ':' + current?.id
  useLayoutEffect(() => {
    if (list.current) list.current.scrollTop = positions.get(listKey) || 0
  }, [listKey])
  useLayoutEffect(() => {
    if (reader.current) reader.current.scrollTop = positions.get(detailKey) || 0
  }, [detailKey])
  useEffect(() => {
    if (!current) return
    if (!read.includes(current.id)) setRead((old) => [...new Set([...old, current.id])])
    host.visit(current)
  }, [current?.id])

  function update(change: Partial<typeof clean>) {
    if (list.current) list.current.scrollTop = 0
    positions.delete(listKey)
    setFilters((old) => ({ ...old, ...change }))
    if (host.id) host.go('校园', sub)
  }
  function pick(item: Article) {
    host.go('校园', sub, item.id)
  }
  function move(i: number, delta: number) {
    const next = [...order]
    next.splice(i + delta, 0, ...next.splice(i, 1))
    reorder(next)
  }

  return (
    <>
      {(hiring || digest) && (
        <div className="campCats">
          {order.map((name, i) => (
            <span key={name}>
              {sorting && (
                <button disabled={!i} aria-label={'左移' + name} onClick={() => move(i, -1)}>
                  <ChevronLeft size={14} />
                </button>
              )}
              <button
                className={(hiring ? filters.category : current?.category) === name ? 'active' : ''}
                onClick={() => {
                  if (hiring) update({ category: name })
                  else {
                    setFilters(clean)
                    pick(entries.find((a) => a.category === name)!)
                  }
                }}
              >
                {name}
              </button>
              {sorting && (
                <button
                  disabled={i === order.length - 1}
                  aria-label={'右移' + name}
                  onClick={() => move(i, 1)}
                >
                  <ChevronRight size={14} />
                </button>
              )}
            </span>
          ))}
          {sorting && <button onClick={() => reorder(hiring ? jobTypes : digestTypes)}>恢复默认</button>}
          <button onClick={() => sort(!sorting)}>{sorting ? '完成' : '排序'}</button>
        </div>
      )}
      <div className="campTools">
        <label>
          <Search size={16} />
          <input
            type="search"
            aria-label="本栏关键词"
            placeholder={'搜索' + sub}
            value={filters.keyword}
            onChange={(e) => update({ keyword: e.target.value })}
          />
        </label>
        {digest ? (
          <button className="btn" onClick={() => subscribe(!subscribed)}>
            {subscribed ? <BellOff size={15} /> : <Bell size={15} />}
            {subscribed ? '取消订阅' : '订阅日报'}
          </button>
        ) : (
          <button className={'btn' + (more ? ' primary' : '')} onClick={() => setMore(!more)}>
            <SlidersHorizontal size={15} />
            筛选
          </button>
        )}
        {hiring && (
          <label>
            <input
              type="checkbox"
              checked={filters.active}
              onChange={(e) => update({ active: e.target.checked })}
            />
            仅看有效
          </label>
        )}
        {JSON.stringify(filters) !== JSON.stringify(clean) && (
          <button onClick={() => update(clean)}>重置</button>
        )}
        <button
          disabled={!results.length}
          onClick={() => {
            setRead((old) => [...new Set([...old, ...results.map((a) => a.id)])])
            host.toast('当前列表已标为已读')
          }}
        >
          <ListChecks size={16} />
          全部已读
        </button>
      </div>
      {more && (
        <div className="campFilters">
          <input
            placeholder="发布单位"
            aria-label="发布单位"
            value={filters.unit}
            onChange={(e) => update({ unit: e.target.value })}
          />
          <label>
            发布日期
            <input
              type="date"
              aria-label="起始日期"
              value={filters.from}
              onChange={(e) => update({ from: e.target.value })}
            />
            至
            <input
              type="date"
              aria-label="结束日期"
              value={filters.to}
              onChange={(e) => update({ to: e.target.value })}
            />
          </label>
          {hiring && (
            <>
              <select
                aria-label="学历"
                value={filters.degree}
                onChange={(e) => update({ degree: e.target.value })}
              >
                <option value="">全部学历</option>
                {['本科', '硕士', '博士'].map((x) => (
                  <option key={x}>{x}</option>
                ))}
              </select>
              <input
                aria-label="专业"
                placeholder="专业关键词"
                value={filters.major}
                onChange={(e) => update({ major: e.target.value })}
              />
            </>
          )}
        </div>
      )}
      <div className="card campLayout">
        <div
          ref={list}
          className="campList"
          onScroll={(e) => positions.set(listKey, e.currentTarget.scrollTop)}
        >
          <div className="campListTop">
            {sub} · {results.length} 条
          </div>
          {external && (
            <button onClick={() => host.go('校园', sub)} className="campBack">
              返回筛选结果
            </button>
          )}
          {results.map((item) => (
            <button
              key={item.id}
              className={'campRow' + (current === item ? ' selected' : '')}
              onClick={() => pick(item)}
              aria-current={current === item}
            >
              <span>
                {!read.includes(item.id) && <i aria-label="未读" />}
                {item.title}
              </span>
              <small>
                {digest ? item.category : item.unit}
                <time>{item.date.slice(5)}</time>
              </small>
            </button>
          ))}
          {!results.length && (
            <div className="campEmpty">
              没有符合条件的内容
              <button className="btn" onClick={() => update(clean)}>
                清空筛选
              </button>
            </div>
          )}
        </div>
        {current ? (
          <article
            ref={reader}
            className="campReader"
            onScroll={(e) => positions.set(detailKey, e.currentTarget.scrollTop)}
          >
            <div className="campToolbar">
              <span>{current.category}</span>
              <button aria-label="上一篇" disabled={index <= 0} onClick={() => pick(results[index - 1])}>
                <ChevronLeft size={17} />
              </button>
              <button
                aria-label="下一篇"
                disabled={index < 0 || index === results.length - 1}
                onClick={() => pick(results[index + 1])}
              >
                <ChevronRight size={17} />
              </button>
            </div>
            <h2>{current.title}</h2>
            <div className="campMeta">
              {current.unit} · {current.date}{' '}
              <button onClick={() => original.current?.showModal()}>
                查看原文
                <ExternalLink size={13} />
              </button>
            </div>
            {hiring && (
              <div className="campInfo">
                学历　{current.degree || '未注明'}
                <br />
                专业　{current.major || '未注明'}
                <br />
                截止　{current.deadline}
                {current.deadline && current.deadline < day() && '（已结束）'}
              </div>
            )}
            <div className="campText">{current.body}</div>
            <div className="campActions">
              <button className="btn" aria-pressed={starred} onClick={() => host.star(current)}>
                <Bookmark size={16} fill={starred ? 'currentColor' : 'none'} />
                {starred ? '已收藏' : '收藏'}
              </button>
              <button
                className="btn"
                onClick={() => host.task(current.title, current.unit + ' · ' + current.title, day())}
              >
                <CirclePlus size={16} />
                加入待办
              </button>
              <button className="btn primary" onClick={() => host.ask(current.title + '\n' + current.body)}>
                <Bot size={16} />
                询问奶蛙
              </button>
            </div>
            {digest && (
              <button
                className="btn campFinished"
                disabled={finished === day()}
                onClick={() => {
                  setFinished(day())
                  host.toast('本期日报已看完')
                }}
              >
                <Check size={16} />
                {finished === day() ? '本期已看完' : '看完本期'}
              </button>
            )}
            <dialog ref={original} className="campOriginal">
              <button onClick={() => original.current?.close()} aria-label="关闭原文">
                <X size={18} />
              </button>
              <small>原文预览 · 虚构示例</small>
              <h2>{current.title}</h2>
              <div className="campText">{current.body}</div>
              <p>
                {current.unit}　{current.date}
              </p>
            </dialog>
          </article>
        ) : (
          <div className="campEmpty">
            <BookOpen size={32} />
            选择一条内容开始阅读
          </div>
        )}
      </div>
    </>
  )
}
