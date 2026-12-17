"""Draws the movements that BodyTest writes to android/carry/build/motion with the maths of Eyes.kt: a panel every few frames, the path with a dot
for every frame, and the speed. These are the app's own numbers at 60 a second, not a recording. strips.py <folder with csv> <out folder>"""
import csv, pathlib, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont
sys.path.insert(0, str(pathlib.Path(__file__).parent)); from eyes_on_apps import eye, sstep
SPAN, Z = .565, 1.7; font = lambda s: ImageFont.load_default(s); RIM, IVORY = np.array([.161, .149, .125]) * 255, np.array([255, 247, 227.])

def eyes(r):
    out = []; unit = r["w"] / SPAN
    for side, lid, sx, sy in ((-1, r["lidL"], r["squashX"], r["squashY"]), (1, r["lidR"], r["squashRX"], r["squashRY"])):
        o = min(max(lid, 0), 1.1); mix = lambda a, b: a + (b - a) * o; g = 1 - min(1, np.hypot(r["gazeX"], r["gazeY"]) * 2); tx, ty = (r["lagX"] / unit, r["lagY"] / unit) if side > 0 else (0, 0)
        out.append(((side * .155 + tx, -ty - (1 - sy) * .132 * .72, .116 * sx, .132 * sy, mix(0, -side * .12 * g) + r["gazeX"] * .42 * o, mix(0, .12 * g) - r["gazeY"] * .36 * o, -side * .06, mix(.035, 1), mix(.0252, .72), mix(-.22, 0), 0, o), (.85 + .4 * min(o, 1)) / unit))
    return out

def panel(r, size, ground):
    """The surroundings stay put and Carry moves over them: lines every 40 dp, the ledges as bars."""
    n = int(size); im = Image.new("RGB", (n, n), "#dfe3ea"); g = ImageDraw.Draw(im); x0, y0 = r["x"] - size / Z / 2, r["y"] - size / Z / 2
    for k in range(-2, 30):
        X, Y = (k * 40 - x0) * Z, (k * 40 - y0) * Z; g.line([(X, 0), (X, n)], fill="#cdd3dc"); g.line([(0, Y), (n, Y)], fill="#cdd3dc")
    for l, t, rr in ground: g.rectangle([(l - x0) * Z, (t - y0) * Z, (rr - x0) * Z, (t + 60 - y0) * Z], fill="#8d97a8")
    a = np.asarray(im).astype(float); unit = r["w"] / SPAN * Z; yy, xx = np.mgrid[0:n, 0:n]; px, py = xx + .5 - n / 2, yy + .5 - n / 2
    c, s = np.cos(np.radians(r["lean"])), np.sin(np.radians(r["lean"])); fy = r["w"] * .46 / 2 * Z; py = py - fy; px, py = c * px + s * py, -s * px + c * py + fy        # turns about its foot
    uv = np.stack([px / unit, -py / unit], -1); aa = .75 / unit; es = eyes(r); fill = lambda v: 1 - sstep(-aa, aa, v)
    rim = np.max([fill(eye(uv, e, w)[0]) for e, w in es], 0)[..., None]; a = a * (1 - rim) + RIM * rim
    for e, _ in es:
        d, pd, op = eye(uv, e); f = fill(d)[..., None]; a = a * (1 - f) + IVORY * f * (1 - (fill(pd) * sstep(.07, .2, op))[..., None])
    return Image.fromarray(a.clip(0, 255).astype("uint8"))

def sheet(path, out):
    R = [{k: (v if k == "doing" else float(v)) for k, v in r.items()} for r in csv.DictReader(open(path))]; v = [0] + [np.hypot(b["x"] - a["x"], b["y"] - a["y"]) * 60 for a, b in zip(R, R[1:])]
    live = [i for i in range(1, len(R)) if v[i] > 2 or any(abs(R[i][k] - R[i - 1][k]) > .004 for k in ("lidL", "lidR", "gazeX", "gazeY", "squashX", "squashRX", "lean"))] or [1]; a, b = max(0, live[0] - 3), min(len(R) - 1, live[-1] + 4)
    cols, rows = 10, 5; step = max(2, -(-(b - a) // (cols * rows - 1))); idx = list(range(a, b + 1, step))[:cols * rows]; S = 150; ground = [(0, 700, 412), (0, 300, 150)] + ([(30, 500, 90)] if path.stem[0] == "2" else [])
    H = 34 + -(-len(idx) // cols) * (S + 34); im = Image.new("RGB", (cols * S + 360, max(H, 560)), "#202020"); g = ImageDraw.Draw(im); g.text((8, 7), f"{path.stem}   one panel every {step * 1000 / 60:.0f} ms", fill="white", font=font(17))
    for n, i in enumerate(idx):
        X, Y = n % cols * S, 34 + n // cols * (S + 34); im.paste(panel(R[i], S, ground).resize((S - 2, S - 2)), (X, Y)); g.text((X + 4, Y + S - 1), f"{(i - a) * 1000 / 60:.0f} ms  {R[i]['doing'].lower()}", fill="#ddd", font=font(12)); g.text((X + 4, Y + S + 13), f"{v[i]:.0f} dp/s", fill="#999", font=font(11))
    ox, oy, k = cols * S + 15, 40, .38
    g.rectangle([ox, oy, ox + 412 * k, oy + 900 * k], fill="#dfe3ea")
    for l, t, rr in ground: g.rectangle([ox + l * k, oy + t * k, ox + rr * k, oy + (t + 60) * k], fill="#8d97a8")
    for r in R[a:b + 1]: X, Y = ox + r["x"] * k, oy + r["y"] * k; g.ellipse([X - 1.5, Y - 1.5, X + 1.5, Y + 1.5], fill="#d22")
    gx, gy, gw, gh = ox, oy + 375, 320, 110; top = max(v) or 1; g.rectangle([gx, gy, gx + gw, gy + gh], outline="#777"); g.line([(gx + (i - a) / max(1, b - a) * gw, gy + gh - v[i] / top * gh) for i in range(a, b + 1)], fill="#ffd24a", width=2); g.text((gx, gy + gh + 5), f"speed, top {top:.0f} dp/s, over {(b - a) * 1000 / 60:.0f} ms", fill="#ddd", font=font(13))
    im.save(out / f"{path.stem.split(' ')[0]}.png"); print(path.stem, f"{(b - a) * 1000 / 60:.0f} ms, top {top:.0f} dp/s")

if __name__ == "__main__":
    out = pathlib.Path(sys.argv[2]); out.mkdir(parents=True, exist_ok=True)
    for p in sorted(pathlib.Path(sys.argv[1]).glob("*.csv")): sheet(p, out)
