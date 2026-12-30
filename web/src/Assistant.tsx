import { useEffect, useRef, useState } from 'react'
import {
  ArrowUp,
  ArrowUpRight,
  Check,
  CircleCheck,
  ClipboardList,
  Copy,
  ExternalLink,
  FileText,
  Lightbulb,
  LockKeyhole,
  MessageSquarePlus,
  Paperclip,
  Square,
  Pencil,
  Plus,
  Quote,
  Sparkles,
  Trash2,
  X,
} from 'lucide-react'
import { account, day, useLocal, type Host } from './shared'
import { ModelPanel, useFrogModel, frogSources } from './FrogModel'
import { Portfolio, Backup, parseAction, previewTools } from './FrogData'
import './assistant.css'
import { FrogAvatar, replyScene, type Scene } from './FrogAvatar'
import { FrogEditor, useFrogLook } from './FrogEditor'

type Turn = { question: string; answer: string; quote: string; endpoint?: string }
type Thread = { id: string; private: boolean; turns: Turn[] }
type Entry = { text: string; enabled: boolean }
type Draft = { id: string; steps: string[]; date: string }
const chat = '新对话',
  history = '历史对话',
  isolated = '独立对话',
  plans = '计划草案'
const sections = [
  chat,
  history,
  isolated,
  '记忆',
  '技能',
  '关注',
  plans,
  '成长档案',
  '个人数据备份',
  '模型与费用',
]
const fresh = (solo = false): Thread => ({ id: crypto.randomUUID(), private: solo, turns: [] })

function Entries({ topic }: { topic: string }) {
  const [items, write] = useLocal<Entry[]>(
    'na-entries-' + topic,
    topic === '技能' ? [{ text: '复习规划 · 拆解目标，分步安排练习与复盘', enabled: true }] : [],
  )
  const [index, select] = useState(-1),
    [text, set] = useState('')
  return (
    <section className="card na-box">
      <h2>{topic === '记忆' ? '我的记忆' : topic === '关注' ? '关注的变化' : '我的技能'}</h2>
      <p className="muted">
        {topic === '记忆'
          ? '仅保留你明确记录的内容，独立对话不读取记忆。'
          : topic === '关注'
            ? '在本机整理希望跟进的课程、考试和通知。不会自动查询学校或调用模型。'
            : '保存常用学习方法。仅记录步骤，不执行外部工具。'}
      </p>
      {items.map((item, i) => (
        <div key={i} className="na-row">
          <button
            className="na-open"
            title={item.enabled ? '停用' : '启用'}
            onClick={() => write(items.map((v, j) => (i === j ? { ...v, enabled: !v.enabled } : v)))}
          >
            {item.enabled ? <CircleCheck size={18} /> : <span>已停用</span>}
            <span>{item.text}</span>
          </button>
          <button
            aria-label="编辑"
            onClick={() => {
              select(i)
              set(item.text)
            }}
          >
            <Pencil size={16} />
          </button>
          <button
            aria-label="删除"
            onClick={() => {
              write(items.filter((_, j) => j !== i))
              select(-1)
              set('')
            }}
          >
            <Trash2 size={16} />
          </button>
        </div>
      ))}
      <form
        className="na-row"
        onSubmit={(e) => {
          e.preventDefault()
          if (!text.trim()) return
          if (index < 0) write([...items, { text: text.trim(), enabled: true }])
          else write(items.map((v, j) => (j === index ? { ...v, text: text.trim() } : v)))
          set('')
          select(-1)
        }}
      >
        <input placeholder={'添加' + topic} value={text} onChange={(e) => set(e.target.value)} />
        <button className="btn primary">{index < 0 ? '确认添加' : '保存'}</button>
      </form>
    </section>
  )
}

function Plan({ draft, host, remove }: { draft: Draft; host: Host; remove: () => void }) {
  const [date, change] = useState(draft.date)
  const [steps, update] = useState(draft.steps)
  const [picked, pick] = useState(steps.map(() => true))
  const [saving, setSaving] = useState(false)
  const selected = steps.flatMap((step, index) => {
    const title = step.trim()
    if (!picked[index] || !title) return []
    // Stable across retries and two windows opening the same draft.
    return [{ id: draft.id + '-' + index, title, date, done: false, source: '奶蛙学习计划 · ' + draft.id }]
  })
  return (
    <section className="card na-box">
      <h3>确认学习计划</h3>
      <label>
        计划日期
        <input type="date" value={date} disabled={saving} onChange={(e) => change(e.target.value)} />
      </label>
      {steps.map((step, i) => (
        <div className="na-row" key={i}>
          <input
            aria-label={'选中步骤' + (i + 1)}
            type="checkbox"
            disabled={saving}
            checked={picked[i]}
            onChange={() => pick(picked.map((v, j) => (i === j ? !v : v)))}
          />
          <input
            aria-label={'第' + (i + 1) + '步'}
            disabled={saving}
            value={step}
            onChange={(e) => update(steps.map((s, j) => (i === j ? e.target.value : s)))}
          />
        </div>
      ))}
      <div className="na-actions">
        <button
          className="btn primary"
          disabled={saving || !host.board.ready || !selected.length || !date}
          onClick={async () => {
            if (saving) return
            setSaving(true)
            try {
              const added = host.board.all.some((t) => t.source === selected[0].source)
              if (!added) {
                await host.board.save(selected)
                host.dirty('待办')
              }
              remove()
              host.toast(added ? '此计划已添加过，未重复创建' : '已添加到待办清单')
            } catch (error) {
              host.toast(error instanceof Error ? error.message : '保存失败，已保留草案')
            } finally {
              setSaving(false)
            }
          }}
        >
          <Check size={16} />
          确认添加 {selected.length} 项
        </button>
        <button className="btn" disabled={saving} onClick={remove}>
          丢弃草案
        </button>
      </div>
    </section>
  )
}

function AnswerBody({ answer }: { answer: string }) {
  const [content, setContent] = useState<{ answer: string; html: string }>()
  useEffect(() => {
    let active = true
    import('./libraryPreview')
      .then(({ preview }) => {
        if (active) setContent({ answer, html: preview(answer) })
      })
      .catch(() => {
        /* 离线时保留原文 */
      })
    return () => {
      active = false
    }
  }, [answer])
  if (content?.answer !== answer) return <>{answer}</>
  return <div className="na-answer" dangerouslySetInnerHTML={{ __html: content.html }} />
}

export function Assistant({ host, compact = false }: { host: Host; compact?: boolean }) {
  const [look, saveLook] = useFrogLook()
  const [linkedQuote, setQuote] = useLocal('assistant-quote', '')
  const [attachment, attach] = useState('')
  const quote = attachment || linkedQuote
  const file = useRef<HTMLInputElement>(null)
  const pending = useRef<AbortController | null>(null)
  const [, record] = useLocal<Record<string, number>>('na-usage', {})
  const [threads, write] = useLocal<Thread[]>('na-threads', [])
  const [active, activate] = useLocal('na-active', '')
  const [drafts, save] = useLocal<Draft[]>('na-plans', [])
  const [text, set] = useState('')
  const model = useFrogModel()
  const [approval, approve] = useState<{
    question: string
    material: string
    names?: string[]
    date?: string
    endpoint: string
    owner: string
  }>()
  const endpoint = JSON.stringify(model.settings)
  const owner = account
  const [setup, configure] = useState(false)
  const [permits] = useLocal<string[]>('preferences', [])
  const [hidden] = useLocal('grade-hidden', false)
  const [profile] = useLocal('frog-portfolio', [])
  useEffect(() => {
    approve(undefined)
    pending.current?.abort()
  }, [owner, hidden, profile, endpoint, host.verified, permits, quote])
  const [checking, check] = useState(false)
  const [response, respond] = useState<{ thread: string; scene: Scene }>()
  useEffect(() => {
    if (!response) return
    const timer = window.setTimeout(() => respond(undefined), 2600)
    return () => window.clearTimeout(timer)
  }, [response])
  const [query, filter] = useState('')
  const section = !compact && sections.includes(host.sub) ? host.sub : chat
  const thread = threads.find(
    (t) => t.id === active && (compact || !host.sub || (section === isolated) === t.private),
  )
  const solo = thread?.private ?? section === isolated
  const visible = compact || section === chat || section === isolated
  useEffect(() => {
    if (!setup) attach('')
    check(false)
    approve(undefined)
    return () => {
      pending.current?.abort()
      pending.current = null
    }
  }, [active, section])
  async function readFile(input: HTMLInputElement) {
    const doc = input.files?.[0]
    input.value = ''
    if (!doc) return
    if (doc.size > 65536 || !/\.(txt|md|markdown)$/i.test(doc.name)) {
      host.toast('请选择 64 KiB 以内的文本或 Markdown 文件')
      return
    }
    try {
      const body = new TextDecoder('utf-8', { fatal: true }).decode(await doc.arrayBuffer()).trim()
      if (!body || body.includes('\0')) throw Error()
      if (input === file.current) attach(body)
    } catch {
      host.toast('请确认文件是非空 UTF-8 文本')
    }
  }
  const end = useRef<HTMLDivElement>(null)
  const field = useRef<HTMLTextAreaElement>(null)
  useEffect(() => {
    const scroll = end.current?.parentElement
    if (scroll) scroll.scrollTop = scroll.scrollHeight
  }, [thread?.id, thread?.turns.length, visible])
  useEffect(() => {
    const chat = end.current?.closest<HTMLElement>('.na-chat')
    if (!chat || !visible) return
    const viewport = window.visualViewport
    const resize = () => {
      if (!chat.contains(document.activeElement)) {
        chat.style.removeProperty('--available')
        return
      }
      const bottom = (viewport?.height ?? innerHeight) + (viewport?.offsetTop ?? 0)
      chat.style.setProperty(
        '--available',
        Math.max(100, bottom - chat.getBoundingClientRect().top - 12) + 'px',
      )
    }
    viewport?.addEventListener('resize', resize)
    viewport?.addEventListener('scroll', resize)
    chat.addEventListener('focusin', resize)
    chat.addEventListener('focusout', resize)
    return () => {
      viewport?.removeEventListener('resize', resize)
      viewport?.removeEventListener('scroll', resize)
      chat.removeEventListener('focusin', resize)
      chat.removeEventListener('focusout', resize)
    }
  }, [visible, compact])
  function navigate(s: string) {
    if (compact) host.panel('')
    host.go('奶蛙助手', s)
  }
  function start(solo: boolean) {
    configure(false)
    const t = fresh(solo)
    write([t, ...threads.filter((it) => it.turns.length)])
    activate(t.id)
    set('')
    setQuote('')
    approve(undefined)
    if (!compact) navigate(solo ? isolated : chat)
  }
  async function send(raw: string, confirmed = false) {
    const question = raw.trim()
    if (!question || pending.current) return
    set(question)
    if (!model.secret) {
      configure(true)
      host.toast('请先连接模型，问题已保留')
      return
    }
    const approved = confirmed ? approval : undefined
    if (
      approved &&
      (approved.endpoint !== endpoint || approved.owner !== account || approved.question !== question)
    )
      return approve(undefined)
    if (!confirmed && quote) {
      approve({ question, material: quote, endpoint, owner })
      return
    }
    const controller = new AbortController()
    pending.current = controller
    const signal = controller.signal
    check(true)
    try {
      if (approved?.names) {
        const fresh = await previewTools(host, approved.names, approved.date!, signal)
        if (fresh !== approved.material) {
          approve({ ...approved, material: fresh })
          if (approved.material) host.toast('资料已变化，请重新确认')
          return
        }
      }
      const references = approved ? approved.material : ''
      const prompt =
        question + (references ? '\n以下是已确认的参考资料，请直接回答，不再查询。\n' + references : '')
      const context = references ? [] : (thread?.turns.filter((t) => t.endpoint === endpoint).slice(-6) ?? [])
      const result = await model.ask(prompt, signal, context)
      if (signal.aborted || owner !== account) return
      const action = parseAction(result)
      if (action?.read) {
        if (approved) throw new Error('模型仍需更多信息，请补充问题后再试。')
        if (solo && action.read.some((k) => ['成长档案', '记忆', '技能', '目标'].includes(k)))
          throw new Error('独立对话无法使用档案、记忆、目标和技能。')
        const names = action.read.filter((k) => frogSources.includes(k))
        if (!names.length) throw new Error('当前模型请求了未开放的资料，本次已停止。')
        if (
          solo ||
          names.some(
            (k) =>
              !permits.includes(
                k === '课表' ? '允许助手查询本机课程' : k === '待办' ? '允许助手查询本机待办' : '未授权',
              ),
          )
        ) {
          approve({ question, material: '', names, date: action.date, endpoint, owner })
          return
        }
        const material = await previewTools(host, names, action.date, signal)
        if (!signal.aborted && owner === account)
          approve({ question, material, names, date: action.date, endpoint, owner })
        return
      }
      const answer = action?.steps
        ? action.answer + '\n\n计划草案\n' + action.steps.map((x) => '- ' + x).join('\n')
        : result
      const current = thread || fresh(solo)
      if (action?.steps) {
        const draft = { id: crypto.randomUUID(), steps: action.steps, date: action.date }
        save((old) => [draft, ...old])
      }
      write((old) => {
        const latest = old.find((t) => t.id === current.id)
        if (thread && !latest) throw new Error('对话已删除。')
        return [
          {
            ...current,
            turns: [
              ...(latest || current).turns,
              { question, answer, quote: '', endpoint: approved ? undefined : endpoint },
            ],
          },
          ...old.filter((t) => t.id !== current.id),
        ]
      })
      const date = day()
      record((counts) => ({ ...counts, [date]: (counts[date] || 0) + 1 }))
      activate(current.id)
      attach('')
      respond({ thread: current.id, scene: replyScene(question) })
      set('')
      setQuote('')
      approve(undefined)
    } catch (e) {
      if (!signal.aborted)
        host.toast(
          e instanceof Error && e.message.length < 90 && /^[\u4e00-\u9fa5]/.test(e.message)
            ? e.message
            : '本次请求未完成，请检查资料、存储和模型配置。',
        )
    } finally {
      if (pending.current === controller) {
        pending.current = null
        check(false)
      }
    }
  }
  return (
    <div className={'na-wrap ' + (compact ? 'na-small' : 'page')}>
      {!compact && (
        <>
          <div className="na-head">
            <h1 className="page-title">奶蛙助手</h1>
            <FrogEditor look={look} save={saveLook} />
            {!host.popup && (
              <button className="btn" onClick={() => host.pop('奶蛙助手', section)}>
                <ExternalLink size={15} />
                独立窗口
              </button>
            )}
          </div>
          <div className="tabs">
            {sections.map((s) => (
              <button
                key={s}
                className={s === (visible ? (solo ? isolated : chat) : section) ? 'active' : ''}
                onClick={() => (s === chat || s === isolated ? start(s === isolated) : navigate(s))}
              >
                {s}
                {s === plans && drafts.length ? ' ' + drafts.length : ''}
              </button>
            ))}
          </div>
        </>
      )}
      {compact && (
        <div className="na-mini">
          <button onClick={() => start(false)}>
            <MessageSquarePlus size={16} />
            新对话
          </button>
          <FrogEditor compact look={look} save={saveLook} />
          <button onClick={() => navigate(history)}>历史</button>
          <button title="展开对话" onClick={() => navigate(solo ? isolated : chat)}>
            <ArrowUpRight size={15} />
          </button>
          <button title="独立窗口" onClick={() => host.pop('奶蛙助手', solo ? isolated : chat)}>
            <ExternalLink size={15} />
          </button>
        </div>
      )}
      {visible && setup ? (
        <div style={{ overflowY: 'auto' }}>
          <button className="btn" onClick={() => configure(false)}>
            返回当前问题
          </button>
          <ModelPanel model={model} toast={host.toast} />
        </div>
      ) : visible ? (
        <div className="na-chat">
          <div className="na-scroll">
            {solo && (
              <p className="na-notice">
                <LockKeyhole size={14} /> 独立对话不使用记忆和其他对话
              </p>
            )}
            {!thread?.turns.length ? (
              <div className="na-intro">
                <FrogAvatar
                  look={look}
                  size={compact ? 82 : 112}
                  scene={checking ? 'thinking' : quote ? 'advice' : 'idle'}
                />
                <h2>{quote ? '一起看看这份资料' : '你好，我是奶蛙'}</h2>
                <p>
                  {quote
                    ? '引用内容将由你核对后发给所选模型。'
                    : '普通问答会附带本对话同一模型最近 6 轮普通问答。引用和工具资料单次确认。'}
                </p>
                <div className="na-options">
                  {[
                    [<FileText size={18} />, quote ? '提炼这段文字的重点' : '看看今天的待办'],
                    [<ClipboardList size={18} />, '拟定复习计划'],
                    [<Lightbulb size={18} />, quote ? '讲解这道题' : '怎么高效复习？'],
                  ].map(([icon, label], i) => (
                    <button key={i} onClick={() => send(String(label))}>
                      {icon}
                      {label}
                    </button>
                  ))}
                </div>
              </div>
            ) : (
              thread.turns.map((t, i) => (
                <div key={i} className="na-turn">
                  <div className="na-question">
                    {t.quote && <blockquote>{t.quote.slice(0, 250)}</blockquote>}
                    {t.question}
                  </div>
                  <div className="na-reply">
                    <FrogAvatar
                      look={look}
                      size={compact ? 28 : 38}
                      animate={false}
                      scene={
                        i !== thread.turns.length - 1
                          ? 'idle'
                          : checking
                            ? 'thinking'
                            : response?.thread === thread.id
                              ? response.scene
                              : 'idle'
                      }
                    />
                    <div>
                      <AnswerBody answer={t.answer} />
                      <div className="na-actions">
                        <button
                          onClick={async () => {
                            try {
                              await navigator.clipboard.writeText(t.answer)
                              host.toast('已复制')
                            } catch {
                              host.toast('无法访问剪贴板，请选中文本复制')
                            }
                          }}
                        >
                          <Copy size={15} />
                          复制
                        </button>
                        {/计划草案/.test(t.answer) ? (
                          <button onClick={() => navigate(plans)}>
                            <ClipboardList size={15} />
                            查看草案
                          </button>
                        ) : (
                          <button
                            onClick={() =>
                              host.task((t.quote || t.question).split('\n')[0].slice(0, 55), '奶蛙助手')
                            }
                          >
                            <Plus size={15} />
                            加入待办
                          </button>
                        )}
                        <button
                          onClick={() => {
                            setQuote(t.quote)
                            set('拟定复习计划')
                            field.current?.focus()
                          }}
                        >
                          拟定计划
                        </button>
                      </div>
                    </div>
                  </div>
                </div>
              ))
            )}
            <div ref={end} />
          </div>
          {checking ? (
            <div className="na-compose na-toolbar" role="status">
              <span>奶蛙正在处理…</span>
              <button
                aria-label="停止"
                onClick={() => {
                  pending.current?.abort()
                  approve(undefined)
                }}
              >
                <Square size={15} />
              </button>
            </div>
          ) : approval ? (
            <div className="na-compose">
              {!approval.material ? (
                <>
                  <b>本次允许读取{approval.names?.join('、')}？</b>
                  <p>只在本机准备预览。你确认后才会把资料发送给模型。</p>
                </>
              ) : (
                <>
                  <b>
                    本次发送给 {model.settings.provider} · {model.settings.model}？
                  </b>
                  <p>
                    模型会看到问题和以下资料，回复将保存在本机。
                    {approval.names ? '继续会再调用一次模型。' : ''}
                  </p>
                  <div className="frog-preview">{approval.material}</div>
                </>
              )}
              <div className="na-actions">
                <button className="btn primary" onClick={() => send(approval.question, true)}>
                  {approval.material ? '本次允许' : '读取并预览'}
                </button>
                <button className="btn" onClick={() => approve(undefined)}>
                  取消
                </button>
              </div>
            </div>
          ) : (
            <div className="na-compose">
              {quote && (
                <div className="na-quote">
                  <Quote size={15} />
                  <span>{quote}</span>
                  <button title="取消引用" onClick={() => (attachment ? attach('') : setQuote(''))}>
                    <X size={15} />
                  </button>
                </div>
              )}
              <textarea
                ref={field}
                rows={compact ? 3 : 2}
                placeholder={quote ? '想了解这段内容的什么？' : '问问奶蛙…'}
                value={text}
                onChange={(e) => set(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
                    e.preventDefault()
                    send(text)
                  }
                }}
              />
              <div className="na-toolbar">
                <input
                  hidden
                  ref={file}
                  type="file"
                  accept=".txt,.md,.markdown"
                  onChange={(e) => void readFile(e.currentTarget)}
                />
                <button
                  title="添加文本附件"
                  aria-label="添加文本附件"
                  className="na-attach"
                  disabled={!!quote}
                  onClick={() => file.current?.click()}
                >
                  <Paperclip size={16} />
                </button>
                <button className="frog-model-button" onClick={() => configure(true)} title="模型与费用">
                  <Sparkles size={14} />
                  <span>
                    {model.secret ? model.settings.provider + ' · ' + model.settings.model : '连接模型'}
                  </span>
                </button>
                <button aria-label="发送" disabled={!text.trim()} onClick={() => send(text)}>
                  <ArrowUp size={18} />
                </button>
              </div>
            </div>
          )}
        </div>
      ) : section === history ? (
        <section className="card na-box">
          <h2>历史对话</h2>
          <input
            type="search"
            value={query}
            onChange={(e) => filter(e.target.value)}
            placeholder="搜索对话内容"
          />
          {!threads.some((t) => t.turns.length) && <p>还没有历史对话。</p>}
          {threads
            .filter((t) => t.turns.some((v) => v.question.includes(query) || v.answer.includes(query)))
            .map((t) => (
              <div className="na-row" key={t.id}>
                <button
                  className="na-open"
                  onClick={() => {
                    activate(t.id)
                    approve(undefined)
                    set('')
                    navigate(t.private ? isolated : chat)
                  }}
                >
                  {t.private && <LockKeyhole size={14} />}
                  {t.turns[0].question.slice(0, 50)}
                </button>
                <button
                  aria-label="删除对话"
                  onClick={() => {
                    write(threads.filter((it) => it.id !== t.id))
                    if (t.id === active) activate('')
                  }}
                >
                  <Trash2 size={16} />
                </button>
              </div>
            ))}
        </section>
      ) : section === plans ? (
        drafts.length ? (
          drafts.map((d) => (
            <Plan
              key={d.id}
              host={host}
              draft={d}
              remove={() => save((current) => current.filter((it) => it.id !== d.id))}
            />
          ))
        ) : (
          <section className="card na-box">
            <h3>还没有计划草案</h3>
            <button className="btn" onClick={() => start(false)}>
              去对话中拟定
            </button>
          </section>
        )
      ) : section === '成长档案' ? (
        <Portfolio host={host} />
      ) : section === '个人数据备份' ? (
        <Backup host={host} />
      ) : section === '模型与费用' ? (
        <ModelPanel model={model} toast={host.toast} />
      ) : (
        <Entries key={section} topic={section} />
      )}
    </div>
  )
}
