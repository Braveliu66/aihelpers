import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'
import { DatabaseSync } from 'node:sqlite'
const code = readFileSync(new URL('../entry/src/main/ets/Session.ets',import.meta.url),'utf8')
  .split('@Observed')[1].replace('export class','class').replace('export function','function')
const fixture = (request, refresh) => {
  const db = new DatabaseSync(':memory:')
  db.exec("CREATE TABLE tasks(owner TEXT,body TEXT,done INTEGER,PRIMARY KEY(owner,body)); INSERT INTO tasks VALUES('test/legacy','legacy',1)")
  const store = {
    executeSync: (sql, values=[]) => db.prepare(sql).run(...values),
    querySqlSync: (sql, values=[]) => {
      const rows = db.prepare(sql).all(...values)
      let i = -1
      return {goToNextRow:()=> ++i < rows.length, getString:j=>Object.values(rows[i])[j], getLong:j=>Object.values(rows[i])[j], close:()=>{}}
    }
  }
  const Session = Function('cards','groups','PreviewSource','NavPathStack','endpoint','request','refreshAccount',
    'logoutAccount', stripTypeScriptTypes(code)+'\nreturn Session')([], [['课程表']], class { page(){ return {rows:['demo']} } },
      class { clear(){} },'test',request,refresh,async()=>{})
  const s = new Session()
  s.busy = false
  s.attachStore(store)
  return s
}
test('real tasks persist by owner, logout, demo and guest cannot mix records',async()=>{
  const s = fixture()
  const task = "物理作业'|今天"
  assert.deepEqual(s.rows('待办清单'),[])
  assert.ok(s.addTask(task))
  s.check(task)
  s.enterDemo()
  assert.deepEqual(s.rows('待办清单'),['demo'])
  s.logout()
  assert.deepEqual(s.done,[task])
  s.accept({username:'a'})
  assert.deepEqual(s.rows('待办清单'),[])
  assert.ok(s.addTask(task))
  s.accept({username:'b'})
  assert.deepEqual(s.rows('待办清单'),[])
  s.accept({username:'a'})
  assert.deepEqual(s.rows('待办清单'),[task])
  assert.deepEqual(s.done,[])
  assert.ok(s.deleteTask(task))
  s.accept({username:'a'})
  assert.deepEqual(s.rows('待办清单'),[])
})
test('an old response cannot cross logout or restart token renewal', async()=>{
  let release
  let refreshes=0
  const s = fixture(()=>new Promise(resolve=>release=resolve),()=>refreshes++)
  s.accept({username:'a',token:'old'})
  const pending=s.api('school/scores')
  s.logout()
  release('private')
  await assert.rejects(pending,/Session changed/)
  assert.equal(refreshes,0)
})
test('a delayed 401 retries using the already rotated access token',async()=>{
  let fail, refreshes=0
  const s = fixture((path,method,body,token)=>token==='new' ? 'ok' : new Promise((_,reject)=>fail=reject),()=>refreshes++)
  s.accept({username:'a',token:'old'})
  const pending=s.api('me')
  s.account.token='new'
  fail(Error('HTTP 401'))
  assert.equal(await pending,'ok')
  assert.equal(refreshes,0)
})

test('v0.2 upgrade preserves untimed completions, saves time and edit atomically', () => {
  const s = fixture()
  const legacy = {username:'legacy'}
  s.accept(legacy)
  assert.deepEqual(s.done,['legacy'])
  assert.equal(s.finishedAt('legacy'),0)
  s.check('legacy')
  const start=Date.now()
  s.check('legacy')
  assert.ok(s.finishedAt('legacy') >= start)
  assert.ok(s.editTask('legacy','new|tomorrow'))
  assert.ok(s.addTask('other'))
  assert.ok(!s.editTask('other','new|tomorrow'))
  s.accept({username:'second'})
  assert.equal(s.finishedAt('new|tomorrow'),0)
  s.accept(legacy)
  assert.deepEqual(s.done,['new|tomorrow'])
  assert.ok(s.finishedAt('new|tomorrow')>=start)
  s.check('new|tomorrow')
  assert.equal(s.finishedAt('new|tomorrow'),0)
  s.deleteTask('new|tomorrow')
  assert.equal(s.finishedAt('new|tomorrow'),0)
})
test('local storage is scoped to owner, never shared with demo', () => {
  const s = fixture()
  assert.equal(s.readLocal('draft'),'')
  assert.equal(s.saveLocal('draft',"guest's draft"),true)
  s.enterDemo()
  assert.equal(s.saveLocal('draft','demo'),false)
  assert.equal(s.readLocal('draft'),'')
  s.logout()
  s.accept({username:'a'})
  assert.equal(s.readLocal('draft'),'')
  assert.ok(s.saveLocal('draft','new'))
  s.accept({username:'b'})
  assert.equal(s.readLocal('draft'),'')
  s.accept({username:'a'})
  assert.equal(s.readLocal('draft'),'new')
  s.logout()
  assert.equal(s.readLocal('draft'),"guest's draft")
})
test('task ids survive edits and reopen, but cannot follow a replacement or another owner',()=>{
  const s=fixture()
  s.addTask('A|original')
  const id=s.taskId('A|original')
  assert.ok(id)
  s.editTask('A|original','B|edited')
  assert.equal(s.taskId('B|edited'),id)
  s.accept({username:'a'})
  assert.equal(s.taskId('B|edited'),'')
  s.logout()
  assert.equal(s.taskId('B|edited'),id)
  s.deleteTask('B|edited')
  s.addTask('B|edited')
  assert.notEqual(s.taskId('B|edited'),id)
})
test('an unreadable draft cannot be overwritten as empty, failed paired write also preserves the index',()=>{
  const s=fixture()
  assert.ok(s.saveLocal('index','v1','note','private'))
  const read=s.store.querySqlSync
  s.store.querySqlSync=()=>{throw Error('offline')}
  assert.equal(s.readLocal('note'),'')
  assert.equal(s.saveLocal('index','v2','note',''),false)
  s.store.querySqlSync=read
  assert.equal(s.readLocal('note'),'private')
  assert.equal(s.readLocal('index'),'v1')
  assert.ok(s.saveLocal('index','v2','note','updated'))
})
test('a rejected delayed request never starts renewal for a different account',async()=>{
  let fail, rotations=0
  const s=fixture(()=>new Promise((_,reject)=>fail=reject),()=>rotations++)
  s.accept({username:'a',token:'old'})
  const old=s.api('notices')
  s.accept({username:'b',token:'new'})
  fail(Error('HTTP 401'))
  await assert.rejects(old,/401/)
  assert.equal(rotations,0)
  assert.equal(s.account.token,'new')
})
