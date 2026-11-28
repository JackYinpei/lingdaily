'use client'

import { useCallback, useEffect, useState } from 'react'

const number = value => (value === null || value === undefined ? '不限' : new Intl.NumberFormat('zh-CN').format(value))
const time = value => (value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—')
const KIND_LABELS = { text: '文字', live: '语音通话', speech: '朗读', transcribe: '听写', models: '模型列表' }
const ROLE_LABELS = { user: '学习者', partner: '对方', tool: '工具' }
const input = 'border border-border rounded-md px-2 py-1 bg-background text-sm'
const button = 'px-3 py-1 rounded-md border border-border text-sm hover:bg-muted disabled:opacity-50'

const toDateInput = value => (value ? value.slice(0, 10) : '')
const fromDateInput = value => (value ? new Date(`${value}T23:59:59+08:00`).toISOString() : null)
const toNumber = value => (value === '' || value === null || value === undefined ? null : Number(value))

function LimitsForm({ initial, submitLabel, onSubmit, busy }) {
  const [form, setForm] = useState({
    name: initial?.name || '', note: initial?.note || '',
    tokenQuota: initial?.token_quota ?? '', rateLimitPerMinute: initial?.rate_limit_per_minute ?? '', expiresAt: toDateInput(initial?.expires_at),
  })
  const set = field => event => setForm(current => ({ ...current, [field]: event.target.value }))
  return (
    <form
      className="flex flex-wrap items-end gap-3"
      onSubmit={event => {
        event.preventDefault()
        onSubmit({
          name: form.name.trim(), note: form.note.trim(), tokenQuota: toNumber(form.tokenQuota),
          rateLimitPerMinute: toNumber(form.rateLimitPerMinute), expiresAt: fromDateInput(form.expiresAt),
        })
      }}
    >
      <label className="text-sm">名称<br /><input className={input} value={form.name} onChange={set('name')} required maxLength={80} /></label>
      <label className="text-sm">备注<br /><input className={input} value={form.note} onChange={set('note')} maxLength={500} /></label>
      <label className="text-sm">token 额度（空=不限）<br /><input className={input} type="number" min="0" value={form.tokenQuota} onChange={set('tokenQuota')} /></label>
      <label className="text-sm">每分钟请求上限（空=不限）<br /><input className={input} type="number" min="1" max="10000" value={form.rateLimitPerMinute} onChange={set('rateLimitPerMinute')} /></label>
      <label className="text-sm">到期日（空=永久）<br /><input className={input} type="date" value={form.expiresAt} onChange={set('expiresAt')} /></label>
      <button className={button} disabled={busy} type="submit">{submitLabel}</button>
    </form>
  )
}

function Records({ keyRow }) {
  const [rows, setRows] = useState([])
  const [open, setOpen] = useState(null)
  const [state, setState] = useState('loading')
  const load = useCallback(async before => {
    setState('loading')
    const params = new URLSearchParams({ keyId: keyRow.id, limit: '30' })
    if (before) params.set('before', before)
    const response = await fetch(`/api/admin/relay-requests?${params}`)
    const data = await response.json().catch(() => ({}))
    if (!response.ok) { setState(data.error || '加载失败'); return }
    setRows(current => (before ? [...current, ...data.requests] : data.requests))
    setState(data.requests.length < 30 ? 'done' : 'more')
  }, [keyRow.id])
  useEffect(() => { load() }, [load])
  return (
    <div className="mt-3 border border-border rounded-lg divide-y divide-border">
      {rows.map(row => (
        <div key={row.id} className="p-3 text-sm">
          <button type="button" className="w-full text-left flex flex-wrap gap-x-4 gap-y-1" onClick={() => setOpen(open === row.id ? null : row.id)}>
            <span className="text-muted-foreground">{time(row.created_at)}</span>
            <span>{KIND_LABELS[row.kind] || row.kind}</span>
            <span>{row.provider} · {row.model || '—'}</span>
            <span>{number(row.total_tokens)} token</span>
            {row.kind === 'live' && <span>{Math.round(row.duration_ms / 1000)} 秒</span>}
            <span className={row.status >= 400 ? 'text-red-600' : 'text-muted-foreground'}>{row.status}{row.error ? ` · ${row.error}` : ''}</span>
          </button>
          {open === row.id && (
            <div className="mt-2 space-y-2">
              {row.transcript?.length > 0 && (
                <div className="space-y-1">
                  {row.transcript.map((entry, index) => (
                    <p key={index}>
                      <span className="font-medium">{ROLE_LABELS[entry.role] || entry.role}{entry.source === 'text' ? '（文字）' : ''}：</span>
                      {entry.role === 'tool' ? `${entry.name} ${JSON.stringify(entry.args)}` : entry.text}
                    </p>
                  ))}
                </div>
              )}
              {row.response && <div><p className="font-medium">回复</p><pre className="whitespace-pre-wrap break-all bg-muted p-2 rounded">{row.response}</pre></div>}
              {row.request && <div><p className="font-medium">请求内容</p><pre className="whitespace-pre-wrap break-all bg-muted p-2 rounded max-h-96 overflow-auto">{JSON.stringify(row.request, null, 2)}</pre></div>}
            </div>
          )}
        </div>
      ))}
      <div className="p-3 text-sm text-muted-foreground">
        {state === 'loading' && '加载中…'}
        {state === 'done' && (rows.length ? '没有更多了' : '还没有记录')}
        {state === 'more' && <button className={button} type="button" onClick={() => load(rows.at(-1)?.created_at)}>加载更多</button>}
        {!['loading', 'done', 'more'].includes(state) && state}
      </div>
    </div>
  )
}

export default function RelayKeysPage() {
  const [keys, setKeys] = useState([])
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [created, setCreated] = useState(null)
  const [editing, setEditing] = useState(null)
  const [viewing, setViewing] = useState(null)

  const load = useCallback(async () => {
    const response = await fetch('/api/admin/relay-keys')
    const data = await response.json().catch(() => ({}))
    if (!response.ok) { setError(data.error || '加载失败'); return }
    setError('')
    setKeys(data.keys)
  }, [])
  useEffect(() => { load() }, [load])

  const call = async (method, body, query = '') => {
    setBusy(true)
    try {
      const response = await fetch(`/api/admin/relay-keys${query}`, {
        method, headers: { 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined,
      })
      const data = await response.json().catch(() => ({}))
      if (!response.ok) { setError(data.error || '操作失败'); return null }
      setError('')
      await load()
      return data
    } finally { setBusy(false) }
  }

  return (
    <main className="max-w-6xl mx-auto px-4 py-8">
      <h1 className="text-2xl font-bold mb-1">中转 Key</h1>
      <p className="text-sm text-muted-foreground mb-6">
        发给学习者的 Key（ld- 开头）。App 里填这个 Key、接口地址留空即可使用，Gemini 和 OpenAI 通用；东京中转用服务器上的真实 Key 转发，并记录用量和对话内容。学习者自己的 Key 只转发、不记录。
      </p>
      {error && <p className="mb-4 text-sm text-red-600">{error}</p>}

      <section className="mb-8 border border-border rounded-lg p-4">
        <h2 className="font-semibold mb-3">新建 Key</h2>
        <LimitsForm submitLabel="生成" busy={busy} onSubmit={async values => {
          const data = await call('POST', values)
          if (data) setCreated(data)
        }} />
        {created && (
          <div className="mt-4 p-3 rounded-md bg-muted text-sm">
            <p className="font-medium mb-1">「{created.row.name}」的 Key 只显示这一次，请现在复制发给学习者：</p>
            <div className="flex flex-wrap items-center gap-2">
              <code className="break-all">{created.key}</code>
              <button className={button} type="button" onClick={() => navigator.clipboard?.writeText(created.key)}>复制</button>
              <button className={button} type="button" onClick={() => setCreated(null)}>我已保存</button>
            </div>
          </div>
        )}
      </section>

      <section className="space-y-3">
        {keys.map(key => {
          const expired = key.expires_at && new Date(key.expires_at) <= new Date()
          const exhausted = key.token_quota !== null && key.used_tokens >= key.token_quota
          return (
            <div key={key.id} className="border border-border rounded-lg p-4">
              <div className="flex flex-wrap items-baseline gap-x-4 gap-y-1 text-sm">
                <span className="text-base font-semibold">{key.name}</span>
                <code className="text-muted-foreground">{key.key_prefix}…</code>
                <span className={key.status === 'active' && !expired && !exhausted ? 'text-green-700' : 'text-red-600'}>
                  {key.status !== 'active' ? '已停用' : expired ? '已过期' : exhausted ? '额度用完' : '可用'}
                </span>
                <span>已用 {number(key.used_tokens)} / {number(key.token_quota)} token</span>
                <span>{number(key.request_count)} 次请求</span>
                <span>限速 {key.rate_limit_per_minute ? `${key.rate_limit_per_minute}/分钟` : '不限'}</span>
                <span>到期 {key.expires_at ? time(key.expires_at) : '永久'}</span>
                <span className="text-muted-foreground">最近使用 {time(key.last_used_at)}</span>
              </div>
              {key.note && <p className="text-sm text-muted-foreground mt-1">{key.note}</p>}
              <div className="flex flex-wrap gap-2 mt-3">
                <button className={button} disabled={busy} type="button"
                  onClick={() => call('PATCH', { id: key.id, status: key.status === 'active' ? 'disabled' : 'active' })}>
                  {key.status === 'active' ? '停用' : '启用'}
                </button>
                <button className={button} type="button" onClick={() => setEditing(editing === key.id ? null : key.id)}>修改限制</button>
                <button className={button} disabled={busy} type="button"
                  onClick={() => window.confirm(`把「${key.name}」的用量清零？`) && call('PATCH', { id: key.id, resetUsage: true })}>
                  用量清零
                </button>
                <button className={button} type="button" onClick={() => setViewing(viewing === key.id ? null : key.id)}>
                  {viewing === key.id ? '收起记录' : '使用记录'}
                </button>
                <button className={`${button} text-red-600`} disabled={busy} type="button"
                  onClick={() => window.confirm(`删除「${key.name}」？它的所有使用记录也会一起删除，无法恢复。`) && call('DELETE', null, `?id=${key.id}`)}>
                  删除
                </button>
              </div>
              {editing === key.id && (
                <div className="mt-3">
                  <LimitsForm initial={key} submitLabel="保存" busy={busy} onSubmit={async values => {
                    if (await call('PATCH', { id: key.id, ...values })) setEditing(null)
                  }} />
                </div>
              )}
              {viewing === key.id && <Records keyRow={key} />}
            </div>
          )
        })}
        {!keys.length && !error && <p className="text-sm text-muted-foreground">还没有 Key。</p>}
      </section>
    </main>
  )
}
