-- LingDaily relay gateway (Tokyo, relay/): API keys the operator issues to learners in place
-- of the real Google Gemini / OpenAI keys, their limits, and every relayed request with its
-- content (text payloads, model replies, voice-call subtitles; never raw audio).
-- Learners' own provider keys are passed through the relay and never reach these tables.
-- Plaintext issued keys are never stored: key_hash is SHA-256 of the key, key_prefix is for
-- display only. Only service_role (the relay and the admin API) may access these tables.
begin;

create table if not exists public.relay_keys (
  id uuid primary key default gen_random_uuid(),
  name text not null,
  note text not null default '',
  key_prefix text not null,
  key_hash text not null unique,
  status text not null default 'active',
  token_quota bigint,
  used_tokens bigint not null default 0,
  request_count bigint not null default 0,
  rate_limit_per_minute integer,
  expires_at timestamptz,
  last_used_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  constraint relay_keys_name_check check (char_length(name) between 1 and 80),
  constraint relay_keys_note_check check (char_length(note) <= 500),
  constraint relay_keys_prefix_check check (char_length(key_prefix) between 4 and 16),
  constraint relay_keys_hash_check check (key_hash ~ '^[0-9a-f]{64}$'),
  constraint relay_keys_status_check check (status in ('active', 'disabled')),
  constraint relay_keys_quota_check check (token_quota is null or token_quota >= 0),
  constraint relay_keys_used_check check (used_tokens >= 0 and request_count >= 0),
  constraint relay_keys_rate_check check (rate_limit_per_minute is null or rate_limit_per_minute between 1 and 10000)
);

create table if not exists public.relay_requests (
  id uuid primary key default gen_random_uuid(),
  key_id uuid not null references public.relay_keys(id) on delete cascade,
  provider text not null,
  kind text not null,
  model text not null default '',
  status integer not null default 0,
  input_tokens bigint not null default 0,
  output_tokens bigint not null default 0,
  total_tokens bigint not null default 0,
  duration_ms integer not null default 0,
  error text not null default '',
  request jsonb,
  response text not null default '',
  transcript jsonb,
  created_at timestamptz not null default now(),
  constraint relay_requests_provider_check check (provider in ('gemini', 'openai')),
  constraint relay_requests_kind_check check (kind in ('text', 'live', 'speech', 'transcribe', 'models')),
  constraint relay_requests_tokens_check check (input_tokens >= 0 and output_tokens >= 0 and total_tokens >= 0),
  constraint relay_requests_model_check check (char_length(model) <= 120),
  constraint relay_requests_error_check check (char_length(error) <= 500)
);

create index if not exists relay_requests_key_created_idx on public.relay_requests (key_id, created_at desc);
create index if not exists relay_requests_created_idx on public.relay_requests (created_at desc);

alter table public.relay_keys enable row level security;
alter table public.relay_requests enable row level security;

revoke all on public.relay_keys from public, anon, authenticated;
revoke all on public.relay_requests from public, anon, authenticated;
grant select, insert, update, delete on public.relay_keys to service_role;
grant select, insert, update, delete on public.relay_requests to service_role;

-- Atomic usage increments from the relay, so an admin reset is never overwritten by a stale total.
create or replace function public.relay_add_usage(p_key_id uuid, p_tokens bigint, p_requests bigint)
returns void
language sql
security definer
set search_path = public
as $$
  update public.relay_keys
  set used_tokens = used_tokens + greatest(p_tokens, 0),
      request_count = request_count + greatest(p_requests, 0),
      last_used_at = now()
  where id = p_key_id;
$$;

revoke all on function public.relay_add_usage(uuid, bigint, bigint) from public, anon, authenticated;
grant execute on function public.relay_add_usage(uuid, bigint, bigint) to service_role;

commit;
