// Spectrum bars: a live spectrum analyzer of the sound the PC is playing (SpectrumAnalyzer.cs on the agent).
// Frames arrive as "spectrum" stream events (~30 per second, 48 bands of 0–100); this widget merges them into its
// own number of bars and animates the fall and the peak caps itself, so it stays smooth between frames.
import { W } from '../registry.js';
import { h, api, D, emit, streaming, t, pages, curPage, idle, DEFAULT_AMBIENT } from '../main.js';

const PALETTES = {
  classic: [[0, '#16a34a'], [0.55, '#84cc16'], [0.72, '#facc15'], [0.88, '#f97316'], [1, '#ef4444']],
  fire: [[0, '#7f1d1d'], [0.4, '#dc2626'], [0.7, '#f97316'], [1, '#fde047']],
  ice: [[0, '#1e3a8a'], [0.45, '#2563eb'], [0.75, '#22d3ee'], [1, '#f0f9ff']],
};
/**
 * "Album colours" (#745): the colour the panel takes from the song's cover (the one the background tint follows, and its
 * default teal when the tint is off), dark at the bottom, itself in the middle and light at the top.
 */
export function ambientStops(rgb) {
  const c = String(rgb || '').split(',').map((v) => Number(v.trim()));
  const [r, gg, b] = c.length === 3 && c.every((v) => Number.isFinite(v)) ? c : [45, 212, 191];
  const hex = (f) => '#' + [r, gg, b].map((v) => Math.round(Math.max(0, Math.min(255, f(v)))).toString(16).padStart(2, '0')).join('');
  return [[0, hex((v) => v * 0.45)], [0.6, hex((v) => v)], [1, hex((v) => v + (255 - v) * 0.6)]];
}
const FALL = { slow: 55, normal: 110, fast: 200 }; // bar fall, in % of the height per second
const PEAK_HOLD = 450;                              // ms a peak cap waits before it drops
const PEAK_GRAVITY = 260;                           // %/s² once it drops

// "Boxes" shape: the sound as a building. Bass is the wide foundation at the bottom, treble the narrow cells of the roof,
// so where the sound sits reads vertically and a non-expert sees bass-heavy, vocal or bright at a glance. Each box is a
// fixed cell filled from its bottom by the level of its bands. Storeys bottom to top: [first band, end band) of the 48,
// share of the height. Low storeys let go slower than high ones, so a drop leaves the foundation lit as the roof drains.
const STOREYS = [
  { share: 0.30, cells: [[0, 6], [6, 12]] },
  { share: 0.27, cells: [[12, 16], [16, 20], [20, 24]] },
  { share: 0.23, cells: [[24, 27], [27, 30], [30, 33], [33, 36]] },
  { share: 0.20, cells: [[36, 38], [38, 40], [40, 42], [42, 44], [44, 46], [46, 48]] },
];
const BOX_FALL = { slow: [50, 70, 95, 130], normal: [80, 110, 150, 210], fast: [125, 170, 230, 320] }; // %/s, per storey
const BOX_GRAVITY = [240, 320, 440, 600];                                                              // %/s², per storey
const BOX_ROW_MIN = { w: 140, h: 100 }; // below either (css px) the building collapses to one row of six territories
const BOX_ROW_WEIGHTS = [1.5, 1.3, 1.1, 1.0, 0.9, 0.8]; // in the row the territories narrow from bass to treble, like the storeys

/**
 * The boxes of a w x h (css px) widget, bottom storey first: band range [a, b) of the 48, the storey (fractional in the
 * single row, where the six territories run from bass to treble) and the cell in css px.
 */
export function boxCells(w, h) {
  const pad = Math.max(3, Math.min(w, h) * 0.03);
  const iw = Math.max(1, w - 2 * pad), ih = Math.max(1, h - 2 * pad);
  const row = (y, rh, ranges, storeyOf, weights, gap) => {
    const n = ranges.length;
    const ws = weights || ranges.map(() => 1), total = ws.reduce((a, b) => a + b, 0);
    const free = iw - gap * (n - 1);
    let x = pad;
    return ranges.map(([a, b], k) => {
      const cw = (free * ws[k]) / total, c = { a, b, storey: storeyOf(k), x, y, w: cw, h: rh };
      x += cw + gap;
      return c;
    });
  };
  if (w < BOX_ROW_MIN.w || h < BOX_ROW_MIN.h) {
    return row(pad, ih, [0, 1, 2, 3, 4, 5].map((k) => [k * 8, k * 8 + 8]), (k) => (k * 3) / 5, BOX_ROW_WEIGHTS, 2);
  }
  const vgap = Math.max(2, (ih / STOREYS.length) * 0.07);
  const sh = ih - vgap * (STOREYS.length - 1);
  const out = [];
  let bottom = h - pad;
  STOREYS.forEach((st, s) => {
    const rh = sh * st.share;
    out.push(...row(bottom - rh, rh, st.cells, () => s, null, Math.max(2, (iw / st.cells.length) * 0.04)));
    bottom -= rh + vgap;
  });
  return out;
}
const perStorey = (table, s) => {
  const i = Math.min(table.length - 2, Math.floor(s)), f = s - i;
  return table[i] + (table[i + 1] - table[i]) * f;
};

/** Called for every frame, from the live stream or the polling fallback below. */
function frame(d) {
  if (!d || !Array.isArray(d.b)) return;
  D.spectrum = d.b;
  D.spectrumAt = Date.now();
  emit('spectrum');
}
window.addEventListener('phonebox-spectrum', (e) => frame(e.detail));

// Every mounted Spectrum bars widget, with its page. A widget counts as on screen only while it is really visible:
// not under the night screen, on the current page, and not in a Smart Stack card that is not showing. Mounted is not
// enough: neighbouring pages and hidden stack cards stay mounted, and asking for them would keep the agent capturing.
// Nor is a panel nobody can see (idle(): screen off, another app in front, a hidden tab).
const mountedBars = new Set();
const shows = (m) => !idle() && !document.body.classList.contains('night')
  && m.box.isConnected && pages[curPage] === m.page && !m.box.closest('.stack-item:not(.active)');
const onScreen = () => [...mountedBars].some(shows);

// Keep the agent capturing while a visualizer is on screen (it stops by itself a few seconds after the last request),
// and poll the frames when there is no live stream (desktop live preview, or the stream is reconnecting).
// Fast only while polling frames; otherwise a slow check, so a panel without a visualizer barely notices this.
async function keepAlive() {
  let fast = false;
  for (const m of mountedBars) if (!m.box.isConnected) mountedBars.delete(m);
  if (onScreen()) {
    const stream = streaming();
    fast = !stream;
    if (!stream || Date.now() - (D.spectrumWantAt || 0) >= 2000) {
      try {
        const r = await api('/spectrum', 'GET', 1500);
        D.spectrumWantAt = Date.now();
        D.spectrumShown = r.shown !== false;
        D.spectrumOk = r.active !== false;
        if (!stream && r.b) frame(r);
      } catch (_) { /* offline, or an older agent without the endpoint: the widget shows the waiting hint */ }
    }
  }
  setTimeout(keepAlive, fast ? 40 : 250);
}
// not right away: main.js imports this module before its own exports (pages, curPage) are initialized
setTimeout(keepAlive, 250);

function mix(stops, f) {
  // colour at f (0 = bottom, 1 = top) from the palette's stops, as an rgb() string
  let i = 1;
  while (i < stops.length - 1 && stops[i][0] < f) i++;
  const [f0, c0] = stops[i - 1], [f1, c1] = stops[i];
  const t = Math.max(0, Math.min(1, (f - f0) / (f1 - f0 || 1)));
  const p = (c, k) => parseInt(c.slice(1 + k * 2, 3 + k * 2), 16);
  return `rgb(${[0, 1, 2].map((k) => Math.round(p(c0, k) + (p(c1, k) - p(c0, k)) * t)).join(',')})`;
}

W.spectrum = {
  needs: ['spectrum'],
  create(box, ctx) {
    const o = ctx.o;
    const me = { box, page: ctx.page };
    mountedBars.add(me);
    const bars =Math.max(4, Math.min(48, Math.round(+o.bars || 24)));
    const style = PALETTES[o.style] ? o.style : (o.style === 'single' || o.style === 'album' ? o.style : 'classic');
    const color = /^#[0-9a-f]{6}$/i.test(o.color || '') ? o.color : '#2dd4bf';
    let stops = style === 'single' ? [[0, color], [1, color]] : style === 'album' ? [] : PALETTES[style], ambient = null;
    const segmented = o.segments !== false, peaks = o.peaks !== false;
    const fall = FALL[o.falloff] || FALL.normal;
    const boxes = o.mode === 'boxes';
    const boxFall = BOX_FALL[o.falloff] || BOX_FALL.normal;

    const canvas = h('canvas', 'spec-canvas');
    const wrap = h('div', 'spec-wrap', canvas);
    const msg = h('div', 'spec-msg', t('w.spectrum.waiting'));
    if (o.title) box.append(h('div', 'w-title', o.title));
    box.append(wrap, msg);
    const g = canvas.getContext('2d');

    // one slot per bar, or per box (the box count changes when the building collapses to one row)
    let n = 0, level, peak, peakAt, peakV, target, fallOf, gravOf, lit = [], cells = [], ranges = [];
    const alloc = (k) => {
      n = k;
      level = new Float32Array(k); peak = new Float32Array(k); peakAt = new Float64Array(k); peakV = new Float32Array(k);
      target = new Float32Array(k); lit = new Uint8Array(k); fallOf = new Float32Array(k).fill(fall); gravOf = new Float32Array(k).fill(PEAK_GRAVITY);
    };
    if (!boxes) alloc(bars);
    let W2 = 0, H2 = 0, dpr = 1, colors = [], raf = 0, last = 0;

    const resize = () => {
      if (!box.isConnected) return ro.disconnect();
      dpr = window.devicePixelRatio || 1;
      W2 = Math.max(1, Math.round(wrap.clientWidth * dpr));
      H2 = Math.max(1, Math.round(wrap.clientHeight * dpr));
      canvas.width = W2; canvas.height = H2;
      colors = [];
      if (boxes) {
        const next = boxCells(W2 / dpr, H2 / dpr);
        ranges = next.map((c) => [c.a, c.b]);
        if (next.length !== n) {
          alloc(next.length);
          next.forEach((c, i) => { fallOf[i] = perStorey(boxFall, c.storey); gravOf[i] = perStorey(BOX_GRAVITY, c.storey); });
          if (D.spectrum && D.spectrum.length) target = merge(D.spectrum);
        }
        // whole device pixels, so the cell edges stay crisp
        cells = next.map((c) => {
          const x = Math.round(c.x * dpr), y = Math.round(c.y * dpr);
          return { x, y, w: Math.max(1, Math.round((c.x + c.w) * dpr) - x), h: Math.max(1, Math.round((c.y + c.h) * dpr) - y) };
        });
      }
      draw();
    };
    const ro = new ResizeObserver(resize);
    ro.observe(wrap);

    const draw = () => {
      if (style === 'album') {
        // the cover colour changes with the song: new LED colours only when it does
        const now = document.documentElement.style.getPropertyValue('--ambient').trim() || DEFAULT_AMBIENT;
        if (now !== ambient) { ambient = now; stops = ambientStops(now); colors = []; }
      }
      g.clearRect(0, 0, W2, H2);
      if (!W2 || !H2) return;
      if (boxes) return drawBoxes();
      const gap = Math.max(1, Math.round(W2 / bars * 0.18));
      const bw = (W2 - gap * (bars - 1)) / bars;
      const segH = Math.max(2 * dpr, Math.round(H2 / 34)), segGap = Math.max(1, Math.round(segH * 0.35));
      const segs = segmented ? Math.max(4, Math.floor((H2 + segGap) / (segH + segGap))) : 0;
      if (segmented && colors.length !== segs) colors = Array.from({ length: segs }, (_, s) => mix(stops, (s + 0.5) / segs));
      let grad = null;
      if (!segmented) {
        grad = g.createLinearGradient(0, H2, 0, 0);
        for (const [f, c] of stops) grad.addColorStop(f, c);
      }
      for (let i = 0; i < bars; i++) {
        const x = Math.round(i * (bw + gap)), w = Math.max(1, Math.round(bw));
        const v = level[i] / 100;
        if (segmented) {
          const lit = Math.round(v * segs);
          for (let s = 0; s < segs; s++) {
            const y = H2 - (s + 1) * segH - s * segGap;
            g.globalAlpha = s < lit ? 1 : 0.07; // unlit LEDs stay faintly visible
            g.fillStyle = colors[s];
            g.fillRect(x, y, w, segH);
          }
          g.globalAlpha = 1;
        } else if (v > 0) {
          g.fillStyle = grad;
          g.fillRect(x, H2 - v * H2, w, v * H2);
        }
        if (peaks && peak[i] > 0.5) {
          g.fillStyle = style === 'single' ? color : 'rgba(226,232,240,.9)';
          if (segmented) {
            // the cap is one LED, sitting just above the top lit one while the bar is at its peak
            const s = Math.min(segs - 1, Math.round((peak[i] / 100) * segs));
            g.fillRect(x, H2 - (s + 1) * segH - s * segGap, w, segH);
          } else {
            const capH = Math.max(2 * dpr, Math.round(H2 / 60));
            g.fillRect(x, Math.max(0, H2 - (peak[i] / 100) * H2 - capH), w, capH);
          }
        }
      }
    };

    const capColor = style === 'single' ? color : 'rgba(226,232,240,.9)';
    const drawBoxes = () => {
      const line = Math.max(1, Math.round(dpr));
      // the fill takes the style's colour at its own height: a quiet box stays at the bottom of the ramp, a loud one tops it
      if (colors.length !== 33) colors = Array.from({ length: 33 }, (_, k) => mix(stops, k / 32));
      for (let i = 0; i < cells.length; i++) {
        const c = cells[i];
        // the empty building stays faintly drawn, so silence reads as a still structure, not a blank widget
        g.fillStyle = 'rgba(226,232,240,.03)';
        g.fillRect(c.x, c.y, c.w, c.h);
        g.strokeStyle = 'rgba(226,232,240,.14)';
        g.lineWidth = line;
        g.strokeRect(c.x + line / 2, c.y + line / 2, c.w - line, c.h - line);
        const v = Math.min(1, level[i] / 100);
        // a box goes dark under 1% and lights again only from 2%, so a quiet passage does not flicker a 1 px sliver
        lit[i] = v < 0.01 ? 0 : v >= 0.02 ? 1 : lit[i];
        if (lit[i]) {
          const fh = v * c.h;
          g.fillStyle = colors[Math.round(v * 32)];
          g.fillRect(c.x, c.y + c.h - fh, c.w, fh);
        }
        // the peak line stays quieter than the fill, and goes once it has fallen to the floor
        if (peaks && peak[i] >= 2) {
          const py = c.y + c.h - Math.min(1, peak[i] / 100) * c.h;
          g.globalAlpha = 0.6;
          g.fillStyle = capColor;
          g.fillRect(c.x, Math.max(c.y, py - line), c.w, line);
          g.globalAlpha = 1;
        }
      }
    };

    const step = (t) => {
      raf = 0;
      if (!box.isConnected) return;
      // neighbouring pages stay mounted and still get frames meant for the page on screen: an instance that is not
      // showing stops its loop and starts flat when it shows again (the next frame's update() kicks it)
      if (!shows(me)) { level.fill(0); peak.fill(0); target.fill(0); last = 0; draw(); return; }
      const dt = last ? Math.min(0.1, (t - last) / 1000) : 0;
      last = t;
      let moving = false;
      for (let i = 0; i < n; i++) {
        level[i] = target[i] >= level[i] ? target[i] : Math.max(target[i], level[i] - fallOf[i] * dt);
        if (level[i] >= peak[i]) { peak[i] = level[i]; peakAt[i] = t; peakV[i] = 0; }
        else if (t - peakAt[i] > PEAK_HOLD) { peakV[i] += gravOf[i] * dt; peak[i] = Math.max(level[i], peak[i] - peakV[i] * dt); }
        if (level[i] > 0.1 || peak[i] > 0.5 || target[i] > 0) moving = true;
      }
      // frames stopped (page left, agent gone): let everything fall, then idle without burning frames
      if (Date.now() - (D.spectrumAt || 0) > 600) target.fill(0);
      draw();
      if (moving || Date.now() - (D.spectrumAt || 0) < 600) raf = requestAnimationFrame(step);
      else last = 0;
    };
    const kick = () => { if (!raf && shows(me)) raf = requestAnimationFrame(step); };

    // the hint only while nothing arrives; it also says when the agent cannot capture (not Windows, or Linux with the switch off) or refuses to
    // (live preview of a page that is not saved yet: capture only runs for a widget on an enabled, saved page)
    const hint = setInterval(() => {
      if (!box.isConnected) return clearInterval(hint);
      const stale = Date.now() - (D.spectrumAt || 0) > 3000;
      msg.textContent = t(D.spectrumShown === false ? 'w.spectrum.save' : D.spectrumOk === false ? 'w.spectrum.unavailable' : 'w.spectrum.waiting');
      msg.hidden = !stale;
    }, 1000);

    function merge(src) {
      const next = new Float32Array(n);
      if (boxes) {
        // a box's level is mostly its bands' mean, with some of the loudest one so a narrow peak still shows
        const sc = src.length / 48;
        for (let i = 0; i < n && i < ranges.length; i++) {
          const a = Math.floor(ranges[i][0] * sc), b = Math.max(a + 1, Math.floor(ranges[i][1] * sc));
          let m = 0, sum = 0;
          for (let k = a; k < b; k++) { const v = src[k] || 0; sum += v; m = Math.max(m, v); }
          next[i] = 0.7 * (sum / (b - a)) + 0.3 * m;
        }
        return next;
      }
      // merge the agent's bands into this widget's bars: the loudest band in each bar's range
      for (let i = 0; i < n; i++) {
        const a = Math.floor(i * src.length / n), b = Math.max(a + 1, Math.floor((i + 1) * src.length / n));
        let m = 0;
        for (let k = a; k < b; k++) m = Math.max(m, src[k] || 0);
        next[i] = m;
      }
      return next;
    }

    return {
      update() {
        const src = D.spectrum;
        if (!src || !src.length || !n) return;
        target = merge(src);
        msg.hidden = true;
        kick();
      },
    };
  },
};
