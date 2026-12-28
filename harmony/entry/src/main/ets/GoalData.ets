export const priorities = ['优先', '普通', '稍后']
export const statuses = ['进行中', '暂停', '已完成']

export class Goal {
  id: string
  title: string = ''
  parent: string = ''
  stage: boolean = false
  standard: string = ''
  start: string = ''
  end: string = ''
  priority: number = 2
  status: string = '进行中'
  result: string = ''
  minutes: number = 0
  tasks: string[] = []
  constructor(id: string) {
    this.id = id
  }
}

export function beijingDay(now: number = Date.now()): string {
  return new Date(now + 8 * 3600000).toISOString().slice(0, 10)
}

function dateValid(date: string): boolean {
  return /^\d{4}-\d\d-\d\d$/.test(date) && !Number.isNaN(Date.parse(date)) &&
    new Date(date + 'T00:00:00Z').toISOString().slice(0, 10) === date
}

export function validGoal(g: Goal): boolean {
  return !!g.title.trim() && !!g.id && statuses.includes(g.status) && [1, 2, 3].includes(g.priority) &&
    Number.isInteger(g.minutes) && g.minutes >= 0 && g.minutes <= 2147483647 &&
    g.parent !== g.id && (!g.stage || !!g.parent) && (!g.start || dateValid(g.start)) &&
    (!g.end || dateValid(g.end)) && (!g.start || !g.end || g.start <= g.end)
}

export function parseGoals(raw: string): Goal[] {
  if (!raw) return []
  const goals = JSON.parse(raw) as Goal[]
  if (!goals.every((g: Goal) => validGoal(g) && Array.isArray(g.tasks))) throw new Error('invalid goal')
  return goals
}

export function copyGoal(g: Goal): Goal {
  return JSON.parse(JSON.stringify(g)) as Goal
}

export function updateGoal(goals: Goal[], goal: Goal): Goal[] {
  const old = goals.find((g: Goal) => g.id === goal.id)
  if (!validGoal(goal) || (old && old.parent !== goal.parent) ||
    (goal.parent && !goals.some((g: Goal) => g.id === goal.parent && !g.stage))) {
    throw new Error('invalid goal')
  }
  const saved = copyGoal(goal)
  saved.title = saved.title.trim()
  const all = old ? goals.map((g: Goal) => g.id === saved.id ? saved : g) : goals.concat([saved])
  return all.sort((a: Goal, b: Goal) => a.priority - b.priority)
}

export function progress(goals: Goal[], goal: Goal): string {
  const stages = goals.filter((g: Goal) => g.parent === goal.id && g.stage)
  return stages.length ? '已完成阶段 · ' + stages.filter((g: Goal) => g.status === '已完成').length +
    ' / ' + stages.length : ''
}

export function homeRows(goals: Goal[]): string[] {
  return goals.filter((g: Goal) => !g.parent && g.status === '进行中')
    .sort((a:Goal,b:Goal) => (a.end || '9999-12-31').localeCompare(b.end || '9999-12-31')).map((g:Goal) => {
      const steps = goals.filter((child:Goal) => child.parent === g.id)
      const done = steps.filter((child:Goal) => child.status === '已完成').length
      return g.title.replace(/\|/g,'｜')+'|'+(steps.length ? '已完成阶段 · '+done+' / '+steps.length : g.status)
    })
}

export function taskRow(title: string, day: string, today: string): string {
  if (!title.trim() || !dateValid(day) || day < today) return ''
  return title.trim().replace(/\|/g, '｜') + '|' + day
}

function stepsFor(title: string): string[] {
  if (/保研/.test(title)) return ['核对本校要求和现有成绩', '整理科研与竞赛证明', '准备材料并模拟面试']
  if (/工作|求职|就业|实习|校招/.test(title)) return ['筛选岗位并对照要求', '完善简历与项目案例', '投递并复盘面试']
  if (/考研/.test(title)) return ['对照大纲梳理基础', '专项练习并整理错题', '限时模拟与查漏补缺']
  if (/考试|证书|六级|四级/.test(title)) return ['做一次摸底练习', '练习薄弱题型', '模拟考试并订正']
  return ['梳理现状与验收标准', '完成核心练习或交付', '检验结果并补缺']
}

// Mirror Android GoalReview.routeStages. Suggestions stay in memory until confirmed.
export function routeStages(goals: Goal[], goal: Goal, today: string, freshId: () => string): Goal[] {
  if (goal.stage || goal.status !== '进行中' || progress(goals, goal)) return []
  const first = Date.parse((goal.start > today ? goal.start : today) + 'T00:00:00Z')
  const days = goal.end ? (Date.parse(goal.end + 'T00:00:00Z') - first) / 86400000 + 1 : 28
  const count = Math.min(3, days)
  const steps = stepsFor(goal.title)
  const stages: Goal[] = []
  for (let i = 0; i < count; i++) {
    const stage = new Goal(freshId())
    stage.parent = goal.id
    stage.stage = true
    stage.priority = goal.priority
    stage.title = i === count - 1 ? steps.slice(i).join('、') : steps[i]
    stage.standard = i === count - 1 ? goal.standard || '记录一次实际检验结果' :
      i === 0 ? '列出待补项目及优先级' : '完成并核对一轮练习或材料'
    stage.start = new Date(first + Math.floor(days * i / count) * 86400000).toISOString().slice(0, 10)
    stage.end = new Date(first + (Math.floor(days * (i + 1) / count) - 1) * 86400000).toISOString().slice(0, 10)
    stages.push(stage)
  }
  return stages
}
