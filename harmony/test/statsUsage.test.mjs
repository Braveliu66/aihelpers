import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { stripTypeScriptTypes } from 'node:module'
import { DatabaseSync } from 'node:sqlite'

const read = name => readFileSync(new URL('../entry/src/main/ets/' + name + '.ets', import.meta.url), 'utf8')
  .replace(/^import .*$/gm,'').replaceAll('export ','')
const code = stripTypeScriptTypes(['JournalData','StatsData','StatsUsage'].map(read).join('\n'))
function fixture() {
  const db = new DatabaseSync(':memory:')
  const store = {
    beginTransaction: () => db.exec('BEGIN'), commit: () => db.exec('COMMIT'), rollBack: () => db.exec('ROLLBACK'),
    executeSync: (sql, args = []) => db.prepare(sql).run(...args),
    querySqlSync: (sql, args = []) => {
      const rows = db.prepare(sql).all(...args)
      let i = -1
      return { goToNextRow: () => ++i < rows.length, getString: j => Object.values(rows[i])[j],
        getLong: j => Object.values(rows[i])[j], close: () => {} }
    }
  }
  let now = new Date(2026,11,31,23,59,45).getTime()
  const clock = { getUptime: () => now, TimeType: { STARTUP: 0 } }
  class FakeDate extends Date { static now() { return now } }
  const api = Function('Date','systemDateTime','endpoint',code+'\nreturn {usage, splitHours, usageReport, DateRange}')(FakeDate,clock,'host')
  api.usage.attach(store)
  return { ...api, db, tick: ms => { now += ms } }
}

test('guest, default off and paused do not record, unknown routes never store content, switch isolates and clear removes one owner', () => {
  const { usage, db, tick } = fixture()
  const rows = () => db.prepare('SELECT * FROM usage_hours').all()
  usage.focus(true)
  usage.enable(true)
  usage.page('secret')
  usage.account('a')
  usage.page('首页')
  tick(10000)
  assert.equal(usage.enabled,false)
  assert.deepEqual(rows(),[])
  usage.enable(true)
  tick(1000)
  usage.page('secret')
  tick(1000)
  usage.enable(false)
  usage.page('我的')
  tick(90000)
  usage.account('b')
  assert.equal(usage.enabled,false)
  assert.deepEqual(rows().map(r=>r.page),['数据统计','其他'])
  usage.enable(true)
  tick(7000)
  usage.account('a')
  assert.equal(usage.enabled,false)
  usage.clear()
  assert.deepEqual(rows().map(r=>r.ms),[7000])
  usage.account('b')
  assert.equal(usage.enabled,true)
})

test('midnight, focus changes and navigation never double-count opens, active reading included once', () => {
  const { usage, tick, DateRange, usageReport } = fixture()
  const range = new DateRange('2026-12-01','2027-01-01')
  usage.account('a')
  usage.focus(true)
  usage.enable(true)
  tick(40000)
  usage.focus(false)
  tick(100000)
  usage.focus(true)
  tick(1000)
  usage.page('首页')
  usage.page('首页')
  usage.background()
  usage.focus(true)
  tick(2000)
  const values = usage.read(range)
  assert.deepEqual(values.map(r=>r.ms),[15000,26000,0,2000])
  assert.equal(values.reduce((n,r)=>n+r.opens,0),2)
  assert.equal(values.reduce((n,r)=>n+r.visits,0),3)
  assert.equal(values[0].hour,23)
  assert.equal(values[1].hour,0)
  const report = usageReport(range,usage.since,values)
  assert.equal(report.value,'43 秒')
  assert.equal(report.charts[1].points.length,168)
  assert.equal(report.hint,'对比期记录不足')
  assert.deepEqual(usage.read(range),values)
})

test('fractional DST rollback preserves elapsed time without duplicate visits', () => {
  const zone = process.env.TZ
  try {
    process.env.TZ = 'Australia/Lord_Howe'
    const { splitHours } = fixture()
    const rows = splitHours('首页',Date.parse('2026-04-04T14:55:00Z'),2400000,1,1)
    assert.equal(rows.reduce((n,r) => n+r.ms,0),2400000)
    assert.ok(rows.every(r => r.ms > 0))
    assert.equal(rows.reduce((n,r) => n+r.visits,0),1)
  } finally {
    if (zone) process.env.TZ = zone
    else delete process.env.TZ
  }
})
