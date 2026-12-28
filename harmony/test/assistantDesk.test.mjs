import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'

const read = name => readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8')
const src = stripTypeScriptTypes(read('AssistantDeskData'))
const { loadDesk, revise, replaceCard, skillDraft, practice, draftText, searchDesk, saveDesk } =
  await import('data:text/javascript;base64,' + Buffer.from(src).toString('base64'))

test('eight Android built-ins are usable offline, skill revisions restore as a new version', () => {
  const skills = loadDesk('', false)
  assert.equal(skills.length, 8)
  assert.ok(skills.every(s => practice(s).length > 1))
  const original = skills[0]
  const edited = revise(original, original.id, '期末复习', '题目\n检查', false)
  const restored = revise(edited, edited.id, original.title, original.body, false)
  assert.equal(restored.history.length, 2)
  assert.equal(restored.title, original.title)
  assert.equal(edited.history[0].body, original.body)
  assert.throws(() => revise({ ...edited, locked: true }, edited.id, '编辑', '步骤', false))
  assert.deepEqual(searchDesk([edited], '期末 检查'), [edited])
  assert.deepEqual(loadDesk('[]', false), [])
})

test('manual memory edits remove old text, paused cards cannot create a draft', () => {
  assert.deepEqual(loadDesk('', true), [])
  const memory = revise(undefined, 'one', '学习习惯', '喜欢上午阅读', true)
  const fresh = revise(memory, 'one', '学习习惯', '喜欢晚上阅读', true)
  assert.deepEqual(fresh.history, [])
  assert.doesNotMatch(JSON.stringify(fresh), /上午/)
  assert.match(draftText(fresh, true), /晚上/)
  assert.throws(() => draftText({ ...fresh, enabled: false }, true))
  assert.deepEqual(replaceCard([fresh], fresh.id), [])
  assert.throws(() => loadDesk('not JSON', true))
  assert.throws(() => loadDesk('[{}]', true))
  assert.throws(() => revise(undefined, 'id', ' ', 'body', true))
})

test('account mismatch, guest, changed contents and failed storage never publish a successful write', () => {
  const owner = { username: 'owner' }
  const s = { account: owner, demo: false, signedIn: true, readLocal: () => '', saveLocal: () => false }
  const write = () => saveDesk(s, owner, true, '', [])
  assert.throws(write)
  s.saveLocal = () => true
  assert.equal(write(), '[]')
  s.readLocal = () => 'stale'
  assert.throws(write)
  s.readLocal = () => ''
  s.account = { username: 'owner' }
  assert.throws(write)
  s.account = undefined
  assert.throws(() => saveDesk(s, undefined, true, '', []))
  s.account = owner
  s.demo = true
  assert.throws(write)
})

test('SKILL.md text needs frontmatter and includes a warning for unsupported dependencies', () => {
  const raw = '---\nname: study-plan\ndescription: 复习\nallowed-tools: shell\n---\n# 步骤\n回顾笔记\n执行脚本'
  const preview = skillDraft(raw)
  assert.equal(preview.title, 'study-plan')
  assert.match(preview.warning, /allowed-tools/)
  assert.match(preview.body, /回顾笔记/)
  assert.throws(() => skillDraft(raw.replace('study-plan', 'invalid name')))
  assert.throws(() => skillDraft(raw.replace('name:', 'name: one\nname:')))
  assert.throws(() => skillDraft(raw + '\0'))
  assert.throws(() => skillDraft('plain content'))
})

test('imported instructions with script or tool references stay in preview', async () => {
  const { unsupportedSkill } = await import('data:text/javascript;base64,' + Buffer.from(src).toString('base64'))
  for (const body of ['执行脚本', 'step\nbash scripts/check.sh', '~~~\ncode\n~~~', '调用 API']) {
    assert.equal(unsupportedSkill(body), true)
  }
  assert.equal(unsupportedSkill('核对考试日期\n整理大纲'), false)
})
