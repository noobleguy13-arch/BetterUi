# Copyright 2026, BetterUi contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""python3 pack.py light.npz ../../apps/island/src/main/res/raw/pour.bin   (read by PourSheet.kt)"""
import struct, sys
import numpy as np
import motion as m

d = np.load(sys.argv[1])
F = m.frames()
n = m.FRAMES
shade, sheen, dark = (np.float32(d[k]) / by for k, by in (("shade", 100), ("sheen", 255), ("dark", 255)))
lh, lw = shade.shape[1:]
sh, sw = dark.shape[1:]


def smooth(a):
    """A light 3 x 3 blur against grain, edges kept."""
    for ax in (1, 2):
        p = np.pad(a, [(1, 1) if i == ax else (0, 0) for i in range(3)], mode="edge")
        lo, mid, hi = (np.take(p, range(k, k + a.shape[ax]), ax) for k in range(3))
        a = 0.25 * lo + 0.5 * mid + 0.25 * hi
    return a


light = np.zeros((n, lh, lw, 2), np.uint8)
rows = np.interp(np.linspace(0, 1, lh), m.V, np.linspace(0, lh - 1, m.ROWS))
for i in range(n):
    # The first frames lie over the real app: untouched, then the light comes up as it turns liquid.
    k = float(m.seg(i / (n - 1), 0.0, 0.3))
    s = 1 - k * (1 - np.clip(shade[i] / 1.15, 0, 1) ** 0.75)
    g = k * 0.6 * np.clip(sheen[i], 0, 1) ** 1.6   # less of the grey rim, all of the highlights
    a = 1 - s * (1 - g)
    at = lambda x: np.stack([np.interp(rows, np.arange(lh), x[:, c]) for c in range(lw)], 1)
    light[i, ..., 0] = np.round(255 * np.minimum(at(g), at(a)))
    light[i, ..., 1] = np.round(255 * at(a))
dark = np.uint8(np.round(255 * np.clip(smooth(smooth(dark)) - 0.02, 0, 1)))
with open(sys.argv[2], "wb") as f:
    f.write(struct.pack(">4sBBBHHHH", b"PR01", m.COLS, m.ROWS, n, lw, lh, sw, sh))
    f.write(np.asarray(m.V, ">f4").tobytes())
    f.write(np.round(F[..., :2] * 8).astype(">i2").tobytes())
    f.write(light[..., 0].tobytes())
    f.write(light[..., 1].tobytes())
    f.write(dark.tobytes())
