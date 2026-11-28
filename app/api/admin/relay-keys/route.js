import { checkAdmin } from '@/app/lib/adminAuth'
import {
  createRelayKey, createRelayKeySchema, deleteRelayKey, listRelayKeys, updateRelayKey, updateRelayKeySchema,
} from '@/app/lib/server/relayKeys'

export const runtime = 'nodejs'
export const dynamic = 'force-dynamic'

const NO_STORE = { 'Cache-Control': 'no-store' }
const forbidden = () => Response.json({ error: 'Forbidden' }, { status: 403 })
const failed = (operation, error) => {
  console.error(`[admin-relay] ${operation} failed`, error?.message)
  return Response.json({ error: '中转 Key 服务暂时不可用' }, { status: 502 })
}

// Relay keys the operator issues to learners (ADMIN_EMAILS only).
export async function GET() {
  if (!await checkAdmin()) return forbidden()
  try {
    return Response.json({ keys: await listRelayKeys() }, { headers: NO_STORE })
  } catch (error) { return failed('list', error) }
}

/** Creates a key; the plaintext is returned once and never stored. */
export async function POST(request) {
  if (!await checkAdmin()) return forbidden()
  const parsed = createRelayKeySchema.safeParse(await request.json().catch(() => null))
  if (!parsed.success) return Response.json({ error: '参数不正确' }, { status: 400 })
  try {
    return Response.json(await createRelayKey(parsed.data), { status: 201, headers: NO_STORE })
  } catch (error) { return failed('create', error) }
}

export async function PATCH(request) {
  if (!await checkAdmin()) return forbidden()
  const parsed = updateRelayKeySchema.safeParse(await request.json().catch(() => null))
  if (!parsed.success) return Response.json({ error: '参数不正确' }, { status: 400 })
  try {
    const row = await updateRelayKey(parsed.data)
    return row ? Response.json({ key: row }, { headers: NO_STORE }) : Response.json({ error: 'Not found' }, { status: 404 })
  } catch (error) { return failed('update', error) }
}

export async function DELETE(request) {
  if (!await checkAdmin()) return forbidden()
  const id = new URL(request.url).searchParams.get('id') || ''
  if (!/^[0-9a-f-]{36}$/i.test(id)) return Response.json({ error: '参数不正确' }, { status: 400 })
  try {
    await deleteRelayKey(id)
    return Response.json({ deleted: true }, { headers: NO_STORE })
  } catch (error) { return failed('delete', error) }
}
