import test from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { join } from 'node:path'
import { rootDir, read } from './catalog.mjs'

// Independent checkpoints from the product decisions and code. A passing text
// check never replaces running the referenced tests or reviewing an auth change.
const product = 'docs/01-产品需求.md'
const sync = 'docs/decisions/ADR-0009-个人待办与账号同步.md'
const scenarios = [
  {
    name:'奶蛙推荐', graphs:['events/flow.mmd','assistant/flow.mmd'],
    decision:[product,'本人勾选最多三场','不发送个人课表、学籍、学分缺口和聊天记录','网页继续在本地排序'],
    code:['EventChoices.kt','.take(3)'], check:'frogCannotPromoteConflictsOrLeakPrivateAgenda',
    limits:[/最多[3三]场/,/预览.*模型.*(费用|计费).*(仅本次|单次)/,/不发.*课表.*学籍.*缺口.*聊天/,/失败不自动重试/,/真实回复待验证/,/(Web|网页).*本地/]
  },
  {
    name:'账号同步', graphs:['tasks/flow.mmd','access/flow.mmd'],
    decision:[sync,'每台设备单独开启','原件授权不随待办授权打开','关闭同步保留两边副本','按账号命名的 IndexedDB'],
    code:['TaskSync.kt','!state.optBoolean("files")'], check:'two_devices_and_another_owner',
    limits:[/普通账号/,/按账号隔离/,/每台设备默认关闭/,/预览后确认/,/原件单独授权/,/关闭.*停止传输.*保留.*副本/,/服务端.*可读取/,/不扩展.*复盘.*教务.*奶蛙/]
  },
  {
    name:'教务采集', graphs:['academic/flow.mmd','academic/impl/login.mmd','academic/impl/sync.mmd'],
    decision:[product,'普通登录不触发教务采集','AI 读取需另行授权','空教室复用当天首个进入新教务学生端的手机会话','公共库仅存校区快照','当期整批数据缺失时'],
    code:['server/crates/school/src/sync.rs','school_job(owner,section,scope)'],
    check:'a failed reread after revocation cannot redisplay the old school records',
    limits:[/普通登录不触发教务采集/,/直登.*授权.*身份核实/,/AI\s*读取另行授权/,/失败.*保留/,/撤权.*停止.*隐藏/,/Web.*只读/,/空教室.*当天首个.*新教务.*手机会话/,/公共库仅存校区快照/]
  },
  {
    name:'组织认证', graphs:['events/flow.mmd','experience/flow.mmd'],
    decision:[product,'发放一次性邀请码','组织署名由服务端核验','个人活动、经验、求助、组队公开自填文字仍送审','编辑保持原署名','认证撤销后保留历史展示','禁止继续以该组织发布或编辑'],
    code:['server/crates/demo/src/organizations.rs','NOT revoked AND claimed IS NULL AND expires>now() FOR UPDATE'],
    check:'organization_invitation_is_single_use_and_controls_avatar',
    limits:[/教务直登/,/一次性邀请码.*过期.*撤销.*已领取.*拒绝/,/资料.*分开/,/服务端.*核验.*认证.*直发/,/原署名/,/撤销后保留.*禁止新发和编辑/,/个人.*求助.*组队.*审核/,/个人好物.*美食.*闲置直发/]
  },
  {
    name:'跨端待办', graphs:['tasks/impl/merge.mmd','tasks/flow.mmd'],
    decision:[sync,'按稳定 ID 合并','保留同名不同 ID','冲突时用户选择','原件授权不随待办授权打开','每份 32 MiB','共 256 MiB'],
    code:['TaskSync.kt','conflicts.put(id, remote)'], check:'mergePreservesEditsAndConflictsAcrossPages',
    limits:[/稳定\s*ID/i,/同名不同.*分开/,/冲突.*本人选择/,/分页.*补传/,/原件单独授权/,/32 MiB.*256 MiB/,/不计费/,/鸿蒙默认仅本机.*每台设备预览后确认开启/]
  },
  {
    name:'模型授权', graphs:['assistant/impl/consent.mmd','assistant/flow.mmd','assistant/impl/tools.mmd'],
    decision:[product,'发送校园资料需另行授权','访客和独立对话每次选择','校园资料和对应回答仅在当前对话临时展示','最多四次模型请求'],
    code:['AssistantSession.kt','if (changed) providerIndependent else shared'], check:'refusingPreloadedFactsStopsBeforeRequest',
    limits:[/本机.*外发分开/,/普通对话.*按类别/,/访客.*独立.*每次/,/可撤回/,/拒绝.*预取.*请求为零/,/最多四次请求/,/压缩.*规划.*另计费/,/不写历史.*摘要.*导出/,/旧版.*失效.*新版.*未撤销.*保留.*静态/]
  }
]

for (const {name,graphs,decision,code,check,limits} of scenarios) {
  test('精简上下文回放 · '+name, () => {
    const run = (...args) => execFileSync(process.execPath,
      ['docs/architecture/build.mjs','--context',name,...args], {cwd:rootDir,encoding:'utf8'})
    const {topic,chosen,related} = JSON.parse(run('--json'))
    assert.equal(topic.name,name)
    const text = run()
    assert.ok(text.includes(topic.rule) && text.includes(graphs[0]),'默认输出必须保留完整约束和首图入口')
    for (const pattern of limits) assert.match(topic.rule,pattern)
    for (const file of graphs) assert.ok(chosen.some(g=>g.file===file),'未下钻 '+file)
    assert.ok(chosen.some(g=>g.tests.some(t=>t.name===check)),'缺少测试 '+check)
    if (name==='奶蛙推荐') assert.ok(related.some(e=>e.from==='events' && e.to==='assistant'))
    if (name==='模型授权') assert.ok(chosen.some(g=>g.gaps.some(s=>s.includes('换模型'))),'缺少模型切换的验证缺口')
    const [doc,...facts] = decision
    assert.ok(topic.requirement.path.startsWith(doc+'#'),'需求链接未指向对应的正式来源')
    assert.ok(topic.acceptance.path.startsWith('docs/05-测试与验收.md#'),'缺少验收入口')
    const source = read(join(rootDir,doc))
    const section = source.split(/^#{1,6} /m).find(s=>s.startsWith(topic.requirement.label+'\n'))
    assert.ok(section?.includes(facts[0]),'需求章节未命中 '+facts[0])
    for (const fact of facts) assert.ok(source.includes(fact),doc+' 需复核 '+fact)
    const ref = chosen.flatMap(g=>g.refs).find(p=>p===code[0]||p.endsWith('/'+code[0]))
    assert.ok(ref && read(join(rootDir,ref)).includes(code[1]),'需复核实现 '+code[0])
  })
}
