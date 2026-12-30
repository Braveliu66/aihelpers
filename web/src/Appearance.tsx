import { useState } from 'react'
import { Check, ChevronRight, Search, Monitor, Sun, Moon, CalendarDays, School, GraduationCap, LibraryBig,
  UsersRound, Bot, Settings, CalendarCheck2, MessageCircle, House, Grid2X2, CircleUserRound } from 'lucide-react'
import { useLocal, type Host } from './shared'
import { features } from './Tools'

const schemes = [
  ['coral','珊瑚',['#D05667','#EE7B70','#F0ECEA']],
  ['celadon','青瓷',['#609AA1','#9EC8D1','#E3E9F2']],
  ['mist','雾蓝',['#6290B1','#99A6B1','#E3E9F2']],
  ['cream','奶油',['#E1C2A2','#F5E8C8','#FEFBF5']],
] as const

export function Appearance() {
  const [theme, setTheme] = useLocal('theme', '跟随系统')
  const [palette, setPalette] = useLocal('palette','celadon')
  return <section className="appearance">
    <div className="mode-switch" aria-label="明暗模式">
      {([['跟随系统','跟随系统',Monitor],['浅色','日间',Sun],['深色','夜间',Moon]] as const).map(([value,label,Icon]) =>
        <button key={value} aria-pressed={value === theme} onClick={()=>setTheme(value)}><Icon size={17}/>{label}</button>)}
    </div>
    <div className="palette-choices">
      {schemes.map(([key,label,colors])=><button key={key} data-palette={key} onClick={()=>setPalette(key)}
        aria-pressed={palette===key} aria-label={label}>
        <span className="mini-window"><i/><i/><i/><i/></span>
        <span className="scheme-name">{label} {palette===key && <Check size={16}/>}</span>
        <span className="swatches">{colors.map(color=><i key={color} style={{backgroundColor:color}}/>)}</span>
      </button>)}
    </div>
    <p className="muted">在本机保存，已打开的同账号窗口会一起切换。</p>
  </section>
}

const groups = [
  ['教务',GraduationCap],['学习规划',CalendarCheck2],['校园',School],['校园生活',UsersRound],
  ['活动日历',CalendarDays],['资料库',LibraryBig],['奶蛙助手',Bot],['个人设置',Settings],
] as const

export function FeatureDirectory({host}:{host:Host}) {
  const [query, setQuery]=useState('')
  const rows=groups.map(([page,Icon])=>({page,Icon,
    links:(features[page] || [page]).filter(s=>(page+s).includes(query.trim()))})).filter(g=>g.links.length)
  return <div className="page tool-directory">
    <h1 className="page-title">功能</h1>
    <label className="find-tool"><Search size={19}/><input value={query} placeholder="搜索功能" onChange={e=>setQuery(e.target.value)}/></label>
    {!query && <section className="fast-tools">
      {([['教务','课程表',CalendarDays],['学习规划','待办清单',CalendarCheck2],['校园生活','临时组队',UsersRound],['奶蛙助手','新对话',Bot]] as const)
        .map(([page,sub,Icon])=><button key={sub} onClick={()=>host.go(page,sub)}><Icon/>{page==='奶蛙助手'?page:sub}</button>)}
    </section>}
    <div className="directory-grid">
      {rows.map(({page,Icon,links})=><section className="card" key={page}>
        <h2><Icon size={20}/>{page}</h2>
        {links.map(s=><button key={s} onClick={()=>host.go(page,s===page?'':s)}>
          {s===page?'查看活动':s}<ChevronRight size={15}/></button>)}
      </section>)}
    </div>
    {!rows.length && <p className="muted">没有找到相关功能</p>}
    <div className="personal-tools"><button className="btn" onClick={()=>host.go('我的收藏')}>我的收藏</button>
      <button className="btn" onClick={()=>host.go('最近打开')}>最近打开</button></div>
  </div>
}

export function MobileBar({host:h,count}:{host:Host; count:number}) {
  const active=h.page==='首页'||h.page==='消息'?h.page:
    ['个人设置','我的收藏','最近打开'].includes(h.page)?'我的':'功能'
  return <nav className="mobile-bar" aria-label="主导航">
    {([['首页',House],['功能',Grid2X2],['消息',MessageCircle],['我的',CircleUserRound]] as const)
      .map(([label,Icon])=><button key={label} aria-current={label===active?'page':undefined}
        onClick={()=>h.go(label==='我的'?'个人设置':label)}>
        <Icon size={22} strokeWidth={label===active?2.35:1.8}/>{label}
        {label==='消息' && count>0 && <b>{count>99?'99+':count}</b>}
      </button>)}
  </nav>
}
