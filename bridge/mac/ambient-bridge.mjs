#!/usr/bin/env node
// Ambient bridge — the "brain" end of PhoneBox Ambient AI (CVF #1195, stage 1).
// Runs on the owner's always-on Mac. The phone does the reflexes (wake, dictation, settings, time,
// weather); anything sent with the explicit send word arrives here and is answered by Claude Code
// signed in with the owner's own plan (the `claude` CLI — no API key, no Anthropic/OpenAI API).
//
// Delivery contract (docs/AMBIENT-AI.md): every submission id is written to disk *before* the engine
// runs, a repeated id is never run twice, `received` is reported on arrival and `accepted` only with
// the engine's answer in hand. A lookup for an id this bridge never logged answers not_found — that
// is verified, because the log is the bridge's own record.
import http from 'node:http';
import { spawn } from 'node:child_process';
import { randomBytes, timingSafeEqual, createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

export function createBridge(opts = {}) {
  const dir = opts.stateDir ?? path.join(os.homedir(), '.ambient-bridge');
  const claudeCmd = opts.claudeCmd ?? process.env.AMBIENT_CLAUDE_CMD ?? 'claude';
  const gptCmd = opts.gptCmd ?? process.env.AMBIENT_GPT_CMD ?? ''; // e.g. "node /path/tt-gpt.mjs new"
  const engineTimeoutMs = opts.engineTimeoutMs ?? 180_000;
  const pairWindowMs = opts.pairWindowMs ?? 10 * 60_000;
  const now = opts.now ?? Date.now;
  fs.mkdirSync(path.join(dir, 'work'), { recursive: true });

  const statePath = path.join(dir, 'state.json');
  const logPath = path.join(dir, 'submissions.jsonl');
  let state = readJson(statePath) ?? {};
  const openPairing = () => { state.pairingUntil = now() + pairWindowMs; save(); };
  if (!state.tokenHash || opts.pair) openPairing();

  const subs = new Map();
  if (fs.existsSync(logPath)) {
    for (const line of fs.readFileSync(logPath, 'utf8').split('\n')) {
      if (!line.trim()) continue;
      try { const r = JSON.parse(line); subs.set(r.id, { ...subs.get(r.id), ...r }); } catch { /* torn last line */ }
    }
    // A run interrupted by a crash/restart has no answer: report it, never re-run it.
    for (const s of subs.values()) if (s.state === 'received') { s.state = 'rejected'; s.error = 'bridge restarted mid-answer'; append(s); }
  }
  const waiters = new Map();

  function save() { fs.writeFileSync(statePath + '.tmp', JSON.stringify(state)); fs.renameSync(statePath + '.tmp', statePath); }
  function append(rec) { fs.appendFileSync(logPath, JSON.stringify({ ...rec, at: now() }) + '\n'); }
  function settle(s) { append(s); for (const w of waiters.get(s.id) ?? []) w(); waiters.delete(s.id); }

  const engines = () => ({ claude: true, gpt: Boolean(gptCmd) });

  function authed(req) {
    const h = req.headers.authorization ?? '';
    if (!state.tokenHash || !h.startsWith('Bearer ')) return false;
    const a = Buffer.from(sha(h.slice(7))); const b = Buffer.from(state.tokenHash);
    return a.length === b.length && timingSafeEqual(a, b);
  }

  function runEngine(s) {
    const voice = `You are ${s.assistant}, a voice assistant answering Ji out loud through her phone. ` +
      `Reply in the language of her message, in one to three short spoken sentences: no markdown, no lists, no code ` +
      `unless she asks. If a task would take long, say what you will do. ${s.persona ?? ''}`.trim();
    let cmd, args;
    if (s.engine === 'gpt') {
      const parts = gptCmd.split(' ').filter(Boolean);
      cmd = parts[0]; args = [...parts.slice(1), `${voice}\n\n${s.text}`];
    } else {
      cmd = claudeCmd;
      args = ['-p', s.text, '--output-format', 'json', '--append-system-prompt', voice, '--allowedTools', 'WebSearch,WebFetch'];
      if (s.conversation?.type === 'resume' && s.conversation.id) args.push('--resume', s.conversation.id);
    }
    const child = spawn(cmd, args, { cwd: path.join(dir, 'work'), stdio: ['ignore', 'pipe', 'pipe'] });
    let out = '', err = '';
    const timer = setTimeout(() => child.kill('SIGTERM'), engineTimeoutMs);
    child.stdout.on('data', d => { out += d; });
    child.stderr.on('data', d => { err += d; });
    child.on('error', e => { clearTimeout(timer); Object.assign(s, { state: 'rejected', error: `engine failed to start: ${e.code ?? e.message}` }); settle(s); });
    child.on('close', code => {
      clearTimeout(timer);
      if (s.state !== 'received') return;
      const parsed = parseEngine(s.engine, out);
      if (code === 0 && parsed.text) Object.assign(s, { state: 'accepted', text: parsed.text, conversationId: parsed.conversationId ?? null });
      else Object.assign(s, { state: 'rejected', error: parsed.error ?? (err.trim().split('\n').pop() || `exit ${code}`) });
      settle(s);
    });
  }

  async function handle(req, res) {
    const url = new URL(req.url, 'http://x');
    const send = (code, body) => { res.writeHead(code, { 'content-type': 'application/json' }); res.end(JSON.stringify(body)); };

    if (req.method === 'GET' && url.pathname === '/v1/health') {
      return send(200, { ok: true, engines: engines(), paired: Boolean(state.tokenHash), pairing: (state.pairingUntil ?? 0) > now() });
    }
    if (req.method === 'POST' && url.pathname === '/v1/pair') {
      if ((state.pairingUntil ?? 0) <= now()) return send(403, { error: 'pairing closed: restart the bridge with --pair' });
      const body = await readBody(req);
      const token = randomBytes(32).toString('base64url');
      state = { ...state, tokenHash: sha(token), device: String(body.device ?? 'phone').slice(0, 80), pairedAt: now(), pairingUntil: 0 };
      save();
      return send(200, { token });
    }
    if (!authed(req)) return send(401, { error: 'unauthorized' });

    if (req.method === 'POST' && url.pathname === '/v1/ask') {
      const b = await readBody(req);
      if (typeof b.id !== 'string' || !b.id || b.id.length > 128 || typeof b.text !== 'string' || !b.text.trim()) return send(400, { state: 'rejected', error: 'bad request' });
      const known = subs.get(b.id);
      if (known) return send(200, view(known)); // dedupe: never run an id twice
      // Legacy callers omitted the field for Claude. An explicit route must never fall through.
      const engine = Object.hasOwn(b, 'engine') ? b.engine : 'claude';
      if (engine !== 'claude' && engine !== 'gpt') {
        return send(200, { id: b.id, state: 'rejected', error: 'requested engine is not supported on this bridge' });
      }
      if (!engines()[engine]) return send(200, { id: b.id, state: 'rejected', error: `${engine} not configured on this Mac` });
      const s = { id: b.id, assistant: String(b.assistant ?? 'Claude').slice(0, 40), persona: String(b.persona ?? '').slice(0, 500),
        engine, text: b.text.slice(0, 20_000), conversation: b.conversation ?? { type: 'new' }, state: 'received' };
      subs.set(s.id, s);
      append(s); // write-ahead, before the engine sees it
      runEngine(s);
      return send(202, view(s));
    }
    const m = url.pathname.match(/^\/v1\/submissions\/([^/]{1,128})$/);
    if (req.method === 'GET' && m) {
      const id = decodeURIComponent(m[1]);
      const s = subs.get(id);
      if (!s) return send(404, { id, state: 'not_found' });
      const wait = Math.min(Number(url.searchParams.get('wait') ?? 0), 30) * 1000;
      if (s.state === 'received' && wait > 0) {
        await new Promise(r => { const t = setTimeout(r, wait); const l = waiters.get(id) ?? []; l.push(() => { clearTimeout(t); r(); }); waiters.set(id, l); });
      }
      return send(200, view(s));
    }
    return send(404, { error: 'not found' });
  }

  const server = http.createServer((req, res) => handle(req, res).catch(e => {
    res.writeHead(500, { 'content-type': 'application/json' }); res.end(JSON.stringify({ error: String(e.message ?? e) }));
  }));
  return { server, openPairing, get state() { return state; } };
}

function view(s) { return { id: s.id, state: s.state, text: s.text ?? null, conversationId: s.conversationId ?? null, error: s.error ?? null }; }
function sha(t) { return createHash('sha256').update(t).digest('hex'); }
function readJson(p) { try { return JSON.parse(fs.readFileSync(p, 'utf8')); } catch { return null; } }
function readBody(req) {
  return new Promise((resolve, reject) => {
    let d = ''; req.on('data', c => { d += c; if (d.length > 100_000) { reject(new Error('body too large')); req.destroy(); } });
    req.on('end', () => { try { resolve(d ? JSON.parse(d) : {}); } catch { resolve({}); } });
  });
}

/** Claude Code `-p --output-format json` prints {type:"result", result, session_id, is_error}. GPT command: JSON {reply, chat} or plain text. */
export function parseEngine(engine, out) {
  const t = out.trim();
  try {
    const j = JSON.parse(t.split('\n').filter(Boolean).pop());
    if (engine === 'claude') return j.is_error ? { error: String(j.result ?? 'claude error') } : { text: String(j.result ?? '').trim(), conversationId: j.session_id };
    return { text: String(j.reply ?? j.text ?? '').trim(), conversationId: j.chat ?? j.url ?? null };
  } catch {
    return engine === 'claude' ? { error: 'unreadable claude output' } : { text: t };
  }
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const port = Number(process.env.AMBIENT_PORT ?? 47615);
  const bridge = createBridge({ pair: process.argv.includes('--pair') });
  bridge.server.listen(port, '0.0.0.0', () => {
    const p = bridge.state.pairingUntil > Date.now();
    console.log(`ambient-bridge listening on :${port}${p ? ' — pairing open for 10 min' : ''}`);
  });
  if (process.platform === 'darwin') {
    // Bonjour so the phone finds the Mac on the home network without typing an address.
    const ad = spawn('dns-sd', ['-R', 'Ambient Bridge', '_ambient._tcp', 'local', String(port)], { stdio: 'ignore' });
    process.on('exit', () => ad.kill());
  }
}
