#!/usr/bin/env python3
"""Builds the wake-benchmark audio from incubation/ambient-wake/corpus.json.
usage: make_corpus.py <corpus.json> <zeroth test parquet> <out dir>
Needs: edge-tts, ffmpeg, numpy, soundfile, pyarrow. In cloud sessions the proxy CA is patched into certifi."""
import sys, os, io, json, asyncio, subprocess, random
import numpy as np, soundfile as sf, pyarrow.parquet as pq
try:
    import certifi
    ca = os.path.expanduser("~/.ccr/ca-bundle.crt")
    if os.path.exists(ca): certifi.where = lambda: ca
except ImportError: pass
import edge_tts

spec_path, parquet, out = sys.argv[1:4]
spec = json.load(open(spec_path)); os.makedirs(out, exist_ok=True)
rng = random.Random(1195)
zeroth = [r for r in pq.read_table(parquet).to_pylist()]
def zclip(i):
    a, sr = sf.read(io.BytesIO(zeroth[i]['audio']['bytes']), dtype='float32'); assert sr == 16000; return a

def tts(text, voice, rate, path):
    mp3 = path + '.mp3'
    if not os.path.exists(path):
        asyncio.run(edge_tts.Communicate(text, voice, rate=rate).save(mp3))
        subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', '-i', mp3, '-ar', '16000', '-ac', '1', path], check=True); os.remove(mp3)
    a, _ = sf.read(path, dtype='float32'); return a

def finish(a, name, tv=None):
    pre = np.zeros(int(16000 * rng.uniform(1.0, 2.0)), np.float32); post = np.zeros(int(16000 * 1.5), np.float32)
    a = np.concatenate([pre, a, post])
    a = a + np.random.default_rng(len(name)).normal(0, 10 ** (-45 / 20), a.size).astype(np.float32)  # room hiss
    if tv is not None:
        bg = np.resize(tv, a.size) * (10 ** (-12 / 20)) * (np.abs(a).max() / max(np.abs(tv).max(), 1e-6))
        a = a + bg
    a = np.clip(a, -1, 1); sf.write(os.path.join(out, name), (a * 32767).astype(np.int16), 16000, subtype='PCM_16')

rows = []; cache = os.path.join(out, 'tts'); os.makedirs(cache, exist_ok=True)
n = 0
for vi, voice in enumerate(spec['voices']):
    for rate in spec['rates']:
        for ti, (text, expect) in enumerate(spec['address']):
            a = tts(text, voice, rate, os.path.join(cache, f'a{vi}{rate}{ti}.wav'))
            tv = zclip(rng.randrange(len(zeroth))) if n % 2 else None
            name = f'address_{n:03d}.wav'; finish(a, name, tv); n += 1
            rows.append({'file': name, 'category': 'address', 'expect': expect, 'text': text, 'voice': voice, 'rate': rate, 'tv': tv is not None})
        for ti, text in enumerate(spec['mention']):
            a = tts(text, voice, rate, os.path.join(cache, f'm{vi}{rate}{ti}.wav'))
            name = f'mention_{n:03d}.wav'; finish(a, name); n += 1
            rows.append({'file': name, 'category': 'mention', 'text': text, 'voice': voice, 'rate': rate})
for i in range(spec['noise_zeroth']):
    name = f'noise_{i:03d}.wav'; finish(zclip(i), name)
    rows.append({'file': name, 'category': 'noise', 'text': '(zeroth test %d)' % i})
with open(os.path.join(out, 'manifest.jsonl'), 'w') as f:
    for r in rows: f.write(json.dumps(r, ensure_ascii=False) + '\n')
print(len(rows), 'clips')
