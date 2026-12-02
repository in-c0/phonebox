#!/usr/bin/env node
// Stand-in for `claude -p ... --output-format json` in tests.
const a = process.argv.slice(2);
const prompt = a[a.indexOf('-p') + 1];
const resume = a.includes('--resume') ? a[a.indexOf('--resume') + 1] : null;
if (prompt === 'FAIL') { console.log(JSON.stringify({ type: 'result', is_error: true, result: 'boom' })); process.exit(1); }
const n = Number(process.env.FAKE_CLAUDE_DELAY ?? 0);
setTimeout(() => {
  require_count();
  console.log(JSON.stringify({ type: 'result', is_error: false, result: `echo:${prompt}`, session_id: resume ?? 'sess-new' }));
}, n);
function require_count() {
  const f = process.env.FAKE_CLAUDE_COUNT; if (!f) return;
  const fs = globalThis.process.getBuiltinModule('fs');
  fs.appendFileSync(f, 'x');
}
