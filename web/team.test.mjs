import assert from 'node:assert/strict'
import { test } from 'node:test'
import { canRecall, mergePosts, teamTask, applyRecalls } from './src/teamRules.ts'

const post = seq => ({ seq, body: 'message ' + seq })
test('older pages and repeated live updates merge in order and keep retractions final', () => {
  const a = [post(2), post(3)]
  const removed = { seq: 2, recalled: true, body: '' }
  const b = mergePosts(a, [post(1), removed])
  assert.deepEqual(mergePosts(b, a), [post(1), removed, post(3)])
  assert.deepEqual(mergePosts(b, [post(8)], true), [post(8)])
})
test('recall cut-off uses the original timestamp, never an application', () => {
  assert.ok(canRecall(1000, 120999))
  assert.ok(!canRecall(1000, 121000))
  assert.ok(!canRecall(1000, 120000, true))
})
test('market photos and text are cleared even when a stale send is received again', () => {
  const input = [{ thread:'room', id:'m', photo:'blocked', text:'private', at:1, mine:true }]
  const other = { ...input[0], id:'other' }
  const result = applyRecalls([...input,other], new Set(['m']))
  assert.equal(result[0].photo, undefined)
  assert.equal(result[0].text, '')
  assert.equal(result[0].recalled, true)
  assert.equal(result[1], other)
})
test('team import takes the Beijing calendar date, deduplicates even after subsequent edits', () => {
  const state = {}
  const t = teamTask(state,'room','比赛',Date.UTC(2026,11,30,16,30)/1000)
  assert.equal(t.date,'2026-12-31')
  assert.equal(t.time,'00:30')
  assert.equal(state.localTeams.room,t.id)
  assert.equal(teamTask(state,'room','改期',0), undefined)
})
