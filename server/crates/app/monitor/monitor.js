const $ = id => document.getElementById(id);
const fmt = value => value == null ? "—" : new Date(value).toLocaleString("zh-CN", {hour12:false});
const elapsed = us => us == null ? "—" : (us < 1000 ? us + " μs" : (us/1000).toFixed(2) + " ms");
let last, paused = false, pending = false;

function navigate(){
  const page = ["sources","events","admin"].includes(location.hash.slice(1)) ? location.hash.slice(1) : "overview";
  document.querySelectorAll("nav a").forEach(a => {
    a.classList.toggle("active", a.hash === "#" + page);
    if(a.classList.contains("active")) $("title").textContent = a.textContent;
  });
  $("overview").hidden = page !== "overview";
  $("sources").hidden = page === "events" || page === "admin";
  $("events").hidden = page === "sources" || page === "admin";
  $("admin").hidden = page !== "admin";
  if(page!=="admin")lockAdmin();
  $("policy").hidden = page !== "sources";
  $("sources").querySelector("a").hidden = page === "sources";
  window.scrollTo(0,0);
}

function chart(data){
  const buckets = new Map(data.buckets);
  const values = Array.from({length:60}, (_,i) => buckets.get(data.now - 59 + i) || 0);
  const peak = Math.max(...values), max = Math.max(4, Math.ceil(peak / 4)*4);
  $("peak").textContent = "峰值 " + peak + " 次/秒";
  const svg = $("chart");
  const width = Math.max(250,svg.clientWidth-44), height=svg.clientHeight;
  svg.setAttribute("viewBox", "0 0 " + width + " " + height);
  svg.replaceChildren();
  function add(name,attrs) {
    const el=document.createElementNS("http://www.w3.org/2000/svg",name);
    for(const [key,val] of Object.entries(attrs)) el.setAttribute(key,val);
    svg.append(el);
    return el;
  }
  const x=i=>34+i*(width-40)/59, y=v=>height-9-v*(height-23)/max;
  for(let i=0;i<=4;i++){
    const n=i*max/4;
    add("line",{x1:x(0),y1:y(n),x2:x(59),y2:y(n),stroke:"#dfe9e9","stroke-dasharray":"4 4"});
    add("text",{x:25,y:y(n)+4,fill:"#708587","font-size":12,"text-anchor":"end"}).textContent=n;
  }
  const points=values.map((v,i)=>x(i)+","+y(v)).join(" ");
  add("polygon",{points:x(0)+","+y(0)+" "+points+" "+x(59)+","+y(0),fill:"#dff6ed"});
  add("polyline",{points,fill:"none",stroke:"#00866a","stroke-linejoin":"round","stroke-width":2.4});
  values.forEach((value,i)=>{
    if(value || i===59) add("circle",{cx:x(i),cy:y(value),r:3.5,fill:"#00866a"});
    const hit=add("rect",{x:x(i)-6,y:0,width:(width-40)/59,height,fill:"transparent"});
    const title=document.createElementNS(svg.namespaceURI,"title");
    title.textContent=(59-i)+" 秒前 · "+value+" 次";hit.append(title);
  });
}

function pill(label,color){
  const tag=document.createElement("span");tag.className="pill "+color;tag.textContent=label;return tag;
}
function row(target,values){
  const tr=$(target).insertRow();
  for(const value of values) tr.insertCell().append(value);
}
function logs(){
  $("logs").replaceChildren();
  for(const r of last.recent){
    if($("filter").value==="failed" && r.status<400) continue;
    row("logs",[fmt(r.time*1000),r.route,pill(r.status,r.status<400?"green":"red"),elapsed(r.duration_us)]);
  }
  if(!$("logs").children.length) {
    const cell=$("logs").insertRow().insertCell();cell.colSpan=4;
    cell.textContent=$("filter").value==="failed"?"最近没有错误请求":"暂无请求。在手机上刷新校园速览后，这里会显示请求记录。";
  }
}
function state(id,ok,good,bad){
  $(id).textContent=ok?good:bad;$(id).className=ok?"ok":"bad";
}
function render(d){
  last=d;
  $("runtime").textContent=d.container?"Docker 容器":"本机进程";
  $("version").textContent="AIHelper  v"+d.version;
  $("updated").textContent="更新于 "+new Date(d.now*1000).toLocaleTimeString("zh-CN",{hour12:false});
  $("warning").hidden=d.config_valid;
  $("warning").textContent="来源配置无效，已暂停采集。请检查 sources.toml。";
  state("api",true,"运行中","");state("db",d.database,"已连接","探测失败");
  $("uptime").textContent="已运行 "+Math.floor(d.uptime/3600)+" 时 "+Math.floor(d.uptime/60)%60+" 分 "+d.uptime%60+" 秒";
  $("requests").textContent=d.requests.toLocaleString("zh-CN");
  $("failures").textContent="其中 "+d.failures+" 次错误响应";
  $("mean").textContent=elapsed(d.mean_us);
  $("active").textContent=d.sources.filter(s=>s.enabled).length+" / "+d.sources.length+" 已启用";
  $("channels").replaceChildren();
  for(const s of d.sources){
    const label=s.enabled ? ({pending:"等待检查",current:"已更新",disabled:"等待启动",failed:"核实失败"})[s.status]:"未启用";
    row("channels",[s.name==="notices"?"通知公告":"学术讲座",
      pill(label,s.status==="failed"?"red":s.enabled?"green":""),s.detail,String(s.items),fmt(s.checked),fmt(s.last_success)]);
  }
  chart(d);logs();
}
async function update(){
  if(pending)return;
  pending=true;
  try{
    const response=await fetch("/status",{cache:"no-store",signal:AbortSignal.timeout(4800)});
    if(!response.ok) throw Error();
    render(await response.json());
  } catch {
    $("warning").textContent="无法连接监控服务。以下保留上次读数，请检查服务进程并重试。";
    $("warning").hidden=false;
    state("api",false,"","离线");state("db",false,"","未知");
  } finally {pending=false}
}
let adminKey="",previews={};
function lockAdmin(){
  adminKey="";previews={};
  $("private").hidden=true;$("unlock").hidden=false;
  $("draftForm").reset();$("secret").value="";$("sourceFile").value="";
  $("adminMessage").textContent="";$("draftResult").textContent="";
  $("previewItems").replaceChildren();$("previewTime").textContent="";
}
async function operator(path="",method="GET",body){
  const response=await fetch("/admin"+path,{method,body,cache:"no-store",redirect:"error",
    headers:{Authorization:"Bearer "+adminKey,"Content-Type":path==="/account"?"application/json":"text/plain;charset=UTF-8"}});
  if(response.status===401){lockAdmin();throw Error("本地管理密钥无效，请通过 127.0.0.1 访问。")}
  if(response.status===400)throw Error("请填写别名并选择至少一个栏目。别名可用文字、数字、空格、短横线和下划线。");
  if(response.status===422)throw Error("没有找到匹配的列表条目，请检查栏目和网页结构。");
  if(!response.ok) throw Error("操作未完成，请检查管理配置和服务状态。");
  if(response.status!==204)return response.json();
}
function showPreview(){
  const list=$("previewItems"),name=$("channel").value;
  const view=previews[name];
  list.replaceChildren();
  if(!view || Date.now()-Date.parse(view.inspected_at)>=1800000){
    delete previews[name];$("previewTime").textContent="暂无预览";return;
  }
  $("previewTime").textContent=view.items.length+" 条 · "+fmt(view.inspected_at);
  for(const item of view.items){
    const a=document.createElement("a"),date=document.createElement("time");
    a.href=item.url;a.target="_blank";a.rel="noopener noreferrer";a.textContent=item.title;
    date.textContent=item.published_on;a.append(date);list.append(a);
  }
}
async function adminAction(action){
  $("adminMessage").textContent="";$("draftResult").textContent="";
  try{await action()}catch(error){
    const msg=error instanceof TypeError?"无法连接管理服务。":error.message;
    $("adminMessage").textContent=msg;$("draftResult").textContent=msg;
  }
}
async function loadAdmin(){
  const key=adminKey,data=await operator();
  if(!key || key!==adminKey)return;
  const draft=data.draft;
  $("alias").value=draft?.label||"";
  $("allowNotices").checked=!!draft?.notices;$("allowLectures").checked=!!draft?.lectures;
  $("draftState").textContent=draft?"已登记 · 尚未登录":"尚未配置";
  $("removeDraft").hidden=!draft;
  $("unlock").hidden=true;$("private").hidden=false;
  previews=data.previews;showPreview();
}
$("unlockForm").onsubmit=e=>{
  e.preventDefault();adminKey=$("secret").value.trim();$("secret").value="";
  adminAction(loadAdmin);
};
$("lock").onclick=lockAdmin;
$("channel").onchange=showPreview;
$("clearPreview").onclick=()=>adminAction(async()=>{
  await operator("/preview","DELETE");previews={};showPreview();
});
$("parseHtml").onclick=()=>adminAction(async()=>{
  const file=$("sourceFile").files[0];
  if(!file||file.size>2000000)throw Error("请选择 2 MB 以内的公开列表页。");
  await operator("/preview/"+$("channel").value,"POST",file);
  $("sourceFile").value="";
  const data=await operator();if(adminKey){previews=data.previews;showPreview()}
});
$("draftForm").onsubmit=e=>{
  e.preventDefault();
  adminAction(async()=>{
    await operator("/account","PUT",JSON.stringify({label:$("alias").value,notices:$("allowNotices").checked,lectures:$("allowLectures").checked}));
    await loadAdmin();$("draftResult").textContent="已保存，未启用登录";
  });
};
$("removeDraft").onclick=()=>adminAction(async()=>{
  if(!confirm("删除服务器专用账号草稿？"))return;
  await operator("/account","DELETE");await loadAdmin();$("draftResult").textContent="已删除";
});
setInterval(()=>{if(adminKey)showPreview()},30000);
$("filter").onchange=()=>{if(last)logs()};
$("refresh").onclick=update;
$("pause").onclick=()=>{paused=!paused;$("pause").textContent=paused?"继续更新":"暂停更新";if(!paused)update()};
window.onhashchange=()=>{navigate();if(last)chart(last)};
window.onresize=()=>{if(last)chart(last)};
navigate();update();setInterval(()=>{if(!paused&&!document.hidden)update()},5000);
