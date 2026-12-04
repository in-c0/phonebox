import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createBridge, parseEngine } from '../ambient-bridge.mjs';

const fake = path.join(path.dirname(fileURLToPath(import.meta.url)), 'fake-claude.mjs');

async function start(extra = {}) {
  const stateDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ab-'));
  const b = createBridge({ stateDir, claudeCmd: fake, ...extra });
  await new Promise(r => b.server.listen(0, '127.0.0.1', r));
  const base = `http://127.0.0.1:${b.server.address().port}`;
  const call = (p, init = {}) => fetch(base + p, init).then(async r => ({ status: r.status, body: await r.json() }));
  return { b, stateDir, call, stop: () => new Promise(r => b.server.close(r)) };
}
const post = (body, token) => ({ method: 'POST', headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) }, body: JSON.stringify(body) });

test('pairing is one-shot and everything else needs the token', async () => {
  const s = await start();
  assert.equal((await s.call('/v1/health')).body.pairing, true);
  assert.equal((await s.call('/v1/ask', post({ id: 'a', text: 'hi' }))).status, 401);
  const { body } = await s.call('/v1/pair', post({ device: 'S10' }));
  assert.ok(body.token);
  assert.equal((await s.call('/v1/pair', post({}))).status, 403, 'second pairing refused');
  assert.equal((await s.call('/v1/ask', post({ id: 'a', text: 'hi' }, 'wrong'))).status, 401);
  assert.ok(!fs.readFileSync(path.join(s.stateDir, 'state.json'), 'utf8').includes(body.token), 'token stored hashed');
  await s.stop();
});

test('received then accepted with answer and conversation id; repeated id never runs twice', async () => {
  const count = path.join(os.tmpdir(), `count-${Date.now()}`);
  process.env.FAKE_CLAUDE_COUNT = count; process.env.FAKE_CLAUDE_DELAY = '150';
  const s = await start();
  const { token } = (await s.call('/v1/pair', post({}))).body;
  const first = await s.call('/v1/ask', post({ id: 'sub-1', assistant: '클로드', text: '안녕' }, token));
  assert.equal(first.status, 202); assert.equal(first.body.state, 'received');
  const dup = await s.call('/v1/ask', post({ id: 'sub-1', text: '안녕' }, token));
  assert.equal(dup.body.state, 'received');
  const done = await s.call('/v1/submissions/sub-1?wait=5', { headers: { authorization: `Bearer ${token}` } });
  assert.deepEqual([done.body.state, done.body.text, done.body.conversationId], ['accepted', 'echo:안녕', 'sess-new']);
  await s.call('/v1/ask', post({ id: 'sub-1', text: '안녕' }, token));
  assert.equal(fs.readFileSync(count, 'utf8'), 'x', 'engine ran exactly once');
  delete process.env.FAKE_CLAUDE_COUNT; delete process.env.FAKE_CLAUDE_DELAY;
  await s.stop();
});

test('resume passes the conversation id; unknown id is a verified not_found', async () => {
  const s = await start();
  const { token } = (await s.call('/v1/pair', post({}))).body;
  await s.call('/v1/ask', post({ id: 'r', text: 'more', conversation: { type: 'resume', id: 'sess-9' } }, token));
  const r = await s.call('/v1/submissions/r?wait=5', { headers: { authorization: `Bearer ${token}` } });
  assert.equal(r.body.conversationId, 'sess-9');
  const nf = await s.call('/v1/submissions/never', { headers: { authorization: `Bearer ${token}` } });
  assert.deepEqual([nf.status, nf.body.state], [404, 'not_found']);
  await s.stop();
});

test('engine error is a definitive rejection; unconfigured gpt is refused, not faked', async () => {
  const s = await start();
  const { token } = (await s.call('/v1/pair', post({}))).body;
  await s.call('/v1/ask', post({ id: 'f', text: 'FAIL' }, token));
  const f = await s.call('/v1/submissions/f?wait=5', { headers: { authorization: `Bearer ${token}` } });
  assert.equal(f.body.state, 'rejected');
  assert.equal((await s.call('/v1/health')).body.engines.gpt, false);
  const g = await s.call('/v1/ask', post({ id: 'g', engine: 'gpt', text: 'hi' }, token));
  assert.equal(g.body.state, 'rejected');
  await s.stop();
});

test('restart: log survives, interrupted run is reported (not rerun), token still valid', async () => {
  process.env.FAKE_CLAUDE_DELAY = '2000';
  const s = await start();
  const { token } = (await s.call('/v1/pair', post({}))).body;
  await s.call('/v1/ask', post({ id: 'cut', text: 'long' }, token));
  await s.stop();
  delete process.env.FAKE_CLAUDE_DELAY;
  const b2 = createBridge({ stateDir: s.stateDir, claudeCmd: fake });
  await new Promise(r => b2.server.listen(0, '127.0.0.1', r));
  const base = `http://127.0.0.1:${b2.server.address().port}`;
  const r = await fetch(`${base}/v1/submissions/cut`, { headers: { authorization: `Bearer ${token}` } }).then(x => x.json());
  assert.equal(r.state, 'rejected');
  assert.equal((await fetch(`${base}/v1/health`).then(x => x.json())).pairing, false, 'no pairing window once paired');
  await new Promise(res => b2.server.close(res));
});

test('parseEngine reads claude json and gpt text', () => {
  assert.deepEqual(parseEngine('claude', '{"type":"result","is_error":false,"result":" hi ","session_id":"s"}'), { text: 'hi', conversationId: 's' });
  assert.deepEqual(parseEngine('gpt', 'plain answer'), { text: 'plain answer' });
  assert.ok(parseEngine('claude', 'garbage').error);
});

test('unsupported explicit engines are rejected before logging or launching Claude', async t => {
  const s = await start();
  t.after(s.stop);
  const { token } = (await s.call('/v1/pair', post({}))).body;
  for (const [id, engine] of [['private', 'local'], ['typo', 'cluade'], ['null', null], ['invalid', {}]]) {
    const r = await s.call('/v1/ask', post({ id, engine, text: 'private test text' }, token));
    assert.equal(r.status, 200);
    assert.equal(r.body.state, 'rejected');
    assert.equal((await s.call('/v1/submissions/' + id, { headers: { authorization: 'Bearer ' + token } })).status, 404);
  }
  assert.equal(fs.existsSync(path.join(s.stateDir, 'submissions.jsonl')), false);
});
