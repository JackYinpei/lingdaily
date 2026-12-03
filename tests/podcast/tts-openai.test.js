import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mkdtemp, readFile, readdir, writeFile, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { createHash } from 'node:crypto';
import path from 'node:path';

// A scripted stand-in for OpenAI's Realtime WebSocket. Each test sets `mock.behave(socket)`,
// called when the renderer asks for a response; `socket.text` / `socket.voice` are what was sent.
const mock = vi.hoisted(() => ({ sockets: [], behave: null }));
vi.mock('server-only', () => ({}));
vi.mock('undici', () => ({
  WebSocket: class FakeSocket {
    constructor(url, options) {
      Object.assign(this, { url, options, sent: [], closed: false });
      mock.sockets.push(this);
      setTimeout(() => this.emit({ type: 'session.created', session: { model: 'gpt-realtime-2.1-mini-2026-11-actual' } }));
    }
    send(data) {
      const event = JSON.parse(data);
      this.sent.push(event);
      if (event.type === 'session.update') {
        this.voice = event.session.audio.output.voice;
        setTimeout(() => this.emit({ type: 'session.updated', session: event.session }));
      }
      if (event.type === 'response.create') {
        this.text = event.response.input[0].content[0].text;
        mock.behave(this);
      }
    }
    close() { this.closed = true; }
    emit(event) { if (!this.closed) this.onmessage?.({ data: JSON.stringify(event) }); }
    drop(reason = '') { if (!this.closed) { this.closed = true; this.onclose?.({ code: reason ? 3000 : 1006, reason }); } }
  },
}));
import { estimateChunkSeconds, synthesizePodcast } from '@/app/lib/podcast/tts';
import { MIN_SIMILARITY, transcriptSimilarity } from '@/app/lib/podcast/tts-openai';

const pcm = Buffer.alloc(24000 * 2);
for (let i = 0; i < pcm.length; i += 2) pcm.writeInt16LE(Math.round(Math.sin(i / 7) * 8000), i);
const reply = (socket, { audio = pcm, transcript = socket.text, status = 'completed' } = {}) => {
  for (let start = 0; start < audio.length; start += 9600) socket.emit({ type: 'response.output_audio.delta', delta: audio.subarray(start, start + 9600).toString('base64') });
  socket.emit({ type: 'response.output_audio_transcript.done', transcript });
  socket.emit({ type: 'response.done', response: { status } });
};
const later = (fn, ms = 5) => socket => setTimeout(() => fn(socket), ms);
const fail = (socket, type, code, message = 'secret provider echo sk-live-1234') => {
  socket.emit({ type: 'error', error: { type, code, message } });
  socket.drop(`${type}.${code}`);
};
const turns = [{ speaker: 'LL', text: '早上好。' }, { speaker: 'DD', text: 'Good morning.' }, { speaker: 'DD', text: '今天的新闻。' }, { speaker: 'LL', text: 'Today in news.' }];
let dir;
beforeEach(async () => {
  dir = await mkdtemp(path.join(process.env.TMPDIR || tmpdir(), 'tts-test-'));
  mock.sockets.length = 0;
  mock.behave = reply;
  vi.stubEnv('OPENAI_API_KEY', 'sk-test-key');
  for (const name of ['OPENAI_BASE_URL', 'PODCAST_OPENAI_TTS_MODEL', 'PODCAST_OPENAI_VOICE_LL', 'PODCAST_OPENAI_VOICE_DD', 'PODCAST_TTS_STYLE', 'PODCAST_TTS_CONCURRENCY', 'PODCAST_TTS_MAX_RETRIES', 'PODCAST_TTS_CALL_TIMEOUT_MS']) vi.stubEnv(name, '');
  vi.stubEnv('PODCAST_TTS_RETRY_BASE_MS', '1'); vi.stubEnv('PODCAST_TTS_RETRY_CAP_MS', '2');
});
afterEach(async () => { vi.unstubAllEnvs(); await rm(dir, { recursive: true, force: true }); });
const run = (dir, ts = turns, extra = {}) => synthesizePodcast({ chunks: [{ turns: ts }] }, { outputMp3Path: path.join(dir, 'out.mp3'), workDir: path.join(dir, 'cache'), ...extra });
const nothingWritten = async () => { expect(await readdir(path.join(dir, 'cache'))).toEqual([]); expect(await readdir(dir)).toEqual(['cache']); };

describe('OpenAI Realtime turn synthesis', () => {
  it('reads each line in its host voice over a fresh session, with the line as data and stable order', async () => {
    let active = 0, peak = 0;
    mock.behave = socket => { peak = Math.max(peak, ++active); setTimeout(() => { active--; reply(socket); }, 5); };
    const result = await run(dir);
    expect(peak).toBe(2);
    expect(mock.sockets).toHaveLength(4);
    expect(result.model).toBe('gpt-realtime-2.1-mini');
    expect(result.metadata.turns.map(t => t.speaker)).toEqual(['LL', 'DD', 'DD', 'LL']);
    expect(result.metadata.turns[0]).toMatchObject({ requestedModel: 'gpt-realtime-2.1-mini', modelVersion: 'gpt-realtime-2.1-mini-2026-11-actual', voice: 'marin', similarity: 1, attempts: 1, cacheHit: false });
    expect(result.size).toBeGreaterThan(1000); expect((await readFile(path.join(dir, 'out.mp3'))).length).toBe(result.size);
    mock.sockets.forEach((socket, i) => {
      expect(socket.url).toBe('wss://api.openai.com/v1/realtime?model=gpt-realtime-2.1-mini');
      expect(socket.options.headers).toEqual({ Authorization: 'Bearer sk-test-key' });
      const [update, create] = socket.sent;
      expect(update.session).toMatchObject({ type: 'realtime', output_modalities: ['audio'], audio: { output: { format: { type: 'audio/pcm', rate: 24000 } } } });
      expect(update.session.instructions).toContain('word for word');
      expect(update.session.instructions).toContain('upbeat');
      expect(update.session.instructions).not.toContain(socket.text);
      expect(create.response).toEqual({ conversation: 'none', output_modalities: ['audio'], input: [{ type: 'message', role: 'user', content: [{ type: 'input_text', text: socket.text }] }] });
      expect(socket.closed).toBe(true);
      expect(socket.voice).toBe(turns.find(t => t.text === socket.text).speaker === 'LL' ? 'marin' : 'cedar');
      expect(mock.sockets.map(s => s.text)).toContain(turns[i].text);
    });
  });
  it('uses configured model, voices and base URL', async () => {
    vi.stubEnv('PODCAST_OPENAI_TTS_MODEL', 'gpt-realtime-2.1'); vi.stubEnv('PODCAST_OPENAI_VOICE_LL', 'coral'); vi.stubEnv('PODCAST_OPENAI_VOICE_DD', 'ash'); vi.stubEnv('OPENAI_BASE_URL', 'https://relay.test/openai/v1/');
    await run(dir, turns.slice(0, 2));
    expect(mock.sockets.every(s => s.url === 'wss://relay.test/openai/v1/realtime?model=gpt-realtime-2.1')).toBe(true);
    expect(Object.fromEntries(mock.sockets.map(s => [s.text, s.voice]))).toEqual({ [turns[0].text]: 'coral', [turns[1].text]: 'ash' });
  });
  it('fails clearly before connecting without a key or with an invalid voice', async () => {
    vi.stubEnv('OPENAI_API_KEY', ''); await expect(run(dir)).rejects.toThrow('OpenAI API key is not configured');
    vi.stubEnv('OPENAI_API_KEY', 'sk-test-key'); vi.stubEnv('PODCAST_OPENAI_VOICE_DD', 'voice with spaces'); await expect(run(dir)).rejects.toThrow('PODCAST_OPENAI_VOICE_DD');
    expect(mock.sockets).toHaveLength(0);
  });
  it.each([
    ['odd PCM length', s => reply(s, { audio: Buffer.alloc(3) })],
    ['no audio', s => reply(s, { audio: Buffer.alloc(0) })],
    ['silence', s => reply(s, { audio: Buffer.alloc(48000) })],
    ['looped audio', s => reply(s, { audio: Buffer.concat(Array(20).fill(pcm)) })],
    ['incomplete response', s => reply(s, { status: 'incomplete' })],
    ['an added remark', s => reply(s, { transcript: `${s.text} Sure, happy to read that for you!` })],
    ['an empty transcript', s => reply(s, { transcript: '' })],
  ])('retries a take with %s and caches only the good one', async (_, bad) => {
    mock.behave = vi.fn().mockImplementationOnce(bad).mockImplementation(reply);
    const result = await run(dir, turns.slice(0, 1));
    expect(mock.sockets).toHaveLength(2); expect(result.metadata.turns[0]).toMatchObject({ attempts: 2, similarity: 1 });
    expect(result.metadata.turns[0].attemptTimings.map(t => t.status)).toEqual([expect.stringMatching(/invalid audio|incomplete|misread/), 'ok']);
    const files = await readdir(path.join(dir, 'cache')); expect(files.filter(f => f.endsWith('.pcm'))).toHaveLength(1); expect(files.filter(f => f.endsWith('.json'))).toHaveLength(1);
    const reused = await run(dir, turns.slice(0, 1)); expect(reused.metadata.turns[0]).toMatchObject({ cacheHit: true, attempts: 0, similarity: 1 }); expect(mock.sockets).toHaveLength(2);
  });
  it('bounds misread takes to three and leaves no cache or partial MP3', async () => {
    mock.behave = s => reply(s, { transcript: 'Something else entirely.' });
    await expect(run(dir, turns.slice(1, 2))).rejects.toThrow('failed after 3 attempts: misread'); expect(mock.sockets).toHaveLength(3);
    await nothingWritten();
  });
  it('rejects a 0.2s clipped take for a 3.8s turn without caching or publishing it', async () => {
    const turn = { speaker: 'LL', text: '今天我们关注全球市场的重要变化。' }; expect(estimateChunkSeconds({ turns: [turn] })).toBeCloseTo(3.8);
    mock.behave = s => reply(s, { audio: pcm.subarray(0, 9600) });
    await expect(run(dir, [turn])).rejects.toThrow('invalid audio'); expect(mock.sockets).toHaveLength(3);
    await nothingWritten();
    mock.behave = s => reply(s, { audio: Buffer.concat([pcm, pcm, pcm]) });
    const recovered = await run(dir, [turn]); expect(recovered.metadata.turns[0]).toMatchObject({ cacheHit: false, duration: 3 });
  });
  it('tries again for a word-perfect take after a near miss', async () => {
    const turn = { speaker: 'LL', text: '一艘移民船在毛里塔尼亚海域翻沉，造成至少100人遇难。' };
    const nearMiss = turn.text.replace('造成', '导致');
    expect(transcriptSimilarity(turn.text, nearMiss)).toBeGreaterThanOrEqual(MIN_SIMILARITY);
    mock.behave = vi.fn().mockImplementationOnce(s => reply(s, { transcript: nearMiss, audio: Buffer.concat([pcm, pcm, pcm, pcm]) })).mockImplementation(s => reply(s, { audio: Buffer.concat([pcm, pcm, pcm, pcm, pcm]) }));
    const result = await run(dir, [turn]);
    expect(result.metadata.turns[0]).toMatchObject({ attempts: 2, similarity: 1, duration: 5 });
    expect(result.metadata.turns[0]).not.toHaveProperty('transcript');
    expect(result.metadata.turns[0].attemptTimings.map(t => t.status)).toEqual(['near miss', 'ok']);
  });
  it('keeps the closest near miss when no take is word-perfect', async () => {
    const turn = { speaker: 'DD', text: 'Nvidia and SpaceX unveiled an ambitious project to launch orbital AI clusters by 2027.' };
    const takes = [turn.text.replace('unveiled', 'revealed'), turn.text.replace('by 2027', 'in 2027'), turn.text.replace('launch', 'send')];
    let take = 0; mock.behave = s => reply(s, { transcript: takes[take++], audio: Buffer.concat(Array(take + 3).fill(pcm)) });
    const result = await run(dir, [turn]);
    expect(mock.sockets).toHaveLength(3);
    const best = takes.reduce((a, b) => transcriptSimilarity(turn.text, b) > transcriptSimilarity(turn.text, a) ? b : a);
    expect(result.metadata.turns[0]).toMatchObject({ attempts: 3, transcript: best, similarity: transcriptSimilarity(turn.text, best) });
    expect(result.metadata.turns[0].duration).toBe(takes.indexOf(best) + 4);
  });
  it('stores new cache files privately', async () => {
    await run(dir, turns.slice(0, 1));
    const cache = path.join(dir, 'cache'); expect((await stat(cache)).mode & 0o777).toBe(0o700);
    for (const file of await readdir(cache)) expect((await stat(path.join(cache, file))).mode & 0o777).toBe(0o600);
  });
  it('revalidates legacy clipped cache even when its checksum and metadata agree', async () => {
    const turn = { speaker: 'LL', text: '今天我们关注全球市场的重要变化。' };
    mock.behave = s => reply(s, { audio: Buffer.concat([pcm, pcm, pcm]) }); await run(dir, [turn]);
    const cache = path.join(dir, 'cache'); const files = await readdir(cache); const metadataPath = path.join(cache, files.find(f => f.endsWith('.json')));
    const meta = JSON.parse(await readFile(metadataPath, 'utf8')); const clipped = pcm.subarray(0, 9600);
    await writeFile(path.join(cache, meta.file), clipped); await writeFile(metadataPath, JSON.stringify({ ...meta, bytes: clipped.length, duration: 0.2, sha256: createHash('sha256').update(clipped).digest('hex') }));
    const result = await run(dir, [turn]); expect(mock.sockets).toHaveLength(2); expect(result.metadata.turns[0]).toMatchObject({ cacheHit: false, duration: 3 });
  });
  it('reuses validated cache, invalidates text/style/voice/model and repairs corruption', async () => {
    await run(dir, turns.slice(0, 1)); const cached = await run(dir, turns.slice(0, 1)); expect(mock.sockets).toHaveLength(1);
    expect(cached.metadata.turns[0]).toMatchObject({ cacheHit: true, modelVersion: 'gpt-realtime-2.1-mini-2026-11-actual' });
    await run(dir, [{ ...turns[0], text: '另一条新闻。' }]); vi.stubEnv('PODCAST_TTS_STYLE', 'bright, upbeat'); await run(dir, turns.slice(0, 1)); vi.stubEnv('PODCAST_OPENAI_VOICE_LL', 'coral'); await run(dir, turns.slice(0, 1)); vi.stubEnv('PODCAST_OPENAI_TTS_MODEL', 'another-model'); await run(dir, turns.slice(0, 1)); expect(mock.sockets).toHaveLength(5);
    const files = await readdir(path.join(dir, 'cache')); for (const f of files.filter(f => f.endsWith('.pcm'))) await writeFile(path.join(dir, 'cache', f), 'broken');
    await run(dir, turns.slice(0, 1)); expect(mock.sockets).toHaveLength(6);
  });
  it.each([['invalid_request_error', 'invalid_api_key'], ['invalid_request_error', 'model_not_found'], ['invalid_request_error', 'invalid_value'], ['permission_error', 'insufficient_permissions']])('does not retry %s.%s or leak the provider message', async (type, code) => {
    mock.behave = s => fail(s, type, code);
    const error = await run(dir, turns.slice(0, 1)).catch(e => e);
    expect(error.message).toContain(`${type}.${code}`); expect(error.message).not.toMatch(/secret|sk-/); expect(mock.sockets).toHaveLength(1);
  });
  it('treats an error that closes the session during the handshake the same way', async () => {
    mock.behave = () => {}; const { WebSocket } = await import('undici');
    const original = WebSocket.prototype.send; WebSocket.prototype.send = function () { this.drop('invalid_request_error.invalid_api_key'); };
    try { await expect(run(dir, turns.slice(0, 1))).rejects.toThrow('1 attempts: invalid_request_error.invalid_api_key'); } finally { WebSocket.prototype.send = original; }
  });
  it.each([
    ['server error', s => fail(s, 'server_error', 'internal')],
    ['rate limit', s => fail(s, 'invalid_request_error', 'rate_limit_exceeded')],
    ['dropped connection', s => s.drop()],
  ])('retries a %s on the same voice', async (_, transient) => {
    mock.behave = vi.fn().mockImplementationOnce(transient).mockImplementation(reply);
    const result = await run(dir, turns.slice(0, 1)); expect(result.metadata.turns[0].attempts).toBe(2); expect(mock.sockets.map(s => s.voice)).toEqual(['marin', 'marin']);
  });
  it('retries a stalled session after the call timeout', async () => {
    vi.stubEnv('PODCAST_TTS_CALL_TIMEOUT_MS', '20'); mock.behave = vi.fn().mockImplementationOnce(() => {}).mockImplementation(reply);
    const result = await run(dir, turns.slice(0, 1)); expect(result.metadata.turns[0].attemptTimings.map(t => t.status)).toEqual(['timeout', 'ok']); expect(mock.sockets[0].closed).toBe(true);
  });
  it('defaults to six attempts, not six retries, and respects the configured limit', async () => {
    mock.behave = s => fail(s, 'server_error', 'internal');
    await expect(run(dir, turns.slice(0, 1))).rejects.toThrow('6 attempts'); expect(mock.sockets).toHaveLength(6);
    vi.stubEnv('PODCAST_TTS_MAX_RETRIES', '0'); await expect(run(dir, turns.slice(0, 1))).rejects.toThrow('after 1 attempts'); expect(mock.sockets).toHaveLength(7);
  });
  it('aborts a backoff sleep promptly', async () => {
    vi.stubEnv('PODCAST_TTS_RETRY_BASE_MS', '60000'); vi.stubEnv('PODCAST_TTS_RETRY_CAP_MS', '60000'); mock.behave = s => fail(s, 'server_error', 'internal');
    const c = new AbortController(); const pending = run(dir, turns.slice(0, 1), { signal: c.signal }); const assertion = expect(pending).rejects.toThrow(/abort|cancel/i);
    setTimeout(() => c.abort(), 20); await assertion; expect(mock.sockets).toHaveLength(1);
  });
  it('closes an in-flight session on caller abort', async () => {
    const c = new AbortController(); mock.behave = () => setTimeout(() => c.abort(), 5);
    await expect(run(dir, turns.slice(0, 1), { signal: c.signal })).rejects.toThrow(/abort|cancel/i); expect(mock.sockets).toHaveLength(1); expect(mock.sockets[0].closed).toBe(true);
  });
  it('persists untouched raw PCM while trimming only the rendered take', async () => {
    const original = Buffer.concat([pcm, Buffer.alloc(4 * 48000)]); mock.behave = s => reply(s, { audio: original });
    const first = await run(dir, turns.slice(0, 1)); const files = await readdir(path.join(dir, 'cache')); const stored = await readFile(path.join(dir, 'cache', files.find(f => f.endsWith('.pcm'))));
    expect(stored).toEqual(original); expect(first.metadata.turns[0].duration).toBeLessThan(2); expect(first.metadata.turns[0].rawDuration).toBe(5);
    const second = await run(dir, turns.slice(0, 1)); expect(second.mp3Buffer).toEqual(first.mp3Buffer); expect(second.metadata.turns[0].cacheHit).toBe(true); expect(mock.sockets).toHaveLength(1);
  });
  it('makes another worker respect the episode-wide cooldown after a transient failure', async () => {
    vi.stubEnv('PODCAST_TTS_RETRY_BASE_MS', '160'); vi.stubEnv('PODCAST_TTS_RETRY_CAP_MS', '160');
    const started = []; mock.behave = s => { started.push(Date.now()); if (started.length === 1) fail(s, 'server_error', 'internal'); else later(reply)(s); };
    await run(dir);
    // One take was already in flight with the failure. All newly started work waits.
    expect(started).toHaveLength(5); expect(started.slice(2).every(time => time - started[0] >= 70)).toBe(true);
  });
  it('preserves completed turns after sibling failure and resumes only missing work', async () => {
    vi.stubEnv('PODCAST_TTS_CONCURRENCY', '1'); mock.behave = vi.fn().mockImplementationOnce(reply).mockImplementationOnce(s => fail(s, 'invalid_request_error', 'invalid_value'));
    await expect(run(dir, turns.slice(0, 2))).rejects.toThrow('invalid_request_error.invalid_value');
    mock.behave = reply; const resumed = await run(dir, turns.slice(0, 2));
    expect(mock.sockets).toHaveLength(3); expect(resumed.metadata.turns.map(t => t.cacheHit)).toEqual([true, false]);
  });
  it('allows concurrent cache writers without corrupting the next read', async () => {
    mock.behave = later(reply);
    await Promise.all([run(dir, turns.slice(0, 1)), run(dir, turns.slice(0, 1), { outputMp3Path: path.join(dir, 'other.mp3') })]);
    const reused = await run(dir, turns.slice(0, 1)); expect(reused.metadata.turns[0].cacheHit).toBe(true); expect(mock.sockets).toHaveLength(2);
  });
  it('keeps byte-for-byte assembly order even when later turns finish first', async () => {
    mock.behave = s => { const index = turns.findIndex(t => t.text === s.text); setTimeout(() => reply(s, { audio: pcm.subarray(0, pcm.length - index * 2000) }), index === 0 ? 25 : 1); };
    const parallel = await run(dir); vi.stubEnv('PODCAST_TTS_CONCURRENCY', '1');
    const sequential = await run(dir, turns, { workDir: path.join(dir, 'sequential') }); expect(parallel.mp3Buffer).toEqual(sequential.mp3Buffer);
  });
});
describe('transcript comparison', () => {
  it('ignores punctuation, case, width and spacing but not words', () => {
    expect(transcriptSimilarity('Thanks for listening. Bye!', 'thanks for listening bye')).toBe(1);
    expect(transcriptSimilarity('标普500指数上涨1.2%，收于5,870点。', '标普５００指数上涨1.2%收于5870点')).toBe(1);
    expect(transcriptSimilarity('Thanks for listening to today\'s show. Bye!', 'Thanks for listening to the show. Bye!')).toBeLessThan(MIN_SIMILARITY);
    expect(transcriptSimilarity('欢迎收听成杨英语日刊，今天我们继续带大家梳理全球热点。', '欢迎收听成杨英语日刊。')).toBeLessThan(MIN_SIMILARITY);
    expect(transcriptSimilarity('Good morning.', '')).toBe(0);
  });
});
