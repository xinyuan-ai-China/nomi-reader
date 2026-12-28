#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate Nomi (诺眠) brand icon and built-in sleep ambience loops.

Everything is procedurally generated with numpy + Pillow: no third-party assets.
Run from the project root:  python tools/gen_assets.py
"""
import math
import os
import wave

import numpy as np
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "apk", "res")
SR = 22050


# ====================================================================== audio

def write_wav(name: str, x: np.ndarray) -> None:
    x = np.asarray(x, dtype=np.float64)
    peak = float(np.max(np.abs(x))) or 1.0
    x = x / peak * 0.72
    data = np.int16(np.clip(x, -1, 1) * 32767)
    path = os.path.join(RES, "raw", name)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(data.tobytes())
    print("wrote", path, len(data), "samples", round(len(data) / SR, 1), "s")


def loop(x: np.ndarray, fade: float = 1.2) -> np.ndarray:
    n = len(x) - int(fade * SR)
    f = len(x) - n
    y = x[:n].copy()
    w = np.linspace(0, 1, f)
    y[:f] = x[:f] * w + x[n:n + f] * (1 - w)
    return y


def lowpass(x, a):
    y = np.empty_like(x)
    acc = 0.0
    for i in range(len(x)):
        acc += a * (x[i] - acc)
        y[i] = acc
    return y


def highpass(x, a):
    return x - lowpass(x, a)


def pink(n, rng):
    white = rng.standard_normal(n)
    out = np.empty(n)
    b0 = b1 = b2 = 0.0
    for i in range(n):
        w = white[i]
        b0 = 0.99765 * b0 + w * 0.0990460
        b1 = 0.96300 * b1 + w * 0.2965164
        b2 = 0.57000 * b2 + w * 1.0526913
        out[i] = b0 + b1 + b2 + w * 0.1848
    return out / (np.max(np.abs(out)) or 1.0)


def bell(freq, dur, sr=SR, decay=4.0):
    t = np.arange(int(dur * sr)) / sr
    env = np.exp(-decay * t) * np.minimum(1.0, t / 0.015)
    return env * (np.sin(2 * np.pi * freq * t) + 0.35 * np.sin(2 * np.pi * freq * 2.01 * t)
                  + 0.12 * np.sin(2 * np.pi * freq * 3.02 * t))


def gen_rain():
    rng = np.random.default_rng(11)
    dur = 16
    n = (dur + 2) * SR
    w = rng.standard_normal(n + SR)
    base = lowpass(highpass(w, 0.08), 0.35)[SR:] * 0.5
    base += lowpass(rng.standard_normal(n + SR), 0.002)[SR:] * 0.8
    drops = np.zeros(n)
    for _ in range(260):
        pos = rng.integers(0, n - 2000)
        f = rng.uniform(900, 4200)
        d = bell(f, 0.045, decay=55) * rng.uniform(0.04, 0.22)
        drops[pos:pos + len(d)] += d
    return loop(base + drops, 1.5)


def gen_waves():
    rng = np.random.default_rng(22)
    dur = 24
    n = (dur + 2) * SR
    base = lowpass(pink(n + SR, rng), 0.12)[SR:]
    t = np.arange(n) / SR
    env = 0.35 + 0.65 * (0.5 - 0.5 * np.cos(2 * np.pi * t / 8.0)) ** 2
    foam = highpass(rng.standard_normal(n), 0.15) * 0.12 * env ** 2
    return loop(base * env + foam, 2.0)


def gen_fire():
    rng = np.random.default_rng(33)
    dur = 16
    n = (dur + 2) * SR
    base = lowpass(rng.standard_normal(n + SR), 0.03)[SR:] * 1.3
    base += lowpass(rng.standard_normal(n + SR), 0.01)[SR:] * 0.8
    pops = np.zeros(n)
    for _ in range(90):
        pos = rng.integers(0, n - 3000)
        f = rng.uniform(150, 900)
        d = bell(f, 0.05, decay=70) * rng.uniform(0.15, 0.5)
        pops[pos:pos + len(d)] += d
    return loop(base + pops, 1.5)


def gen_forest():
    rng = np.random.default_rng(44)
    dur = 20
    n = (dur + 2) * SR
    noise = rng.standard_normal(n + SR)[SR:]
    wind = lowpass(highpass(noise, 0.04), 0.16)
    t = np.arange(n) / SR
    env = 0.55 + 0.25 * np.sin(2 * np.pi * t / 9.0) + 0.12 * np.sin(2 * np.pi * t / 3.3 + 1)
    chirps = np.zeros(n)
    for _ in range(14):
        pos = rng.integers(0, n - 9000)
        tt = np.arange(4000) / SR
        f0 = rng.uniform(2300, 3300)
        f = f0 + 350 * np.sin(2 * np.pi * 5 * tt)
        c = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-18 * tt) * np.minimum(1, tt / 0.01)
        chirps[pos:pos + 4000] += c * rng.uniform(0.05, 0.13)
        pos2 = pos + 5200
        if pos2 + 4000 < n:
            chirps[pos2:pos2 + 4000] += c * rng.uniform(0.04, 0.1)
    return loop(wind * env + chirps, 1.8)


def gen_noise():
    rng = np.random.default_rng(55)
    dur = 16
    n = int((dur + 1.5) * SR)
    base = lowpass(pink(n, rng), 0.22)
    return loop(base, 1.2)


def gen_piano():
    dur = 24
    n = int(dur * SR)
    x = np.zeros(n + 3 * SR)
    notes = [261.63, 293.66, 329.63, 392.0, 440.0, 523.25, 587.33, 659.25, 783.99]
    pattern = [0, 2, 4, 6, 5, 3, 4, 2, 1, 3, 5, 4, 2, 0, 3, 4, 6, 8, 5, 4, 2, 1, 0, 2, 4, 3, 1, 0, 2, 4]
    step = 1.6
    for i, p in enumerate(pattern):
        start = int(i * step * SR)
        if start > n:
            break
        d = bell(notes[p], 4.2, decay=1.15) * (0.52 if i % 4 else 0.66)
        end = min(len(x), start + len(d))
        x[start:end] += d[:end - start]
        if i % 3 == 0:
            h = bell(notes[p] * 1.5, 3.0, decay=1.5) * 0.18
            e2 = min(len(x), start + len(h))
            x[start:e2] += h[:e2 - start]
    pad_t = np.arange(n) / SR
    pad = (np.sin(2 * np.pi * 130.81 * pad_t) + 0.5 * np.sin(2 * np.pi * 196.0 * pad_t)) * 0.06
    pad *= 0.6 + 0.4 * np.sin(2 * np.pi * pad_t / 12.0)
    y = x[:n] + pad
    fade = int(2.0 * SR)
    w = np.linspace(0, 1, fade)
    y = y.copy()
    y[:fade] = y[:fade] * w + x[n:n + fade] * (1 - w)
    return loop(y, 1.0)


# ====================================================================== brand icon

def smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def lerp(a, b, t):
    return a + (b - a) * t


def make_icon():
    """诺眠 · Nomi app icon: crescent moon over lavender clouds, deep indigo night.

    Concept: a crescent moon drifting into soft cloud waves = letting go of thoughts
    and sinking into deep sleep (No + Mind -> Nomi).
    """
    S = 1536
    yy, xx = np.mgrid[0:S, 0:S].astype(np.float32) / float(S)
    img = np.zeros((S, S, 3), np.float32)

    # ---- night sky gradient (top deep indigo -> luminous violet near the clouds)
    stops = [
        (0.00, (13, 14, 62)),
        (0.30, (20, 22, 88)),
        (0.55, (34, 35, 124)),
        (0.74, (66, 58, 180)),
        (0.90, (106, 90, 232)),
        (1.00, (138, 118, 250)),
    ]
    img[:] = np.array(stops[0][1], np.float32)
    for (t0, c0), (t1, c1) in zip(stops[:-1], stops[1:]):
        a = smoothstep(t0, t1, yy)[..., None]
        seg = np.array(c0, np.float32) * (1 - a) + np.array(c1, np.float32) * a
        img = np.where(yy[..., None] >= t0, seg, img)

    # subtle blue radial glow behind the moon
    d = np.sqrt((xx - 0.44) ** 2 + ((yy - 0.36) * 1.05) ** 2)
    glow = np.exp(-(d / 0.30) ** 2)[..., None]
    img += glow * np.array((44, 46, 118), np.float32)

    def add_blob(cx, cy, r, color, strength):
        dd = ((xx - cx) ** 2 + (yy - cy) ** 2) / (r * r)
        img[...] += (np.exp(-dd * 2.2) * strength)[..., None] * np.array(color, np.float32)

    def add_star(cx, cy, r, color, halo=0.55, halo_r=0.035, power=0.56, rotation=0.0):
        # soft halo
        dd = ((xx - cx) ** 2 + (yy - cy) ** 2) / (halo_r * halo_r)
        img[...] += (np.exp(-dd * 2.0) * halo)[..., None] * np.array(color, np.float32)
        dx = xx - cx
        dy = yy - cy
        if rotation:
            cr, sr_ = math.cos(rotation), math.sin(rotation)
            dx, dy = dx * cr + dy * sr_, -dx * sr_ + dy * cr
        q = (np.abs(dx) / r) ** power + (np.abs(dy) / r) ** power
        core = 1.0 - smoothstep(0.92, 1.06, q)
        img[...] = img * (1 - core[..., None]) + np.array(color, np.float32) * core[..., None]

    # ---- scattered small stars (behind the moon)
    rng = np.random.default_rng(2026)
    for _ in range(46):
        cx = rng.uniform(0.06, 0.94)
        cy = rng.uniform(0.06, 0.56)
        r = rng.uniform(0.0022, 0.0052)
        b = rng.uniform(0.45, 1.0)
        add_blob(cx, cy, r * 2.2, (226, 226, 255), b * 0.9)
        # crisp core
        core = 1.0 - smoothstep(r * 0.45, r * 0.95, np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2))
        img[...] = img * (1 - core[..., None]) + np.array((244, 242, 255), np.float32) * core[..., None]

    # ---- four-point sparkles
    add_star(0.775, 0.235, 0.050, (236, 236, 255), halo=0.40, halo_r=0.065, power=0.52)
    add_star(0.685, 0.395, 0.118, (255, 244, 222), halo=0.50, halo_r=0.150, power=0.50)

    # ---- crescent moon
    def circle(cx, cy, r, soft=0.0012):
        dd = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2)
        return 1.0 - smoothstep(r - soft, r + soft, dd)

    outer = circle(0.455, 0.385, 0.232)
    inner = circle(0.590, 0.330, 0.204)
    crescent = np.clip(outer - inner, 0.0, 1.0)

    # bloom (wide soft halo + tight glow)
    def blur_mask(mask, radius):
        im = Image.fromarray((np.clip(mask, 0, 1) * 255).astype(np.uint8), "L")
        from PIL import ImageFilter
        return np.asarray(im.filter(ImageFilter.GaussianBlur(radius)), np.float32) / 255.0

    bloom = blur_mask(crescent, 92)
    tight = blur_mask(crescent, 26)
    img += bloom[..., None] * np.array((150, 140, 255), np.float32) * 0.95
    img += tight[..., None] * np.array((255, 240, 220), np.float32) * 0.55

    # moon surface gradient: warm cream at the top -> lilac toward the cloud
    ty = np.clip((yy - 0.15) / (0.58 - 0.15), 0.0, 1.0)[..., None]
    moon_col = lerp(np.array((255, 247, 228), np.float32), np.array((208, 190, 255), np.float32), ty ** 1.15)
    # brighter left rim
    rim = np.clip((0.50 - xx) / 0.27, 0.0, 1.0)[..., None]
    moon_col = np.clip(moon_col + rim * np.array((10, 8, 12), np.float32), 0, 255)
    img[...] = img * (1 - crescent[..., None]) + moon_col * crescent[..., None]

    # ---- cloud hills (soft lavender waves) --------------------------------
    def hill(cx, cy, rx, ry):
        dd = np.sqrt(((xx - cx) / rx) ** 2 + ((yy - cy) / ry) ** 2)
        return 1.0 - smoothstep(1.0 - 0.0035, 1.0 + 0.0015, dd)

    right_mask = hill(0.795, 0.845, 0.330, 0.365)
    right_mask = np.maximum(right_mask, smoothstep(0.90, 0.94, yy))
    left_mask = hill(0.285, 0.965, 0.435, 0.415)
    left_mask = np.maximum(left_mask, smoothstep(0.90, 0.94, yy))

    # glow spilling upward from the clouds
    up_glow = blur_mask(np.maximum(right_mask, left_mask), 110)
    img += up_glow[..., None] * np.array((120, 112, 245), np.float32) * 0.42

    def paint_hill(mask, top_col, mid_col, bot_col, top_y, front, rim_strength):
        t = np.clip((yy - top_y) / (1.02 - top_y), 0.0, 1.0)[..., None]
        col = lerp(np.array(top_col, np.float32), np.array(mid_col, np.float32), smoothstep(0.0, 0.5, t))
        col = lerp(col, np.array(bot_col, np.float32), smoothstep(0.45, 1.0, t))
        if rim_strength > 0:
            rim = blur_mask(mask, 10)
            edge = np.clip(mask - rim * 0.55, 0.0, 1.0)
            col = np.clip(col + edge[..., None] * np.array((255, 250, 255), np.float32) * rim_strength, 0, 255)
        img[...] = img * (1 - mask[..., None]) + col * mask[..., None]
        if front:
            # subtle inner shadow / depth at the bottom
            shade = smoothstep(0.85, 1.02, yy)[..., None] * mask[..., None]
            img[...] = img * (1 - 0.18 * shade)

    paint_hill(right_mask, (172, 162, 252), (120, 110, 242), (82, 76, 214), 0.48, False, 0.50)
    paint_hill(left_mask, (203, 192, 255), (142, 128, 250), (90, 84, 224), 0.55, True, 0.72)

    # soft white highlight on the left cloud crest
    crest = np.exp(-(((xx - 0.335) / 0.165) ** 2 + ((yy - 0.575) / 0.050) ** 2))
    img += (crest * left_mask)[..., None] * np.array((52, 46, 76), np.float32) * 0.48

    # ---- round to RGBA and downsample to 384
    img = np.clip(img, 0, 255).astype(np.uint8)
    rgba = np.dstack([img, np.full((S, S), 255, np.uint8)])
    im = Image.fromarray(rgba, "RGBA")
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.235), fill=255)
    im.putalpha(mask)
    out = im.resize((384, 384), Image.LANCZOS)
    p = os.path.join(RES, "drawable", "ic_launcher.png")
    os.makedirs(os.path.dirname(p), exist_ok=True)
    out.save(p)
    print("wrote", p, 384, "x", 384)


def make_stat_icon():
    """Monochrome white crescent + sparkle for the status bar (alpha only)."""
    S = 384
    yy, xx = np.mgrid[0:S, 0:S].astype(np.float32) / float(S)
    a = np.zeros((S, S), np.float32)

    def circle(cx, cy, r, soft=0.006):
        dd = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2)
        return 1.0 - smoothstep(r - soft, r + soft, dd)

    moon = np.clip(circle(0.44, 0.50, 0.335) - circle(0.605, 0.405, 0.290), 0.0, 1.0)
    a = np.maximum(a, moon)
    # sparkle
    cx, cy, r = 0.715, 0.335, 0.135
    q = (np.abs(xx - cx) / r) ** 0.55 + (np.abs(yy - cy) / r) ** 0.55
    star = 1.0 - smoothstep(0.92, 1.08, q)
    a = np.maximum(a, star)
    rgba = np.zeros((S, S, 4), np.uint8)
    rgba[..., 0:3] = 255
    rgba[..., 3] = (np.clip(a, 0, 1) * 255).astype(np.uint8)
    out = Image.fromarray(rgba, "RGBA").resize((96, 96), Image.LANCZOS)
    p = os.path.join(RES, "drawable", "ic_stat.png")
    out.save(p)
    print("wrote", p, 96, "x", 96)


if __name__ == "__main__":
    make_icon()
    make_stat_icon()
    write_wav("rain.wav", gen_rain())
    write_wav("waves.wav", gen_waves())
    write_wav("fire.wav", gen_fire())
    write_wav("forest.wav", gen_forest())
    write_wav("noise.wav", gen_noise())
    write_wav("piano.wav", gen_piano())
