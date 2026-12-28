import { relationalStore } from '@kit.ArkData'
import { systemDateTime } from '@kit.BasicServicesKit'
import { endpoint } from './Gateway'
import { DateRange, daysInRange, duration, localDay, shiftDay, weekIndex } from './JournalData'
import { Report, StatChart, StatPoint, moveRange } from './StatsData'

const allowedPages: string[] = ['首页', '功能', '我的', 'AI 助手', '模型与 API', '目标与规划', '管理关注',
  '经验分享', '好物分享', '闲置集市', '同频交友', '待办清单', '每日复盘', '校招信息', '校园资讯', 'AI 日报',
  '数据统计', '消息中心', '消息通知', '首页卡片', '课程表', '番茄专注', '专注统计', '专注设置', '教务个人数据',
  '查成绩', '学分绩', '学习进度', '考试安排', '空闲教室', '四六级成绩', '创新学分']

interface UsageHour {
  day: string
  hour: number
  page: string
  ms: number
  visits: number
  opens: number
}

export function splitHours(page: string, start: number, ms: number, visits: number, opens: number): UsageHour[] {
  const rows: UsageHour[] = []
  let at = start
  do {
    const date = new Date(at)
    const offset = date.getMinutes() * 60000 + date.getSeconds() * 1000 + date.getMilliseconds()
    let end = Math.min(start + ms, at + 3600000 - offset)
    // A fractional daylight-saving transition can occur before the next whole hour.
    if (new Date(end - 1).getTimezoneOffset() !== date.getTimezoneOffset() && end > at) {
      let low = at
      while (end - low > 1) {
        const mid = Math.floor((low + end) / 2)
        if (new Date(mid).getTimezoneOffset() === date.getTimezoneOffset()) low = mid
        else end = mid
      }
    }
    rows.push({ day: localDay(at), hour: date.getHours(), page: page, ms: end - at,
      visits: at === start ? visits : 0, opens: at === start ? opens : 0 })
    at = end
  } while (at < start + ms)
  return rows
}

class UsageMeter {
  enabled: boolean = false
  failed: boolean = false
  since: string = ''
  private db?: relationalStore.RdbStore
  private owner: string = ''
  private focused: boolean = false
  private current: string = ''
  private previous: string = ''
  private start: number = 0
  private elapsed: number = 0

  attach(store: relationalStore.RdbStore): void {
    try {
      store.executeSync('CREATE TABLE IF NOT EXISTS usage_settings(owner TEXT PRIMARY KEY, enabled INTEGER, since TEXT)')
      store.executeSync('CREATE TABLE IF NOT EXISTS usage_hours(owner TEXT, day TEXT, hour INTEGER, page TEXT, ' +
        'ms INTEGER, visits INTEGER, opens INTEGER, PRIMARY KEY(owner,day,hour,page))')
      this.db = store
    } catch {
      this.failed = true
    }
  }

  matches(username: string): boolean {
    return !!username && this.owner === endpoint + '/' + username
  }

  account(username: string): void {
    this.leave()
    this.owner = username ? endpoint + '/' + username : ''
    this.enabled = false
    this.since = ''
    this.current = ''
    this.previous = ''
    this.failed = !this.db
    if (!this.db || !this.owner) return
    try {
      const row = this.db.querySqlSync('SELECT enabled,since FROM usage_settings WHERE owner=?', [this.owner])
      try {
        if (row.goToNextRow()) {
          this.enabled = row.getLong(0) === 1
          this.since = row.getString(1)
        }
      } finally {
        row.close()
      }
      this.page('首页')
    } catch {
      this.failed = true
    }
  }

  enable(value: boolean): void {
    if (!this.db || !this.owner || value === this.enabled) return
    if (!value) {
      this.leave()
      this.enabled = false
      this.current = ''
      this.previous = ''
    }
    try {
      const since = this.since || localDay()
      this.db.executeSync('INSERT OR REPLACE INTO usage_settings VALUES(?,?,?)', [this.owner, value ? 1 : 0, since])
      this.since = since
      this.enabled = value
      if (value) this.page('数据统计')
    } catch {
      this.failed = true
    }
  }

  clear(): void {
    this.enable(false)
    if (!this.db || !this.owner) return
    try {
      this.db.beginTransaction()
      try {
        this.db.executeSync('DELETE FROM usage_hours WHERE owner=?', [this.owner])
        this.db.executeSync('DELETE FROM usage_settings WHERE owner=?', [this.owner])
        this.db.commit()
      } catch {
        this.db.rollBack()
        this.failed = true
        return
      }
      this.since = ''
      this.failed = false
    } catch {
      this.failed = true
    }
  }

  page(name: string): void {
    if (!this.enabled) return
    const page = allowedPages.includes(name) ? name : '其他'
    if (this.current === page) return
    this.leave()
    this.current = page
    this.enter()
  }

  focus(value: boolean): void {
    this.focused = value
    if (value) this.enter()
    else this.leave()
  }

  background(): void {
    this.focus(false)
    this.previous = ''
  }

  private enter(): void {
    if (!this.enabled || !this.focused || !this.current || this.start) return
    this.elapsed = systemDateTime.getUptime(systemDateTime.TimeType.STARTUP)
    this.start = Date.now()
  }

  private active(): UsageHour[] {
    if (!this.start) return []
    const ms = Math.max(0, systemDateTime.getUptime(systemDateTime.TimeType.STARTUP) - this.elapsed)
    return splitHours(this.current, this.start, ms, this.current === this.previous ? 0 : 1, this.previous ? 0 : 1)
  }

  private leave(): void {
    if (!this.start || !this.db) return
    const rows = this.active()
    this.start = 0
    this.elapsed = 0
    this.previous = this.current
    try {
      this.db.beginTransaction()
      try {
        for (const row of rows) {
          this.db.executeSync('INSERT OR IGNORE INTO usage_hours VALUES(?,?,?,?,0,0,0)',
            [this.owner, row.day, row.hour, row.page])
          this.db.executeSync('UPDATE usage_hours SET ms=ms+?, visits=visits+?, opens=opens+? ' +
            'WHERE owner=? AND day=? AND hour=? AND page=?', [row.ms, row.visits, row.opens, this.owner, row.day, row.hour, row.page])
        }
        this.db.commit()
      } catch {
        this.db.rollBack()
        this.failed = true
      }
    } catch {
      this.failed = true
    }
  }

  read(range: DateRange): UsageHour[] {
    const rows: UsageHour[] = []
    if (!this.db || !this.owner || !this.since || range.last < this.since) return rows
    const before = moveRange('自定义', usageWindow(range, this.since), false, range.last)
    try {
      const data = this.db.querySqlSync('SELECT day,hour,page,ms,visits,opens FROM usage_hours ' +
        'WHERE owner=? AND day BETWEEN ? AND ? ORDER BY day,hour', [this.owner, before.first, range.last])
      try {
        while (data.goToNextRow()) {
          rows.push({ day: data.getString(0), hour: data.getLong(1), page: data.getString(2), ms: data.getLong(3),
            visits: data.getLong(4), opens: data.getLong(5) })
        }
      } finally {
        data.close()
      }
    } catch {
      this.failed = true
    }
    return rows.concat(this.active().filter((r: UsageHour) => r.day >= before.first && r.day <= range.last))
  }
}

export const usage = new UsageMeter()

function usageWindow(range: DateRange, since: string): DateRange {
  return new DateRange(range.first > since ? range.first : since, range.last)
}

function ranking(counts: Map<string, number>, time: boolean): StatPoint[] {
  const points: StatPoint[] = []
  counts.forEach((n: number, name: string) => {
    points.push(new StatPoint(name, n, time ? duration(n / 1000) : n + ' 次'))
  })
  return points.sort((a: StatPoint, b: StatPoint) => b.value - a.value)
}

export function usageReport(range: DateRange, since: string, rows: UsageHour[]): Report {
  const out = new Report()
  if (!since || range.last < since) return out
  const span = usageWindow(range, since)
  const days = daysInRange(span)
  const before = shiftDay(span.first, -days)
  let previous = 0
  let total = 0
  let visits = 0
  let opens = 0
  const byDay = new Map<string, number>()
  const times = new Map<string, number>()
  const counts = new Map<string, number>()
  const heat = new Array<number>(168).fill(0)
  for (const r of rows) {
    if (r.day < before || r.day > span.last) continue
    if (r.day < span.first) {
      previous += r.ms
      continue
    }
    total += r.ms
    visits += r.visits
    opens += r.opens
    byDay.set(r.day, (byDay.get(r.day) || 0) + r.ms)
    times.set(r.page, (times.get(r.page) || 0) + r.ms)
    counts.set(r.page, (counts.get(r.page) || 0) + r.visits)
    heat[r.hour * 7 + weekIndex(r.day)] += r.ms
  }
  out.title = '前台使用'
  out.value = duration(total / 1000)
  out.hint = before >= since ? '前 ' + days + ' 天 · ' + duration(previous / 1000) : '对比期记录不足'
  out.items = ['日均|' + duration(total / days / 1000), '启动与返回|' + opens + ' 次', '功能访问|' + visits + ' 次']
  if (!times.size) return out
  const trend: StatPoint[] = []
  for (let day = span.first; day <= span.last; day = shiftDay(day, 1)) {
    const key = days <= 62 ? day : day.slice(0, 4) + '年 ' + Number(day.slice(5, 7)) + '月'
    if (trend[trend.length - 1]?.label !== key) trend.push(new StatPoint(key, 0, ''))
    const p = trend[trend.length - 1]
    p.value += byDay.get(day) || 0
    p.detail = duration(p.value / 1000)
  }
  out.charts.push(new StatChart('使用趋势', trend))
  out.ranking = ranking(times, true)
  out.timeline = ranking(counts, false)
  out.charts.push(new StatChart('使用时段', heat.map((ms: number, i: number) =>
    new StatPoint('周' + '一二三四五六日'.charAt(i % 7) + ' · ' + Math.floor(i / 7) + ' 时', ms, duration(ms / 1000))),
    'heat', '横向 0–23 时，纵向周一至周日 · 颜色越深，使用越久'))
  return out
}
