import { TaskSettings } from './TaskSettings'
import { useState } from 'react'
import { Download, LogOut, RefreshCw, HardDrive, UserCircle, CloudCheck } from 'lucide-react'
import { type LiveHost, clearResponses, responseBytes, useQuery, request } from './client'
import { useLocal, storageKey } from './shared'
import { exportCopy } from './Tools'
import { clearLibraryFiles } from './Library'
import { logout } from './Access'
const tabs = ['账号与身份', '设备', '消息订阅', '隐私授权', '数据同步', '缓存', '导出', '外观']
function sizeLabel(bytes: number) {
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1048576) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / 1048576).toFixed(2) + ' MB'
}
export function LiveSettings({
  host: h,
  durable,
  store,
}: {
  host: LiveHost
  durable: boolean
  store: (v: boolean) => void
}) {
  const tab = tabs.includes(h.sub) ? h.sub : tabs[0]
  const [theme, setTheme] = useLocal('theme', '跟随系统')
  const [permits, save] = useLocal<string[]>('preferences', [])
  const [busy, working] = useState(false)
  const daily = useQuery<{ subscribed: boolean }>(
    h.online && tab === '消息订阅' ? '/ai-daily/subscription' : null
  )
  const health = useQuery<{ ok: boolean }>(h.online && tab === '数据同步' ? '/health' : null)
  const [confirm, show] = useState(false)
  const [, refreshSize] = useState(0)
  async function change(action: () => Promise<void>) {
    working(true)
    try {
      await action()
    } catch (e) {
      h.toast((e as Error).message)
    } finally {
      working(false)
    }
  }
  return (
    <div className="page">
      <h1 className="page-title">个人设置</h1>
      <div className="tabs">
        {tabs.map((t) => (
          <button
            key={t}
            className={t === tab ? 'active' : ''}
            onClick={() => {
              show(false)
              h.go('个人设置', t)
            }}
          >
            {t}
          </button>
        ))}
      </div>
      <div className="card padded settings">
        <h2>{tab}</h2>
        {tab === '账号与身份' && (
          <>
            <div className="identity-row">
              <UserCircle size={36} />
              <div>
                <strong>{h.username}</strong>
                <br />
                <small>{h.verified ? '哈尔滨工业大学（威海） · 已核验' : '尚未核实本校身份'}</small>
              </div>
            </div>
            <p>
              {h.verified
                ? '课表、考试等内容按当前账号从服务端读取。'
                : '未绑定的普通账号可以使用个人规划和资料库。若要查看校园内容，请退出后使用教务登录。两种身份不会自动合并。'}
            </p>
            <button className="btn" disabled={busy} onClick={() => change(logout)}>
              <LogOut size={16} />
              退出登录
            </button>
          </>
        )}
        {tab === '设备' && (
          <>
            <p>当前设备 · 自用电脑</p>
            <p>刷新页面可恢复当前会话。独立窗口可共享同一次登录，退出后同步锁定。</p>
          </>
        )}
        {tab === '消息订阅' && (
          <>
            <p>{daily.error || (!h.online ? '请联网后管理订阅' : '最新一期发布后可在校园页阅读。')}</p>
            {daily.data && (
              <label className="setting-row">
                订阅 AI 日报
                <input
                  type="checkbox"
                  role="switch"
                  checked={daily.data.subscribed}
                  disabled={busy}
                  onChange={() =>
                    change(async () => {
                      await request('/ai-daily/subscription', {
                        method: 'PUT',
                        body: JSON.stringify({ subscribed: !daily.data?.subscribed }),
                      })
                      daily.reload()
                    })
                  }
                />
              </label>
            )}
            <button className="btn" onClick={() => h.go('校园', 'AI 日报', 'favorites')}>
              日报收藏
            </button>
          </>
        )}
        {tab === '隐私授权' && (
          <>
            <p>以下授权仅供普通对话查询，独立对话始终单次确认。此版本不向外部模型发送资料。</p>
            {['允许助手查询本机课程', '允许助手查询本机待办'].map((p) => (
              <label key={p} className="setting-row">
                {p}
                <input
                  type="checkbox"
                  role="switch"
                  checked={permits.includes(p)}
                  onChange={() =>
                    save(permits.includes(p) ? permits.filter((x) => p !== x) : [...permits, p])
                  }
                />
              </label>
            ))}
          </>
        )}
        {tab === '数据同步' && <TaskSettings board={h.board} />}
        {tab === '数据同步' && (
          <>
            <p>
              <CloudCheck size={17} /> 学生公网接口 ·{' '}
              {!h.online ? '离线' : health.error || (health.data?.ok ? '连接正常' : '正在检查…')}
            </p>
            <p>消息、日报与社区使用同一个服务账号。教务页面只读取最近保存的记录。</p>
            <p>
              <HardDrive size={17} />{' '}
              日程、笔记、文件与阅读位置仅保存在这台电脑的浏览器中，尚未跨设备同步。
            </p>
            <button
              className="btn"
              onClick={() => {
                if (!h.online) {
                  location.reload()
                  return
                }
                clearResponses()
                window.dispatchEvent(new Event('refresh-web'))
              }}
            >
              <RefreshCw size={16} />
              重新核验
            </button>
          </>
        )}
        {tab === '缓存' && (
          <>
            <p>
              {durable
                ? '此浏览器已允许持久存储。'
                : '浏览器尚未允许持久存储。清理站点数据可能导致本机记录丢失，请先导出。'}
            </p>
            <button
              className="btn"
              disabled={durable || busy}
              onClick={() =>
                change(async () => {
                  const ok = await navigator.storage.persist()
                  store(ok)
                  if (!ok) h.toast('浏览器未授予持久存储权限')
                })
              }
            >
              申请持久存储
            </button>
            <button
              className="btn"
              onClick={() => {
                clearResponses()
                refreshSize((n) => n + 1)
                h.toast('已清除本次会话的请求缓存')
              }}
            >
              清除本页网络缓存（{sizeLabel(responseBytes())} / 500 MB）
            </button>
            <button className="btn" onClick={() => show(true)}>
              移除此账号的本机资料库
            </button>
            {confirm && (
              <div className="conflict">
                <p>将删除此账号在本浏览器导入的文件、笔记、批注和阅读位置。请先备份，关闭其他窗口。</p>
                <button className="btn" onClick={() => show(false)}>
                  取消
                </button>
                <button
                  className="btn"
                  disabled={busy}
                  onClick={() =>
                    change(async () => {
                      await clearLibraryFiles(h.account)
                      for (const key of Object.keys(localStorage))
                        if (key.startsWith(storageKey('lib-'))) localStorage.removeItem(key)
                      for (const k of ['stars', 'history']) {
                        const key = storageKey(k)
                        localStorage.setItem(
                          key,
                          JSON.stringify(
                            JSON.parse(localStorage.getItem(key) || '[]').filter(
                              (x: { page: string }) => x.page !== '资料库'
                            )
                          )
                        )
                      }
                      location.reload()
                    })
                  }
                >
                  确认永久移除
                </button>
              </div>
            )}
          </>
        )}
        {tab === '导出' && (
          <>
            <p>
              导出此账号在当前浏览器保存的明文
              JSON，包括个人记录与笔记。请妥善保管。原始文件和服务端内容需单独保存。
            </p>
            <button className="btn" onClick={()=>exportCopy(h)}>
              <Download size={16} />
              导出本机记录
            </button>
          </>
        )}
        {tab === '外观' && (
          <p>
            {['跟随系统', '浅色', '深色'].map((x) => (
              <button key={x} className={'btn ' + (theme === x ? 'primary' : '')} onClick={() => setTheme(x)}>
                {x}
              </button>
            ))}
          </p>
        )}
      </div>
    </div>
  )
}
