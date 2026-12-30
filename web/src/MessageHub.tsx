import { useEffect, useRef, useState } from 'react'
import { Bell, MessageCircle, Settings } from 'lucide-react'
import { request, sessionKey, type LiveHost } from './client'
import { Inbox, loadInbox } from './Inbox'
import { useMarket, attention, openChat } from './MarketFeed'
import { storageKey, useLocal } from './shared'
import { subscribeTeams } from './teamLive'
import { Avatar } from './TradeMessages'
import { hasFriendActivity } from './FriendShared'

type Team={id:string;title?:string;muted?:boolean;unread:number;waiting:number}
type Contact = {id: string; at: number; unread: number; peer: {nickname: string;avatarVersion?:string}}
type Entry = Awaited<ReturnType<typeof loadInbox>>['items'][number]

export function DesktopAlerts() {
  const [on,enable]=useLocal('desktop-alerts',false)
  const [hint,setHint]=useState('')
  const supported='Notification' in window && window.isSecureContext
  return <section>
    <label className="setting-row">聊天和消息桌面通知
      <input type="checkbox" role="switch" disabled={!supported} checked={supported && on && Notification.permission==='granted'}
        onChange={async e=>{
          if(!e.target.checked) { enable(false); setHint(''); return }
          const allow=await Notification.requestPermission()==='granted'
          enable(allow)
          setHint(allow?'':'请在浏览器网站权限中允许通知，站内提醒仍可使用。')
        }}/>
    </label>
    <small>{!supported?'当前浏览器不支持桌面通知。':hint || '切到其他窗口时提醒，网页关闭后由手机负责。通知隐藏私聊正文。'}</small>
  </section>
}

async function desktopAlert(key:string,title:string,go:()=>void,alive:()=>boolean) {
  if(!('Notification' in window) || Notification.permission!=='granted' || document.hasFocus()) return
  const store=storageKey('delivered-alerts')
  const digest=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(store+'|'+key))
  const token=Array.from(new Uint8Array(digest),byte=>byte.toString(16).padStart(2,'0')).join('')
  const send=()=>{
    if(!alive() || document.hasFocus()) return
    try {
      const seen:string[]=JSON.parse(localStorage.getItem(store)||'[]')
      if(seen.includes(token)) return
      const notice=new Notification('问小懂',{body:title,tag:token})
      localStorage.setItem(store,JSON.stringify([token,...seen].slice(0,150)))
      notice.onclick=()=>{if(alive()){window.focus();go()} notice.close()}
      window.setTimeout(()=>notice.close(),12000)
    } catch { /* 浏览器拒绝时保留站内提醒 */ }
  }
  if(navigator.locks) await navigator.locks.request(store,send)
  else send()
}

export function NoticeWatcher({host,count}:{host:LiveHost;count:(value:number)=>void}) {
  const [enabled]=useLocal('desktop-alerts',false)
  const [entries,update]=useState<Entry[]>([])
  const [friendCount, setFriendCount] = useState(0)
  const [ready,loaded]=useState(false)
  const market=useMarket()
  const prev=useRef<Set<string>|undefined>(undefined)
  const page=useRef(host)
  page.current=host
  useEffect(()=>{
    let version=0, timer=0
    const check=async()=>{
      const n=++version
      if(document.hidden && !enabled) return
      if(document.hidden && enabled) window.dispatchEvent(new Event('background-market'))
      try {
        const [data,friends]=await Promise.all([
          loadInbox(),
          request<{unread:number}>('/friendship/status').catch(()=>({unread:0})),
        ])
        if(n===version) setFriendCount(friends.unread || 0)
        if(n===version){ update(data.items.filter(e=>!e.read));loaded(true) }
      } catch { if(n===version) {update([]);setFriendCount(0);prev.current=undefined;loaded(false)} }
    }
    const schedule=()=>{clearTimeout(timer); timer=window.setTimeout(check,280)}
    const off=subscribeTeams(schedule)
    const id=window.setInterval(check,25000)
    schedule()
    document.addEventListener('visibilitychange',schedule)
    window.addEventListener('student-notices-dot',schedule)
    window.addEventListener('refresh-web',schedule)
    window.addEventListener('friendship-read',schedule)
    return ()=>{ version++;off();clearTimeout(timer);clearInterval(id)
      window.removeEventListener('friendship-read',schedule)
      window.removeEventListener('refresh-web',schedule)
      document.removeEventListener('visibilitychange',schedule)
      window.removeEventListener('student-notices-dot',schedule) }
  },[host.account,enabled])
  useEffect(()=>{
    const sid=sessionStorage.getItem(sessionKey)
    const live=()=>!!sid && sid===sessionStorage.getItem(sessionKey)
    const threads=market.data?.threads.filter(attention) || []
    const total=friendCount+entries.length+threads.reduce((sum,t)=>sum+attention(t),0)
    count(total)
    const original=document.title.replace(/^\(\d+\) /,'')
    document.title=(total?'('+total+') ':'')+original
    if(!ready || market.loading) return ()=>{document.title=original}
    const old=prev.current
    const next=new Set(entries.map(e=>e.key))
    if(friendCount>0) {
      const key='friend:'+friendCount
      next.add(key)
      const before=Array.from(old||[]).find(k=>k.startsWith('friend:'))
      if(old && friendCount>Number(before?.slice(7)||0) && !page.current.id.startsWith('thread:')) {
        const summary='同频交友 · '+friendCount+' 条未读消息'
        if(!document.hidden) page.current.toast(summary)
        if(enabled) void desktopAlert(key+':'+Math.floor(Date.now()/30000),summary,()=>page.current.go('消息'),live)
      }
    }
    for(const t of threads){
      const key='market:'+t.lastId+':'+t.id
      next.add(key)
      if(enabled && old && !old.has(key) && page.current.id!=='messages:'+t.id)
        void desktopAlert(key,'闲置集市 · '+attention(t)+' 条新动态',()=>openChat(page.current,t.id),live)
    }
    for(const e of entries) {
      if(!old || old.has(e.key) || (e.subject?.type==='teams' &&
        (page.current.id===e.subject.target || 'board:'+page.current.id===e.subject.target))) continue
      if(!document.hidden && page.current.page!=='消息') page.current.toast(e.title+' · '+(e.subject?.type==='teams'?e.body:'有新消息'))
      if(enabled) void desktopAlert(e.key,e.subject?.type==='teams'?'临时组队 · 有新动态':'收到新通知',
        ()=>e.subject?.type==='teams'?page.current.go('校园生活','临时组队',e.subject.target):page.current.go('消息','通知'),live)
      break
    }
    prev.current=next
    return ()=>{document.title=original}
  },[ready,entries,friendCount,enabled,market.data,market.loading,count])
  return null
}

export function MessageHub({host}:{host:LiveHost}) {
  const [teams,show]=useState<Team[]>([])
  const [contacts,setContacts]=useState<Contact[]>([])
  const market=useMarket()
  const conversations=host.sub!=='通知'
  useEffect(()=>{
    if(!host.online || !conversations) return
    let revision=0
    const load=async()=>{
      const n=++revision
      if(document.hidden){show([]);setContacts([]);return}
      try {
        const [r,f]=await Promise.all([
          request<{items:Team[]}>('/teams?view=mine',{method:'GET'}).catch(()=>({items:[]})),
          request<Parameters<typeof hasFriendActivity>[0]>('/friendship/status')
            .then(s=>hasFriendActivity(s)
              ? request<{items:Contact[]}>('/friendship/conversations',{method:'GET'})
              : {items:[] as Contact[]})
            .catch(()=>({items:[]})),
        ])
        if(n===revision) {
          show(r.items || [])
          setContacts((f.items||[]).map(({id,peer,at,unread})=>({id,peer,at,unread})))
        }
      } catch { if(n===revision) {show([]);setContacts([])} }
    }
    const stop=subscribeTeams(load)
    const timer=window.setInterval(load,25000)
    window.addEventListener('student-notices-dot',load)
    void load()
    document.addEventListener('visibilitychange',load)
    return ()=>{revision++;clearInterval(timer);stop();document.removeEventListener('visibilitychange',load)
      window.removeEventListener('student-notices-dot',load)}
  },[host.online,conversations])
  return <section className="page message-hub">
    <header><h1 className="page-title">消息</h1><button className="icon" aria-label="通知设置" onClick={()=>host.go('个人设置','消息订阅')}><Settings/></button></header>
    <div className="mode-switch">
      <button aria-pressed={conversations} onClick={()=>host.go('消息')}><MessageCircle size={18}/>会话</button>
      <button aria-pressed={!conversations} onClick={()=>host.go('消息','通知')}><Bell size={18}/>通知</button>
    </div>
    {!conversations?<div className="card padded"><Inbox host={host}/></div>:
     !host.online?<p>请联网后查看会话。</p>:<div className="card thread-list">
      {teams.map(t=><button key={t.id} onClick={()=>host.go('校园生活','临时组队','chat:'+t.id)}>
        <i>{(t.title||'组')[0]}</i><span>{t.title||'我的队伍'}<small>临时组队{t.muted?' · 免打扰':''}{t.waiting?' · '+t.waiting+' 人待审批':''}</small></span>
        {!t.muted && t.unread>0 && <b>{t.unread}</b>}</button>)}
      {market.data?.threads.map(t=><button key={t.id} onClick={()=>openChat(host,t.id)}>
        <Avatar name={t.peer.name} version={t.peer.avatarVersion}/><span>{t.peer.name}<small>{t.state==='pending'?'联系申请 · ':''}{t.title||'闲置集市'}</small></span>
        {t.lastAt>0 && <time>{new Date(t.lastAt).toLocaleString('zh-CN',{month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit'})}</time>}
        {attention(t)>0 && <b>{attention(t)}</b>}</button>)}
      {contacts.map(t=><button key={t.id} onClick={()=>host.go('校园生活','同频交友','thread:'+t.id)}>
        <Avatar name={t.peer.nickname} version={t.peer.avatarVersion}/><span>{t.peer.nickname}<small>同频交友</small></span>
        <time>{new Date(t.at).toLocaleString('zh-CN',{month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit'})}</time>
        {t.unread>0 && <b>{t.unread}</b>}</button>)}
      {!teams.length && !contacts.length && !market.data?.threads.length && <p>暂无会话。加入队伍或在集市联系同学后可从这里继续聊天。</p>}
    </div>}
  </section>
}
