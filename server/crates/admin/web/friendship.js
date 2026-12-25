// 详情按记录单独请求，列表与定时刷新不取审核正文、举报证据或个人画像。
export function friendshipAdmin({esc,btn,button,select,panel,pairs,pill,table,stamp,input,modal,confirmAction,api}){
 const kinds={rounds:'匹配与统计',reviews:'资料审核',members:'用户管理',reports:'举报与申诉',settings:'题库与规则'}
 const reviews={card:'交友卡与头像',notes:'活动说明',weekly:'本周回答'}
 const states={open:'报名中',computed:'待揭晓',ready:'待揭晓',revealed:'已揭晓',failed:'异常'}
 const dimensions={values:'价值观',communication:'性格与沟通',expectations:'交友期待',pace:'生活节奏'}
 let config
 const name=(key,label,value,type='text',extra='')=>input(key,label,type,'value="'+esc(value)+'" '+extra)
 const reason=()=>input('reason','操作原因（请勿填写私人内容）','text','maxlength="150"')
 const rate=(a,b)=>b?((a||0)*100/b).toFixed(1)+'%':'—'

 function rounds(rows,s){
    return panel('服务与待办',pairs({'待审资料':s.pending,'待处理举报与申诉':s.reports,'当前拉黑记录':s.blocks,'待收消息':s.waiting,'近 24 小时 AI 请求失败':s.errors}))+
      panel('每周匹配',table('周五批次|状态|报名|交友 / 搭子 / 综合|有效配对|匹配率|互选率|耗时|失败次数|详情',rows.map(x=>[
        esc(x.id),pill(states[x.state]||x.state),x.registrations||0,[x.friends||0,x.partners||0,x.combined||0].join(' / '),
        x.matches||0,rate(2*x.matches,x.registrations),rate(x.mutual,x.matches),x.duration_ms==null?'—':x.duration_ms+' 毫秒',x.failures,
        btn('查看','friend-detail',x.id)])))+
      panel('交流与活动',table('批次|48 小时双向|次日至第七天双向|四周后双向|邀约确认|活动履约反馈|满意度 / 样本',rows.map(x=>[
        esc(x.id),rate(x.replied,x.mutual),rate(x.week,x.mutual),rate(x.later,x.mutual),
        rate(x.accepted,x.proposals),rate(x.met,x.answered),x.ratings?x.satisfaction+' / '+x.ratings:'—'])))+
      '<p>交流按揭晓时间分段，以互选成功的配对为分母，仅按双方发信记录统计。观察期未满时数字仍会变化。活动履约按已回答人数统计。</p>'
 }
 function settings(c){
    return panel('匹配规则 · 版本 '+c.version,
        pairs({'每周五北京时间揭晓':clock(c.revealMinute),'提前截止':c.closeBefore+' 分钟','确认期限':c.decisionHours+' 小时','近期去重':c.skipWeeks+' 周',
            '默认门槛':c.threshold,'双方放宽':c.relaxed,'交友权重':c.friendWeights.join(' / '),'搭子权重':c.partnerWeights.join(' / '),
            '每周问题':c.weeklyQuestion,'预设答案':c.weeklyOptions.join('、')})+
            '<p>新版本从下一次新建的批次生效，不改变已创建的批次。</p>',button('编辑规则','friend-rules'))+
        panel('情境题库',table('编号|维度|问题|选项|操作',c.items.map(x=>[esc(x.id),esc(dimensions[x.dimension]),esc(x.text),
            esc(x.options.join(' / ')),btn('编辑','friend-question',x.id)])),button('新增题目','friend-question'))+
        panel('活动目录',table('项目编号|分类|名称|操作',c.activities.map(x=>[esc(x.id),esc(x.category),esc(x.name),
            btn('编辑','friend-activity',x.id)])),button('新增活动','friend-activity'))
 }
 const clock=m=>[Math.floor(m/60),m%60].map(v=>String(v).padStart(2,'0')).join(':')
 let current=[]
 function render(response,filters,index){
    const kind=filters.kind||'rounds'
    const search=kind==='members'?'<input name="q" placeholder="昵称或交友编号" value="'+esc(filters.q)+'">':''
    const top='<section><form id="search">'+select('kind',kinds,kind)+search+'<button class="primary">查询</button></form></section>'
    if(!response)return top
    const {items,summary}=response
    current=items
    config=response.config
    if(kind==='settings')return top+settings(config)
    const body=({
      rounds:()=>rounds(items,summary),
      reviews:()=>panel('待审核资料',table('类型|发布者|批次|提交时间|操作',items.map(x=>[
          esc(reviews[x.kind]),esc(x.nickname),esc(x.round||'—'),stamp(x.created),button('审核','friend-review',x.id)]))),
      members:()=>panel('交友资格',table('昵称|交友编号|学籍核验|当前状态|操作',items.map(x=>[
          esc(x.nickname),esc(x.id),pill(x.eligible?'有效':'无有效核验',x.eligible?'':'gray'),
          pill(x.suspended?'已限制':x.paused?'本人暂停':'正常',x.suspended?'red':''),
          btn(x.suspended?'恢复':'限制',x.suspended?'friend-restore':'friend-suspend',x.id)]))),
      reports:()=>panel('待处理举报与申诉',table('类型|被举报人|原因|提交时间|操作',items.map(x=>[
          pill(x.state==='appeal'?'申诉':'举报','orange'),esc(x.nickname),esc(x.reason),stamp(x.created),button('处理','friend-report',x.id)])))
    })[kind]()
    return top+body+'<div class="pager">'+(index>1?button('上一页','prev'):'')+'第 '+index+' 页'+(items.length===20?button('下一页','next'):'')+'</div>'
 }
 function edit(title,fields,transform){
    const version=config.version
    modal(title,fields+reason(),d=>api('friendship',{action:'config',version,patch:transform(d),reason:d.reason}))
 }
 const split=s=>s.split(/[，,]/).map(x=>x.trim())
 function rules(c){
    const entries={threshold:'默认门槛',relaxed:'双方放宽分数',closeBefore:'提前截止（分钟）',decisionHours:'确认期限（小时）',skipWeeks:'去重周期（周）'}
    edit('匹配规则',name('time','每周五北京时间揭晓',clock(c.revealMinute),'time')+
      Object.entries(entries).map(([key,label])=>name(key,label,c[key],'number','min="1"')).join('')+
      name('friend','交友权重（价值观、性格、期待、兴趣、节奏）',c.friendWeights)+
      name('partner','搭子权重（时间、目的、频率、水平、性格）',c.partnerWeights)+
      '<p>五项权重用逗号分隔，各组之和为 100。</p>'+
      name('question','本周问题',c.weeklyQuestion)+name('options','预设答案（逗号分隔）',c.weeklyOptions),d=>{
        const [h,m]=d.time.split(':').map(Number)
        return {...Object.fromEntries(Object.keys(entries).map(k=>[k,Number(d[k])])),revealMinute:h*60+m,
            friendWeights:split(d.friend).map(Number),partnerWeights:split(d.partner).map(Number),weeklyQuestion:d.question,weeklyOptions:split(d.options)}
      })
 }
 async function action(op,id){
    if(op==='detail'){
        const x=current.find(x=>x.id===id)
        return modal('批次 '+x.id,pairs({'规则版本':x.version,'报名截止':stamp(x.cutoff),'揭晓时间':stamp(x.reveal_at),
            '双方确认':x.mutual||0,'邀约':x.proposals||0,'已接受邀约':x.accepted||0,'有效反馈':x.ratings||0}))
    }
    if(op==='rules')return rules(config)
    if(op==='question'||op==='activity'){
        const question=op==='question'
        const list=question?config.items:config.activities
        const x=list.find(x=>x.id===id)
        const key=name('id','固定编号',id,'text',id?'readonly':'maxlength="50"')
        const fields=question?name('text','问题',x?.text)+'评分维度 '+select('dimension',dimensions,x?.dimension)+
            [0,1,2].map(i=>name('opt'+i,'选项 '+(i+1),x?.options[i])).join(''):
            name('name','活动名称',x?.name)+name('category','活动分类',x?.category)
        return edit((id?'编辑':'新增')+(question?'题目':'活动'),key+fields,d=>{
            if(!id&&list.some(i=>i.id===d.id))throw Error('编号已存在')
            return question?{question:{id:d.id,text:d.text,dimension:d.dimension,options:[d.opt0,d.opt1,d.opt2]}}:
                {activity:{id:d.id,name:d.name,category:d.category}}
        })
    }
    if(op==='suspend'||op==='restore'){
        return confirmAction(op==='suspend'?'限制交友资格':'恢复交友资格','交友编号 '+id+
            (op==='suspend'?'。会撤销待匹配报名、未建立关系的匹配，暂停交友会话。':'。恢复后仍须符合学籍核验要求。'),
            'friendship',{id,action:op})
    }
    const review=op==='review'
    const x=(await api('friendship?'+new URLSearchParams({kind:review?'reviews':'reports',id}))).items[0]
    if(!x)throw Error('该记录已处理，请刷新')
    if(review){
        const fields={nickname:'昵称',intro:'介绍',weeklyAnswer:'本周回答'}
        const {avatar,...text}=x.content
        const photo=x.kind==='card' && /^data:image\/jpeg;base64,[A-Za-z0-9+/]+=*$/.test(avatar)
          ? '<img style="display:block;width:128px;height:128px;object-fit:contain;margin:12px auto;border-radius:12px" alt="待审核头像" src="'+esc(avatar)+'">' : ''
        const body=photo+pairs(Object.fromEntries(Object.entries(text).map(([k,v])=>[fields[k]||k,v])))
        return modal(reviews[x.kind]+' · '+x.nickname,body+select('action',{'':'请选择操作',approve:'通过审核',return:'退回修改'})+reason(),d=>{
            if(!d.action)throw Error('请选择审核操作')
            return api('friendship',{id,...d})
        })
    }
    return modal('举报与申诉',pairs({'被举报人':x.nickname,'交友编号':x.peer,'举报原因':x.reason,'主动提交的证据':x.evidence||'未附证据',
        '上次回复':x.reply||'—','申诉':x.appeal||'—'})+input('reply','给举报人的回复','text','maxlength="150"')+reason(),
        d=>api('friendship',{id,action:'close',...d}))
 }
 return {render,action}
}
