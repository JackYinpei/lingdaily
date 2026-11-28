import { checkAdmin } from '@/app/lib/adminAuth'
import { listRelayRequests } from '@/app/lib/server/relayKeys'

export const runtime = 'nodejs'
export const dynamic = 'force-dynamic'

// Requests relayed for issued keys, with the stored content (ADMIN_EMAILS only).
export async function GET(request) {
  if (!await checkAdmin()) return Response.json({ error: 'Forbidden' }, { status: 403 })
  const params = new URL(request.url).searchParams
  const keyId = params.get('keyId') || undefined
  const before = params.get('before') || undefined
  if ((keyId && !/^[0-9a-f-]{36}$/i.test(keyId)) || (before && Number.isNaN(Date.parse(before)))) {
    return Response.json({ error: '参数不正确' }, { status: 400 })
  }
  const limit = Math.min(100, Math.max(1, Number(params.get('limit')) || 30))
  try {
    return Response.json({ requests: await listRelayRequests({ keyId, before, limit }) }, { headers: { 'Cache-Control': 'no-store' } })
  } catch (error) {
    console.error('[admin-relay] requests failed', error?.message)
    return Response.json({ error: '记录暂时加载不了' }, { status: 502 })
  }
}
