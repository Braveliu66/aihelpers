'use strict'
const {graphs,dependencies,changes,patterns}=data
const $=sel=>document.querySelector(sel)
const main=$('main')
const esc=value=>String(value).replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;')
const page=()=>{try{return decodeURIComponent(location.hash.slice(1))}catch{return ''}}
const byFile=f=>graphs.find(d=>d.file===f)
const flow=domain=>byFile(domain+'/flow.mmd')
const icons={
  menu:'M4 6h16M4 12h16M4 18h16',down:'M5 9l7 7 7-7',close:'M6 6l12 12M6 18 18 6',
  search:'M18 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0M16 15l5 6',
  branch:'M6 4v12m0 0c0-7 12-1 12-9M9 18a3 3 0 1 1-6 0 3 3 0 1 1 6 0M21 5a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
  context:'M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z',
  network:'M9 3h6v5H9zM2 16h6v5H2zM16 16h6v5h-6zM12 8v4m-7 4v-4h14v4',
  evidence:'M9 4H5v17h14V4h-4M9 2h6v5H9zM8 13l3 3 5-6',
  patterns:'M3 3h12v12H3zM9 15v6h12V9h-6M9 15V9h6',
  lab:'M9 3h6M10 3v7L4 20q0 1 2 1h12q2 0 2-1l-6-10V3M7 15h10',
  code:'M7 7l-5 5 5 5M17 7l5 5-5 5M14 4l-4 16',
  download:'M12 3v12m-5-5 5 5 5-5M4 16v5h16v-5',
  zoom:'M12 5v14M5 12h14',minus:'M5 12h14',fit:'M3 9V3h6m6 0h6v6m0 6v6h-6m-6 0H3v-6M8 8h8v8H8z',
  focus:'M3 9V3h6m6 0h6v6m0 6v6h-6m-6 0H3v-6',open:'M10 5H4v15h15v-6M13 3h8v8M10 14 21 3',
  detail:'M3 4h18v16H3zM14 4v16',lock:'M5 10h14v11H5zM8 10V7a4 4 0 0 1 8 0v3M12 14v3',
  home:'M3 11l9-8 9 8m-16-2v12h5v-7h4v7h5V9',mail:'M3 5h18v14H3zM3 6l9 7 9-7',
  db:'M3 6a9 3 0 1 0 18 0 9 3 0 0 0-18 0M3 6v12a9 3 0 0 0 18 0V6M3 12a9 3 0 0 0 18 0',
  school:'M2 8l10-5 10 5-10 5zM6 10v7q6 5 12 0v-7M22 8v8',
  calendar:'M4 6h16v15H4zM4 11h16M8 3v5M16 3v5M8 15h3',
  book:'M12 6Q6 3 3 5v14q4-2 9 1 5-3 9-1V5q-4-2-9 1v14',
  time:'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M12 6v6l4 2',
  spark:'M10 3q0 8 8 9-8 1-8 9-1-8-8-9 7-1 8-9M19 2v6m-3-3h6',
  users:'M14 8A4 4 0 1 1 6 8a4 4 0 1 1 8 0M3 21v-2q0-5 7-5t7 5v2M18 5q5 3 0 6m1 4q3 1 3 5',
  screen:'M3 4h18v13H3zM12 17v4m-5 0h10',phone:'M6 2h12v20H6zM11 19h2',
  server:'M3 4h18v6H3zM3 14h18v6H3zM6 7h1M6 17h1',pulse:'M2 12h5l3-8 4 16 3-8h5',
  globe:'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0M2 12h20M12 2q-8 10 0 20 8-10 0-20',
  file:'M5 2h9l5 5v15H5zM14 2v6h5M9 12h6M9 16h6'
}
const icon=(id,size=17)=>`<svg class="ico" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true"><path d="${icons[id]||icons.file}"/></svg>`
const symbol={access:'lock',home:'home',messages:'mail',browse:'db',academic:'school',campus:'book',daily:'calendar',tasks:'evidence',planning:'calendar',focus:'time',journal:'book',library:'db',assistant:'spark',memory:'db',companion:'spark',events:'calendar',teams:'users',shares:'branch',experience:'book',market:'context',friendship:'users',admin:'lock',ops:'pulse'}
const nav=[['context.mmd','network','架构图谱','图谱'],['changes','branch','变更分析','变更'],['tests','evidence','验证中心','验证'],['platforms','screen','多端对照','多端'],['patterns','patterns','共性分析','共性'],['sandbox','lab','演进沙盘','沙盘']]
const statusNames={passed:'已通过',failed:'失败',unknown:'无报告',stale:'已过期',skipped:'已跳过'}
const badge=(name,cls='')=>`<span class="pill ${cls}">${esc(name)}</span>`
const fileLink=(path,label=path)=>`<a target="_blank" rel="noopener" href="../../${esc(encodeURI(path))}" title="${esc(path)}">${esc(label)}</a>`
const jump=(file,text)=>`<a href="#${esc(file)}">${esc(text)}</a>`
const graphLink=d=>`<a href="#${d.file}">${icon(symbol[d.domain]||'network')}${esc(d.label)}</a>`
const btn=(id,text,key,cls='btn')=>`<button class="${cls}" id="${id}" title="${text}" aria-label="${text}">${icon(key)}${cls.includes('btn')?text:''}</button>`
const platforms=d=>[...new Set(d.refs.map(p=>({Android:'Android',web:'学生 Web',harmony:'鸿蒙',server:'Rust'})[p.split('/')[0]]).filter(Boolean))]
const summary=s=>`<div class="stats">${s.map(([label,n])=>`<div class="card"><small>${label}</small><b>${n}</b></div>`).join('')}</div>`
const indexedTests=new Map()
for(const d of graphs)for(const t of d.tests){
  const key=t.path+'|'+t.name
  if(!indexedTests.has(key))indexedTests.set(key,{...t,files:[]})
  indexedTests.get(key).files.push(d.file)
}
const tests=[...indexedTests.values()]
const testBadge=t=>badge(statusNames[t.status],t.status)
let current=graphs[0], generation=0, scale=1, serial=0
const query=$('input')
query.placeholder='搜专题、业务或源码'
query.setAttribute('aria-label',query.placeholder)
for(const el of document.querySelectorAll('[data-icon]')) el.innerHTML=icon(el.dataset.icon)
$('#branch').innerHTML=icon('branch')+'<span class="truncate">'+esc(data.branch)+'</span> · '+esc(data.revision)
$('#branch').title=data.branch+' · '+data.revision+' 工作区'
$('#total').innerHTML=`<i></i>本地图谱　${graphs.length} 张图 · ${graphs.filter(g=>g.file.endsWith('/flow.mmd')).length} 个域`
const groups=Object.groupBy(graphs,d=>d.group)
const topics=graphs.flatMap(g=>(g.topics||[]).map(t=>({name:t.name,graph:g})))
const selectedTopic=()=>topics.find(t=>page()==='topic/'+t.name)
function menu(){
  const q=query.value.trim().toLowerCase()
  const selected=selectedTopic()
  const matches=topics.filter(t=>t.name.toLowerCase().includes(q))
    .sort((a,b)=>Number(b.name.toLowerCase()===q)-Number(a.name.toLowerCase()===q))
  let html=matches.length?`<details ${q||selected?'open':''}><summary>${icon('down')}专题阅读<small>${matches.length}</small></summary>
    ${matches.map(t=>`<a href="#topic/${encodeURIComponent(t.name)}" class="${t===selected?'active':''}">${icon('book')}${esc(t.name)}</a>`).join('')}</details>`:''
  for(const [group,list] of Object.entries(groups)){
    const sorted=list.filter(g=>!g.file.includes('/impl/')).flatMap(d=>[d,...list.filter(t=>t.domain===d.domain&&t.file.includes('/impl/'))])
    const hits=sorted.filter(g=>!q||[g.group,g.file,g.title,g.label,g.source,...platforms(g)].join(' ').toLowerCase().includes(q))
    if(!hits.length)continue
    html+=`<details open><summary>${icon('down')}${esc(group)}<small>${hits.length}</small></summary>${hits.map(d=>{
      const sub=d.file.includes('/impl/')
      return `<a href="#${d.file}" class="${sub?'sub ':''}${d===current&&byFile(page()||'context.mmd')?'active':''}">${sub?'':icon(symbol[d.domain]||(d===graphs[0]?'context':'network'))}${esc(d.label)}</a>`
    }).join('')}</details>`
  }
  $('#catalog').innerHTML=html||'<p class="card">没有匹配项，请尝试专题、业务名或源码名。</p>'
}
query.oninput=()=>{menu();$('#catalog').scrollTop=0}
query.onkeydown=e=>{
  if(e.key==='Enter'&&!e.isComposing&&query.value.trim())$('#catalog a')?.click()
}
$('#menu').onclick=()=>$('#side').classList.toggle('open')
$('#catalog').onclick=e=>{
  const link=e.target.closest('a')
  if(!link)return
  $('#side').classList.remove('open')
  if(link.hash===location.hash&&selectedTopic())$('.panel').classList.add('show')
}
document.onkeydown=e=>{
  if(e.key==='Escape'){document.body.classList.remove('focus');$('#side').classList.remove('open');$('.panel')?.classList.remove('show')}
  if(e.key==='/'&&!e.ctrlKey&&!e.metaKey&&!$('dialog').open&&!['INPUT','TEXTAREA','SELECT'].includes(e.target.tagName)){
    e.preventDefault();$('#side').classList.add('open');query.focus()
  }
}
function save(name,body,type='text/plain'){
  const a=document.createElement('a')
  a.download=name
  a.href=URL.createObjectURL(new Blob([body],{type}))
  a.click()
  setTimeout(()=>URL.revokeObjectURL(a.href),1000)
}
function modal(title,body){
  const el=$('dialog')
  el.innerHTML=`<div class="heading"><h2>${esc(title)}</h2>${btn('close','关闭','close','')}</div><div class="source">${body}</div>`
  $('#close').onclick=()=>el.close()
  el.showModal()
}


// Presentation coordinates only. Nodes, labels and relationships come from context.mmd.
const colors=['#3777df','#6451dc','#008b77','#b56b19']
const contextLayout={
  Admin:[100,57,'users',0,'admin'],PC:[300,57,'book',0,'library'],Lab:[500,57,'phone',0,'access'],
  Android:[700,57,'phone',0,'access'],Harmony:[900,57,'phone',0,'access'],
  Browser:[1100,57,'screen',0,'access'],Hosted:[1100,181,'network',1,'ops'],Web:[1300,57,'screen',0,'access'],
  Console:[100,181,'lock',1,'admin'],Personal:[400,181,'lock',1,'access'],Student:[1300,181,'network',1,'access'],
  Edge:[700,181,'globe',1,'access'],Tunnel:[700,288,'network',1,'ops'],Beijing:[505,288,'network',3,'ops'],
  Monitor:[100,411,'pulse',2,'ops'],API:[700,411,'server',1,'domains'],ModelClient:[1100,411,'spark',0,'assistant'],
  DB:[270,553,'db',2,'domains'],Relay:[480,553,'mail',2,'market'],Cache:[690,553,'db',2,'browse'],
  School:[900,553,'school',1,'academic'],Model:[1110,553,'spark',3,'assistant'],Source:[900,684,'globe',3,'campus']
}
function contextData(source){
  const nodes=[...source.matchAll(/(\w+)\[\(?"([^"]+)"\)?\]/g)]
  const links=[...source.matchAll(/^\s*(\w+)(?:\[.*?\])?\s*-->\s*(?:\|([^|]+)\|\s*)?(\w+)/gm)]
  if(nodes.length!==Object.keys(contextLayout).length||nodes.some(([_,n])=>!contextLayout[n])||links.length!==(source.match(/-->/g)||[]).length)return null
  return {nodes,links}
}
function contextSvg(source){
  const data=contextData(source)
  if(!data)return null
  const {nodes,links}=data
  let svg=`<svg xmlns="http://www.w3.org/2000/svg" viewBox="-8 0 1420 744" font-family="Microsoft YaHei, sans-serif">
    <defs><marker id="tip" markerWidth="7" markerHeight="7" refX="5" refY="3" orient="auto"><path d="M0 0 L6 3 L0 6" fill="#899bb7"/></marker></defs>`
  for(const [,a,label,b] of links){
    if(!contextLayout[a]||!contextLayout[b])return null
    let [x,y]=contextLayout[a],[u,v]=contextLayout[b]
    y+=32;v-=36
    const mid=(y+v)/2
    const path=a==='Student'&&b==='API'?`M${x} ${y} Q${x-200} ${y+110} ${u+108} ${v+36}`:
      a==='Personal'&&b==='API'?`M${x} ${y} Q${x} ${v+36} ${u-108} ${v+36}`:
      a==='Console'&&b==='DB'?`M${x+55} ${y}Q225 ${y+15} 225 295V${v}`:
      `M${x} ${y} C${x} ${mid+22} ${u} ${mid-22} ${u} ${v}`
    svg+=`<path d="${path}" stroke="#93a4c1" stroke-width="1.9" fill="none" marker-end="url(#tip)"/>`
    if(label){
      const tx=a==='API'?942:a==='ModelClient'?1115:(x+u)/2
      const ty=mid+(a==='API'?25:a==='ModelClient'?-7:5)
      svg+=`<text x="${tx}" y="${ty}" font-size="14" text-anchor="middle" stroke="#fbfcff" stroke-width="6" paint-order="stroke" fill="#526079">${esc(label)}</text>`
    }
  }
  for(const [,key,text] of nodes){
    const [x,y,g,c,domain]=contextLayout[key],color=colors[c]
    const label=text.replace('学生 Web 同源网关','学生 Web · 同源网关').replace(' · 按配置开放',' / 按配置开放')
    const parts=key==='Cache'&&text==='可选公共缓存 Redis'?['公共缓存','Redis · 可选']:label.split(/ · |或| \/ /)
    const width=key==='API'?206:key==='Source'?202:key==='Cache'?158:key==='DB'?150:key==='Relay'?154:key==='School'?160:key==='Model'?168:key==='ModelClient'?190:180
    const target=flow(domain)||byFile('domains.mmd')
    svg+=`<g class="jump" data-target="${target.file}" tabindex="0" role="link" aria-label="${esc(text)}" transform="translate(${x-width/2} ${y-32})">
      <title>${esc(text)} · 查看${esc(target.label)}</title>
      <rect y="3" width="${width}" height="64" rx="12" fill="#e8ecf6"/>
      <rect width="${width}" height="64" rx="12" stroke="${key==='API'?color:'#cbd5e4'}" stroke-width="1.4" fill="${key==='API'?'#6051da':'white'}"/>
      <rect x="10" y="13" width="38" height="38" rx="10" fill="${key==='API'?'#ffffff30':color+'15'}"/>
      <g transform="translate(18 21) scale(.92)" fill="none" stroke="${key==='API'?'white':color}" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="${icons[g]}"/></g>
      <text x="56" y="${parts.length>1?27:38}" font-size="${parts[0].length>8||key==='Relay'||key==='School'?14:16}" font-weight="600" fill="${key==='API'?'white':'#21324e'}">${esc(parts[0])}</text>
      ${parts.length>1?`<text x="56" y="47" font-size="13" fill="${key==='API'?'white':'#64748b'}">${esc(parts.slice(1).join(' / '))}</text>`:''}
    </g>`
  }
  return svg+'</svg>'
}
mermaid.initialize({
  startOnLoad:false,htmlLabels:false,securityLevel:'strict',theme:'base',fontFamily:'Microsoft YaHei, sans-serif',
  themeVariables:{primaryColor:'#eeedff',primaryTextColor:'#262451',primaryBorderColor:'#7668e2',lineColor:'#7889a7',
    clusterBkg:'#f5f8ff',clusterBorder:'#d0d9eb',edgeLabelBackground:'#fbfcff',fontSize:'16px'},
  flowchart:{htmlLabels:false,nodeSpacing:34,rankSpacing:45,padding:13},sequence:{wrap:true}
})
const diagramBody=s=>s.replace(/^---[\s\S]*?\n---\n/,'').replace(/^%%.*$/gm,'').trim()
async function render(source){
  const body=diagramBody(source)
  if(!body||/^---|%%\{|^\s*click\s/im.test(body))throw Error('请使用不含设置或脚本的 Mermaid 图。')
  return (await mermaid.render('diagram'+(++serial),body)).svg
}
function topicPanel(d){
  if(!d.topics?.length)return ''
  const active=selectedTopic()?.name||d.topics[0].name
  return `<div class="block topics"><h3>${icon('book')}专题阅读</h3>${d.topics.map(t=>`
    <details class="topic" name="topic" data-topic="${esc(t.name)}" ${t.name===active?'open':''}>
      <summary>${icon('down')}${esc(t.name)}</summary>
      <p>${esc(t.rule)}</p>
      ${fileLink(t.requirement.path,'需求 · '+t.requirement.label)}
      ${fileLink(t.acceptance.path,'验收 · '+t.acceptance.label)}
      ${t.related.map(f=>graphLink(byFile(f))).join('')}
      <button class="btn" data-command="node docs/architecture/build.mjs --context &quot;${esc(t.name)}&quot;">${icon('code')}复制选读命令</button>
    </details>`).join('')}</div>`
}
async function copyContext(button){
  const command=button.dataset.command
  try{
    await navigator.clipboard.writeText(command)
    button.textContent='已复制'
    setTimeout(()=>button.innerHTML=icon('code')+'复制选读命令',1800)
  }catch{
    modal('选读命令',`<input class="field" readonly aria-label="选读命令" value="${esc(command)}">`)
    $('#modal input').select()
  }
}
function dependenciesFor(d){
  const nodes=dependencies.filter(e=>d.domain&&(e.from===d.domain||e.to===d.domain))
  const same=graphs.filter(t=>t!==d&&t.domain===d.domain)
  const refs=d.refs.filter(r=>!r.includes('/test/'))
  const chips=platforms(d).map(p=>badge(p,'unknown')).join('')
  const section=(title,body)=>body?`<div class="block"><h3>${title}</h3>${body}</div>`:''
  const tests=d.tests.map(t=>`<a href="#tests/${d.file}">${testBadge(t)}<span>${esc(t.rule)}</span></a>`).join('')
  const links=refs.map(path=>{
    const tag=path.split('.').pop()
    const name=path.endsWith('/main.rs')?path.split('/').slice(-3).join('/'):path.split('/').pop()
    return `<a target="_blank" rel="noopener" href="../../${esc(encodeURI(path))}" title="${esc(path)}"><span class="label ${tag}">${esc(tag.toUpperCase())}</span><span class="truncate">${esc(name)}</span></a>`
  }).join('')
  const adr=d.adrs.map(path=>fileLink(path,path.split('/').pop().replace('.md',''))).join('')
  const neighbors=nodes.map(e=>{
    const from=e.from===d.domain
    const other=flow(from?e.to:e.from)
    return `<a href="#${other.file}">${badge(from?'依赖':'被依赖',from?'':'good')}${esc(other.label)}</a>`
  }).join('')
  return `<div class="panel links">
    <div class="block"><div class="row between"><h2>图谱详情</h2>${btn('dismiss','收起','close','mobile')}</div>
      <p style="margin-top:12px">${esc(d.title)}</p>
      <div class="pills">${chips}</div>${Object.keys(d.scope).length?jump('platforms/'+d.file,'查看多端差异 ↗'):'<small>按核对依据标注涉及的端</small>'}
    </div>
    ${topicPanel(d)}
    ${section('关联图谱',same.map(graphLink).join('')+neighbors)}
    ${section('验证依据',d.gaps.map(s=>`<p class="warning">${esc(s)}</p>`).join('')+tests+(d.acceptance?fileLink(d.acceptance.path,'验收 · '+d.acceptance.label):''))}
    ${section('实现与契约 '+refs.length,links)}
    ${section('架构决策',adr)}
    ${section('演进',jump('sandbox/'+d.file,'在沙盘中试改这张图 ↗'))}
  </div>`
}
// On small screens keep an overview and a full-size list of the same directed edges.
function readingList(d){
  const context=d.file==='context.mmd'?contextData(d.source):null
  if(!context&&d.file!=='domains.mmd')return ''
  const labels=new Map(context?.nodes.map(([,id,text])=>[id,text]))
  const link=id=>{
    const graph=context?(flow(contextLayout[id]?.[4])||byFile('domains.mmd')):flow(id)
    return jump(graph.file,labels.get(id)||graph.label)
  }
  const paths=context?context.links.map(([,from,label,to])=>({from,label,to})):dependencies
  const rows=paths.map(({from,to,label})=>'<div>'+link(from)+'<span>→</span>'+link(to)+(label?'<small>'+esc(label)+'</small>':'')+'</div>')
  return '<div class="paths"><h3>逐条阅读 · '+rows.length+' 条连接</h3>'+rows.join('')+'</div>'
}
function zoom(n){
  const panel=$('#canvas'),svg=panel?.querySelector('svg')
  if(!svg)return
  const box=svg.viewBox.baseVal
  panel.classList.toggle('reading',!n&&!!panel.querySelector('.paths'))
  scale=n?Math.max(.05,Math.min(6,n)):Math.min((panel.clientWidth-40)/box.width,(panel.clientHeight-40)/box.height)
  svg.style.width=box.width*scale+'px'
  svg.style.height=box.height*scale+'px'
  $('output').textContent=Math.round(scale*100)+'%'
}
async function mapPage(d,version){
  const overview=d.file==='context.mmd'
  const kind=!d.domain?'全局视图':d.file.includes('/impl/')?'机制约束':'主流程'
  const legend=['访问端','业务服务','数据与运行','外部系统'].map((s,i)=>`<i class="dot" style="background:${colors[i]}"></i>${s}`).join('')
  main.innerHTML=`<div class="workspace"><div class="heading">
    <div><small>${esc(d.group)}　/　${esc(d.file)}</small><div class="row"><h1>${esc(d.label)}</h1>${badge(kind)}</div></div>
    <div class="row">${btn('raw','图源','code')}${btn('export','导出 SVG','download','btn primary')}${btn('info','详情','detail','btn mobile')}</div>
    </div>
    <div class="stage"><div id="canvas">正在绘制…</div>
    <div class="toolbar"><div class="legend">${overview?legend:!d.domain?'点击业务节点进入主流程':'滚动查看 · 拖动画布'}</div>
    <div class="tools">${btn('smaller','缩小','minus','')}<output></output>${btn('larger','放大','zoom','')}<span class="sep"></span>${btn('fit','适应窗口','fit','')}${btn('focus','专注模式 · Esc 退出','focus','')}</div></div></div></div>
    ${dependenciesFor(d)}`
  $('#info').onclick=()=>$('.panel').classList.add('show')
  $('#dismiss').onclick=()=>$('.panel').classList.remove('show')
  for(const button of main.querySelectorAll('[data-command]'))button.onclick=()=>copyContext(button)
  for(const title of main.querySelectorAll('.topic summary'))title.onclick=()=>{
    const {open,dataset:{topic}}=title.parentElement
    if(open||selectedTopic()?.name===topic)return
    history.replaceState(null,'','#topic/'+encodeURIComponent(topic))
    if(!topic.toLowerCase().includes(query.value.trim().toLowerCase()))query.value=''
    menu()
  }
  if(selectedTopic())$('.panel').classList.add('show')
  $('#raw').onclick=()=>modal(d.file,`<pre>${esc(d.source)}</pre>`)
  $('#fit').onclick=()=>zoom()
  $('#larger').onclick=()=>zoom(scale*1.25)
  $('#smaller').onclick=()=>zoom(scale/1.25)
  $('#focus').onclick=()=>document.body.classList.toggle('focus')
  const canvas=$('#canvas')
  $('#export').disabled=true
  try{
    const svg=(overview&&contextSvg(d.source))||await render(d.source)
    if(version!==generation)return
    canvas.innerHTML=svg+readingList(d)
    canvas.dataset.file=d.file
    if(d.file==='domains.mmd'){
      for(const node of canvas.querySelectorAll('.node')){
        const target=flow(node.id.split('-').at(-2)?.toLowerCase())
        if(target)node.dataset.target=target.file
      }
    }
    for(const node of canvas.querySelectorAll('[data-target]')){
      node.classList.add('jump')
      node.setAttribute('tabindex','0')
      node.onclick=()=>{location.hash=node.dataset.target}
      node.onkeydown=e=>{if(e.key==='Enter')node.onclick()}
    }
    $('#export').disabled=false
    $('#export').onclick=()=>save(d.file.replaceAll('/','-').replace('.mmd','.svg'),svg,'image/svg+xml')
    let pos
    canvas.onpointerdown=e=>{
      if(e.pointerType!=='mouse'||e.button!==0||e.target.closest('.jump, a'))return
      canvas.setPointerCapture(e.pointerId)
      pos=[e.clientX+canvas.scrollLeft,e.clientY+canvas.scrollTop]
      canvas.classList.add('drag')
    }
    canvas.onpointermove=e=>{if(pos)canvas.scrollTo(pos[0]-e.clientX,pos[1]-e.clientY)}
    canvas.onlostpointercapture=()=>{pos=null;canvas.classList.remove('drag')}
    zoom()
  }catch(e){canvas.textContent='图源绘制失败 · '+e.message}
}

function pageHead(title,desc,body){
  main.innerHTML=`<div class="scroll"><h1>${title}</h1><p class="muted">${esc(desc)}</p>${body}</div>`
}
function diff(before,after){
  const a=before.split('\n'),b=after.split('\n')
  const delta=(a,b,sign,cls)=>{
    const rest=b.slice()
    return a.map(line=>{
      const i=rest.indexOf(line)
      if(i>=0){rest.splice(i,1);return ''}
      return line.trim()?`<pre class="${cls}">${sign} ${esc(line)}</pre>`:''
    }).join('')
  }
  const rows=delta(a,b,'−','bad')+delta(b,a,'+','good')
  return `<div class="diff">${rows||'<small>没有增删行，顺序与空行请看原图。</small>'}</div>`
}
async function preview(holder,source){
  if(!source){holder.textContent='这个版本没有该图';return}
  holder.textContent='绘制中…'
  const id=Symbol()
  holder.renderId=id
  try{
    const svg=await render(source)
    if(id!==holder.renderId)return
    const img=new Image()
    img.alt='架构预览'
    img.src='data:image/svg+xml;charset=utf-8,'+encodeURIComponent(svg)
    img.title='点击放大'
    img.onclick=()=>modal('图形预览',`<img style="width:100%" alt="图形预览" src="${esc(img.src)}">`)
    holder.replaceChildren(img)
  }catch(e){if(id===holder.renderId)holder.textContent='图源需要修正 · '+e.message}
}
function compare(parent,before,after,left,right){
  parent.innerHTML=`<div class="pair"><div class="card"><h3>${esc(left)}</h3><div class="preview"></div></div>
    <div class="card"><h3>${esc(right)}</h3><div class="preview"></div></div></div>
    <div class="card"><h3>变动行 · 含约束注释</h3>${diff(before,after)}</div>`
  const [l,r]=parent.querySelectorAll('.preview')
  preview(l,before);preview(r,after)
}
function changePage(){
  const {files,affected,unmapped,base,head,graphs:edits}=changes
  const pending=affected.filter(a=>!a.changed)
  pageHead('变更分析',base+' → '+head+'　按当前图谱核对依据反查。风险词来自新增代码，仅提示复核。',
    summary([['文件变动',files.length],['关联图谱',affected.length],['图源变动',edits.length],['业务路径未关联',unmapped.length]])+
    `<div class="card"><div class="row between"><h2>需要核对的边界</h2>${badge(pending.length+' 张关联图未改','warn')}</div>
    ${edits.length?'<button class="btn" id="go-diff">跳到图源版本对照 ↓</button>':''}
    <details><summary>${icon('down')}未直接匹配的业务代码 · ${unmapped.length}</summary><pre>${esc(unmapped.map(p=>[p,...changes.pathRisks[p]||[]].join(' · ')).join('\n')||'无')}</pre></details>
    <details><summary>${icon('down')}变动路径与版本比较命令</summary><pre>node docs/architecture/build.mjs --base &lt;旧提交&gt; --head &lt;新提交&gt;\n\n${esc(files.join('\n')||'工作树无变化')}</pre></details></div>
    <div class="list">${[...pending,...affected.filter(a=>a.changed)].map(a=>{
      const d=byFile(a.file)
      return `<div class="card"><div class="row between">${graphLink(d)}<div class="row">${a.risks.map(r=>badge(r,'warn')).join('')}${badge(a.changed?'图源有改动':'待核对',a.changed?'':'warn')}${jump('tests/'+a.file,'关联测试 '+d.tests.length)}</div></div>
        <code>${esc(a.paths.join(' · '))}</code></div>`
    }).join('')}</div>
    <div class="row between"><h2>图源版本对照</h2>${edits.length?`<select aria-label="对比图源" id="revision">${edits.map((g,i)=>`<option value="${i}">${esc(g.file)}</option>`).join('')}</select>`:''}</div>
    <div id="diff">${edits.length?'':'所选范围没有图源变动。'}</div>`)
  if(edits.length){
    $('#go-diff').onclick=()=>$('#revision').scrollIntoView({block:'start'})
    const change=()=>{
      const g=edits[$('#revision').value]
      compare($('#diff'),g.before||'',g.after||'',base,head)
    }
    $('#revision').onchange=change
    change()
  }
}
function platformPage(file){
  const list=graphs.filter(g=>Object.keys(g.scope).length)
  const sorted=[...list.filter(g=>g.file===file),...list.filter(g=>g.file!==file)]
  pageHead('多端对照','只列有明确依据的功能差异，空白代表尚未核对。点击业务名称查看流程和源码。',
    '<div class="list">'+sorted.map(g=>`<div class="card"><h3>${graphLink(g)}</h3><div class="matrix">${['Android','鸿蒙','学生 Web'].map(p=>`<div>${badge(p,g.scope[p]?'':'unknown')}<p>${esc(g.scope[p]||'未核对')}</p></div>`).join('')}</div></div>`).join('')+'</div>')
}
function testPage(file){
  const graph=byFile(file)
  const list=graph?graph.tests.map(t=>({...t,files:[file]})):tests
  const count=status=>list.filter(t=>t.status===status).length
  pageHead('验证中心','按测试路径和用例名去重。只显示本地已有的测试证据，无报告不代表失败。构建不会执行图中命令。',
    summary([['关联用例',list.length],['已通过',count('passed')],['失败',count('failed')],['无报告或已过期',count('unknown')+count('stale')],['跳过',count('skipped')]])+
    graphs.filter(d=>!graph||graph===d).flatMap(d=>d.gaps.map(g=>`<div class="card warning">${graphLink(d)}${esc(g)}</div>`)).join('')+
    (graph?`<div class="row">${graphLink(graph)}${jump('tests','查看全部用例')}</div>`:'')+
    `<div class="row filters">${Object.entries({all:'全部',...statusNames}).map(([k,v])=>`<button data-filter="${k}">${v}</button>`).join('')}</div><div id="results" class="list"></div>`)
  function show(key){
    for(const b of document.querySelectorAll('[data-filter]'))b.classList.toggle('active',b.dataset.filter===key)
    $('#results').innerHTML=list.filter(t=>key==='all'||key===t.status).map(t=>`<div class="card testrow">${testBadge(t)}
      <div><div class="row between"><h3>${esc(t.rule)}</h3>${t.files.map(f=>graphLink(byFile(f))).join('')}</div>
      <code>${esc(t.name)}</code>${fileLink(t.path,t.path.split('/').pop())}
      ${t.time?`<small> · ${esc(new Date(t.time).toLocaleString('zh-CN',{hour12:false}))} · ${fileLink(t.report,'本地报告')}</small>`:''}</div></div>`).join('')||'<p class="card">此范围没有对应记录。</p>'
  }
  for(const b of document.querySelectorAll('[data-filter]'))b.onclick=()=>show(b.dataset.filter)
  show('all')
}
function patternPage(){
  pageHead('共性分析','对照不同业务中的相同操作。先检查授权、数据归属、失败处理和保留时限，再决定是否复用。',
    `<div class="list">${patterns.map(p=>`<div class="card"><div class="row between"><h2>${esc(p.name)}</h2>
      ${badge(p.explicit?'图中标注':'关键词候选',p.explicit?'good':'warn')}</div>
      <div class="cards">${p.items.map(i=>`<div>${graphLink(byFile(i.file))}
        <pre>${esc(i.boundary)}</pre></div>`).join('')}</div></div>`).join('')||'未发现跨域候选。'}</div>`)
}
const drafts=new Map()
function sandboxPage(file){
  const d=byFile(file)||current
  const key='arch-proposal:'+d.file
  let draft=drafts.get(key)
  try{draft??=JSON.parse(localStorage.getItem(key))}catch{}
  const original=diagramBody(d.source)
  pageHead('演进沙盘','候选方案只留在浏览器中，可导出供评审。正式图、授权和业务代码保持原样。',
    `<div class="row between filters"><select id="choose" aria-label="选择架构图">${graphs.map(g=>`<option value="${g.file}" ${g===d?'selected':''}>${esc(g.group+' / '+g.label)}</option>`).join('')}</select>
    <div class="row">${btn('reset','恢复现状','branch')}${btn('proposal','导出提案','download','btn primary')}</div></div>
    <div class="card"><h3>候选图 · Mermaid</h3><textarea id="candidate" aria-label="候选图源" spellcheck="false">${esc(draft?.target??original)}</textarea>
    <label>方案理由与代价<input class="field" id="reason" placeholder="哪些边界要保留？可以消除哪些重复？风险和验收条件是什么？"></label>
    <div class="row between" style="margin-top:10px"><small id="feedback"></small><button class="btn" id="refresh">更新对照</button></div></div><div id="diff"></div>`)
  const reason=$('#reason'),candidate=$('#candidate')
  reason.value=draft?.reason||''
  $('#choose').onchange=e=>{location.hash='sandbox/'+e.target.value}
  const get=()=>({target:candidate.value,reason:reason.value,base:draft?.base??original})
  function refresh(){
    const target=candidate.value
    const connections=s=>(s.match(/-->|->>|-->>/g)||[]).length
    compare($('#diff'),original,target,'现状 · '+connections(original)+' 条连线','候选 · '+connections(target)+' 条连线')
  }
  let timer
  function changed(){
    drafts.set(key,get())
    try{localStorage.setItem(key,JSON.stringify(get()));$('#feedback').textContent='草稿保存在当前浏览器'}
    catch{$('#feedback').textContent='仅保留到页面关闭，请及时导出'}
    clearTimeout(timer)
    timer=setTimeout(()=>{if(candidate.isConnected)refresh()},650)
  }
  candidate.oninput=reason.oninput=changed
  $('#reset').onclick=()=>{
    if(!confirm('清除此图的候选草稿并恢复现状？'))return
    clearTimeout(timer);drafts.delete(key)
    try{localStorage.removeItem(key)}catch{}
    sandboxPage(d.file)
  }
  $('#proposal').onclick=async()=>{
    const snapshot=get()
    try{await mermaid.parse(snapshot.target)}
    catch{$('#feedback').textContent='请先修正候选图的语法';return}
    save('proposal-'+d.file.replaceAll('/','-')+'.md',
      ['# '+d.title+' · 候选方案','工作区基线 '+data.revision+' · .arch/'+d.file,snapshot.reason||'待补充理由和代价','## 现状','~~~mermaid\n'+original+'\n~~~','## 候选','~~~mermaid\n'+snapshot.target+'\n~~~','## 回归检查',...d.tests.map(t=>'- [ ] '+t.rule+' · '+t.path+' · '+t.name)].join('\n\n'))
  }
  $('#refresh').onclick=refresh
  $('#feedback').textContent=draft?.base&&draft.base!==original?'当前图已变化，请重新核对候选方案。':'修改后自动更新，连线数仅供比较。'
  refresh()
}

function route(){
  const version=++generation
  document.body.classList.remove('focus')
  $('#side').classList.remove('open')
  const hash=page()||'context.mmd'
  const [type,...rest]=hash.split('/')
  const file=rest.join('/')
  const handlers={changes:changePage,tests:testPage,patterns:patternPage,sandbox:sandboxPage,platforms:platformPage}
  const handler=Object.hasOwn(handlers,type)&&handlers[type]
  current=selectedTopic()?.graph||byFile(hash)||current
  $('#tabs').innerHTML=nav.map(([id,key,text,short])=>`<a href="#${id}" aria-label="${text}" class="${(handler?id===type:id==='context.mmd')?'active':''}">${icon(key)}<span>${text}</span><b>${short}</b></a>`).join('')
  menu()
  $('#tabs .active')?.scrollIntoView({block:'nearest',inline:'nearest'})
  if(handler)handler(file)
  else{
    mapPage(current,version)
    $('#catalog .active')?.scrollIntoView({block:'nearest'})
  }
}
onhashchange=route
new ResizeObserver(()=>zoom()).observe(main)
route()
