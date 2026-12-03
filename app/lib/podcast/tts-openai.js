// Podcast turns voiced through OpenAI's Realtime API. The Speech API models
// (tts-1, gpt-4o-mini-tts) shut down on 2027-01-06 and their named replacement,
// gpt-realtime-2.1-mini, is Realtime-only. A realtime model is a speaker, not a
// reader, so every take is checked against the script using the model's own
// transcript of what it said, and misread takes are retried.
import { createHash, randomUUID } from 'node:crypto';
import { readFile, writeFile, rename, unlink, mkdir } from 'node:fs/promises';
import path from 'node:path';
import { WebSocket } from 'undici';

const FORMAT = 'pcm16le-mono-24000-v1';
const DEFAULT_MODEL = 'gpt-realtime-2.1-mini';
const DEFAULT_VOICES = { LL: 'marin', DD: 'cedar' };
const DEFAULT_STYLE = 'bright, upbeat morning-news delivery; warm, engaged, conversational; crisp but unhurried; steady, not theatrical';
// Below this a take is a misreading (a dropped clause, an added remark). Between it
// and an exact match (a single swapped word) the take is kept, but a word-perfect
// one is tried for a few more times first.
export const MIN_SIMILARITY = 0.9;
const MAX_NEAR_MISSES = 2;
const MAX_INVALID_TAKES = 2;
const MAX_TAKE_BYTES = 24000 * 2 * 180;
// Errors after which resending the same request cannot succeed.
const PERMANENT_ERROR_TYPES = ['invalid_request_error', 'authentication_error', 'permission_error'];
const hash = value => createHash('sha256').update(value).digest('hex');

export function numberSetting(name, fallback, min, max) {
  const raw = process.env[name];
  const value = raw?.trim() ? Number(raw) : NaN;
  return Number.isFinite(value) ? Math.min(max, Math.max(min, value)) : fallback;
}
export function ttsSettings() {
  const voices = Object.fromEntries(['LL', 'DD'].map(speaker => {
    const voice = (process.env[`PODCAST_OPENAI_VOICE_${speaker}`] || DEFAULT_VOICES[speaker]).trim();
    if (!/^[a-zA-Z0-9_-]{1,64}$/.test(voice)) throw new Error(`Invalid PODCAST_OPENAI_VOICE_${speaker}`);
    return [speaker, voice];
  }));
  const style = (process.env.PODCAST_TTS_STYLE || DEFAULT_STYLE).trim();
  if (!style || style.length > 300 || /[\r\n]/.test(style)) throw new Error('PODCAST_TTS_STYLE must be one short line (1-300 characters)');
  const model = (process.env.PODCAST_OPENAI_TTS_MODEL || DEFAULT_MODEL).trim();
  if (!/^[a-zA-Z0-9._-]+$/.test(model)) throw new Error('Invalid PODCAST_OPENAI_TTS_MODEL');
  const key = process.env.OPENAI_API_KEY?.trim();
  if (!key) throw new Error('OpenAI API key is not configured');
  const base = (process.env.OPENAI_BASE_URL?.trim() || 'https://api.openai.com').replace(/\/+$/, '').replace(/\/v1$/, '').replace(/^http/, 'ws');
  return { voices, style, model, key, url: `${base}/v1/realtime?model=${encodeURIComponent(model)}`,
    retries: Math.floor(numberSetting('PODCAST_TTS_MAX_RETRIES', 5, 0, 10)),
    timeout: numberSetting('PODCAST_TTS_CALL_TIMEOUT_MS', 60000, 1, 600000),
    base: numberSetting('PODCAST_TTS_RETRY_BASE_MS', 1000, 1, 60000),
    cap: numberSetting('PODCAST_TTS_RETRY_CAP_MS', 60000, 1, 300000),
    concurrency: Math.floor(numberSetting('PODCAST_TTS_CONCURRENCY', 2, 1, 5)),
    gap: numberSetting('PODCAST_TTS_TURN_GAP_MS', 180, 0, 2000) };
}
function abortError() { return new Error('TTS cancelled (abort)'); }
export function wait(ms, signal) {
  if (signal?.aborted) return Promise.reject(abortError());
  return new Promise((resolve, reject) => {
    const done = () => { clearTimeout(timer); signal?.removeEventListener('abort', abort); resolve(); };
    const abort = () => { clearTimeout(timer); signal.removeEventListener('abort', abort); reject(abortError()); };
    const timer = setTimeout(done, Math.max(0, ms));
    signal?.addEventListener('abort', abort, { once: true });
  });
}
function checkPcm(pcm) {
  if (!pcm.length || pcm.length % 2) throw new Error('Invalid PCM16 audio length');
  return Buffer.from(pcm); // owned, aligned buffer for Int16Array consumers
}

const comparable = text => [...String(text || '').normalize('NFKC').toLowerCase().replace(/[^\p{L}\p{N}]+/gu, '')];
/** 1 when the spoken transcript has the script's letters and digits in order (punctuation, case and spacing ignored), toward 0 as words change. */
export function transcriptSimilarity(expected, actual) {
  const a = comparable(expected), b = comparable(actual);
  if (!a.length || !b.length) return a.length === b.length ? 1 : 0;
  let previous = Array.from({ length: b.length + 1 }, (_, j) => j);
  for (let i = 1; i <= a.length; i++) {
    const current = [i];
    for (let j = 1; j <= b.length; j++) current[j] = Math.min(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
    previous = current;
  }
  return 1 - previous[b.length] / Math.max(a.length, b.length);
}

export function readerInstructions(style) {
  return `You are the voice of a host on a bilingual Chinese-English morning news podcast. Your only job is to read one script line aloud.
Read the line exactly as written, word for word, in the language it is written in: Mandarin Chinese for Chinese, natural English for English. Do not add, drop, translate, reorder, answer or comment on anything. No greeting, no preamble, nothing after the line.
Delivery: ${style}.`;
}

// kind: 'transient' (retry with backoff), 'invalid' (a bad take: bounded retries) or 'permanent'.
class TakeError extends Error {
  constructor(reason, kind) { super(reason); this.reason = reason; this.kind = kind; }
}
const errorKind = (type, code) => PERMANENT_ERROR_TYPES.includes(type) && !/rate_limit/.test(code || '') ? 'permanent' : 'transient';

/** One take of `text`: a fresh session (voices are fixed per session), one out-of-band response. */
function speak(settings, voice, text, signal) {
  if (signal.aborted) return Promise.reject(abortError());
  return new Promise((resolve, reject) => {
    const socket = new WebSocket(settings.url, { headers: { Authorization: `Bearer ${settings.key}` } });
    const audio = [];
    let bytes = 0, transcript = '', model = null, requested = false, settled = false;
    const finish = (error, value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
      try { socket.close(); } catch { /* already closed */ }
      if (error) reject(error); else resolve(value);
    };
    const abort = () => finish(abortError());
    const timer = setTimeout(() => finish(new TakeError('timeout', 'transient')), settings.timeout);
    signal.addEventListener('abort', abort, { once: true });
    // A throw inside an event listener would be an uncaught exception in Node.
    const send = event => { try { socket.send(JSON.stringify(event)); } catch { finish(new TakeError('network interruption', 'transient')); } };
    socket.onmessage = ({ data }) => {
      let event;
      try { event = JSON.parse(String(data)); } catch { return finish(new TakeError('invalid server event', 'transient')); }
      if (event.type === 'session.created') {
        model = typeof event.session?.model === 'string' ? event.session.model : null;
        send({ type: 'session.update', session: { type: 'realtime', output_modalities: ['audio'], instructions: readerInstructions(settings.style),
          audio: { output: { format: { type: 'audio/pcm', rate: 24000 }, voice } } } });
      } else if (event.type === 'session.updated' && !requested) {
        requested = true;
        // The line is data in the user turn, never part of the instructions.
        send({ type: 'response.create', response: { conversation: 'none', output_modalities: ['audio'],
          input: [{ type: 'message', role: 'user', content: [{ type: 'input_text', text }] }] } });
      } else if (event.type === 'response.output_audio.delta') {
        const chunk = Buffer.from(typeof event.delta === 'string' ? event.delta : '', 'base64');
        bytes += chunk.length;
        if (bytes > MAX_TAKE_BYTES) finish(new TakeError('runaway audio', 'invalid'));
        else audio.push(chunk);
      } else if (event.type === 'response.output_audio_transcript.done') {
        transcript = typeof event.transcript === 'string' ? event.transcript : '';
      } else if (event.type === 'response.done') {
        const status = event.response?.status;
        if (status === 'completed') finish(null, { pcm: Buffer.concat(audio), transcript, model });
        else finish(new TakeError(`response ${typeof status === 'string' ? status : 'unknown'}`, 'invalid'));
      } else if (event.type === 'error') {
        // Provider messages can echo request data or part of the key: keep only type and code.
        const { type, code } = event.error || {};
        finish(new TakeError(`${type || 'error'}${code ? `.${code}` : ''}`, errorKind(type, code)));
      }
    };
    socket.onerror = () => finish(new TakeError('network interruption', 'transient'));
    socket.onclose = ({ reason }) => {
      const [type, code] = String(reason || '').split('.');
      finish(type && /^[a-z_]+$/.test(type) ? new TakeError(String(reason).slice(0, 80), errorKind(type, code)) : new TakeError('network interruption', 'transient'));
    };
  });
}

async function cached(dir, fingerprint, validate) {
  try {
    const meta = JSON.parse(await readFile(path.join(dir, `${fingerprint}.json`), 'utf8'));
    // Metadata is the commit record and names an immutable PCM generation.
    if (meta.fingerprint !== fingerprint || meta.format !== FORMAT || !/^[a-f0-9-]+\.pcm$/.test(meta.file)) return null;
    const pcm = await readFile(path.join(dir, meta.file));
    if (meta.sha256 !== hash(pcm) || meta.bytes !== pcm.length || meta.duration !== pcm.length / 48000) return null;
    checkPcm(pcm);
    const checked = validate(pcm);
    return { pcm: checked, rawDuration: meta.duration, synthesis: meta.synthesis };
  } catch { return null; }
}
async function cacheWrite(dir, fingerprint, pcm, synthesis) {
  const file = `${fingerprint}-${randomUUID()}.pcm`;
  const temporary = path.join(dir, `${fingerprint}.${randomUUID()}.tmp`);
  try {
    await writeFile(path.join(dir, file), pcm, { flag: 'wx', mode: 0o600 });
    await writeFile(temporary, JSON.stringify({ fingerprint, format: FORMAT, file, sha256: hash(pcm), bytes: pcm.length, duration: pcm.length / 48000, synthesis }), { flag: 'wx', mode: 0o600 });
    await rename(temporary, path.join(dir, `${fingerprint}.json`));
  } finally { await unlink(temporary).catch(() => {}); }
}
export async function synthesizeTurns(turns, { workDir, signal, validate }) {
  const settings = ttsSettings();
  for (const turn of turns) if (!settings.voices[turn.speaker] || typeof turn.text !== 'string' || !turn.text.trim()) throw new Error('Invalid TTS turn: expected LL/DD and nonempty text');
  if (!turns.length) throw new Error('TTS script contains no turns');
  await mkdir(workDir, { recursive: true, mode: 0o700 });
  const controller = new AbortController();
  const sharedSignal = signal ? AbortSignal.any([signal, controller.signal]) : controller.signal;
  let next = 0, failure, cooldownUntil = 0;
  const results = new Array(turns.length);
  async function cooldown() { while (cooldownUntil > Date.now()) await wait(cooldownUntil - Date.now(), sharedSignal); if (sharedSignal.aborted) throw abortError(); }
  async function voiceTurn(turn, index) {
    const started = Date.now(), voice = settings.voices[turn.speaker];
    const fingerprint = hash(JSON.stringify({ format: FORMAT, provider: 'openai-realtime', model: settings.model, voice, style: settings.style, text: turn.text }));
    const metadata = { index, speaker: turn.speaker, model: settings.model, requestedModel: settings.model, modelVersion: null, voice, fingerprint, attempts: 0, cacheHit: false, attemptTimings: [] };
    const check = pcm => validate(turn, pcm);
    const hit = await cached(workDir, fingerprint, check);
    if (sharedSignal.aborted) throw abortError();
    if (hit) {
      Object.assign(metadata, { cacheHit: true, modelVersion: hit.synthesis?.modelVersion ?? null, similarity: hit.synthesis?.similarity ?? null,
        elapsedMs: Date.now() - started, duration: hit.pcm.length / 48000, rawDuration: hit.rawDuration });
      return { pcm: hit.pcm, metadata };
    }
    let best = null, nearMisses = 0, invalidTakes = 0;
    for (let attempt = 0; attempt <= settings.retries; attempt++) {
      await cooldown();
      const attemptStart = Date.now();
      metadata.attempts++;
      try {
        const take = await speak(settings, voice, turn.text, sharedSignal);
        let pcm;
        try { pcm = check(checkPcm(take.pcm)); } catch { throw new TakeError('invalid audio', 'invalid'); }
        const similarity = transcriptSimilarity(turn.text, take.transcript);
        if (similarity < MIN_SIMILARITY) throw new TakeError('misread', 'invalid');
        if (!best || similarity > best.similarity) best = { raw: take.pcm, pcm, similarity, transcript: take.transcript, modelVersion: take.model };
        metadata.attemptTimings.push({ attempt: attempt + 1, elapsedMs: Date.now() - attemptStart, status: similarity === 1 ? 'ok' : 'near miss' });
        if (similarity === 1 || ++nearMisses > MAX_NEAR_MISSES) break;
      } catch (error) {
        if (sharedSignal.aborted) throw abortError();
        const { reason = 'network interruption', kind = 'transient' } = error instanceof TakeError ? error : {};
        metadata.attemptTimings.push({ attempt: attempt + 1, elapsedMs: Date.now() - attemptStart, status: reason });
        const retryable = kind === 'transient' || (kind === 'invalid' && ++invalidTakes <= MAX_INVALID_TAKES);
        if (!retryable || attempt === settings.retries) {
          if (best) break;
          throw new Error(`TTS turn ${index} (${turn.speaker}, ${settings.model}) failed after ${attempt + 1} attempts: ${reason}`);
        }
        cooldownUntil = Math.max(cooldownUntil, Date.now() + Math.min(settings.cap, settings.base * 2 ** attempt) * (0.5 + Math.random() * 0.5));
      }
    }
    Object.assign(metadata, { modelVersion: best.modelVersion, similarity: best.similarity, ...(best.similarity < 1 ? { transcript: best.transcript } : {}) });
    // Do not interrupt a completed cache commit when a sibling fails.
    // Persist decoded model PCM before trim/levelling; never alter pitch.
    await cacheWrite(workDir, fingerprint, best.raw, { ...metadata, elapsedMs: Date.now() - started, duration: best.pcm.length / 48000, rawDuration: best.raw.length / 48000 });
    metadata.elapsedMs = Date.now() - started;
    metadata.duration = best.pcm.length / 48000;
    metadata.rawDuration = best.raw.length / 48000;
    return { pcm: best.pcm, metadata };
  }
  async function worker() {
    while (!failure && next < turns.length) {
      const index = next++;
      try { results[index] = await voiceTurn(turns[index], index); }
      catch (error) { failure ||= error; controller.abort(); }
    }
  }
  await Promise.all(Array.from({ length: Math.min(settings.concurrency, turns.length) }, worker));
  if (failure) throw failure;
  return { results, model: settings.model, gap: settings.gap };
}
