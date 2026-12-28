# Copyright 2026, BetterUi contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The way an app flows into the island, as a sheet of (COLS x ROWS) points per frame.

Units are pixels of a 1080 x 2340 screen with the pill at (540, 80); z points at the viewer.
"""
import numpy as np

COLS, ROWS = 21, 57
FRAMES = 31          # keys over the whole way in; the app fills in between
W, H = 1080.0, 2340.0
PX, PY = 540.0, 80.0


def seg(x, a, b):
    t = np.clip((x - a) / (b - a), 0.0, 1.0)
    return t * t * (3 - 2 * t)


def lerp(a, b, t):
    return a + (b - a) * t


# Closer together at the lower end, which gets round.
V = 1 - (1 - np.linspace(0, 1, ROWS)) ** 1.5


def sheet(s):
    """Points at time s (0..1): array ROWS x COLS x 3."""
    v, u = np.meshgrid(V, np.linspace(0, 1, COLS), indexing="ij")
    c = 2 * u - 1
    liquid = seg(s, 0.02, 0.50)                      # from a flat card to a drop
    gone = 1.04 * np.clip((s - 0.10) / 0.90, 0, 1) ** 1.9   # how much of it is in the pill
    length = lerp(0.86 * H * 0.955, 1000.0, seg(s, 0.0, 0.85))
    top = lerp(0.085 * H, PY, seg(s, -0.12, 0.34))
    left = max(1.0 - gone, 0.0) * length            # what still hangs out
    l = (v - gone) * length
    body = lerp(0.86 * W, 470.0, seg(s, 0.0, 0.80)) * min(1.0, 0.25 + left / 520.0)
    mouth = lerp(210.0, 110.0, seg(s, 0.4, 1.0))
    neck = max(60.0, min(820.0, left * 0.92))
    pulled = lerp(mouth, body, seg(l, -30.0, neck) ** 0.85)
    width = lerp(body, pulled, liquid)
    # Lumps travel up the neck as it swallows.
    width = width * (1 + 0.07 * liquid * np.sin(l / 105.0 + s * 26.0) * seg(l, 0, 200) * (1 - seg(l, 0.5 * neck, neck)))
    # The lower end rounds up into a drop.
    r = lerp(20.0, body * 0.62, seg(s, 0.05, 0.6))
    d = np.clip((1.0 - v) * length / max(min(r, max(left, 1.0)), 1.0), 0, 1)
    end = np.sqrt(np.clip(1 - (1 - d) ** 2, 0, 1))
    end = lerp(np.ones_like(end), end, seg(s, 0.05, 0.4))
    x = PX + c * width * 0.5 * end
    # The middle is pulled in first, the sides trail.
    bow = 95.0 * liquid * np.exp(-np.clip(l, 0, None) / 360.0) * seg(l, -20, 60) * end ** 2 * min(1.0, left / 500.0)
    y = top + np.clip(l, 0, None) + bow * c ** 2
    inside = seg(-l, 0.0, 60.0)
    x = lerp(x, PX + c * mouth * 0.35, inside)
    y = lerp(y, PY, inside)
    fat = np.sqrt(np.clip(1 - np.abs(c) ** 2.6, 0, 1)) * np.sqrt(np.clip(end, 0, 1))
    z = 12.0 + lerp(6.0, 0.30, liquid) * lerp(1.0, width, liquid) * fat * (1 - inside)
    return np.stack([x, y, z], -1)


def frames():
    return np.stack([sheet(i / (FRAMES - 1)) for i in range(FRAMES)])
