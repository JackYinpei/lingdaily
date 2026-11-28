import 'server-only'

import { createHash, randomBytes } from 'node:crypto'
import { z } from 'zod'
import { getHistoryDatabaseConfig, historyDatabaseRequest } from '../history/server'

// Keys the operator issues for the Tokyo relay (relay/). The relay recognises them by this
// prefix and looks them up by SHA-256 hash; the plaintext is shown to the admin once.
export const RELAY_KEY_PREFIX = 'ld-'
const ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'

export function generateRelayKey() {
  const bytes = randomBytes(40)
  return RELAY_KEY_PREFIX + Array.from(bytes, byte => ALPHABET[byte % ALPHABET.length]).join('')
}

export const hashRelayKey = key => createHash('sha256').update(key).digest('hex')

const KEY_COLUMNS = 'id,name,note,key_prefix,status,token_quota,used_tokens,request_count,rate_limit_per_minute,expires_at,last_used_at,created_at'
const REQUEST_COLUMNS = 'id,key_id,provider,kind,model,status,input_tokens,output_tokens,total_tokens,duration_ms,error,request,response,transcript,created_at'

const limits = {
  note: z.string().trim().max(500),
  tokenQuota: z.number().int().min(0).max(1e12).nullable(),
  rateLimitPerMinute: z.number().int().min(1).max(10000).nullable(),
  expiresAt: z.string().datetime({ offset: true }).nullable(),
}

export const createRelayKeySchema = z.object({
  name: z.string().trim().min(1).max(80),
  note: limits.note.default(''),
  tokenQuota: limits.tokenQuota.default(null),
  rateLimitPerMinute: limits.rateLimitPerMinute.default(null),
  expiresAt: limits.expiresAt.default(null),
}).strict()

export const updateRelayKeySchema = z.object({
  id: z.string().uuid(),
  name: z.string().trim().min(1).max(80).optional(),
  note: limits.note.optional(),
  status: z.enum(['active', 'disabled']).optional(),
  tokenQuota: limits.tokenQuota.optional(),
  rateLimitPerMinute: limits.rateLimitPerMinute.optional(),
  expiresAt: limits.expiresAt.optional(),
  resetUsage: z.boolean().optional(),
}).strict()

function database() {
  const config = getHistoryDatabaseConfig()
  if (!config) throw new Error('Database is not configured')
  return config
}

async function request(path, options) {
  const result = await historyDatabaseRequest(database(), path, options)
  if (!result.ok) throw new Error(`relay ${options?.method || 'GET'} ${path} failed (${result.status})`)
  return result.data
}

export async function listRelayKeys() {
  return request('relay_keys', { params: new URLSearchParams({ select: KEY_COLUMNS, order: 'created_at.desc' }) })
}

/** Creates a key and returns it with its plaintext, which is never stored. */
export async function createRelayKey(input) {
  const key = generateRelayKey()
  const [row] = await request('relay_keys', {
    method: 'POST',
    params: new URLSearchParams({ select: KEY_COLUMNS }),
    prefer: 'return=representation',
    body: {
      name: input.name, note: input.note, key_prefix: key.slice(0, 10), key_hash: hashRelayKey(key),
      token_quota: input.tokenQuota, rate_limit_per_minute: input.rateLimitPerMinute, expires_at: input.expiresAt,
    },
  })
  return { key, row }
}

export async function updateRelayKey({ id, resetUsage, ...input }) {
  const fields = { updated_at: new Date().toISOString() }
  if (input.name !== undefined) fields.name = input.name
  if (input.note !== undefined) fields.note = input.note
  if (input.status !== undefined) fields.status = input.status
  if (input.tokenQuota !== undefined) fields.token_quota = input.tokenQuota
  if (input.rateLimitPerMinute !== undefined) fields.rate_limit_per_minute = input.rateLimitPerMinute
  if (input.expiresAt !== undefined) fields.expires_at = input.expiresAt
  if (resetUsage) Object.assign(fields, { used_tokens: 0, request_count: 0 })
  const [row] = await request('relay_keys', {
    method: 'PATCH',
    params: new URLSearchParams({ id: `eq.${id}`, select: KEY_COLUMNS }),
    prefer: 'return=representation',
    body: fields,
  })
  return row || null
}

export async function deleteRelayKey(id) {
  await request('relay_keys', { method: 'DELETE', params: new URLSearchParams({ id: `eq.${id}` }), prefer: 'return=minimal' })
}

/** One page of a key's relayed requests (newest first), with their stored content. */
export async function listRelayRequests({ keyId, before, limit = 30 }) {
  const params = new URLSearchParams({ select: REQUEST_COLUMNS, order: 'created_at.desc', limit: String(limit) })
  if (keyId) params.set('key_id', `eq.${keyId}`)
  if (before) params.set('created_at', `lt.${before}`)
  return request('relay_requests', { params })
}
