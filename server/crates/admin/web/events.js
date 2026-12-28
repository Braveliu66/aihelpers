export function eventAdmin({esc,btn,button,pill,stamp,input,modal,api,dlg}){
 const tabs={pending:'待审投稿',published:'已发布',reports:'举报与纠错',orgs:'组织认证',invites:'待领取邀请'}
 const state={pending:'待审核',published:'已发布',cancelled:'已取消',old:'历史版本',removed:'已下架',expired:'原文已更新或过期'}
 const benefit={culture:'文化素质',innovation:'创新创业',volunteer:'志愿服务',other:'其他'}
 const when=value=>value?.replace('T',' ')||''
 const scope=value=>[value?.colleges?.join('、'),value?.grades?.join('、')].filter(Boolean).join(' · ')||'不限'
 const source=x=>x.source==='org'?pill(x.orgActive?'认证组织':'认证已撤销',x.orgActive?'':'gray'):
   x.source==='school'?pill('学校官网','blue'):pill('学生投稿','gray')
 const status=x=>source(x)+pill(state[x.state]||'不可用',x.state==='pending'?'orange':x.state==='published'?'':'gray')+
   (x.creditVerified?pill('学分依据已核实','blue'):'')+'<small>第 '+esc(x.version)+' 版</small>'
 function row(x,kind){
   if(kind==='invites')return '<article class="event-row"><div><strong>'+esc(x.name)+'</strong><div class="event-tags">'+pill('待领取','orange')+'</div></div><small>有效至 '+stamp(x.expires)+'</small>'+button('撤销邀请','event-cancelInvite',x.id)+'</article>'
   if(kind==='orgs')return '<article class="event-row"><div><strong>'+esc(x.name)+'</strong><div class="event-tags">'+
     pill(x.active?'已认证':'已撤销',x.active?'':'gray')+'<span>'+(x.active?'':'原')+'负责人 #'+esc(x.account)+'</span></div><small>'+esc(x.intro||'')+'</small></div>'+
     '<small>变更于 '+stamp(x.updated)+'</small><div>'+button(x.active?'交接':'重新授权','event-transfer',x.id)+
     (x.active?button('撤销','event-revoke',x.id):'')+'</div></article>'
   const report=kind==='reports'
   return '<article class="event-row"><div><strong>'+esc(x.title||'原活动已不可用')+'</strong>'+
     '<div class="event-tags">'+status(x)+'</div><small>'+esc([x.nickname,x.kind,when(x.start)].filter(Boolean).join(' · '))+'</small></div>'+
     '<small>'+(report?'反馈于 ':'提交于 ')+stamp(x.created)+'</small>'+
     button(report?'处理反馈':kind==='pending'?'查看并审核':'查看详情','event-view',x.id)+'</article>'
 }
 function render(items,filters,index,tasks){
   const kind=filters.kind||'pending',orgs=kind==='orgs'||kind==='invites'
   const counts={pending:tasks?.events,reports:tasks?.eventReports}
   const menu=Object.entries(tabs).map(([k,label])=>btn(label+(counts[k]?' '+pill(counts[k],'orange'):''),
      'nav',k==='pending'?'events':'events/'+k,k===kind?'btn selected':'btn')).join('')
   const placeholder=orgs?'组织名或账号编号':'活动标题或发布者'
   return '<section class="event-page"><div class="event-tabs">'+menu+'</div>'+
     '<div class="event-tools"><form id="search"><input type="hidden" name="kind" value="'+kind+'">'+
     '<input type="search" aria-label="'+placeholder+'" name="q" placeholder="'+placeholder+'" value="'+esc(filters.q)+'">'+
     '<button class="btn">查询</button></form>'+(orgs?btn('生成邀请码','event-invite','','primary'):'')+'</div>'+
     (items.length?items.map(x=>row(x,kind)).join(''):'<div class="empty">'+(filters.q?'未找到匹配记录':'暂无记录')+'</div>')+
     '<div class="pager">'+(index>1?button('上一页','prev'):'')+'第 '+index+' 页'+(items.length===20?button('下一页','next'):'')+'</div></section>'
 }
 function invite(){
   modal('发放组织邀请','<p>核对组织名称后生成一次性邀请码。领取人可用该组织身份直接发布活动和经验。</p>'+
     input('name','组织名称','text','maxlength="30"')+input('reason','发放依据','text','maxlength="150"'),async form=>{
       const dialogForm=dlg.querySelector('form')
       const result=await api('events',{action:'invite',...form})
       if(!dialogForm.isConnected||!dlg.open)return
       modal('邀请码已生成','<p>'+esc(form.name)+' · 7 天内仅可使用一次。请私下交给负责人，关闭后不再显示。</p>'+
         '<label>组织邀请码<input readonly autocomplete="off" value="'+esc(result.code)+'"></label>'+
         '<p>负责人在 Android 有谱「我的 → 组织认证」输入。若遗失，可在「待领取邀请」撤销后重发。</p>')
       dlg.querySelector('input').select()
       dlg.addEventListener('close',()=>{if(!dlg.open)dlg.replaceChildren()},{once:true})
     })
   dlg.querySelector('.primary').textContent='生成邀请码'
 }
 function organization(action,x){
   const revoke=action==='revoke',cancel=action==='cancelInvite'
   const title=cancel?'撤销邀请':revoke?'撤销认证':x.active?'交接负责人':'重新授权'
   const subject='<strong>'+esc(x.name)+'</strong>'
   const owner=revoke||cancel?'':input('account','新负责人账号编号','text','inputmode="numeric" pattern="[1-9][0-9]*" maxlength="19" placeholder="见用户列表中的编号"')
   const hint=cancel?'未领取的邀请码将立即失效。':revoke?'撤销组织发布权限，同时暂停展示该组织的活动与经验。':
     '先核实负责人身份。授权后可直接发布活动和经验，学分依据仍需单独核实。'+
     (x.active?'交接后原负责人将失去组织权限。':'重新授权会恢复该组织已发布的活动和经验。')
   modal(title,subject+'<p>'+hint+'</p>'+owner+input('reason','操作原因','text','maxlength="150"'),
     form=>api('events',{action,id:x.id,updated:x.updated,...form}))
   dlg.querySelector('.primary').textContent='确认'+title
 }
 const link=url=>/^https?:\/\//i.test(url)?'<a href="'+esc(url)+'" rel="noopener noreferrer" target="_blank">'+esc(url)+' ↗</a>':esc(url)
 function details(x){
   const d=x.data
   let body='<div class="event-tags">'+status(x)+'</div>'
   if(x.reason)body+='<div class="event-report"><b>反馈内容</b><div class="body">'+esc(x.reason)+'</div></div>'
   if(!d)return body+'<p>原文已更新或过期，请根据反馈记录复核。</p>'
   body+='<div class="event-meta">'+esc([x.nickname,d.kind,d.host&&'主办 · '+d.host].filter(Boolean).join('　'))+'</div>'+
     '<div class="body">'+esc(d.summary)+'</div>'+(d.link?'<div>来源 · '+link(d.link)+'</div>':'')+
     '<div class="event-block">可见范围 · '+esc(scope(d.visible))+'<br>参加资格 · '+esc(scope(d.eligible))+'</div>'+
     '<strong>场次与报名 · 北京时间</strong>'
   for(const s of d.sessions){
     const timing=[s.opens&&'开放 '+when(s.opens),s.deadline&&'截止 '+when(s.deadline)].filter(Boolean).join('　')
     body+='<div class="event-block"><b>'+esc([when(s.start),when(s.end)].filter(Boolean).join(' 至 '))+'</b> '+
       (s.full?pill('已满','orange'):'')+'<div>'+esc([s.place,s.limit?'限 '+s.limit+' 人':'名额未说明'].join(' · '))+'</div>'+
       '<div>'+esc(timing)+'</div><div class="body">'+esc(s.instructions)+'</div>'+link(s.signup)+'</div>'
   }
   if(d.benefits.length)body+='<strong>学分与认定</strong>'+
     (x.creditVerified?'':' <small>依据未核实</small>')+d.benefits.map(b=>
       '<div class="event-block"><b>'+esc([benefit[b.type],b.label,b.amount?b.amount+' '+b.unit:'数量未说明'].filter(Boolean).join(' · '))+
       '</b><div class="body">'+esc(b.condition)+'</div><small>适用范围 · '+esc(b.scope?scope(b.scope):'同参加资格')+'</small></div>').join('')
   for(const [key,label] of Object.entries({avatar:'头像',poster:'海报',qr:'报名二维码'})){
     if(x.photos?.[key])body+='<img class="review-photo" alt="'+label+'" src="data:image/jpeg;base64,'+esc(x.photos[key])+'">'
   }
   return body
 }
 function review(x,kind){
   const report=kind==='reports'
   const choices={}
   if(report)choices.resolve=['标记已处理','仅记录处理结果，保留原活动。']
   if(kind==='pending'){
     choices.approve=['通过投稿','通过后发布本版，替换原先的公开版本。学分依据仍未核实。']
     choices.return=['退回修改','原因对作者可见，已发布的旧版继续展示。']
   }
   if(kind==='published'&&x.source!=='school'){
     if(x.creditVerified)choices.unverify=['撤销核验','本版将不再显示学分依据已核实。']
     else if((x.source==='student'||x.orgActive)&&x.data.benefits.length)choices.verify=['核实学分依据','请逐项核对认定条件、适用范围与数量，记录依据。核验仅对本版生效。']
   }
   if(x.source!=='school'&&['published','cancelled'].includes(x.state))
     choices.hide=[report?'下架并结案':'下架活动','将移除公开内容并同时取消待审版本。下架原因对作者可见，请勿透露举报信息。']
   const options=Object.entries(choices).map(([key,[label]])=>
     '<label><input type="radio" name="action" value="'+key+'" required>'+label+'</label>').join('')
   modal(x.title||'活动反馈','<div class="event-detail">'+details(x)+'</div>'+
     '<fieldset class="event-choices"><legend>处理方式</legend>'+options+'</fieldset><p class="event-hint"></p>'+
     '<label>处理说明或依据<textarea name="reason" rows="2" maxlength="150" required></textarea></label>',
     ({action,reason})=>api('events',{action,reason:reason.trim()||(action==='approve'?'审核通过':''),version:x.version,
       id:action==='resolve'?x.id:x.event,...(report&&action==='hide'?{report:x.id}:{})}))
   const submit=dlg.querySelector('.primary')
   submit.disabled=true
   dlg.querySelector('.event-choices').onchange=e=>{
     const action=e.target.value
     dlg.querySelector('.event-hint').textContent=choices[action][1]
     const reason=dlg.querySelector('[name=reason]')
     reason.required=action!=='approve'
     reason.placeholder=action==='approve'?'通过时选填':'必填，请勿填写私人信息'
     submit.textContent='确认'+choices[action][0]
     submit.classList.toggle('event-danger',action==='hide')
     submit.disabled=false
   }
 }
 async function action(name,key,items,filters){
   if(name==='invite')return invite()
   const row=items.find(x=>x.id===key)
   if(!row)throw Error('记录已变更，请刷新列表')
   if(name!=='view')return organization(name,row)
   const page=document.querySelector('.event-page')
   const kind=filters.kind||'pending'
   const {items:[x]}=await api('events?'+new URLSearchParams({kind,id:key}))
   if(!page?.isConnected||dlg.open)return
   if(!x||row.version!==x.version)throw Error('该版本已变更，请刷新列表')
   review(x,kind)
 }
 return {action,render}
}
