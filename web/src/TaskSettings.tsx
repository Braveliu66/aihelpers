import { useState } from 'react'
import type { TaskBoardStore, Preview } from './taskStore'

function size(bytes: number) {
  return (bytes / 1048576).toFixed(2) + ' MiB'
}
export function TaskSettings({ board: b }: { board: TaskBoardStore }) {
  const s = b.status
  const [preview, show] = useState<Preview>()
  const [files, allow] = useState(false)
  const [error, report] = useState('')
  const [busy, wait] = useState(false)
  async function run(action: () => Promise<void>) {
    if (busy) return
    wait(true)
    report('')
    try {
      await action()
    } catch (e) {
      report(e instanceof Error ? e.message : '操作未完成')
    } finally {
      wait(false)
    }
  }
  const local = b.all.flatMap((t) => t.attachments || [])
  return (
    <section className="task-settings">
      <h3>待办同步</h3>
      <p>
        {s.enabled ? '已开启' : '仅本机'}
        {s.revoke ? ' · 已在本机停用，待联网撤回授权' : ''} · {Object.keys(s.pending).length} 项本机变更 ·{' '}
        {s.last ? '上次同步 ' + new Date(s.last).toLocaleString() : '尚未同步'}
      </p>
      <p>仅同步本人账号。服务器加密保存，处理时可读取内容。关闭后保留已上传副本。</p>
      {s.enabled ? (
        <>
          <label>
            <input
              type="checkbox"
              checked={s.files}
              disabled={busy}
              onChange={(e) => {
                const checked = e.target.checked
                void run(() => b.configure(true, checked))
              }}
            />{' '}
            同步附件原件
          </label>
          <button className="btn" disabled={busy} onClick={() => run(() => b.tick())}>
            立即同步
          </button>
          <button className="btn" disabled={busy} onClick={() => run(() => b.configure(false, false))}>
            停止同步
          </button>
        </>
      ) : (
        <button
          className="btn"
          disabled={!b.online || busy || !b.ready}
          onClick={() =>
            run(async () => {
              show(await b.preview())
              allow(false)
            })
          }
        >
          预览并开启
        </button>
      )}
      {preview && !s.enabled && (
        <div className="card">
          <h4>确认合并待办</h4>
          <p>
            本机 {b.all.filter((t) => !t.kind).length} 项 · 附件 {local.length} 份 ·{' '}
            {size([...new Map(local.map((f) => [f.hash, f.size])).values()].reduce((a, n) => a + n, 0))}
          </p>
          <p>
            云端 {preview.tasks} 项 · 附件 {preview.attachments} 份 · {size(preview.used)} /{' '}
            {size(preview.limit)}
          </p>
          <p>
            同一编号合并，同名不同编号保留。同步包括描述、关系、回收站和附件名称，原件另选。每份最多 32
            MiB，回收站计入容量。
          </p>
          <label>
            <input type="checkbox" checked={files} onChange={(e) => allow(e.target.checked)} /> 同步附件原件
          </label>
          <button
            className="btn primary"
            disabled={busy}
            onClick={() =>
              run(async () => {
                await b.configure(true, files)
                show(undefined)
              })
            }
          >
            确认合并
          </button>
          <button className="btn" onClick={() => show(undefined)}>
            取消
          </button>
        </div>
      )}
      {Object.entries(s.conflicts).map(([id, r]) => (
        <div className="card" key={id}>
          <h4>待选择的版本</h4>
          {([true, false] as const).map((mine) => {
            const t = mine ? s.pending[id]?.doc : r.doc
            return (
              <div key={String(mine)}>
                <details>
                  <summary>
                    {mine ? '本机' : '云端'} · {t?.purged ? '已永久删除' : t?.title}{' '}
                    {t?.removed ? '（回收站）' : ''}
                  </summary>
                  <pre style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>
                    {JSON.stringify(t, null, 2)}
                  </pre>
                </details>
                <button
                  className="btn"
                  disabled={busy || !!(mine && !t)}
                  onClick={() => run(() => b.resolve(id, mine))}
                >
                  {mine && r.doc.purged ? '本机另存新事项' : mine ? '保留本机版本' : '保留云端版本'}
                </button>
              </div>
            )
          })}
        </div>
      ))}
      {(error || b.error) && (
        <p role="alert">
          {error || b.error}{' '}
          <button className="btn" onClick={() => run(() => b.tick())}>
            重试
          </button>
        </p>
      )}
      <p>
        网页打开时显示待办提醒，关闭后由手机提醒。
        {'Notification' in window && Notification.permission === 'default' && (
          <button className="btn" onClick={() => Notification.requestPermission()}>
            允许桌面通知
          </button>
        )}
      </p>
    </section>
  )
}
