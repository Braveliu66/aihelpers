// A topic points at its evidence. Only follow links explicitly attached to this topic.
export function planRead(graphs,hits,dependencies,{context,depth,full}) {
  const q=context.trim().toLowerCase()
  const matches=hits.flatMap(g=>g.topics.filter(t=>q.includes(t.name.toLowerCase())))
  const exact=matches.find(t=>q===t.name.toLowerCase())
  const topics=exact?[exact]:matches
  // A file may touch several topics. Keep their risk hints without choosing one on the reader's behalf.
  const risk=topics.length ? topics.map(t=>t.rule).join(' ') :
    hits.map(g=>[g.title,g.label,...g.topics.map(t=>t.name+' '+t.rule)].join(' ')).join(' ')
  const focus=[...new Set([...hits,...topics.flatMap(t=>t.related.map(f=>graphs.find(g=>g.file===f)))])]
  const levels=['咨询','界面','功能','跨端','授权','架构']
  if (depth && !levels.includes(depth)) throw Error('读取范围可选 '+levels.join('、'))
  const kind=depth || (/架构调整|架构重构|全局架构/.test(q)?'架构':/界面|排版|布局/.test(q)?'界面':
    /咨询|进度|上次/.test(q)?'咨询':'功能')
  const cross=kind==='跨端'||/跨端|账号同步|数据迁移|接口契约/.test(q+' '+risk)
  const sensitive=kind==='授权'||/授权|外发|发送|撤权|付费|计费|费用|隐私|认证|采集|隔离|数据安全|支付/.test(q+' '+risk)
  const selected=full || sensitive || cross || kind==='架构' || topics.length ? focus : focus.slice(0,6)
  const chosen=kind==='架构' ? [...new Set([...selected,...graphs.filter(g=>!g.domain)])] : selected
  const domains=new Set(chosen.filter(g=>g.domain).map(g=>g.domain))
  const related=dependencies.filter(e=>domains.has(e.from)||domains.has(e.to))
  const steps={
    咨询:'核对当前现场及对应交接',
    界面:'核对需求、主流程和界面入口',
    功能:'核对需求、主流程、依赖、决策、源码和测试',
    架构:'结合两张总图和受影响业务域比较替代方案，重大取舍等负责人确认'
  }
  const review=[steps[kind]||steps.功能]
  if (cross) review.push('核对 contracts/openapi/aihelper.yaml 与 docs/03-数据库设计.md、各端实现、旧版兼容与失败恢复')
  if (sensitive) review.push('读完整相关规则、历史决定、拒绝与失败路径，核对授权主体、撤权、费用和数据边界')
  if (topics.length>1) review.push('涉及多个专题，分别核对，不能互相套用授权')
  if (selected.length<focus.length) review.push('部分候选未展开，请用 --full 查看')
  return {topic:topics.length===1?topics[0]:null,topics,chosen,related,review}
}

export function outline({chosen,topics,review}) {
  const lines=[]
  for (const t of topics) {
    lines.push(t.name+' · '+t.rule)
    for (const ref of [t.requirement,t.acceptance])
      lines.push(ref.path.split('#')[0]+' → '+ref.label)
  }
  for (const g of chosen) {
    lines.push('.arch/'+g.file+' · '+g.label+' · '+g.tests.length+' 条测试引用')
    if (!topics.length) for (const t of g.topics) lines.push('可按专题选读 · '+t.name)
    for (const gap of g.gaps) lines.push('待验证 · '+gap)
  }
  for (const path of new Set(chosen.flatMap(g=>g.adrs))) lines.push(path)
  return [...lines,...review].join('\n')
}
