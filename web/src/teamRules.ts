import type { Task } from './taskRules'
import type { Message } from './MarketFeed'

export function canRecall(sentMs: number, nowMs: number, application = false) {
  return !application && nowMs < sentMs + 120000
}

export function mergePosts<T extends { seq: number; recalled?: boolean }>(existing: T[], page: T[], reset = false) {
  const posts = new Map((reset ? [] : existing).map(p => [p.seq, p]))
  for (const row of page) if (!posts.get(row.seq)?.recalled) posts.set(row.seq, row)
  return [...posts.values()].sort((a, b) => a.seq - b.seq)
}

export function applyRecalls(list: Message[], ids: ReadonlySet<string>) {
  return list.map(m => !ids.has(m.id) || m.recalled ? m : {
    id: m.id, thread: m.thread, mine: m.mine, at: m.at, text: '', recalled: true,
  })
}

// This map lives only in the encrypted per-account task board, under the board's cross-window lock.
export type LocalTeams = { localTeams?: Record<string, string> }
export function teamTask(state: LocalTeams, room: string, title: string, start: number): Task | undefined {
  const origins = state.localTeams ??= {}
  if (origins[room]) return
  const id = origins[room] = crypto.randomUUID()
  const minute = new Date(start * 1000 + 8 * 3600000).toISOString()
  return { id, title, date: minute.slice(0, 10), time: minute.slice(11, 16), done: false, source: '临时组队 · 仅本机' }
}
