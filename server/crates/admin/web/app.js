import {noticeAdmin} from './notices.js'
import {eventAdmin} from './events.js'
import {charts,dispose} from './charts.js'
import {friendshipAdmin} from './friendship.js'
const $=selector=>document.querySelector(selector)
const root=$('#root'), dlg=$('dialog')
const menu=[
 ['overview','运行总览','M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z'],
 ['resources','资源监控','M3 4h18v13H3z M8 21h8 M12 17v4 M6 11h3l2-4 3 7 2-3h2','服务器监控'],
 ['api','接口性能','M2 12h5l3-8 4 16 3-8h5'],
 ['database','数据库','M3 6a9 3 0 1 0 18 0 9 3 0 1 0-18 0v12a9 3 0 0 0 18 0V6 M3 12a9 3 0 0 0 18 0'],
 ['jobs','任务队列','M4 5h16v4H4z M4 12h16 M4 16h16 M4 20h10'],
 ['alerts','提醒与告警','M4 17h16l-2-4V9a6 6 0 0 0-12 0v4z M10 20q2 3 4 0'],
 ['accounts','用户列表','M9 4a4 4 0 1 0 .01 0 M2 20v-1a7 5 0 0 1 14 0v1 M16 5q6 3 0 6 M18 15q4 1 4 5','用户管理'],
 ['notices','通知管理','M3 5h18v14H3z M3 5l9 8 9-8'],
 ['sources','采集管理','M20 10a8 8 0 0 0-14-4l-2 2 M4 3v5h5 M4 14a8 8 0 0 0 14 4l2-2 M20 21v-5h-5','校园数据'],
 ['articles','信息浏览','M4 3h13v17H4z M17 8h4v10q0 2-2 2h-2 M8 8h5 M8 12h5 M8 16h3'],
 ['events','校园活动','M3 5h18v16H3z M7 3v4 M17 3v4 M3 10h18 M8 15l3 3 5-5'],
 ['teams','临时组队','M3 20v-2a6 6 0 0 1 12 0v2M9 4a4 4 0 1 0 0 8 4 4 0 1 0 0-8M17 7h6M20 4v6','社区管理'],
 ['experiences','经验与求助审核','M4 4h16v16H4z M7 12l3 3 7-7'],
 ['friendship','同频交友','M8 12a4 4 0 1 0 0-8a4 4 0 1 0 0 8M2 20a6 6 0 0 1 12 0M15 4a4 4 0 0 1 0 8M16 14a6 6 0 0 1 6 6'],
 ['feedback','问题反馈','M4 4h16v13H9l-5 4z M12 7v4 M12 13v1','系统管理'],
 ['audit','操作日志','M3 11a9 9 0 1 1 2 7 M3 5v6h6 M12 7v5l4 2'],
 ['security','安全设置','M12 2 4 5v6q0 7 8 11 8-4 8-11V5z M9 12l2 2 4-5']]
const icons=Object.fromEntries(menu.map(([k,,d])=>[k,d]))
Object.assign(icons,{cpu:'M5 5h14v14H5z M9 9h6v6H9z M9 2v3m6-3v3M9 19v3m6-3v3M2 9h3m-3 6h3M19 9h3m-3 6h3',memory:'M2 5h20v12H2z M6 9v4 M10 9v4 M14 9v4 M18 9v4 M6 17v3 M12 17v3 M18 17v3',disk:'M3 14l3-10h12l3 10v6H3z M3 14h18 M7 17h1 M11 17h1',net:'M7 20V4L3 8 M7 4l4 4 M17 4v16l4-4 M17 20l-4-4',moon:'M20 15A9 9 0 0 1 9 3a9 9 0 1 0 11 12z',exit:'M10 4H4v16h6 M9 12h12 M17 8l4 4-4 4',menu:'M3 6h18M3 12h18M3 18h18',arrow:'M5 12h14m-6-6 6 6-6 6'})
const icon=k=>`<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${icons[k]}"/></svg>`
const brand=`<div class="brand"><svg viewBox="0 0 40 40" aria-hidden="true"><rect width="40" height="40" rx="13" fill="#12684f"/><path fill="#d7ef99" d="M9 11Q22 9 20 23Q8 24 9 11"/><path d="M16 30Q19 12 32 9Q33 26 16 30" fill="white"/></svg>有谱 <small>管理后台</small></div>`
const rules={school_access:'教务访问异常，已暂停新增同步',cpu:'CPU 使用率 (%)',memory:'内存使用率 (%)',disk:'磁盘使用率 (%)',connections:'连接使用率 (%)',p95:'接口 P95 (秒)',errors:'服务端错误率 (%)',api_down:'业务服务中断 (秒)',db_down:'数据库中断 (秒)',feed_failure:'失败栏目数',queue:'任务等待 (分钟)',missing:'采样中断 (秒)',no_agent:'采集器未连接'}
const channels={notice:'通知公告',lecture:'学术讲座',abroad:'留学咨询',disclosure:'信息公开',job:'就业信息',internship:'实习信息',startup:'创新创业',fair:'专场招聘'}
const ranges={'15m':'15 分钟','1h':'1 小时','6h':'6 小时','24h':'24 小时','7d':'7 天','15d':'15 天','30d':'30 天','90d':'90 天'}
const esc=v=>String(v??'').replace(/[&<>"']/g,k=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[k]))
const num=(v,d=1)=>v==null||!Number.isFinite(+v)?'暂无数据':(+v).toLocaleString('zh-CN',{maximumFractionDigits:d})
const pct=v=>v==null?'暂无数据':num(v)+'%'
const bytes=v=>{if(v==null)return '暂无数据';let u=0;while(v>=1024&&u<4){v/=1024;u++}return num(v)+' '+['B','KB','MB','GB','TB'][u]}
const stamp=t=>t?new Date(t).toLocaleString('zh-CN',{hour12:false,timeZone:'Asia/Shanghai'}):'暂无记录'
const duration=t=>t==null?'暂无数据':t>=3600?num(t/3600)+' 小时':t>=60?num(t/60)+' 分钟':num(t)+' 秒'
const pill=(s,tone='')=>`<span class="pill ${tone}">${esc(s)}</span>`
const btn=(text,action,value='',style='link')=>`<button class="${style}" data-a="${action}" data-v="${esc(value)}">${text}</button>`
const button=(text,action,value)=>btn(text,action,value,'btn')
const select=(name,list,current='')=>`<select name="${name}" aria-label="${name}">${Object.entries(list).map(([v,t])=>`<option value="${esc(v)}" ${v===current?'selected':''}>${esc(t)}</option>`).join('')}</select>`
const panel=(title,body,action='')=>`<section><div class="head"><h3>${title}</h3>${action}</div>${body}</section>`
const plot=(title,keys,unit='')=>panel(title,`<div class="plot" data-plot="${keys}" data-unit="${unit}"></div>`,`<small>${unit}</small>`)
const pairs=obj=>`<dl>${Object.entries(obj).map(([k,v])=>`<div><dt>${esc(k)}</dt><dd>${esc(v??'暂无数据')}</dd></div>`).join('')}</dl>`
const table=(heads,rows)=>`<div class="scroll"><table><thead><tr>${heads.split('|').map(h=>'<th>'+h+'</th>').join('')}</tr></thead><tbody>${rows.map(r=>'<tr>'+r.map(v=>'<td>'+v+'</td>').join('')+'</tr>').join('')}</tbody></table>${rows.length?'':'<div class="empty">暂无记录</div>'}</div>`
let page='overview',range='1h',filters={},index=1,user='',generation=0,timer,noticeTimer
let active=[],items=[],sources=[],values={},trend
const monitoring=()=>!document.hidden&&(page==='alerts'||!$('[name=range]').hidden)
const refreshSeconds=()=>monitoring()?5:30
function schedule(){
 clearInterval(timer)
 timer=setInterval(()=>load(true),refreshSeconds()*1000)
}
document.addEventListener('visibilitychange',()=>{
 if(!user)return
 schedule()
 if(!document.hidden)load()
})
const notify=text=>{const t=$('#toast');t.textContent=text;t.hidden=false;clearTimeout(noticeTimer);noticeTimer=setTimeout(()=>t.hidden=true,4000)}
async function api(path,body){
 const r=await fetch('/api/v1/admin/'+path,body?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}:{})
 const value=await r.json().catch(()=>({}))
 if(!r.ok){if(r.status===401&&user)login();throw Error(value.error||'请求失败，请稍后重试')}
 return value
}
function login(){
 generation++;clearInterval(timer);dispose();trend=undefined;user='';previous=undefined;tasks=null;active=[];items=[];notices.reset();dlg.close();dlg.replaceChildren()
 root.innerHTML=`<div class="login"><form id="login">${brand}<h1>管理员登录</h1><p>请使用独立管理员账号和验证器动态码。</p>
 <label>管理员账号<input name="username" autocomplete="username" required autofocus></label>
 <label>密码<input name="password" autocomplete="current-password" type="password" required></label>
 <label>动态码<input name="code" autocomplete="one-time-code" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" placeholder="6 位动态码" required></label>
 <button class="primary">登录后台 ${icon('arrow')}</button><p role="alert"></p></form></div>`
 $('#login').onsubmit=async e=>{e.preventDefault();const f=e.target;f.querySelector('button').disabled=true
 try{shell(await api('auth/login',Object.fromEntries(new FormData(f))))}catch(err){f.querySelector('p[role]').textContent=err.message;f.querySelector('button').disabled=false}}
}
function shell(session){
 user=session.username
 root.innerHTML=`<aside>${brand}<nav>${menu.map(([k,t,,g])=>(g?`<small>${g}</small>`:'')+btn(icon(k)+t,'nav',k,'nav')).join('')}</nav><div class="foot">${icon('security')}本机安全连接</div></aside>
 <div class="layout"><header>${btn(icon('menu'),'menu','','mobile')}<span class="crumb">有谱管理后台　 /　 <b id="crumb"></b></span><span id="state"></span>
 ${btn(icon('moon'),'theme')}${btn(icon('alerts')+'<i id="dot"></i>','nav','alerts')}<span class="owner"><strong>管</strong>管理员</span>${btn(icon('exit'),'logout')}</header>
 <main><div class="intro"><h1></h1><div class="tools"><small id="updated"></small>${select('range',ranges,range)}${button(icon('sources')+'刷新','refresh')}</div></div><div id="content"></div></main></div>`
 for(const [k,title] of [['theme','切换深浅色'],['logout','退出登录'],['menu','导航菜单'],['nav','提醒与告警']]){
 const el=$('header [data-a='+k+']');el.title=title;el.setAttribute('aria-label',title)}
 $('[name=range]').onchange=e=>{range=e.target.value;load()}
 navigate(location.hash.slice(1))
}
function navigate(k){
 const target=k.split('/');k=target[0]
 const selected=menu.find(x=>x[0]===k)||menu[0];page=selected[0];index=1;filters={}
 if(page==='friendship'&&['reviews','reports'].includes(target[1]))filters.kind=target[1]
 if(page==='experiences'&&target[1]==='reports')filters.status='reports'
 if(page==='events'&&['published','reports','orgs','invites'].includes(target[1]))filters.kind=target[1]
 document.body.classList.remove('expanded')
 document.querySelectorAll('.nav').forEach(el=>el.classList.toggle('selected',el.dataset.v===page))
 $('h1').textContent=$('#crumb').textContent=selected[1]
 $('[name=range]').hidden=!['overview','api','database','jobs','resources'].includes(page)
 schedule()
 $('#content').innerHTML='<div class="empty">正在读取…</div>'
 load()
}
window.onhashchange=()=>{if(user)navigate(location.hash.slice(1))}
function cards(v){
 const metrics=[['cpu','CPU 使用率',pct(v.cpu),(v.cores?.length||'—')+' 个逻辑核心'],['memory','内存使用率',pct(v.memory),bytes(v.used)+' / '+bytes(v.total)],['disk','磁盘使用率',pct(v.disk),'使用率最高的磁盘'],['net','网络速率',v.rx==null?'暂无数据':bytes(v.rx)+'/s','↑ '+bytes(v.tx)+'/s　↓ 下载']]
 return '<div class="grid four">'+metrics.map(([k,title,val,sub])=>`<section class="metric ${k}"><div>${icon(k)}${title}</div><b>${val}</b><small>${sub}</small><div class="spark" data-plot="${k==='net'?'rx':k}" data-unit=""></div></section>`).join('')+'</div>'
}
function state(r){return !r.permitted?pill('已停用','gray'):r.running?pill(r.paused?'完成后暂停':'采集中','blue'):r.paused?pill('已暂停','gray'):r.last_error?pill(r.last_error==='stale'?'超过两天未更新':'采集异常','red'):r.checked_at?pill('已核实'):pill('待采集','gray')}
const group=(a,b)=>'<div class="grid">'+a+b+'</div>'
const more=(k)=>btn('查看全部 '+icon('arrow'),'nav',k)
function overview(v,o){
 const t=o.summary||{}
 return cards(v)+group(plot('CPU 与内存','cpu,memory','%'),plot('接口响应时间','p50,p95,p99','ms'))+
 '<div class="totals">'+[['accounts','用户总数',t.users],['accounts','有效会话',t.sessions],['articles','校园信息',t.articles],['sources','异常栏目',t.failures]].map(([k,title,val])=>btn(icon(k)+'<span>'+title+'</span><b>'+num(val)+'</b>','nav',k,'total')).join('')+'</div>'+
 '<div class="grid wide">'+panel('校园采集',table('栏目|可见文章|最近核实|状态',sources.map(r=>[esc(r.name),r.articles,stamp(r.checked_at),state(r)])),more('sources'))+
 '<div>'+panel('当前告警',active.length?active.map(a=>`<div class="entry">${severity(a)} <b>${esc(rules[a.key]||a.key)}</b><small>${stamp(a.started)}</small></div>`).join(''):'<div class="empty">暂无活动告警</div>',more('alerts'))+
 panel('最近操作',(o.audit||[]).map(x=>`<div class="entry">${esc(actions[x.action]||x.action)}<small>${stamp(x.at)}</small></div>`).join('')||'<div class="empty">暂无记录</div>',more('audit'))+'</div></div>'
}
function resources(v){
 return cards(v)+group(panel('主机信息',pairs({'系统':v.os,'开机时间':stamp(v.boot*1000),'运行时长':duration(v.uptime),'可用内存':bytes(v.free),'累计接收':bytes(v.totalRx),'累计发送':bytes(v.totalTx)})),
 panel('Rust 业务服务',pairs({'运行状态':v.api?'在线':'未连接','CPU 占整机':pct(v.api_cpu),'常驻内存':bytes(v.api_memory),'运行时长':duration(v.api_uptime)})))+
 panel('逻辑核心','<div class="cores">'+(v.cores||[]).map((c,i)=>`<div>CPU ${i+1} <b>${pct(c)}</b><meter value="${c}" max="100"></meter></div>`).join('')+'</div>')+
 group(plot('主机与业务 CPU','cpu,api_cpu','%'),plot('网络速率','rx,tx','MB/s'))+
 panel('磁盘',table('分区|容量|剩余|使用率|读取|写入',(v.drives||[]).map(x=>[esc(x.name),bytes(x.total),bytes(x.free),pct(x.pct),bytes(x.read)+'/s',bytes(x.write)+'/s'])))+
 group(plot('磁盘读写','read,write','MB/s'),plot('业务进程内存','api_memory','MB'))+
 panel('Docker 容器',v.containers?table('容器|状态|CPU|内存|重启次数',v.containers.map(c=>[esc(c.name),esc(c.state),esc(c.cpu||'—'),esc(c.memory||'—'),esc(c.restarts)])):'<div class="empty">Docker 暂不可用</div>')
}
function performance(v,h){
 const stats=h?.stats||[],codes=stats.filter(x=>x.metric.status),total=codes.reduce((a,x)=>a+(+x.value[1]),0)
 const ratio=re=>total?pct(100*codes.reduce((a,x)=>a+(re.test(x.metric.status)?+x.value[1]:0),0)/total):'暂无数据'
 return panel('请求统计',pairs({'时段请求量（估算）':codes.length?num(total,0):'暂无数据','成功率 (2xx)':ratio(/^2/),'错误率 (4xx / 5xx)':ratio(/^[45]/),'当前并发':v.api?.youpu_inflight_now}))+
 group(plot('每秒请求','qps','次/s'),plot('接口耗时','avg,p50,p95,p99','ms'))+
 group(plot('服务端错误率','error_percent','%'),plot('并发请求','inflight_now','次'))+
 group(panel('最慢接口',table('路由模板|平均耗时',stats.filter(x=>x.metric.route&&isFinite(+x.value[1])).sort((a,b)=>b.value[1]-a.value[1]).map(x=>[esc(x.metric.route),num(1000*x.value[1])+' ms']))),
 panel('状态码分布',table('HTTP|请求数（估算）',codes.map(x=>[esc(x.metric.status),num(x.value[1],0)]))))
}
function database(v){
 const d=v.db,a=v.api
 return (d?panel('PostgreSQL',pairs({'数据库大小':bytes(d.size),'探测耗时':num(d.probe,2)+' ms','实例连接':d.connections+' / '+d.max,'活跃连接':d.active,'空闲连接':d.idle,'连接池使用 / 总计':a?(a.youpu_pool_size-a.youpu_pool_idle)+' / '+a.youpu_pool_size:'暂无数据','提交':d.commits,'回滚':d.rollbacks,'等待锁':d.locks,'死锁':d.deadlocks})):'<section>数据库暂不可用</section>')+
 group(plot('数据库连接使用率','connections','%'),panel('主要业务表',table('表名|占用',(d?.tables||[]).map(x=>[esc(x.name),bytes(x.bytes)]))))
}
function jobs(o){
 const j=o.jobs||{}
 return panel('个人教务任务 · 脱敏汇总',pairs({'等待执行':j.queued,'运行中':j.running,'已完成':j.done,'失败':j.failed,'部分完成':j.partial,'等待验证':j.verification,'可执行任务最长等待':duration(j.oldest)}))+
 group(plot('队列最长等待','wait','秒'),plot('公开采集异常','failed','栏'))+
 panel('公共栏目任务',table('栏目|最近尝试|耗时|15 天成功率|新增|更新|详情失败|待补正文|下次检查',sources.map(s=>[esc(s.name),stamp(s.attempt),duration(s.seconds),pct(s.rate),num(s.added),num(s.changed),num(s.failed),s.pending,s.paused?'已暂停':stamp(s.next_check)])),more('sources'))
}
function collectorList(rooms){
 const states={waiting:'等待今天首次进入新教务平台',outside_term:'非教学期',running:'采集中',done:'已更新',interrupted:'采集中断，保留上次结果',failed:'采集失败，保留上次结果'}
 const info=panel('空闲教室 · 威海校区',pairs({'今日状态':states[rooms?.state]||'暂时无法读取','上次成功':stamp(rooms?.checked_at)})+
   '<p>教学期内，每天首次有人成功进入新教务平台时，系统会顺带更新全校空闲教室。公共库只保存教室和空闲时段。</p>')
 if(!items.length)return info
 const rows=items.map(r=>[esc(r.alias),r.state==='removing'?'清理中':'已停用',r.state==='removing'?'—':btn('移除','collector-remove',r.id)])
 return info+panel('旧采集配置','<p>这些账号已停止自动登录。移除旧配置不会影响个人档案或公共数据更新。</p>'+table('别名|状态|操作',rows))
}
function sourceList(){
 return panel('校园公开信息',table('栏目|状态|文章|新增|待补正文|最近心跳|上次成功|下次检查|操作',sources.map(s=>[btn(esc(s.name),'source',s.channel),state(s),s.articles,num(s.added),s.pending,stamp(s.heartbeat),stamp(s.checked_at),!s.permitted?'—':s.paused?'已暂停':stamp(s.next_check),(s.permitted?button(s.paused?'恢复':'暂停','pause',s.channel):'')+button(s.permitted?'停用':'启用','source-enable',s.channel)])),'<small>八个公开栏目按各自配置匿名采集，每天北京时间 08:00 至 20:00 每整点更新，按原发布日期保留七个月</small>')+panel('失败原因',table('栏目|最近错误',sources.filter(x=>x.last_error).map(s=>[esc(s.name),esc(s.last_error==='stale'?'超过两天未更新':s.last_error)])))
}
const actions={events:'校园活动','notices/publish':'发布通知','notices/withdraw':'撤回通知','notices/receipts':'查看个人回执','auth/login':'管理员登录','auth/logout':'退出登录','auth/init':'初始化','auth/verify':'身份验证','auth/enroll':'开始绑定','auth/confirm':'验证器已更新','auth/password':'修改密码','accounts/status':'变更账号状态','accounts/revoke':'撤销会话','sources/pause':'调整采集','alerts/update':'处理告警','thresholds/update':'修改阈值'}
const severity=a=>pill(({critical:'严重',warning:'警告',info:'提示'})[a.level]||a.level,({critical:'red',warning:'orange',info:'blue'})[a.level])
Object.assign(actions,{'auth/review-device':'签发审核配对码','review-devices/revoke':'撤销审核手机','moderation/pair':'手机配对','moderation/approve':'手机审核通过','moderation/return':'手机退回修改','moderation/remove':'手机删除帖子','sources/enable':'启停采集来源','collectors/remove':'移除旧采集配置'})
function listing(){
 const filter=(name,options)=>select(name,options,filters[name])
 let controls='',content=''
 if(page==='notices')return notices.render(items,index)
 if(page==='events')return events.render(items,filters,index,tasks)
 if(page==='feedback'){
    const kinds={bug:'功能异常',suggestion:'改进建议',other:'其他'}
    const platforms={harmony:'鸿蒙',android:'Android'}
    controls=filter('kind',{'':'全部类型',...kinds})
    content=table('类型|反馈内容|平台与版本|提交时间',items.map(x=>[
      pill(kinds[x.category]),'<div class="review-copy body">'+esc(x.content)+'</div>',
      esc(platforms[x.platform]??x.platform)+' '+esc(x.version),stamp(x.created)]))
 }else if(page==='teams'){
    controls=filter('status',{'':'招募待审',reports:'待处理举报'})
    content=table('操作|招募或举报依据|时间',items.map(x=>[
      button(x.report?'处理举报':'审核招募','team-review',x.id),
      '<div class="review-copy"><strong>'+esc(x.title)+'</strong><div>'+esc(x.body)+'</div></div>',stamp(x.created)]))
 }else if(page==='experiences'){
    controls=filter('status',{'':'待审核',reports:'待处理举报'})
    content=table('处理|标题与内容|类型|范围|提交时间',items.map(x=>[
        button(x.reason?'查看并处理':'查看并审核','moderate',x.id),
        '<div class="review-copy"><strong>'+esc(x.title)+'</strong><div>'+esc(x.body)+'</div></div>',
        pill(x.kind==='help'?'求助':'经验'),esc(x.colleges.join('、')||'全校'),stamp(x.created)]))
 }else if(page==='alerts'){
    controls=filter('status',{'':'全部状态',active:'活动中',resolved:'已恢复'})+filter('q',{'':'所有告警',...rules})
    content=table('级别|告警|开始时间|恢复时间|处理状态|操作',items.map(a=>[severity(a),a.id?btn(esc(rules[a.key]||a.key),'detail',a.id):esc(rules[a.key]||a.key),stamp(a.started),a.resolved?stamp(a.resolved):'—',a.resolved?pill('已恢复'):Date.parse(a.muted_until)>Date.now()?pill('已静默','gray'):a.confirmed?pill('已确认','blue'):pill('待处理','orange'),a.resolved||!a.id?'—':btn('确认','confirm',a.id)+btn('静默 1 小时','mute',a.id)]))
 }else{
    controls=`<input name="q" type="search" placeholder="${page==='accounts'?'用户名或编号':page==='audit'?'操作、对象或原因':'标题或发布单位'}" value="${esc(filters.q)}">`
    if(page==='accounts'){
        controls+=filter('kind',{'':'全部类型',user:'普通账号',school:'教务直登'})+filter('status',{'':'全部状态',enabled:'正常',disabled:'已禁用'})
        content=table('编号|账号|类型|注册时间|有效会话|状态|操作',items.map(a=>['#'+a.id,esc(a.username||'已脱敏'),a.kind==='user'?'普通账号':'教务直登',a.registered_at?stamp(a.registered_at):'未知',a.sessions,a.disabled?pill('已禁用','red'):pill('正常'),btn('管理会话','sessions',a.id)+(a.kind==='user'?btn(a.disabled?'恢复':'禁用','disable',a.id):'')]))
    }else if(page==='articles'){
        controls+=filter('channel',{'':'全部栏目',...channels})
        content=table('标题|栏目|发布单位|发布时间',items.map(a=>[btn(esc(a.title),'article',a.id),esc(channels[a.channel]),esc(a.publisher||'—'),stamp(a.published)]))
    }else content=table('操作时间|管理员|操作|对象|原因|结果',items.map(x=>[stamp(x.at),esc(x.actor),esc(actions[x.action]||x.action),esc(x.target),esc(x.reason),x.success?pill('成功'):pill('失败','red')]))
 }
 return (page==='alerts'?taskPanel():'')+'<section><form id="search">'+controls+'<button class="primary">查询</button></form>'+content+`<div class="pager">${index>1?button('上一页','prev'):''}第 ${index} 页${items.length===20?button('下一页','next'):''}</div></section>`
}
function security(devices){
 return group(panel('管理员安全',pairs({'当前管理员':user,'验证方式':'密码 + 验证器动态码'})+button('修改密码','password')+button('重新绑定验证器','enroll')),panel('桌面通知','<p>管理页面打开时通知新增待办、告警和恢复情况。</p>'+button('授权桌面通知','notify')))+
 panel('管理员手机','<p>普通管理员可审核投稿、搜索和下架已发布帖子。超级管理员还可查看用户反馈，处理举报和交友申诉。修改管理员密码或重新绑定验证器会撤销全部手机授权。</p>'+button('配对审核手机','review-pair')+
 table('设备|账号|角色|签发时间|状态|操作',devices.map(d=>[esc(d.label),esc(d.account??'未绑定账号'),d.role==='super_admin'?pill('超级管理员'):'普通管理员',stamp(d.created),d.paired?'已配对':'等待配对',btn('撤销','review-revoke',d.id)])))+
 panel('告警规则',table('监控项|触发阈值|持续条件|操作',values.map(v=>[esc(rules[v.key]),v.value,['cpu','memory','connections','p95','errors'].includes(v.key)?'连续 5 分钟'+(v.key==='errors'?'，至少 20 次请求':''):'超过阈值',btn('编辑','threshold',v.key)])))
}
const taskKinds={events:['校园活动待审','events'],eventReports:['活动举报与纠错','events/reports'],posts:['经验与求助待审','experiences'],reports:['经验举报','experiences/reports'],reviews:['交友资料待审','friendship/reviews'],appeals:['交友举报与申诉','friendship/reports'],sources:['采集失败或检查超期','sources'],rooms:['今日空闲教室未能更新','sources'],jobs:['近 24 小时任务失败或待核验','jobs']}
let tasks=null,previous
function taskPanel(){
 if(!tasks)return panel('待处理事项','<p class="warn">暂时无法读取</p>')
 const entries=Object.entries(taskKinds).filter(([k])=>tasks[k]>0)
 return panel('待处理事项',entries.length?entries.map(([k,[label,path]])=>'<div class="entry">'+pill(tasks[k],'orange')+btn(label+'　→','nav',path)+'</div>').join(''):'<div class="empty">没有待处理事项</div>')
}
function updateTasks(data){
 if(tasks&&data&&window.Notification&&Notification.permission==='granted'){
   for(const [k,[label,path]] of Object.entries(taskKinds)){
     if(data[k]>(tasks[k]||0)){
       const note=new Notification('有谱 · '+label,{body:'当前 '+data[k]+' 项',tag:'youpu-task-'+k})
       note.onclick=()=>{window.focus();if(user)location.hash=path;note.close()}
     }
   }
 }
 tasks=data||null
 const count=active.filter(a=>!a.confirmed&&!(Date.parse(a.muted_until)>Date.now())).length+Object.values(tasks||{}).reduce((sum,n)=>sum+n,0)
 const badge=$('#dot')
 badge.hidden=!count
 badge.textContent=count>99?'99+':String(count)
 badge.parentElement.setAttribute('aria-label','提醒与告警，待处理 '+count+' 项')
}
function notifications(list){
 const now=new Map(list.map(a=>[a.key,a]))
 if(window.Notification&&Notification.permission==='granted'&&previous){
    for(const [id,a] of now)if(!previous.has(id)&&!a.confirmed&&!(Date.parse(a.muted_until)>Date.now()))new Notification('有谱 · 服务器告警',{body:rules[a.key],tag:'youpu-'+id})
    for(const [id,a] of previous)if(!now.has(id)&&!(Date.parse(a.muted_until)>Date.now()))new Notification('有谱 · 已恢复',{body:rules[a.key],tag:'youpu-'+id})
 }
 previous=now
}
async function load(quiet=false){
 const tick=++generation
 const listPage=['notices','events','accounts','articles','alerts','audit','feedback','teams','experiences','friendship','sources'].includes(page)
 const resource=monitoring()?'resources?live=true':'resources'
 const history='history?range='+range
 const cached=quiet&&trend?.path===history&&Date.now()<trend.until
 const requests=[resource,'alerts?status=active','tasks']
 if(!document.hidden&&!$('[name=range]').hidden&&!cached)requests.push(history)
 if(['overview','jobs','sources'].includes(page))requests.push('overview')
 if(listPage)requests.push(page==='sources'?'collectors':page+'?'+new URLSearchParams({...filters,page:index}))
 if(page==='security')requests.push('thresholds','review-devices')
 const byPath=new Map(requests.map(p=>[p,null]))
 for(const p of byPath.keys())byPath.set(p,api(p))
 const results=await Promise.allSettled(requests.map(p=>byPath.get(p)))
 if(tick!==generation||!user)return
 const result=k=>results[requests.indexOf(k)]?.value
 const v=result(resource)||{},h=cached?trend.data:result(history),o=result('overview')
 if(!cached&&h){
    const ttl={'15m':5,'1h':10,'6h':60,'24h':240}[range]||300
    trend={path:history,data:h,until:Date.now()+ttl*1000}
 }
 if(result('alerts?status=active')){active=result('alerts?status=active').items;notifications(active)}
 updateTasks(result('tasks'))
 $('#state').innerHTML=!v.sample_time?pill('等待采样','gray'):!v.db?pill('数据库离线','red'):!v.api?pill('业务未连接','orange'):pill('服务在线')
 $('#updated').textContent=refreshSeconds()+' 秒刷新 · '+new Date().toLocaleTimeString('zh-CN',{hour12:false})
 const missing=results.find(r=>r.status==='rejected')
 const fail=result('alerts?status=active')?.offline?'<p class="warn">数据库离线，仅显示实时告警。历史及处理操作将在重连后恢复。</p>':missing?`<p class="warn">${esc(missing.reason.message)}，部分数据不可用</p>`:''
 if(document.hidden||quiet&&(dlg.open||document.querySelector('main form:focus-within')))return
 const offsets=[...document.querySelectorAll('.scroll')].map(x=>x.scrollLeft)
 sources=o?.sources||[];items=listPage?results.at(-1).value?.items||[]:[];values=result('thresholds')?.items||[]
 const view=({overview:()=>overview(v,o||{}),resources:()=>resources(v),api:()=>performance(v,h),database:()=>database(v),jobs:()=>jobs(o||{}),sources:sourceList,security:()=>security(result('review-devices')?.items||[])})[page]||listing
 const plots=cached?[...document.querySelectorAll('[data-plot]')]:[]
 if(!plots.length)dispose()
 $('#content').innerHTML=fail+(page==='sources'?collectorList(result('collectors')?.rooms):'')+(page==='friendship'?friendship.render(results.at(-1).value,filters,index):view())
 document.querySelectorAll('.scroll').forEach((x,i)=>x.scrollLeft=offsets[i]||0)
 if(plots.length)document.querySelectorAll('[data-plot]').forEach((x,i)=>x.replaceWith(plots[i]))
 else charts(h,range)
}
const input=(name,label,type='text',extra='')=>`<label>${label}<input name="${name}" type="${type}" required ${extra}></label>`
dlg.addEventListener('close',()=>{const password=dlg.querySelector('input[name=password]');if(password)password.value=''})
function modal(title,body,apply){
 dlg.innerHTML=`<form><div class="head"><h3>${esc(title)}</h3><button type="button" data-a="close" aria-label="关闭">×</button></div>${body}<p role="alert"></p>${apply?'<button class="primary">确认操作</button>':''}</form>`
 if(!dlg.open)dlg.showModal()
 dlg.querySelector('form').onsubmit=async e=>{
    e.preventDefault();if(!apply)return
    const form=e.target;form.querySelector('.primary').disabled=true
    try{await apply(Object.fromEntries(new FormData(form)))
      if(form.isConnected){dlg.close();notify('操作已完成');if(user)load()}}
    catch(err){form.querySelector('[role]').textContent=err.message;form.querySelector('.primary').disabled=false}
 }
}
function confirmAction(title,desc,path,body,fields=''){
 modal(title,'<p>'+esc(desc)+'</p>'+fields+input('reason','操作原因','text','maxlength="150"'),async data=>{
    if('value'in data)data.value=Number(data.value)
    await api(path,{...body,...data})
 })
}
function reviewModal(title,body,path,id,report=false){
 const choices=report&&path==='teams'?{'':'请选择操作',hide:'下架队伍',suspend:'暂停被举报人的组队权限',dismiss:'驳回举报'}:report?{'':'请选择操作',hide:'隐藏被举报内容',dismiss:'驳回举报'}:{'':'请选择操作',approve:'通过审核',return:'退回修改'}
 const label=report?'处理说明':path==='friendship'?'操作原因（通过时选填，请勿填写私人内容）':'处理说明（通过时选填，退回时作者可见）'
 modal(title,body+select('action',choices)+input('reason',label,'text','maxlength="150"'),data=>{
    if(!data.action)throw Error('请选择操作')
    if(data.action==='approve'&&!data.reason.trim())data.reason='审核通过'
    return api(path,{id,...data})
 })
 const action=dlg.querySelector('[name=action]')
 action.onchange=()=>{dlg.querySelector('[name=reason]').required=action.value!=='approve'}
}
const notices=noticeAdmin({esc,btn,button,select,panel,pairs,pill,table,stamp,modal,confirmAction,api,dlg})
const events=eventAdmin({esc,btn,button,pill,stamp,input,modal,api,dlg})
const friendship=friendshipAdmin({reviewModal,esc,btn,button,select,panel,pairs,pill,table,stamp,input,modal,confirmAction,api})
async function action(a,k){
 if(a.startsWith('event-'))return events.action(a.slice(6),k,items,filters)
 if(a==='team-review'){
   const row=items.find(x=>x.id===k)
   return reviewModal(row.title,'<p>'+esc(row.body)+'</p>','teams',k,row.report)
 }
 if(a.startsWith('notice-'))return notices.action(a.slice(7),k,items)
 if(a.startsWith('friend-'))return friendship.action(a.slice(7),k)
 const id=Number(k),row=items.find(x=>x.id===id),s=sources.find(x=>x.channel===k)
 if(a==='collector-remove'&&row)return confirmAction('移除旧配置 · '+row.alias,'清除旧采集账号保存的密码和专用浏览器会话，保留个人档案。','collectors/remove',{id})
 switch(a){
 case 'nav':if(location.hash.slice(1)!==k)location.hash=k;else document.body.classList.remove('expanded');break
 case 'menu':document.body.classList.toggle('expanded');break
 case 'refresh':await load();break
 case 'moderate':{
    const status=filters.status||''
    const x=(await api('experiences?'+new URLSearchParams({id:k,status}))).items[0]
    if(!x)throw Error('该记录已处理，请刷新')
    reviewModal(x.title,pairs({'栏目':x.kind==='help'?'求助':'经验','分类':x.categories.join('、'),'范围':x.colleges.join('、')||'全校'})+
        (x.reason?'<p class="warn">'+(x.reply?'发言':'主帖')+'被举报 · '+esc(x.reason)+'</p>':'')+
        '<div class="body review-body">'+esc(x.body)+'</div>'+
        (x.photos||[]).map(j=>'<img class="review-photo" alt="投稿配图" src="data:image/jpeg;base64,'+esc(j)+'">').join(''),
        'experiences',k,!!x.reason)
    break
 }
 case 'theme':localStorage.theme=document.body.dataset.theme=document.body.dataset.theme==='dark'?'light':'dark';await load();break
 case 'next':case 'prev':index+=a==='next'?1:-1;await load();break
 case 'close':dlg.close();break
 case 'logout':await api('auth/logout',{});login();break
 case 'source':modal(s.name,pairs({'最近尝试':stamp(s.attempt),'最近核实':stamp(s.checked_at),'下次检查':stamp(s.next_check),'执行耗时':duration(s.seconds),'成功率':pct(s.rate),'新增':s.added,'更新':s.changed,'失败':s.failed,'待补正文':s.pending,'最近错误':s.last_error||'无'}));break
 case 'source-enable':confirmAction(s.permitted?'停用栏目':'启用栏目',s.name+(s.permitted?' 将停止采集并移除已存文章，若需保留请使用暂停。':' 将在北京时间 08:00 至 20:00 每整点更新，白天漏跑只补当轮。'),'sources/enable',{channel:k,enabled:!s.permitted});break
 case 'pause':confirmAction(s.paused?'恢复采集':'暂停采集',s.name+(s.paused?' 将按原计划检查，到期时补采。':' 将停止领取新任务，在途任务继续，原有文章按原规则保留。'),'sources/pause',{channel:k,paused:!s.paused});break
 case 'article':{
    const x=(await api('articles?id='+encodeURIComponent(k))).items[0]
    if(!x)throw Error('内容已不可用')
    modal(x.title,pairs({'发布单位':x.publisher,'发布时间':stamp(x.published),...x.facts})+'<p class="body">'+esc(x.body||'暂无公开正文')+'</p>'+(/^https?:\/\//i.test(x.link)?`<a href="${esc(x.link)}" rel="noopener noreferrer" target="_blank">查看原文 ↗</a>`:''))
    break}
 case 'disable':confirmAction(row.disabled?'恢复账号':'禁用账号',row.username+(row.disabled?' 恢复后需重新登录。':' 将撤销所有平台会话并禁止登录。'),'accounts/status',{id,disabled:!row.disabled});break
 case 'sessions':{
    const list=(await api('sessions?id='+id)).items
    modal('账号 #'+id+' · 有效会话',table('登录方式|失效时间|操作',list.map(x=>[x.school?'教务':'普通',stamp(x.until),btn('下线','revoke',id+':'+x.session)]))+(list.length?button('全部下线','revoke',id):''));break}
 case 'revoke':{const [uid,session]=k.split(':');confirmAction('强制下线','账号 #'+uid+' 即将撤销'+(session?'指定':'全部')+'平台会话。','accounts/revoke',{id:+uid,session});break}
 case 'detail':modal(rules[row.key],pairs({'告警级别':row.level,'开始':stamp(row.started),'恢复':stamp(row.resolved),'确认':row.confirmed?'已确认':'未确认','静默至':stamp(row.muted_until)}));break
 case 'confirm':case 'mute':confirmAction(a==='mute'?'静默一小时':'确认告警',rules[row.key],'alerts/update',{id,action:a});break
 case 'threshold':confirmAction('修改阈值',rules[k],'thresholds/update',{key:k},input('value','新阈值','number',`min="0" step="any" value="${values.find(v=>v.key===k).value}"`));break
 case 'notify':notify(window.Notification&&await Notification.requestPermission()==='granted'?'已开启桌面通知':'通知不可用，请检查浏览器权限和证书');break
 case 'review-revoke':confirmAction('撤销手机授权','该手机的全部权限和未领取的配对码会立即失效。','review-devices/revoke',{id:k});break
 case 'review-pair':{
    modal('配对审核手机',input('label','设备名称','text','maxlength="40"')+
       '<label>角色'+select('role',{admin:'普通管理员',super_admin:'本人（超级管理员）'})+'</label>'+
       '<label>管理员账号<input name="account" maxlength="40" placeholder="留空使用设备名称"></label>'+
       '<p>超级管理员可查看用户反馈、举报与交友申诉，仅限配对本人的手机。</p>'+input('password','管理员密码','password')+
       input('code','新的 6 位动态码','text','pattern="[0-9]{6}" inputmode="numeric"'),async data=>{
        if(!data.account?.trim())delete data.account
        const r=await api('auth/review-device',data)
        const target=data.role==='super_admin'?'超级管理员配对码，仅限本人手机。':'普通管理员配对码。'
        modal('在「问小懂管理」输入配对码','<p>'+target+'5 分钟内使用一次，请勿转发。</p><code>'+esc(r.code.match(/.{4}/g).join(' '))+'</code>')
        dlg.addEventListener('close',()=>{dlg.replaceChildren();load()},{once:true})
    })
    const role=dlg.querySelector('[name=role]'),account=dlg.querySelector('[name=account]')
    let ordinary=''
    role.onchange=()=>{
       if(!account.disabled)ordinary=account.value
       account.disabled=role.value==='super_admin'
       account.value=account.disabled?user:ordinary
    }
    break}
 case 'password':case 'enroll':{
    const code=input('code','新的 6 位动态码','text','pattern="[0-9]{6}" inputmode="numeric"')
    modal(a==='password'?'修改密码':'重新绑定验证器',input('password','当前密码','password')+(a==='password'?input('nextPassword','新密码（8–128 位）','password','minlength="8"'):'')+code,async data=>{
        const r=await api('auth/'+a,data)
        if(a==='password')login()
        else modal('扫描二维码，5 分钟内确认',`<img alt="验证器二维码" src="data:image/svg+xml,${encodeURIComponent(r.qr)}">`+code,async data=>{await api('auth/confirm',data);login()})
    });break}
 }
}
document.addEventListener('submit',e=>{if(e.target.id==='search'){e.preventDefault();filters=Object.fromEntries(new FormData(e.target));index=1;load()}})
document.addEventListener('click',e=>{
 const b=e.target.closest('[data-a]');if(!b)return
 e.preventDefault();action(b.dataset.a,b.dataset.v).catch(e=>notify(e.message))
})
document.body.dataset.theme=localStorage.theme||(matchMedia('(prefers-color-scheme:dark)').matches?'dark':'light')
api('auth/session').then(shell).catch(login)
