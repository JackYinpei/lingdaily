# Podcast voice operation (OpenAI Realtime)

## Release path

Push to `main` runs `.github/workflows/deploy.yml`: lint, JS/Python tests, isolated migration smoke tests and production build; then build/push `ghcr.io/jackyinpei/lingdaily:latest`; finally the existing server pulls and recreates its Compose service. Do not replace this path with a VPS-built derived image. Keep the stable Server Actions encryption key and existing public build settings unchanged.

The workflow **does not synchronize host Compose, .env or cron files**. Provision those host settings before the first release and verify them after deployment; source changes alone do not make them live. Never put API keys in this document, Git or deployment output.

## Runtime setup

Scripts are still written by Gemini (`GEMINI_API_KEY`). Since 2026-12-03 the hosts are voiced by OpenAI's Realtime API (`app/lib/podcast/tts-openai.js`): OpenAI's Speech API models (`tts-1`, `gpt-4o-mini-tts`) shut down on 2027-01-06 and the replacement it names, `gpt-realtime-2.1-mini`, only runs on the Realtime API. These are the **server-side** settings (defaults in brackets):

```dotenv
OPENAI_API_KEY=…                      # required, server only
# OPENAI_BASE_URL                     [https://api.openai.com]
# PODCAST_OPENAI_TTS_MODEL            [gpt-realtime-2.1-mini]
# PODCAST_OPENAI_VOICE_LL             [marin]
# PODCAST_OPENAI_VOICE_DD             [cedar]
PODCAST_TTS_CONCURRENCY=1             # [2], 1-5 lines at once
PODCAST_TTS_MAX_RETRIES=5             # [5]
PODCAST_TTS_CALL_TIMEOUT_MS=240000    # [60000] per take
PODCAST_TTS_DEADLINE_MS=6600000
PODCAST_CACHE_DIR=/app/podcast-cache
PODCAST_TTS_STYLE=bright, warm morning conversation; alert and engaged, with a natural smile; clear, steady pace and vocal register throughout; no shouting, dramatic emphasis or closing flourish
```

The Gemini-only `PODCAST_TTS_MODEL` and `PODCAST_TTS_VOICE_LL/DD` (the replicated `voice_…` IDs) are no longer read and can be removed from the host `.env`; `/api/ios/speech` keeps its own `GEMINI_SPEECH_MODEL` [gemini-3.8-flash-tts].

Each line is one fresh Realtime session (a session's voice is fixed once it has spoken): the reading rules and delivery style are the session instructions, the line itself is the only user input of an out-of-band response. A realtime model speaks rather than reads, so every take is checked against the script with the model's own transcript of what it said (letters and digits compared, punctuation and spacing ignored): an exact take is kept; a near miss (similarity ≥ 0.9, e.g. one swapped word) is kept but up to two more takes are tried for an exact one; anything lower is a misreading and is retried (at most three bad takes per line). Authentication, permission and invalid-request errors are not retried. On 2026-12-03 a real 42-line episode took 2 min 20 s at concurrency 3: 38 lines on the first take, one line kept as a 0.97 near miss after the model smoothed an ungrammatical script sentence.

Compose must bind `./podcast-cache:/app/podcast-cache` **outside** the public podcasts mount. Create the host cache with mode `0700`. `.env` is `0600`. No cache or audio enters the image context or Git.

Install `scripts/podcast-cron.py` at `/root/lingdaily/podcast-cron.py` with mode `0700`; the existing `cron_generate.sh` invokes `/usr/bin/python3 /root/lingdaily/podcast-cron.py`. Keep the existing 05:00 schedule/timezone. The Python trigger reads the local private .env, holds a nonblocking process lock, makes at most three same-date requests without `force=true`, bounds each request to 7200 seconds and the entire run to 10800 seconds. It logs statuses, not keys or provider response bodies. Set the site reverse proxy read/send timeout to 7500 seconds; test nginx config before reload.

## Recovery and provenance

Private checkpoints are grouped by date and canonical script fingerprint. A failed ordinary retry reuses that saved script and successful raw PCM turns. Text/model/voice/style/format changes invalidate incompatible turn caches (cached Gemini turns are never reused for OpenAI voices). `force=true` generates a new script intentionally; it is not the normal recovery action. Full output is assembled only after all turns pass validation.

`script.json`, per-turn metadata and `tts.json` preserve requested model, the session's model, voice, attempts, transcript similarity (and the transcript of a kept near miss) and cache provenance. PCM is kept before edge trim and loudness levelling; no pitch conversion is used. There is no automatic cache retention policy: monitor disk usage and archive old date directories deliberately. No public/RSS item is created by the opt-in live test.

## Verification

```bash
npm run lint -- --max-warnings=0
npm test
python3 -m unittest discover -s tests/ops -v
npm run test:migrations
npm run build
```

The live fixture test is skipped in ordinary CI. Explicit authorized use requires `LINGDAILY_LIVE_TTS=1`, `LINGDAILY_SAMPLE_SCRIPT`, `LINGDAILY_SAMPLE_DIR`, plus `OPENAI_API_KEY` and any voice overrides. It performs real synthesis and a second cached render, checking that the cached MP3 is identical without more API attempts. Do not enable it in routine CI.

After deployment inspect the actual container image, fixed voices, cache mount and model settings without printing secrets; verify unauthenticated generation is rejected, homepage/API/feed remain reachable and existing feed/audio still work. Do not trigger a public paid episode merely to health-check the release. Mock tests do not prove speaker identity or subjective delivery quality, and the transcript check trusts the model's own transcript of its audio.

## Rollback

Before deployment retain a tagged old image plus private copies of Compose, .env, cron and nginx configuration. On the existing host, the original image is tagged `lingdaily-local:pre-gemini38-20261029`; restore the matching saved Compose/env if rolling back. Recreate only `app`, do not delete public episodes or private checkpoints. Revert the source commit as well so the next CI release does not unknowingly restore the failed change. Do not use untagged-image pruning as a rollback strategy.
