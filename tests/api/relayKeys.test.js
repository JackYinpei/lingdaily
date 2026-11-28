import { createHash } from 'node:crypto'
import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('server-only', () => ({}))
const checkAdmin = vi.fn()
vi.mock('@/app/lib/adminAuth', () => ({ checkAdmin: () => checkAdmin() }))
const calls = []
vi.mock('@/app/lib/history/server', () => ({
  getHistoryDatabaseConfig: () => ({ url: 'https://db.test', key: 'service' }),
  historyDatabaseRequest: async (_config, path, options = {}) => {
    calls.push({ path, ...options })
    if (options.method === 'POST') return { ok: true, status: 201, data: [{ id: 'k1', ...options.body }] }
    return { ok: true, status: 200, data: [] }
  },
}))

const { POST, GET } = await import('@/app/api/admin/relay-keys/route')
const { generateRelayKey, hashRelayKey } = await import('@/app/lib/server/relayKeys')

const post = body => POST(new Request('https://site.test/api/admin/relay-keys', { method: 'POST', body: JSON.stringify(body) }))

describe('relay keys admin API', () => {
  beforeEach(() => { calls.length = 0; checkAdmin.mockResolvedValue({ user: { email: 'admin@test' } }) })

  it('generates ld- keys the Go relay can look up by SHA-256', () => {
    const key = generateRelayKey()
    expect(key).toMatch(/^ld-[A-Za-z0-9]{40}$/)
    expect(hashRelayKey(key)).toBe(createHash('sha256').update(key).digest('hex'))
    expect(generateRelayKey()).not.toBe(key)
  })

  it('refuses non-admins', async () => {
    checkAdmin.mockResolvedValue(null)
    expect((await GET()).status).toBe(403)
    expect((await post({ name: 'x' })).status).toBe(403)
    expect(calls).toHaveLength(0)
  })

  it('stores only the hash and returns the plaintext once', async () => {
    const response = await post({ name: '小王', tokenQuota: 100000, rateLimitPerMinute: 30, expiresAt: '2026-12-31T15:59:59.000Z' })
    expect(response.status).toBe(201)
    const { key, row } = await response.json()
    expect(key).toMatch(/^ld-/)
    const stored = calls.find(call => call.method === 'POST').body
    expect(stored).toMatchObject({ name: '小王', token_quota: 100000, rate_limit_per_minute: 30, key_prefix: key.slice(0, 10), key_hash: hashRelayKey(key) })
    expect(JSON.stringify(stored)).not.toContain(key)
    expect(row.key_hash).toBe(hashRelayKey(key))
  })

  it('validates input', async () => {
    expect((await post({ name: '' })).status).toBe(400)
    expect((await post({ name: 'x', tokenQuota: -1 })).status).toBe(400)
    expect((await post({ name: 'x', extra: true })).status).toBe(400)
  })
})
