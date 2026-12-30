// Each entry is a title, a summary, and an optional detail, separated by |.
// The preview provider never stores credentials or sends requests.
export class Topic {
  name: string
  rows: string[]
  links: string[]
  action: string

  constructor(name: string, rows: string[] = [], links: string[] = [], action: string = '') {
    this.name = name
    this.rows = rows
    this.links = links
    this.action = action
  }
}

export const categories: string[] = ['教务查询', '学习与规划', '校园资讯', '校园生活']
export const groups: string[][] = [
  ['课程表', '查成绩', '考试安排', '空闲教室', '教务个人数据'],
  ['重要事情', '待办清单', '番茄专注', '每日复盘', '个人知识库', '数据统计'],
  ['校园资讯', '校招信息', 'AI 日报', '校园知识库'],
  ['活动日历', '闲置集市', '临时组队', '任务委托', '同频交友', '好物分享', '经验分享']
]
const aliases: Record<string, string> = {
  '课程表': '课表 上课 周课表', '查成绩': '查分 分数 学分绩 排名', '考试安排': '考场 考试时间',
  '空闲教室': '空教室 自习室', '教务个人数据': '学籍 教务处 个人信息', '重要事情': '重要事件 已收起',
  '待办清单': '今日任务', '番茄专注': '番茄钟 定时器', '每日复盘': '日记', '个人知识库': '个人资料库 课件 笔记',
  '数据统计': '学习统计', '校园资讯': '通知 公告 新闻', '校招信息': '招聘 就业', 'AI 日报': 'AI日报 人工智能',
  '活动日历': '校园活动 文化素质 创新学分 讲座 志愿服务 报名', '闲置集市': '二手 交易',
  '临时组队': '比赛 课设 运动 拼车 招募', '任务委托': '跑腿 搬运 代购 辅导 接单 互助', '同频交友': '匹配', '好物分享': '美食', '经验分享': '求助 讨论'
}

export function matchTool(name: string, input: string): boolean {
  const term = input.trim().toLowerCase()
  return name.toLowerCase().includes(term) || (aliases[name] ?? '').toLowerCase().includes(term)
}

export const settings: string[][] = [
  ['账号登录', '学校身份', '教务个人数据', '首页卡片', '外观与动效'],
  ['我的 AI 伙伴', '模型与 API', '记忆管理', '目标与规划', '管理关注'],
  ['数据与同步', '消息通知', '隐私与安全', '设置', '演示状态']
]
export const states: string[] = ['正常', '空数据', '加载中', '加载失败', '未登录', '权限不足']
export const cards: string[] = ['今日课程', '重要事情', '待办清单', '奶蛙', '目标与规划', 'AI 日报']
export const targets: string[] = ['课程表', '重要事情', '待办清单', '聊一聊', '目标与规划', 'AI 日报']
export const timetable: string[][] = [
  ['高等数学|08:00 – 09:45 · 主楼 302|第 1–2 节 · 林老师 · 第 1–16 周', '大学物理|14:00 – 15:45 · 实验楼 203|第 5–6 节 · 陈老师 · 带实验手册'],
  ['程序设计|10:00 – 11:45 · 研学楼 204', '大学英语|16:00 – 17:45 · 主楼 310'],
  ['线性代数|08:00 – 09:45 · 主楼 502'], ['大学体育|14:00 – 15:45 · 体育馆'],
  ['高等数学|10:00 – 11:45 · 主楼 302'], [], []
]
export const periods: string[] = ['08:00', '10:00', '14:00', '16:00']
export function lessonAt(day: number, time: string): string {
  return timetable[day].find((row: string) => row.split('|')[1].startsWith(time)) ?? ''
}

export function matchesSection(page: string, section: string, row: string, marked: boolean): boolean {
  if (section === '全部') return true
  if (section === '收藏') return marked
  if (page === '个人知识库') {
    const file = row.split('|')[0].endsWith('.pdf')
    return section === '文件' ? file : !file
  }
  return row.includes(section)
}

export const topics: Topic[] = [
  new Topic('课程表', timetable[0], ['考试安排', '空闲教室']),
  new Topic('考试安排', ['大学物理|1 月 5 日 · 09:00|实验楼 301 · 11 号座位 · 请带学生证', '高等数学|1 月 8 日 · 14:00|主楼 203 · 18 号座位']),
  new Topic('查成绩', ['高等数学|92 分 · 5 学分|期中 90 · 期末 94', '大学英语|88 分 · 2 学分', '程序设计|95 分 · 3 学分'], ['学分绩', '成绩排名']),
  new Topic('学分绩', ['本学期  91.6|较上学期 +1.4', '上学期  90.2|已计入 24 学分'], ['成绩排名']),
  new Topic('成绩排名', ['专业排名|12 / 120 人', '班级排名|3 / 30 人']),
  new Topic('学习进度', ['专业必修|68 / 96 学分', '选修课程|12 / 20 学分', '英语四级|已通过'], ['创新学分']),
  new Topic('创新学分', ['机器人竞赛|已认定 · 1 学分', '海洋科普志愿活动|待审核 · 未计入']),
  new Topic('空闲教室', ['主楼 202|周一 · 第 3–4 节 · 64 座', '研学楼 316|周一 · 第 5–6 节 · 48 座', '主楼 507|周二 · 第 1–2 节 · 90 座']),
  new Topic('教务个人数据', ['威海校区 · 计算机学院|2025 级 · 本科', '大学英语四六级|四级 563 · 六级待查'], ['学校身份', '课程表', '考试安排', '查成绩', '学分绩', '学习进度', '创新学分']),
  new Topic('学校身份', ['哈尔滨工业大学（威海）|演示身份 · 未进行真实核验'], ['教务处登录', '隐私与安全']),
  new Topic('待办清单', ['整理物理实验报告|今天 18:00', '复习微积分第三章|今天 20:30', '归还图书|明天'], ['番茄专注'], '添加待办'),
  new Topic('每日复盘', ['昨天 · 状态不错|完成两个番茄钟，整理了三页笔记。'], ['待办清单'], '记录今天'),
  new Topic('番茄专注', ['今日专注|50 分钟 · 2 次', '休息设置|短休息 5 分钟 · 长休息 15 分钟'], ['数据统计']),
  new Topic('数据统计', ['本周专注|6 小时 25 分钟', '待办完成|12 / 16 项', '复盘记录|4 天'], ['学习进度']),
  new Topic('目标与规划', ['期末复习|已完成 3 / 5 个阶段|这周整理错题，周五进行模拟测验。'], ['联合规划', '复习试排', '待办清单'], '新建目标'),
  new Topic('联合规划', ['周一 19:00|复习微积分 · 45 分钟', '周三 15:00|核对物理错题 · 30 分钟'], ['复习试排'], '添加计划'),
  new Topic('复习试排', ['第一轮 · 基础概念|12 月 28 日 · 19:00', '第二轮 · 模拟练习|12 月 30 日 · 14:00'], ['待办清单'], '添加复习任务'),
  new Topic('个人知识库', ['高数课堂笔记|笔记 · 今天 10:20|函数在某点可导，则在该点连续。反过来未必成立。', '实验记录.pdf|示例文件 · 2 页|实验一：测量与误差分析。'], ['数据与同步'], '新建笔记'),
  new Topic('校园知识库', ['图书馆借阅|如何预约阅览室|在图书馆服务页选择日期、楼层与座位。', '校园交通|校内站点一览'], ['校园资讯']),
  new Topic('校园资讯', ['图书馆延长开放时间|通知公告 · 08:30|期末复习期间，阅览区开放至 22:30。', '从海洋观测到智能航行|学术讲座 · 明天 15:00|地点为研学楼报告厅。'], ['活动日历', '校招信息']),
  new Topic('校招信息', ['软件工程师实习|实习信息 · 威海|面向计算机相关专业，需准备一份项目作品。', '研发专场宣讲|专场招聘 · 线上']),
  new Topic('AI 日报', ['今天的 AI 日报|3 分钟读完|今日主题：怎样用一个反例验证自己的推理。先明确命题，再尝试构造边界条件。', '昨日回顾|端侧模型与学习工具'], ['聊一聊']),
  new Topic('活动日历', ['海岸摄影展|12 月 29 日 · 16:00 · 大学生活动中心|校园摄影社举办，可预约参观。', '冬日读书会|12 月 30 日 · 19:00 · 图书馆|分享一本最近读过的书。'], ['我的活动'], '发布活动'),
  new Topic('我的活动'),
  new Topic('重要事情', ['实验报告即将截止|今天 18:00 · 课程待办', '大学物理考试|1 月 5 日 · 09:00'], ['待办清单', '考试安排']),
  new Topic('消息中心', ['活动提醒|摄影展明天开放', '教务提醒|新增 1 项考试安排'], ['通知设置']),
  new Topic('闲置集市', ['九成新台灯|¥ 35 · 校内自提|三档亮度，附充电线。', '高数辅导书|¥ 12 · 北门自提'], ['交易消息'], '发布闲置'),
  new Topic('交易消息', ['小满|台灯还在吗？'], [], '回复消息'),
  new Topic('好物分享', ['桌面收纳盒|宿舍好物 · 12 人喜欢', '不洇墨的笔记本|学习用品 · 8 人喜欢'], [], '分享好物'),
  new Topic('经验分享', ['怎样准备第一次答辩|经验 · 先列出三个关键结论', '求助：选修课如何安排？|求助 · 5 条讨论'], [], '发布经验或求助'),
  new Topic('同频交友', ['小海|摄影 · 羽毛球 · 周末徒步', '南风|读书 · 科幻 · 音乐'], ['交友名片', '交友消息']),
  new Topic('交友名片', ['小满|爱好读书和慢跑'], [], '编辑名片'),
  new Topic('交友消息', ['南风|周末一起去读书会吗？'], [], '回复消息'),
  new Topic('临时组队', ['羽毛球双打|运动 · 2 / 4 人 · 仅演示|真实组队需核实教务身份。', '期末自习搭子|学习 · 3 / 6 人 · 仅演示'], [], '发起组队'),
  new Topic('任务委托', ['任务委托仅安卓端开放|请使用安卓端发布委托或接单。']),
  new Topic('问题反馈', ['离线演示不提交反馈|退出演示后，可在「我的」中提交问题反馈。']),
  new Topic('组织认证', ['校园读书社|虚构组织 · 演示不领取邀请码']),
  new Topic('奶蛙工作台', ['今天的建议|晚饭后留 25 分钟复习微积分。|先做两道错题，再复述关键步骤。'], ['聊一聊', '奶蛙装扮', '目标与规划', '联合规划', '复习试排', '管理关注', '记忆管理', '技能库', '模型与 API', '模型与费用']),
  new Topic('管理关注', ['课程变更|仅在课表变化时提醒', '期末复习|检查计划冲突'], [], '新增关注'),
  new Topic('记忆管理', ['学习偏好|喜欢在上午阅读，晚上做题。'], ['技能库'], '添加记忆'),
  new Topic('技能库', ['错题归类|按知识点和原因分组', '考前自测|用三个问题检查掌握程度'], [], '新建技能'),
  new Topic('模型与 API', ['本地演示|不连接模型 · 不需要密钥'], ['模型与费用', '隐私与安全']),
  new Topic('模型与费用', ['今日用量|0 Token · ¥ 0.00', '后台预算|付费调用已关闭']),
  new Topic('数据与同步', ['浏览缓存|仅本次会话', '跨端同步|未开启'], ['个人资料明文导出', '隐私与安全']),
  new Topic('个人资料明文导出', ['导出范围|仅预览，未生成文件|真实导出需要重新核实身份，并由本人选择保存位置。']),
  new Topic('消息通知', [], ['消息中心', '通知设置']),
  new Topic('设置', [], ['账号资料', '外观与动效', '桌面组件', '首页卡片', '通知设置', '数据与同步', '隐私与安全', '演示状态']),
  new Topic('隐私与安全', [], ['学校身份', '个人资料明文导出']),
  new Topic('桌面组件', ['桌面组件仅安卓端开放|在鸿蒙端可通过首页卡片调整应用内布局。'], ['首页卡片']),
  new Topic('通知设置'), new Topic('外观与动效'), new Topic('演示状态'), new Topic('首页卡片'),
  new Topic('账号资料'), new Topic('账号登录'), new Topic('账号注册'), new Topic('教务处登录'),
  new Topic('我的 AI 伙伴'), new Topic('聊一聊'), new Topic('奶蛙装扮'), new Topic('常用功能')
]

export interface DataSource {
  page(name: string): Topic
}
export class PreviewSource implements DataSource {
  page(name: string): Topic {
    if (name === '外观与主题') return this.page('外观与动效')
    if (name === '个人资料库') return this.page('个人知识库')
    return topics.find((t: Topic) => t.name === name) ?? new Topic(name)
  }
}

export function move(items: string[], from: number, to: number): string[] {
  const result = items.slice()
  if (from >= 0 && from < items.length && to >= 0 && to < items.length) {
    result.splice(to, 0, result.splice(from, 1)[0])
  }
  return result
}

// Navigation parameters pair the owning module with the complete entry.
// Saved activities keep the same key in both views.
export function recordKey(owner: string, row: string): string {
  return (owner === '我的活动' ? '活动日历' : owner) + '|' + row
}
