#!/usr/bin/env python3
"""Paints the wallpapers in launcher/assets/wallpapers: soft light on true black. Needs numpy and Pillow."""
import os
import numpy as np
from PIL import Image

W, H = 1920, 1080
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../launcher/assets/wallpapers")
y, x = np.mgrid[0:H, 0:W].astype(np.float32)
x, y = (x - W / 2) / H, (y - H / 2) / H
glow = lambda d, r: np.exp(-(d / r) ** 2)
step = lambda d, w: 1 / (1 + np.exp(-np.clip(d / w, -30, 30)))


def ribbons():
    """Folded silk: each fold has one sharp edge and one that melts away."""
    v = np.zeros_like(x)
    for at, tilt, wide, bright in ((-.55, .9, .30, .5), (-.05, .75, .20, .34), (.42, .85, .42, .8), (.85, .7, .2, .4)):
        d = (x - at) * np.cos(tilt) - y * np.sin(tilt) + .05 * np.sin(3 * y + at * 9)
        v += bright * step(d, .004) * np.exp(-np.maximum(d, 0) / wide * 2.6) * glow(y - .25 * np.sin(at * 5), .55)
    return v


def horizon():
    """A planet's edge with light just behind it."""
    r = np.hypot(x - .1, y - 1.75) - 1.5
    return step(r, .0025) * (.95 * np.exp(-np.maximum(r, 0) / .035) + .33 * np.exp(-np.maximum(r, 0) / .2)) * glow(x - .25, .75)


def rings():
    """Ripples of light, wide apart, fading outward."""
    r = np.hypot(x + .62, y - .45)
    p = r * 2.9 % 1
    return .85 * p ** 5 * step(.985 - p, .006) * glow(r - .6, .55) * step(r - .4, .02)


def bloom():
    """Two soft lights crossing."""
    a = glow(np.hypot((x - .5) * .8 + y * .5, (y + .1) * 1.8 - x * .5), .42)
    b = glow(np.hypot((x + .55) * .9 - y * .4, (y - .25) * 2 + x * .3), .36)
    return .62 * a * step(y + .35 * x - .02, .03) + .4 * b * step(.12 - y + .2 * x, .05)


os.makedirs(OUT, exist_ok=True)
rng = np.random.default_rng(27)
for i, art in enumerate((ribbons, horizon, rings, bloom), 1):
    v = np.clip(art(), 0, 1) ** 1.15
    v = np.clip(v - .012, 0, 1)                                      # black stays off on an OLED
    v += (rng.random(v.shape) - .5) / 255 * 2.4 * (v > 0)            # keeps the fades from banding
    rgb = np.stack([v * .97, v * .98, v], -1)
    Image.fromarray((np.clip(rgb, 0, 1) * 255 + .5).astype(np.uint8)).save(f"{OUT}/{i}-{art.__name__}.jpg", quality=92, optimize=True)
