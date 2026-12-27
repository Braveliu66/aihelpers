import { useCallback, useSyncExternalStore, useMemo, type Dispatch, type SetStateAction } from 'react'

import type { Task } from './taskRules'
import type { TaskBoardStore } from './taskStore'
export type { Task } from './taskRules'
export type LinkItem = { title: string; page: string; sub?: string; id?: string; detail?: string }
export type Category = '日程' | '待办' | '文字笔记' | '阅读位置'
export type Panel = '安排' | '笔记' | '奶蛙' | ''
export interface Host {
  live?: boolean
  page: string
  sub: string
  id: string
  account: string
  online: boolean
  verified: boolean
  identityState?: string
  schoolRefresh?: string
  popup: boolean
  go(page: string, sub?: string, id?: string): void
  pop(page: string, sub?: string, id?: string): void
  panel(p: Panel): void
  ask(text: string): void
  task(title: string, source?: string, date?: string): void
  board: TaskBoardStore
  tasks: Task[]
  setTasks: Dispatch<SetStateAction<Task[]>>
  star(item: LinkItem): void
  stars: LinkItem[]
  visit(item: LinkItem): void
  toast(text: string): void
  dirty(kind: Category): void
}
export function day(offset = 0) {
  const d = new Date()
  d.setDate(d.getDate() + offset)
  return [
    d.getFullYear(),
    String(d.getMonth() + 1).padStart(2, '0'),
    String(d.getDate()).padStart(2, '0'),
  ].join('-')
}
export const isLive = import.meta.env.MODE === 'student'
export let account = isLive ? '' : localStorage.getItem('wxd:demo') === '2' ? '2' : '1'
export function selectAccount(id: string) {
  account = id
}
export const storageKey = (key: string) => (isLive ? 'wxd:student:' : 'wxd:v1:') + account + ':' + key
export function useLocal<T>(key: string, initial: T): [T, Dispatch<SetStateAction<T>>] {
  const id = storageKey(key)
  const start = JSON.stringify(initial)
  const subscribe = useCallback(
    (fn: () => void) => {
      const change = (e: StorageEvent) => {
        if (e.key === id || e.key === null) fn()
      }
      window.addEventListener('storage', change)
      return () => window.removeEventListener('storage', change)
    },
    [id]
  )
  const json = useSyncExternalStore(subscribe, () => localStorage.getItem(id) ?? start)
  const value = useMemo(() => JSON.parse(json) as T, [json])
  const set = useCallback<Dispatch<SetStateAction<T>>>(
    (update) => {
      const old = localStorage.getItem(id)
      const next = JSON.stringify(
        typeof update === 'function' ? (update as (x: T) => T)(JSON.parse(old ?? start)) : update
      )
      if (next === old) return
      try {
        localStorage.setItem(id, next)
      } catch (err) {
        window.dispatchEvent(new Event('storage-full'))
        throw err
      }
      window.dispatchEvent(new StorageEvent('storage', { key: id, oldValue: old, newValue: next }))
    },
    [id, start]
  )
  return [value, set]
}
export const same = (a: LinkItem, b: LinkItem) =>
  a.page === b.page && a.sub === b.sub && a.id === b.id && (!!a.id || a.title === b.title)
export function openLink(h: Host, item: LinkItem) {
  h.go(item.page, item.sub, item.id)
}
