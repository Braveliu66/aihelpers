import { Batch, Room, Week, checkedTime, parseWeeks, periods, weekLabel } from './Timetable'

interface SavedSchedule {
  week?: number
}

interface Snapshot extends Batch {
  first_week: number
  last_week: number
}

// 与 Android schoolResponse 一致，整批教室必须覆盖完整周次，校验通过后才能写缓存。
export function validateRoomBatch(raw: string): boolean {
  const data = JSON.parse(raw) as Snapshot | null
  if (data === null || (Array.isArray(data.rooms) && !data.rooms.length)) return false
  if (!Array.isArray(data.rooms) || !Number.isInteger(data.first_week) || !Number.isInteger(data.last_week) ||
    data.first_week < 1 || data.last_week > 53 || data.last_week < data.first_week) throw new Error('rooms')
  const seen = new Set<number>()
  for (const room of data.rooms) {
    if (!Number.isInteger(room.week) || room.week < data.first_week || room.week > data.last_week ||
      typeof room.room !== 'string' || typeof room.building !== 'string') throw new Error('room')
    seen.add(room.week)
  }
  if (seen.size !== data.last_week - data.first_week + 1) throw new Error('weeks')
  return true
}

// 只在用户点击刷新、平台已返回完整响应后判断。筛选结果不参与判断。
export function roomSnapshotNeedsSync(raw: string, schedule: string): boolean {
  const data = JSON.parse(raw) as Snapshot | null
  if (!data || !data.rooms.length) return true
  if (!schedule) return false
  try {
    const term = parseWeeks(schedule)[0]?.term
    return !!term && term !== data.term
  } catch {
    return false
  }
}

export interface RoomWeek {
  number: number
  title: string
  dates: string[]
}

export class RoomCalendar {
  today: string = ''
  error: string = ''
  checked: string = ''
  weeks: RoomWeek[] = []
  rooms: Room[] = []

  constructor(raw: string, schedule: string, now: number, demoWeeks: Week[] = []) {
    let data: Snapshot | null
    try {
      data = JSON.parse(raw) as Snapshot | null
    } catch {
      this.error = '尚未取得本周空教室数据。'
      return
    }
    if (data === null) {
      this.error = '尚未获取空教室数据。'
      return
    }
    let weeks: Week[] = demoWeeks
    if (schedule) {
      try {
        weeks = parseWeeks(schedule)
      } catch {
        // 课表不可用时保留教室周次，不推算学校日期。
        weeks = []
      }
    }
    if (weeks.length && weeks[0].term !== data.term) {
      this.error = '空教室快照属于其他学期，请等待本学期更新。'
      return
    }
    const today = new Date(now + 8 * 3600000).toISOString().slice(0, 10)
    this.today = today.slice(5).replace('-', '/')
    const stamp = checkedTime(data.checked_at)
    this.checked = data.term === '演示学期' ? '离线示例' : '教务系统 · ' + (stamp.slice(5) || '待核实') + ' 更新' +
      (stamp.slice(0, 10) < today ? ' · 今日尚未更新' : '')
    const matching = weeks.filter((w: Week) => w.dates.includes(this.today))
    let current = matching.length === 1 ? matching[0] : weeks[0]
    if (matching.length !== 1 && weeks.length && schedule) {
      const saved = (JSON.parse(schedule) as SavedSchedule).week
      current = weeks.find((w: Week) => w.number === saved) ?? weeks[0]
    }
    const first = Math.max(data.first_week, current?.number ?? 1)
    if (!Array.isArray(data.rooms) || !Number.isInteger(first) || !Number.isInteger(data.last_week) ||
      first < 1 || data.last_week < first || data.last_week > 53) {
      this.error = '尚未取得本周空教室数据。'
      return
    }
    this.rooms = data.rooms
    for (let n = first; n <= data.last_week; n++) {
      const dates = weeks.find((w: Week) => w.number === n)?.dates ?? []
      const label = '第' + n + '周'
      const title = dates.length ? weekLabel(dates) + ' · ' + label : label + ' · 日期待核实'
      this.weeks.push({ number: n, dates: dates, title: title })
    }
  }
}

const floors = '其一二三四五六七八九'
export const slots: number[] = [1, 2, 3, 4, 5, 6]
const codes = periods.map((p: string) => p.replace('-', ','))

export function floorLabel(floor: number): string {
  return floor ? floors.charAt(floor) + '楼' : '其他'
}

export function period(slot: number): string {
  return periods[slot - 1].replace('-', '–') + '节'
}

export class RoomEntry {
  name: string
  building: string
  ambiguous: boolean
  block: string
  shortName: string
  floor: number
  days: number[][] = []
  known: boolean[] = []

  constructor(row: Room) {
    this.name = row.room
    this.building = row.building
    this.ambiguous = row.ambiguous === true
    const prefix = /^([A-Z])楼[-－ ]*/.exec(row.room)
    this.block = prefix ? prefix[1] + '楼' : row.building
    this.shortName = prefix ? prefix[1] + row.room.slice(prefix[0].length) : row.room
    const level = /([一二三四五六七八九1-9])楼/.exec(row.room)
    const number = /(?:^|[^0-9])([1-9])[0-9]{2}(?![0-9])/.exec(row.room)
    this.floor = level ? Number(level[1]) || floors.indexOf(level[1]) : Number(number?.[1] ?? 0)
    for (let i = 0; i < 7; i++) {
      const free = row.availableMondayToSunday?.[i]
      const known = Array.isArray(free) && free.every((code: string) => codes.includes(code))
      this.known.push(known)
      this.days.push(known ? slots.filter((n: number) => free.includes(codes[n - 1])) : [])
    }
  }
}

export class RoomList {
  rows: RoomEntry[]
  blocks: string[]

  constructor(rooms: Room[], week: number) {
    this.rows = rooms.filter((row: Room) => row.week === week).map((row: Room) => new RoomEntry(row))
    this.blocks = Array.from(new Set(this.rows.map((r: RoomEntry) => r.block))).sort()
  }

  floors(block: string): number[] {
    const levels = this.rows.filter((r: RoomEntry) => r.block === block).map((r: RoomEntry) => r.floor)
    return Array.from(new Set(levels)).sort((a: number, b: number) => (a || 100) - (b || 100))
  }
}

export function roomGrid(rows: RoomEntry[], block: string, floor: number, query: string,
  selected: number[], day: number): RoomEntry[] {
  const key = query.trim().toLowerCase()
  return rows.filter((r: RoomEntry) => {
    const match = key ? [r.name, r.shortName, r.building].some((v: string) => v.toLowerCase().includes(key)) :
      r.block === block && r.floor === floor
    return match && selected.every((slot: number) => r.days[day].includes(slot))
  }).sort((a: RoomEntry, b: RoomEntry) => a.shortName < b.shortName ? -1 : a.shortName > b.shortName ? 1 : 0)
}

export function roomDescription(room: RoomEntry, day: number): string {
  if (!room.known[day]) return '待核实'
  return room.days[day].length ? '空闲 ' + room.days[day].map(period).join('、') : '全天占用'
}

export function toggleRange(selected: number[], n: number): number[] {
  if (!selected.length) return [n]
  const end = selected[selected.length - 1]
  if (n === end) return selected.slice(0, -1)
  if (selected.includes(n)) return selected.slice(selected.indexOf(n) + 1)
  return slots.slice(Math.min(n, selected[0]) - 1, Math.max(n, end))
}

export function sampleRooms(now: number): string {
  const rooms: Room[] = []
  const labels = ['B201', 'E406', 'G203', 'H105', 'M102', 'M104', 'M105', 'M106', 'M108',
    'M202', 'M303', 'M401', 'N202']
  for (let week = 2; week <= 3; week++) {
    labels.forEach((label: string, i: number) => {
      const days: string[][] = []
      for (let day = 0; day < 7; day++) {
        days.push(codes.filter((code: string, slot: number) => (i + day + week + slot * 2) % 7 < 3))
      }
      rooms.push({ week: week, building: label.charAt(0) === 'M' ? '明学楼' : label.charAt(0) + '楼',
        room: label.charAt(0) + '楼-' + label.slice(1), ambiguous: i === 1, availableMondayToSunday: days })
    })
  }
  const data: Snapshot = { term: '演示学期', first_week: 2, last_week: 3, checked_at: new Date(now).toISOString(), rooms: rooms }
  return JSON.stringify(data)
}
