import { useState } from 'react'
import { TradeBubble, TradePicker } from './TradeMessages'
import { Discussion } from './Discussion'
import {
  ArrowLeft,
  Check,
  ChevronRight,
  HeartHandshake,
  MessageCircle,
  Pencil,
  Plus,
  Send,
  Star,
  UserRoundCheck,
} from 'lucide-react'
import { useLocal, type Host, type LinkItem } from './shared'
import './life.css'

const market = '闲置集市',
  goods = '好物与美食',
  forum = '经验分享与求助',
  friends = '同频交友'
const lifeTabs = [market, goods, forum, friends]
type Post = LinkItem & { body: string; question: boolean; author?: boolean }
const samplePosts: Post[] = [
  ['期末周图书馆自习，哪里比较安静？', '听海', '连续复习需要安静的位置，想问问大家上午通常去哪个区域？'],
  [
    '从零开始的大学物理实验报告指南',
    '小麦',
    '上课先记录仪器精度、实验条件和每次读数。画图时记得写单位，保留原始数据。\n\n写总结前，再对照一次实验目的，解释误差的来源和可能的改进。',
  ],
  [
    '第一次参加数学建模比赛怎么组队？',
    '大树',
    '想试试建模，已经找到一个擅长编程的朋友，第三个人应该怎么选？',
  ],
  [
    '威海海边散步路线，日落前出发',
    '栀子',
    '从校园慢慢往海边走，沿步道折返。冬天风大，记得带围巾，日落后和同伴一起返回。',
  ],
  [
    '简历上怎样写好第一个课程项目',
    '南风',
    '写清项目解决了什么问题、你的具体分工、用了什么方法、怎么验证结果。\n\n面试前把关键代码重新跑一次，准备好讲讲设计选择。',
  ],
  ['四六级听力备考笔记', '白帆', '每天精听一小段，先盲听，再核对原文，最后跟读。每周整理一次漏听的词组。'],
].map(([title, detail, body], i) => ({
  page: '校园生活',
  sub: forum,
  title,
  detail,
  body,
  question: title.endsWith('？'),
  id: 'post' + i,
}))
export const experiences: LinkItem[] = samplePosts.map(({ page, sub, title, detail, id }) => ({
  page,
  sub,
  title,
  detail,
  id,
}))

function Favorite({ host, item }: { host: Host; item: LinkItem }) {
  const active = host.stars.find((s) => s.page === item.page && s.id === item.id)
  return (
    <button
      className="btn"
      onClick={() =>
        host.star(
          active ?? { page: item.page, sub: item.sub, title: item.title, id: item.id, detail: item.detail }
        )
      }
    >
      <Star size={15} fill={active ? 'currentColor' : 'none'} />
      {active ? '已收藏' : '收藏'}
    </button>
  )
}
function ThreadChat({ name, source, greeting, trade }: { name: string; source: string; greeting: string; trade?: boolean }) {
  const [photos, add] = useState<{ at: number; photo: string }[]>([])
  const [threads, write] = useLocal<Record<string, string[]>>('life-chat', {})
  const [text, setText] = useState('')
  return (
    <section className="card li-chat">
      <h3>{name}</h3>
      <small className="muted">本机模拟会话，消息不会发给他人</small>
      <div className="li-log">
        {trade ? <>
          <TradeBubble name={name} text={greeting} />
          {Array.from({ length: (threads[source]?.length || 0) + 1 }, (_, i) => [
            ...photos.filter(p => p.at === i).map((p, j) => <TradeBubble key={i + '-' + j} name="我" mine text="[图片]" photo={p.photo} />),
            threads[source]?.[i] && <TradeBubble key={i} name="我" mine text={threads[source][i]} />,
          ])}
        </> : <>
          <p>{greeting}</p>
          {threads[source]?.map((m, i) => <p key={i}>{m}</p>)}
        </>}
      </div>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          if (!text.trim()) return
          write((prev) => ({ ...prev, [source]: [...(prev[source] || []), text.trim()] }))
          setText('')
        }}
        className="li-line"
      >
        {trade && <TradePicker busy={false} peer={name} send={(photo,done) => {
          add(list => [...list, { at: threads[source]?.length || 0, photo }]); done()
        }} />}
        <input
          placeholder="发消息…"
          aria-label="消息内容"
          value={text}
          onChange={(e) => setText(e.target.value)}
        />
        <button aria-label="发送消息" className="btn primary">
          <Send size={16} />
        </button>
      </form>
    </section>
  )
}

type Listing = LinkItem & { art: string; category: string; price: number; body: string; tried: boolean }
const listings: Listing[] = [
  ['复古头戴式耳机', '数码', 128, 'headphones', '北屿', '自用半年，耳罩干净。附收纳袋和充电线。'],
  ['高等数学上下册 · 第七版', '教材', 25, 'books', '小麦', '附章节练习和期末整理。少量铅笔记号。'],
  ['可调光阅读台灯', '生活', 48, 'lamp', '微光', '暖光冷光都可以调，底座有少许使用痕迹。'],
  ['轻量运动水杯', '运动', 12, 'bottle', '浅蓝', '未拆封的活动奖品，容量 600 mL。'],
  ['便携蓝牙键盘', '数码', 58, 'keyboard', '石榴', '可以连接平板，含防尘罩。'],
  ['复古数码相机', '数码', 289, 'camera', '拾光', '毕业清理，功能正常。'],
  ['海盐奶盖拿铁', '美食', 15, 'coffee', '南风', '校园咖啡角，半糖搭配咸奶盖刚好。'],
  ['手作草莓蛋糕', '美食', 19, 'cake', '竹林', '东门甜品屋，草莓和奶油之间夹着薄薄一层果酱。'],
  ['折叠护眼灯', '好物', 68, 'lamp', '晨星', '小桌子也能摆开，折起来刚好放进背包。'],
  ['番茄牛肉面', '美食', 16, 'noodle', '云朵', '一食堂二楼，汤底酸甜，份量足。'],
  ['随身保温杯', '好物', 45, 'bottle', '牧野', '窄口杯盖防漏，很适合上课带水。'],
  ['学习用有线耳机', '好物', 79, 'headphones', '泡泡', '图书馆里听课用，夹力适中。'],
  ['彩色键帽机械键盘', '好物', 139, 'keyboard', '镜湖', '在宿舍打字声音轻，布局紧凑。'],
  ['二手相机入门推荐', '好物', 358, 'camera', '嘉树', '轻便易用，适合初学者拍校园日常。'],
  ['木质网球拍', '运动', 32, 'racket', '野柚', '带收纳袋，拍面完整。'],
  ['小组报告展示板', '生活', 9, 'board', '白桦', '只用过一次，白板笔和板擦一起送。'],
].map(([title, category, price, art, detail, body], i) => ({
  page: '校园生活',
  sub: category === '美食' || category === '好物' ? goods : market,
  title: String(title),
  category: String(category),
  price: Number(price),
  art: String(art),
  detail: String(detail),
  body: String(body),
  id: 'goods' + i,
  tried: i % 3 !== 1,
}))

function Art({ name }: { name: string }) {
  const fruit = (
    <g fill="#db6554">
      <circle cx="97" cy="59" r="9" />
      <circle cx="117" cy="48" r="10" />
      <circle cx="135" cy="59" r="8" />
    </g>
  )
  return (
    <svg className={'li-art ' + name} viewBox="0 0 240 158" aria-hidden="true">
      <ellipse cx="122" cy="131" rx="68" ry="8" fill="#342f43" opacity=".09" />
      {name === 'keyboard' && (
        <g transform="rotate(11,120,80)">
          <rect x="36" y="45" width="168" height="77" rx="8" fill="#536761" />
          <rect x="36" y="40" width="168" height="76" rx="8" fill="#abc1bc" />
          {Array.from({ length: 40 }, (_, i) => (
            <rect
              key={i}
              x={46 + (i % 10) * 15}
              y={48 + Math.floor(i / 10) * 15}
              width="13"
              height="13"
              rx="3"
              fill={i === 0 ? '#d8754d' : i % 10 === 9 || i % 10 === 0 ? '#3d635d' : '#faf9f0'}
            />
          ))}
          <rect x="91" y="93" width="58" height="13" rx="3" fill="#447d78" />
        </g>
      )}
      {name === 'camera' && (
        <g transform="rotate(-9,120,80)">
          <rect x="56" y="43" width="128" height="80" rx="8" fill="#edf4fa" />
          <path fill="#344f56" d="M56 60h128v52H56zM69 36h22v7H69zM103 43l5-14h32l5 14z" />
          <circle cx="124" cy="84" r="33" fill="#ccc9b8" />
          <circle cx="124" cy="84" r="27" fill="#192b37" />
          <circle cx="124" cy="84" r="16" fill="#496a75" />
          <circle cx="118" cy="78" r="6" fill="#94b8c0" />
          <circle cx="75" cy="73" r="5" fill="#e78a51" />
        </g>
      )}
      {name === 'board' && (
        <g transform="rotate(-8,120,80)">
          <rect
            x="54"
            y="30"
            width="138"
            height="92"
            rx="6"
            fill="#fefcf6"
            stroke="#c69369"
            strokeWidth="7"
          />
          <path d="M71 88l23-17 19 10 29-29 22 8" stroke="#467f73" strokeWidth="4" fill="none" />
          <path stroke="#5a716c" strokeWidth="7" d="M110 114h44" />
          <circle cx="80" cy="48" r="6" fill="#ec9052" />
        </g>
      )}
      {name === 'racket' && (
        <g transform="rotate(36,120,80)">
          <ellipse cx="120" cy="56" rx="34" ry="43" fill="#fcfaf4" stroke="#a35934" strokeWidth="7" />
          {[-20, -10, 0, 10, 20].map((v) => (
            <path key={v} stroke="#d7b688" d={'M' + (120 + v) + ' 24v64M95 ' + (56 + v) + 'h50'} />
          ))}
          <path d="M120 98v50" stroke="#7b4737" strokeWidth="12" />
          <path d="M120 109v39" stroke="#335856" strokeWidth="14" />
          <circle cx="166" cy="84" r="13" fill="#bbcf52" />
        </g>
      )}
      {name === 'headphones' && (
        <g transform="rotate(-12,120,84)">
          <path d="M69 98V73a51 51 0 0 1 102 0v25" stroke="#424951" strokeWidth="16" fill="none" />
          <path d="M66 94V71a54 54 0 0 1 108 0v25" stroke="#879196" strokeWidth="4" fill="none" />
          {[0, 1].map((i) => (
            <g key={i} transform={i ? 'translate(240 0) scale(-1 1)' : ''}>
              <rect x="56" y="75" width="35" height="52" rx="16" fill="#515d67" />
              <rect x="79" y="73" width="18" height="58" rx="8" fill="#232e38" />
              <rect x="61" y="80" width="11" height="36" rx="5" fill="#aeb5be" />
            </g>
          ))}
        </g>
      )}
      {name === 'books' && (
        <g transform="rotate(-10,120,91)">
          {['#275658', '#cd6e43', '#719c98'].map((c, i) => (
            <g key={i} transform={'translate(' + [0, 7, -5][i] + ' ' + i * -25 + ')'}>
              <path d="M61 103h117v24H61a12 12 0 0 1 0-24" fill={c} />
              <path d="M96 108h80v14H96a7 7 0 0 1 0-14" fill="#fffaec" />
              <path d="M63 107v16m5-16v16" stroke="#e0bc69" strokeWidth="3" />
            </g>
          ))}
          <path d="M56 54l30-20h117l-30 20" fill="#9bc2bd" />
          <path d="M136 115v27l6-6 6 6v-27" fill="#b64435" />
        </g>
      )}
      {name === 'lamp' && (
        <>
          <path
            d="M140 127L97 79l38-47"
            fill="none"
            stroke="#44615f"
            strokeWidth="9"
            strokeLinejoin="round"
          />
          <circle cx="97" cy="79" r="8" fill="#e3b46f" />
          <path d="M110 119h53q10 0 10 12h-73q0-12 10-12" fill="#456965" />
          <g transform="rotate(-40,154,48)">
            <circle cx="154" cy="64" r="15" fill="#fff5c7" />
            <path d="M118 60q35-80 72 0z" fill="#df9846" />
            <path d="M116 60h76" stroke="#be7234" strokeWidth="7" />
          </g>
        </>
      )}
      {name === 'bottle' && (
        <g transform="rotate(11,120,82)">
          <rect x="96" y="28" width="48" height="106" rx="13" fill="#407c71" />
          <rect x="96" y="42" width="48" height="78" rx="6" fill="#88b7a3" />
          <rect x="95" y="20" width="50" height="17" rx="7" fill="#29534d" />
          <path d="M106 53v54" stroke="#b7d7bf" strokeLinecap="round" strokeWidth="5" />
          <circle cx="128" cy="77" r="9" fill="#f6f1d6" />
        </g>
      )}
      {name === 'coffee' && (
        <>
          <path d="M151 66h12q34 18-13 39" stroke="#fdf6ed" strokeWidth="10" fill="none" />
          <path d="M74 55h84q-1 74-42 74T74 55" fill="#fbf4e3" />
          <ellipse cx="116" cy="55" rx="42" ry="14" fill="#fff" />
          <ellipse cx="116" cy="55" rx="36" ry="10" fill="#ad6340" />
          <path d="M95 55q20-9 30 1 10 7-10 3" stroke="#ffe9be" strokeWidth="5" fill="none" />
        </>
      )}
      {name === 'cake' && (
        <>
          <path d="M55 74h124v48H55" fill="#ffefce" />
          <path d="M55 90h124v10H55" fill="#ef9b8a" />
          <path d="M55 74l65-33 59 33" fill="#fffdf6" />
          {fruit}
        </>
      )}
      {name === 'noodle' && (
        <>
          <path d="M49 76h139q-8 56-70 56T49 76" fill="#466574" />
          <ellipse cx="118" cy="76" rx="70" ry="20" fill="#fff4dd" />
          <ellipse cx="118" cy="76" rx="61" ry="16" fill="#d97640" />
          <path d="M83 78q65-20 62-2T95 81" stroke="#ffd99f" strokeWidth="5" fill="none" />
          <path d="M130 73l53-54m-44 55 53-47" stroke="#805231" strokeWidth="4" />
          <circle cx="93" cy="73" r="8" fill="#7aa650" />
        </>
      )}
    </svg>
  )
}

function Shop({ host, sub }: { host: Host; sub: string }) {
  const [query, change] = useState(''),
    [kind, choose] = useState('全部'),
    [price, budget] = useState(''),
    [tried, filter] = useState(false)
  const [order, sort] = useState('最新'),
    [requests, apply] = useLocal<string[]>('market-requests', [])
  const [replies, reply] = useLocal<Record<string, (string | Reply)[]>>('goods-comments', {})
  const all = listings.filter((it) => it.sub === sub),
    item = all.find((it) => it.id === host.id)
  const result = all.filter(
    (it) =>
      it.title.includes(query) &&
      (kind === '全部' || it.category === kind) &&
      (!price || it.price <= Number(price)) &&
      (!tried || it.tried)
  )
  if (order !== '最新') result.sort((a, b) => (order === '价格升序' ? a.price - b.price : b.price - a.price))
  if (item) {
    const key = item.id!
    return (
      <>
        <button className="btn" onClick={() => host.go('校园生活', sub)}>
          <ArrowLeft size={16} />
          返回列表
        </button>
        <div className="li-split">
          <div className="card li-detail">
            <Art name={item.art} />
            <div className="li-line">
              <strong>¥ {item.price}</strong>
              <span className="muted">
                {item.detail} · {item.category}
              </span>
            </div>
            <h2>{item.title}</h2>
            <p>{item.body}</p>
            <Favorite host={host} item={item} />
          </div>
          {sub === market ? (
            requests.includes(key) ? (
              <ThreadChat trade
                key={key}
                name={item.detail!}
                source={key}
                greeting="你好，商品还在，可以在图书馆门口面交。"
              />
            ) : (
              <section className="card li-apply">
                <h3>联系卖家</h3>
                <p>对方同意后可站内沟通，约定线下面交。演示中将模拟卖家通过申请。</p>
                <button className="btn primary" onClick={() => apply([...requests, key])}>
                  申请联系
                </button>
              </section>
            )
          ) : (
            <section className="card li-apply">
              <p>{item.tried ? '作者标注亲测' : '作者尚未标注亲测'}</p>
              <LocalComments key={key} replies={(replies[key] || []).map(x => typeof x === 'string' ? {by:'我', text:x} : x)}
                send={r => reply({ ...replies, [key]: [...(replies[key] || []),r] })}/>
            </section>
          )}
        </div>
      </>
    )
  }
  return (
    <>
      <div className="li-line li-filter">
        <input
          type="search"
          placeholder={'搜索' + sub}
          value={query}
          onChange={(e) => change(e.target.value)}
        />
        <select aria-label="分类" value={kind} onChange={(e) => choose(e.target.value)}>
          {['全部', ...new Set(all.map((it) => it.category))].map((k) => (
            <option key={k}>{k}</option>
          ))}
        </select>
        <input
          type="number"
          aria-label="最高价"
          placeholder="最高价 ¥"
          min="0"
          value={price}
          onChange={(e) => budget(e.target.value)}
        />
        <select aria-label="排序" value={order} onChange={(e) => sort(e.target.value)}>
          {['最新', '价格升序', '价格降序'].map((s) => (
            <option key={s}>{s}</option>
          ))}
        </select>
        {sub === goods && (
          <label>
            <input type="checkbox" checked={tried} onChange={(e) => filter(e.target.checked)} /> 只看亲测
          </label>
        )}
      </div>
      <div className="li-grid">
        {result.map((it) => (
          <button
            key={it.id}
            className="card li-product"
            onClick={() => {
              host.visit({ page: '校园生活', sub, id: it.id, title: it.title })
              host.go('校园生活', sub, it.id)
            }}
          >
            <Art name={it.art} />
            <span>{it.title}</span>
            <div className="li-line">
              <strong>¥ {it.price}</strong>
              <small>
                {it.detail}
                {sub === goods && it.tried ? ' · 亲测' : ''}
              </small>
            </div>
          </button>
        ))}
      </div>
      {!result.length && <p>暂无符合条件的内容，请调整筛选条件。</p>}
    </>
  )
}

type Reply = { by: string; text: string; parent?: string; created?: number }
function LocalComments({replies, help = false, chosen, choose, send}: {
  replies: Reply[]; help?: boolean; chosen?: number; choose?: (id:number) => void; send:(r:Reply) => void
}) {
  const [open, show] = useState(false)
  const [target, reply] = useState('')
  const [body, set] = useState('')
  const posts = replies.map((r,i) => ({id:String(i),author:r.by,body:r.text,parent:r.parent,created:r.created}))
  const verb = help ? '回答' : '评论'
  return <>
    <button className="btn" onClick={() => show(true)}>{verb} · {posts.length}</button>
    {open && <Discussion posts={posts} help={help} accepted={String(chosen)} close={() => show(false)}
      reply={reply} actions={r => choose && !r.parent && r.author !== '我' && chosen === undefined &&
        <button onClick={() => choose(Number(r.id))}>采纳回答</button>}>
      <form onSubmit={e => {
        e.preventDefault()
        if (!body.trim()) return
        send({by:'我',text:body.trim(),parent:target || undefined,created:Date.now()/1000})
        set(''); reply('')
      }}>
        {target && <button type="button" onClick={() => reply('')}>回复 {posts[Number(target)]?.author} ×</button>}
        <textarea rows={1} placeholder={'写下你的'+verb+'…'} value={body} onChange={e => set(e.target.value)}/>
        <button className="btn primary" disabled={!body.trim()}>发送</button>
      </form>
    </Discussion>}
  </>
}
function Forum({ host }: { host: Host }) {
  const [posts, setPosts] = useLocal<Post[]>('life-posts', samplePosts)
  const [answers, setAnswers] = useLocal<Record<string, Reply[]>>('life-answers', {
    post0: [{ by: '小鱼', text: '上午可以先试试靠窗的安静区，记得提前查看当日开放时间。' }],
  })
  const [accepted, accept] = useLocal<Record<string, number>>('life-accepted', {})
  const [draft, edit] = useState<Post | null>(null)
  const [mode, select] = useState('全部')
  const post = posts.find((it) => it.id === host.id)
  const back = () => host.go('校园生活', forum)
  if (draft)
    return (
      <form
        className="card li-editor"
        onSubmit={(e) => {
          e.preventDefault()
          if (!draft.title.trim() || !draft.body.trim()) return host.toast('请填写标题和正文')
          const saved = { ...draft, id: draft.id || crypto.randomUUID() }
          setPosts([saved, ...posts.filter((it) => it.id !== saved.id)])
          edit(null)
          host.go('校园生活', forum, saved.id)
        }}
      >
        <h3>{draft.id ? '编辑' : '发布'} · 仅本机演示</h3>
        <div className="li-line">
          <select
            aria-label="发布类型"
            disabled={!!draft.id}
            value={draft.question ? '求助' : '经验'}
            onChange={(e) => edit({ ...draft, question: e.target.value === '求助' })}
          >
            <option>经验</option>
            <option>求助</option>
          </select>
          <input
            placeholder="标题"
            required
            maxLength={80}
            value={draft.title}
            onChange={(e) => edit({ ...draft, title: e.target.value })}
          />
        </div>
        <textarea
          rows={9}
          required
          placeholder={draft.question ? '遇到了什么问题？' : '分享你的方法和经历…'}
          value={draft.body}
          onChange={(e) => edit({ ...draft, body: e.target.value })}
        />
        <div className="li-line">
          <button className="btn primary">保存</button>
          <button type="button" className="btn" onClick={() => edit(null)}>
            取消
          </button>
        </div>
      </form>
    )
  if (post) {
    const id = post.id!,
      replies = answers[id] || [],
      chosen = accepted[id]
    return (
      <>
        <div className="li-line">
          <button className="btn" onClick={back}>
            <ArrowLeft size={16} />
            全部帖子
          </button>
          <Favorite host={host} item={post} />
          {post.author && (
            <button className="btn" onClick={() => edit(post)}>
              <Pencil size={14} />
              编辑
            </button>
          )}
        </div>
        <article className="card li-article">
          <small>
            {post.detail} · {post.question ? '求助' : '经验分享'}
          </small>
          <h2>{post.title}</h2>
          <p>{post.body}</p>
          <LocalComments key={id} replies={replies} help={!!post.question} chosen={chosen}
            choose={post.author && post.question ? i => accept({...accepted,[id]:i}) : undefined}
            send={r => setAnswers({...answers,[id]:[...replies,r]})}/>
          {post.author && post.question && !replies.some((r) => r.by !== '我') && (
            <button
              className="btn"
              onClick={() =>
                setAnswers({
                  ...answers,
                  [id]: [
                    ...replies,
                    { by: '模拟同学', text: '可以先看看校园知识库的办事指南，里面有相关的办理流程。' },
                  ],
                })
              }
            >
              模拟收到同学回答
            </button>
          )}
        </article>
      </>
    )
  }
  const view = posts.filter(
    (it) => mode === '全部' || (mode === '我的' ? it.author : it.question === (mode === '求助'))
  )
  return (
    <>
      <div className="li-line li-filter">
        {['全部', '经验', '求助', '我的'].map((s) => (
          <button key={s} className={'btn ' + (mode === s ? 'primary' : '')} onClick={() => select(s)}>
            {s}
          </button>
        ))}
        <button
          className="btn primary"
          style={{ marginLeft: 'auto' }}
          onClick={() =>
            edit({
              title: '',
              page: '校园生活',
              sub: forum,
              body: '',
              detail: '我',
              author: true,
              question: mode === '求助',
            })
          }
        >
          <Plus size={16} />
          发布
        </button>
      </div>
      <div className="card li-feed">
        {view.map((it) => (
          <button
            key={it.id}
            onClick={() => {
              host.visit({ page: it.page, sub: forum, title: it.title, id: it.id })
              host.go('校园生活', forum, it.id)
            }}
          >
            <span className={it.question ? 'li-question' : ''}>
              {it.question ? (accepted[it.id!] != null ? '已解决' : '求助') : '经验'}
            </span>
            <div>
              {it.title}
              <small>
                {it.detail} · {answers[it.id!]?.length || 0} 条{it.question ? '回答' : '评论'}
              </small>
            </div>
            <ChevronRight size={16} />
          </button>
        ))}
        {!view.length && <p>还没发布过内容</p>}
      </div>
    </>
  )
}
function Friends() {
  const [auth, grant] = useLocal('friend-auth', false)
  const [stage, advance] = useLocal('friend-stage', '未参加')
  const [enabled, toggle] = useState(false)
  const [mode, select] = useLocal('friend-mode', '找搭子')
  const [bio, setBio] = useLocal('friend-bio', '喜欢图书馆自习，也喜欢傍晚散步。')
  function leave() {
    grant(false)
    advance('未参加')
    toggle(false)
  }
  if (!auth)
    return (
      <section className="card li-consent">
        <HeartHandshake size={42} />
        <h2>遇见同频的同学</h2>
        <p>每周一次，找朋友或活动搭子。双方同意后才开放聊天。此处仅使用虚构资料，所有操作都留在本机。</p>
        <label>
          <input type="checkbox" checked={enabled} onChange={(e) => toggle(e.target.checked)} />{' '}
          同意本次演示使用模拟在读身份和性别，并在匹配卡中显示认证信息
        </label>
        <button className="btn primary" disabled={!enabled} onClick={() => grant(true)}>
          授权并继续
        </button>
      </section>
    )
  return (
    <div className="li-split">
      <section className="card li-editor">
        <h3>我的匹配卡</h3>
        <small className="li-line">
          <UserRoundCheck size={16} /> 本校在读 · 女 · 模拟认证
        </small>
        <select
          aria-label="匹配模式"
          disabled={stage !== '未参加'}
          value={mode}
          onChange={(e) => select(e.target.value)}
        >
          <option>找搭子</option>
          <option>交朋友</option>
          <option>综合</option>
        </select>
        <textarea
          disabled={stage !== '未参加'}
          aria-label="个人介绍"
          rows={4}
          value={bio}
          onChange={(e) => setBio(e.target.value)}
        />
        {stage === '未参加' && (
          <button className="btn primary" onClick={() => advance('已匹配')}>
            报名并模拟揭晓
          </button>
        )}
        <button className="btn" onClick={leave}>
          退出并撤回授权
        </button>
      </section>
      {stage === '互相同意' ? (
        <ThreadChat source="friend-pine" name="青松 · 已互相同意" greeting="你好！周末一起去图书馆吗？" />
      ) : (
        <section className="card li-apply">
          <h3>{stage === '已匹配' ? '本周匹配 · 青松' : stage === '已跳过' ? '本周已跳过' : '等待报名'}</h3>
          {stage === '已匹配' ? (
            <>
              <small>本校在读 · 女 · 模拟认证</small>
              <p>你们都选了「{mode}」，有相同的自习习惯，周末上午都有空。</p>
              <p>对方已模拟同意，72 小时内可确认。</p>
              <div className="li-line">
                <button className="btn primary" onClick={() => advance('互相同意')}>
                  <Check size={15} />
                  同意聊天
                </button>
                <button className="btn" onClick={() => advance('已跳过')}>
                  跳过
                </button>
              </div>
            </>
          ) : (
            <p>周五 19:30 截止，20:00 揭晓。拒绝或超时后本周不再补配。</p>
          )}
        </section>
      )}
    </div>
  )
}

export function Life({ host }: { host: Host }) {
  const sub = lifeTabs.includes(host.sub) ? host.sub : market
  return (
    <div className="page li-page">
      <h1 className="page-title">
        <MessageCircle size={23} />
        校园生活
      </h1>
      <div className="tabs">
        {lifeTabs.map((t) => (
          <button key={t} className={t === sub ? 'active' : ''} onClick={() => host.go('校园生活', t)}>
            {t}
          </button>
        ))}
      </div>
      <div className="li-content" key={sub}>
        {sub === friends ? (
          <Friends />
        ) : sub === forum ? (
          <Forum host={host} />
        ) : (
          <Shop sub={sub} host={host} />
        )}
      </div>
    </div>
  )
}
