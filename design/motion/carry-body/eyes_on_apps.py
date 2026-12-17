"""Renders the approved eye maths (eyes.frag) without black behind it, with candidate ways to keep it visible on light apps."""
import sys
import numpy as np
from PIL import Image, ImageDraw

def eye(uv, e, grow=0.):
    """grow: the same eye drawn larger by this much on every side, so a rim closes at the corners."""
    cx, cy, sx, sy, gx, gy, tilt, up, lo, curv, tens, inten = e
    if grow: up, lo, curv = (up * sy + grow) / (sy + grow), (lo * sy + grow) / (sy + grow), curv * sy / (sy + grow); sx += grow; sy += grow
    c, s = np.cos(tilt), np.sin(tilt)
    x, y = uv[..., 0] - cx, uv[..., 1] - cy
    # GLSL mat2(c,-s,s,c)*v is column-major: (c*x+s*y, -s*x+c*y)
    px, py = (c * x + s * y) / sx, (-s * x + c * y) / sy
    m = np.maximum(0, 1 - px * px); arch = np.sqrt(m); spine = curv * m
    upper = spine + arch * up * (1 - .15 * px) - tens * .012 * arch
    lower = spine - arch * lo + tens * .008 * arch
    k = min(sx, sy)
    d = np.maximum(np.maximum(py - upper, lower - py), np.abs(px) - 1) * k
    q = np.hypot((px - gx) / .25, (py - gy) / .43)
    pd = (q - 1) * k * .25
    return d, pd, up + lo

def sstep(a, b, x): t = np.clip((x - a) / (b - a), 0, 1); return t * t * (3 - 2 * t)

def draw(bg, cx, cy, size, eyes, mode):
    h, w, _ = bg.shape
    yy, xx = np.mgrid[0:h, 0:w]
    uv = np.stack([(xx + .5 - cx) / size, -(yy + .5 - cy) / size], -1)
    aa = 1 / size; out = bg.astype(float)
    ivory = np.array([255, 247, 227.])
    ink = np.array([18, 16, 14.])
    es = [eye(uv, e) for e in eyes]; d = np.minimum(es[0][0], es[1][0])
    fill = lambda v: 1 - sstep(-aa, aa, v)
    def over(a, col): nonlocal out; out = out * (1 - a[..., None]) + col * a[..., None]
    ring = lambda g: fill(np.minimum(*[eye(uv, e, g)[0] for e in eyes]))
    if mode == "rim": over(ring(.012), ink)
    if mode == "shadow":
        for g in np.linspace(.05, .0, 9): over(.10 * fill(np.minimum(*[eye(uv - np.array([0., -.015]), e, g)[0] for e in eyes])), ink)
    if mode == "sockets": over(.92 * ring(.035), ink)
    for dd, pd, op in es:
        b = fill(dd); p = fill(pd) * sstep(.07, .2, op)
        over(b, ivory); over(b * p, np.array([8, 7, 6.]))
    return out

def pose(side, u, l, c, gx, gy, w=1, h=1, tilt=None): return (side * .155, 0, .116 * w, .132 * h, gx, gy, -side * .06 if tilt is None else tilt, u, l, c, 0, 1)
READY = [pose(s, 1, .72, 0, -s * .12, .12) for s in (-1, 1)]
REST = [pose(s, .035, .0252, -.22, 0, 0) for s in (-1, 1)]
SIDE = [pose(s, .95 if s > 0 else .72, .64, .015, .3, .2, tilt=-s * .08) for s in (-1, 1)]

def page(w, h, kind):
    im = Image.new("RGB", (w, h), {"white": "#ffffff", "dark": "#101214", "photo": "#7fa6c9"}[kind]); g = ImageDraw.Draw(im)
    if kind == "photo":
        for y in range(h): g.line([(0, y), (w, y)], fill=(int(120 + 110 * y / h), int(160 + 40 * y / h), int(205 - 90 * y / h)))
    else:
        c = "#d9dce1" if kind == "white" else "#33383f"
        for y in range(20, h, 34): g.rounded_rectangle([20, y, w - 20 - (y * 37) % 120, y + 12], 6, fill=c)
    return np.array(im)

if __name__ == "__main__":
    modes = ["plain", "rim", "shadow", "sockets"]; kinds = ["white", "dark", "photo"]
    W, H = 360, 190; sheet = Image.new("RGB", (W * 3 + 90, H * 4 + 24), "#888888"); g = ImageDraw.Draw(sheet)
    for i, m in enumerate(modes):
        g.text((8, 24 + i * H + H // 2), chr(65 + i) + " " + m, fill="black")
        for j, k in enumerate(kinds):
            b = page(W, H, k)
            for n, e in enumerate((READY, SIDE, REST)): b = draw(b, 65 + n * 115, H // 2, 165, e, m)
            sheet.paste(Image.fromarray(np.clip(b, 0, 255).astype("uint8")), (90 + j * W, 24 + i * H))
    for j, k in enumerate(kinds): g.text((100 + j * W, 6), k + ": ready, looking aside, resting", fill="black")
    sheet.save(sys.argv[1])
