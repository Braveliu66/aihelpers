export function noticeAdmin({esc,btn,button,select,panel,pairs,pill,table,stamp,modal,confirmAction,api,dlg}){
 const fields={schools:'学校代码',colleges:'学院',grades:'年级',majors:'专业'}
 const split=value=>[...new Set(value.split(/[,，、\n]+/).map(x=>x.trim()).filter(Boolean))]
 const describe=a=>a.mode==='all'?'全体有效账号':a.mode==='accounts'?'指定账号 '+a.accounts.map(x=>'#'+x).join('、'):
    Object.keys(fields).filter(k=>a[k].length).map(k=>fields[k]+' '+a[k].join('、')).join(' · ')
 let draft
 function edit(data={}){
    const modes={'':'请选择范围',all:'全体有效账号',accounts:'指定账号',students:'已核验学籍'}
    const field=(k,name,placeholder='')=>'<label>'+name+'<input name="'+k+'" value="'+esc(data[k])+'" placeholder="'+placeholder+'"></label>'
    modal('发布通知','<label>标题<input required name="title" maxlength="80" value="'+esc(data.title)+'"></label>'+
        '<label>正文<textarea name="body" required maxlength="2000" rows="5">'+esc(data.body)+'</textarea></label>'+
        '<label>接收范围'+select('mode',modes,data.mode)+'</label>'+
        '<div id="accountScope">'+field('accounts','账号编号','多个编号用逗号分隔')+'</div>'+
        '<div id="schoolScope"><p>填写一项或多项，使用与学籍一致的名称。同一项用逗号分隔，不同项需同时满足。已退出定向的账号不接收。</p>'+
        Object.entries(fields).map(([k,label])=>field(k,label,k==='schools'?'哈尔滨工业大学（威海）填写 hitwh':'不限')).join('')+'</div>',async form=>{
        const {title,body,mode}=form
        let audience={mode}
        if(mode==='accounts'){
          const ids=split(form.accounts)
          if(!ids.length||ids.some(id=>!/^\d+$/.test(id)||!Number.isSafeInteger(+id)||+id<=0))throw Error('请填写有效的账号编号')
          audience.accounts=ids.map(Number)
        }else if(mode==='students'){
          for(const key of Object.keys(fields))audience[key]=split(form[key])
          if(!Object.keys(fields).some(k=>audience[k].length))throw Error('请至少填写一个学籍条件')
        }else if(mode!=='all')throw Error('请选择接收范围')
        const payload={title,body,audience,request:crypto.randomUUID()}
        const current=dlg.querySelector('form')
        const {proof,count}=await api('notices/preview',payload)
        if(!current.isConnected||!dlg.open)return
        draft=form
        modal('预览通知',pairs({'接收范围':describe(audience),'目标人数':count})+
          '<article class="notice-preview"><h3>'+esc(title)+'</h3>'+esc(body)+'</article>'+
          '<p>确认后将向以上账号发布，阅读通知时会记录个人回执。</p>'+button('返回修改','notice-edit'),
          ()=>api('notices/publish',{...payload,proof}))
        dlg.querySelector('.primary').textContent='确认发布给 '+count+' 人'
    })
    const mode=dlg.querySelector('[name=mode]')
    mode.onchange=()=>{
        dlg.querySelector('#accountScope').hidden=mode.value!=='accounts'
        dlg.querySelector('#schoolScope').hidden=mode.value!=='students'
    }
    mode.onchange()
    dlg.querySelector('.primary').textContent='预览并核对人数'
 }
 function render(items,index){
    return panel('已发布通知',table('标题与接收范围|发布时间|目标|已送达|已读|送达未读|未送达|操作',items.map(n=>[
      '<div class="review-copy">'+btn(esc(n.title),'notice-view',n.id)+'<small>'+esc(describe(n.audience))+'</small></div>',
      stamp(n.created),n.total,n.delivered,n.opened,n.delivered-n.opened,n.total-n.delivered,
      btn('个人回执','notice-receipts',n.id)+(n.withdrawn?pill('已撤回','gray'):btn('撤回','notice-withdraw',n.id))
    ]))+'<div class="pager">'+(index>1?button('上一页','prev'):'')+'第 '+index+' 页'+(items.length===20?button('下一页','next'):'')+'</div>',button('发布通知','notice-new'))
 }
 async function receipts(id,page){
    const pageRoot=document.querySelector('#content')
    const {items}=await api('notices/receipts',{id,page})
    if(!pageRoot?.isConnected||location.hash!=='#notices')return
    modal('个人回执',table('账号编号|送达时间|阅读时间',items.map(r=>['#'+esc(r.account),r.delivered?stamp(r.delivered):'未送达',r.opened?stamp(r.opened):'未读']))+
       '<div class="pager">'+(page>1?button('上一页','notice-receipts',id+':'+(page-1)):'')+
       '第 '+page+' 页'+(items.length===20?button('下一页','notice-receipts',id+':'+(page+1)):'')+'</div>')
 }
 async function action(name,key,items){
    if(name==='new')return edit()
    if(name==='edit')return edit(draft)
    if(name==='receipts'){
        const [id,page]=key.split(':')
        return receipts(id,Number(page)||1)
    }
    const n=items.find(r=>r.id===key)
    if(!n)throw Error('请刷新列表后重试')
    if(name==='withdraw')return confirmAction('撤回通知','将停止展示「'+n.title+'」，已阅读的内容无法收回。','notices/withdraw',{id:n.id})
    modal(n.title,pairs({'接收范围':describe(n.audience),'发布人':n.actor,'撤回时间':n.withdrawn?stamp(n.withdrawn):'未撤回'})+
      '<article class="notice-preview">'+esc(n.body)+'</article>')
 }
 return {action,render,reset(){draft=undefined}}
}
