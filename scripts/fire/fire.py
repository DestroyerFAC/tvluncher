"""Procedural fireplace: renders frames of a seamless loop."""
import numpy as np, sys, os
from PIL import Image

W, H = 1280, 720
rng = np.random.default_rng(7)

# --- value noise --------------------------------------------------------------
GRID = 256
LAT = rng.random((GRID, GRID)).astype(np.float32)

def vnoise(x, y):
    xi = np.floor(x).astype(np.int64); yi = np.floor(y).astype(np.int64)
    xf = x - xi; yf = y - yi
    u = xf * xf * (3 - 2 * xf); v = yf * yf * (3 - 2 * yf)
    x0 = xi % GRID; x1 = (xi + 1) % GRID; y0 = yi % GRID; y1 = (yi + 1) % GRID
    a = LAT[y0, x0]; b = LAT[y0, x1]; c = LAT[y1, x0]; d = LAT[y1, x1]
    return (a + (b - a) * u) + ((c + (d - c) * u) - (a + (b - a) * u)) * v

def fbm(x, y, octaves=5):
    s = np.zeros_like(x); amp = 0.5; f = 1.0
    for o in range(octaves):
        s += amp * vnoise(x * f + o * 17.3, y * f + o * 9.1)
        f *= 2.03; amp *= 0.5
    return s

ys, xs = np.mgrid[0:H, 0:W].astype(np.float32)
nx = xs / H          # normalised, aspect-correct
ny = ys / H          # 0 top, 1 bottom

def ramp(t):
    """Black-body-ish fire ramp: 0 black -> deep red -> orange -> yellow -> white."""
    t = np.clip(t, 0, 1)[..., None]
    stops = np.array([[0.0, 0, 0, 0], [0.25, 0.35, 0.03, 0.0], [0.45, 0.80, 0.18, 0.02],
                      [0.65, 1.0, 0.45, 0.07], [0.82, 1.0, 0.75, 0.30], [1.0, 1.0, 0.95, 0.80]], np.float32)
    out = np.zeros(t.shape[:-1] + (3,), np.float32)
    tt = t[..., 0]
    for i in range(len(stops) - 1):
        a, b = stops[i], stops[i + 1]
        m = (tt >= a[0]) & (tt <= b[0])
        w = ((tt - a[0]) / (b[0] - a[0]))[m][:, None]
        out[m] = a[1:] * (1 - w) + b[1:] * w
    return out

# --- static scene: brick back wall, hearth floor, logs -----------------------
def bricks():
    bw, bh = 0.30, 0.12
    row = np.floor(ny / bh)
    off = (row % 2) * bw / 2
    bx = (nx + off) / bw; by = ny / bh
    mortar = (np.minimum(bx - np.floor(bx), 1 - (bx - np.floor(bx))) < 0.025) | \
             (np.minimum(by - np.floor(by), 1 - (by - np.floor(by))) < 0.06)
    tone = 0.55 + 0.45 * vnoise(np.floor(bx) * 3.1 + row * 7.7, row * 1.3)
    grain = 0.75 + 0.25 * fbm(nx * 40, ny * 40, 3)
    base = np.stack([0.30, 0.13, 0.08])[None, None, :] * (tone * grain)[..., None]
    base[mortar] *= 0.25
    # Soot: darker towards the top centre.
    soot = np.clip(1.15 - 1.3 * np.exp(-((nx - W / H / 2) ** 2) / 0.35) * (1 - ny) ** 1.5, 0.15, 1)
    return base * soot[..., None]

WALL = bricks()
CX = W / H / 2
FLOOR_Y = 0.80
floor = ny > FLOOR_Y
FLOORCOL = np.stack([0.10, 0.07, 0.06]) * (0.7 + 0.3 * fbm(nx * 30, ny * 60, 3))[..., None]

def log_mask(x0, y0, x1, y1, r):
    """Distance-to-segment capsule, 1 inside."""
    px, py = nx - x0, ny - y0
    dx, dy = x1 - x0, y1 - y0
    h = np.clip((px * dx + py * dy) / (dx * dx + dy * dy), 0, 1)
    d = np.hypot(px - dx * h, py - dy * h)
    return d, h


LOG_TOP = 0.70
LOGS = [  # x0, y0, x1, y1, radius  (back to front)
    (CX - 0.30, 0.700, CX + 0.34, 0.672, 0.036),
    (CX - 0.46, 0.770, CX + 0.06, 0.735, 0.044),
    (CX - 0.04, 0.735, CX + 0.47, 0.772, 0.042),
]
LOG_DATA = []
for (x0, y0, x1, y1, r) in LOGS:
    d, h = log_mask(x0, y0, x1, y1, r)
    # Signed side: negative above the axis, positive below.
    dx, dy = x1 - x0, y1 - y0
    side = ((nx - x0) * dy - (ny - y0) * dx) / np.hypot(dx, dy)
    inside = d < r
    across = np.clip(side / r, -1, 1)            # -1 top edge .. 1 bottom edge
    length = np.hypot(dx, dy)
    along = h * length / r                        # in radii along the log
    bark = fbm(along * 1.2 + x0 * 13, across * 9 + y0 * 7, 4)
    groove = np.clip(np.abs(fbm(along * 0.6 + 3 + x0, across * 5, 3) - 0.5) * 6, 0, 1)
    crack = np.clip(1 - np.abs(fbm(along * 0.9 + 9 + x0, across * 3.5 + 2, 3) - 0.5) * 22, 0, 1)
    crack *= np.clip(across * 2.0 - 0.3, 0, 1) * 0.5  # embers glow on the underside only
    # Sawn ends: a lighter disc with rings at each end of the log.
    end = np.zeros_like(nx)
    for (ex, ey) in ((x0, y0), (x1, y1)):
        de = np.hypot((nx - ex) * 1.9, ny - ey) / r
        end = np.maximum(end, np.clip(1.05 - de, 0, 1) * (0.6 + 0.4 * np.sin(de * 22) ** 2))
    LOG_DATA.append((inside, across, bark * (0.6 + 0.4 * groove), crack, end))

COAL_ZONE = np.exp(-((nx - CX) ** 2) / 0.12) * np.exp(-((ny - 0.80) ** 2) / 0.0012)
COAL_TEX = np.clip((fbm(nx * 70, ny * 70, 3) - 0.45) * 3, 0, 1)

def blur(img, r):
    """Cheap separable box blur, three passes ~ gaussian."""
    out = img
    for _ in range(3):
        k = 2 * r + 1
        c = np.cumsum(np.pad(out, ((0, 0), (r + 1, r)), mode='edge'), axis=1)
        out = (c[:, k:] - c[:, :-k]) / k
        c = np.cumsum(np.pad(out, ((r + 1, r), (0, 0)), mode='edge'), axis=0)
        out = (c[k:, :] - c[:-k, :]) / k
    return out

def fire_field(t):
    rise = t * 1.5
    warp = fbm(nx * 2.4 + 3.0, ny * 2.4 + rise * 0.6, 3) - 0.5
    n = fbm(nx * 9.0 + warp * 1.4 + 20.0, ny * 3.0 + rise * 2.1 + warp * 0.5, 5)
    fine = fbm(nx * 20 + 7.0, ny * 7 + rise * 3.2, 3)
    # Flame height wanders slowly along the fire.
    hgt = 0.30 + 0.42 * fbm(nx * 4.2 + 50.0, np.full_like(nx, 3.0) + t * 0.45, 3) \
        * np.exp(-((nx - CX) ** 2) / 0.18)
    span = np.clip(1 - (np.abs(nx - CX) / 0.50) ** 3, 0, 1)
    v = np.clip((LOG_TOP + 0.02 - ny) / hgt, 0, 1.4)
    env = np.clip(1 - v, 0, 1) ** 0.65 * span
    env = np.where(ny > LOG_TOP + 0.02, span * np.clip(1 - (ny - LOG_TOP - 0.02) / 0.06, 0, 1), env)
    # Tongues: a vertical-streak noise splits the mass into separate flames,
    # strongest near the top so the roots stay a continuous bright bed.
    tongues = fbm(nx * 16 + warp * 2.0 + 70.0, ny * 2.0 + rise * 1.2, 3)
    f = env * 1.45 - (n * 1.25 + fine * 0.4 - 0.30) - np.clip(tongues - 0.30, 0, None) * 1.6 * (1 - env)
    # Nothing burns outside the flame envelope.
    f = f * np.clip(env * 12, 0, 1)
    return np.clip(f * 1.5, 0, 1)

def frame(t, sparks):
    f = fire_field(t)
    flick = 0.88 + 0.12 * np.sin(t * 6.3) * np.sin(t * 2.9 + 1.0)
    glow = blur(f, 36) * flick
    light = 0.22 + 4.4 * blur(glow, 34)
    warm = np.stack([1.0, 0.52, 0.22])
    img = WALL * light[..., None] * warm
    img = np.where(floor[..., None], FLOORCOL * (0.3 + 2.0 * light)[..., None] * warm, img)
    # Bed of embers under the logs.
    coal = COAL_ZONE * COAL_TEX * (0.6 + 0.4 * fbm(nx * 30, ny * 30 + t * 0.4, 2))
    img = img + ramp(0.3 + 0.45 * coal) * coal[..., None] * 1.3
    # Flames behind the logs (additive), toned so white stays at the roots.
    img = img + ramp(f * 0.86) * 1.0
    # Logs, opaque, back to front.
    pulse = 0.7 + 0.3 * fbm(nx * 8, ny * 8 + t * 0.6, 2)
    for inside, across, bark, crack, end in LOG_DATA:
        cyl = np.sqrt(np.clip(1 - across ** 2, 0, 1))
        top_lit = np.clip(-across * 0.8 + 0.4, 0, 1) * light
        woodc = np.stack([0.10, 0.06, 0.035])[None, None, :] * \
            (0.25 + 0.75 * cyl * (0.55 + 0.45 * bark))[..., None]
        woodc = woodc * (0.6 + 2.4 * top_lit)[..., None] * warm
        endc = np.stack([0.32, 0.20, 0.11])[None, None, :] * (0.5 + 1.5 * light)[..., None] * warm
        woodc = woodc * (1 - end[..., None]) + endc * end[..., None]
        emb = crack * pulse
        logc = woodc * (1 - emb[..., None]) + ramp(0.35 + 0.5 * emb) * emb[..., None] * 1.25
        img = np.where(inside[..., None], logc, img)
    # Small tongues licking in front of the logs, and a soft bloom.
    img = img + ramp(f * 0.6) * 0.22 * (ny < LOG_TOP + 0.03)[..., None]
    img = img + ramp(np.clip(glow * 0.6, 0, 0.55)) * 0.45
    for (sx, sy, vx, vy, born, life) in sparks:
        age = (t - born) % 8.0
        if age > life:
            continue
        px = sx + vx * age + 0.015 * np.sin(age * 4 + sx * 30)
        py = sy - vy * age
        a = (1 - age / life) ** 1.5
        ix, iy = int(px * H), int(py * H)
        if 2 <= ix < W - 2 and 2 <= iy < H - 2:
            img[iy - 1:iy + 1, ix - 1:ix + 1] += np.array([1.0, 0.55, 0.15]) * a * 1.4
    vig = np.clip(1.3 - 0.95 * ((nx - CX) ** 2 / 1.0 + (ny - 0.58) ** 2 / 0.45), 0.2, 1)
    img *= vig[..., None]
    img = 1 - np.exp(-img * 1.5)
    return (np.clip(img, 0, 1) * 255).astype(np.uint8)

def make_sparks(n=36):
    out = []
    for _ in range(n):
        out.append((CX + rng.uniform(-0.40, 0.40), rng.uniform(0.60, 0.70), rng.uniform(-0.025, 0.025),
                    rng.uniform(0.12, 0.24), rng.uniform(0, 8.0), rng.uniform(0.8, 2.0)))
    return out

if __name__ == '__main__':
    mode = sys.argv[1]
    out = sys.argv[2]
    sparks = make_sparks()
    if mode == 'still':
        Image.fromarray(frame(1.3, sparks)).save(out)
    else:
        # Seamless loop of L seconds: crossfade the first X seconds with L..L+X.
        fps, L, X = 30, float(os.environ.get('LOOP', '8')), 1.5
        n = int(L * fps)
        start, stop = int(sys.argv[3]), int(sys.argv[4])
        for i in range(start, min(stop, n)):
            t = i / fps
            a = frame(t, sparks).astype(np.float32)
            if t < X:
                w = t / X
                b = frame(t + L, sparks).astype(np.float32)
                a = a * w + b * (1 - w)
            Image.fromarray(a.astype(np.uint8)).save(os.path.join(out, f'f{i:04d}.png'))
