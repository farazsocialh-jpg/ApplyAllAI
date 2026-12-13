#!/usr/bin/env python3
"""Rasterise the ApplyAllAI launcher mark into every Android/Play PNG.

The geometry is shared with the adaptive-icon vectors in
``app/src/main/res/drawable/ic_launcher_foreground.xml``: a bold alabaster "A"
with a signal-lime upward launch arrow nested in its lower opening and a
signal-lime 4-point AI spark in the upper-right.

Design tokens
  background  Matte Carbon   #111113
  letterform  Alabaster      #F5F5F7
  accent      Signal Lime    #A3E635

Usage (Pillow is the only dependency; nothing is added to the Gradle build):
    python3 scripts/generate_icons.py
"""

from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app" / "src" / "main" / "res"

MATTE_CARBON = (0x11, 0x11, 0x13, 255)
ALABASTER = (0xF5, 0xF5, 0xF7, 255)
SIGNAL_LIME = (0xA3, 0xE6, 0x35, 255)

VIEWPORT = 108.0
SUPERSAMPLE = 8

# Bold geometric "A" (fill).
A_PATH = [(50.0, 26.0), (58.0, 26.0), (78.0, 80.0), (68.0, 80.0),
          (54.0, 41.0), (40.0, 80.0), (30.0, 80.0)]
# Upward launch arrow inside lower opening (fill).
ARROW_PATH = [(54.0, 56.0), (61.0, 67.0), (56.5, 67.0), (56.5, 78.0),
              (51.5, 78.0), (51.5, 67.0), (47.0, 67.0)]
# 4-point AI spark (quadratic beziers).
SPARK_SEGMENTS = [
    ((73.0, 25.0), (73.0, 33.0), (81.0, 33.0)),
    ((81.0, 33.0), (73.0, 33.0), (73.0, 41.0)),
    ((73.0, 41.0), (73.0, 33.0), (65.0, 33.0)),
    ((65.0, 33.0), (73.0, 33.0), (73.0, 25.0)),
]


def _quad(p0, ctrl, end, n=16):
    pts = []
    for i in range(n + 1):
        t = i / n
        x = (1 - t) ** 2 * p0[0] + 2 * (1 - t) * t * ctrl[0] + t ** 2 * end[0]
        y = (1 - t) ** 2 * p0[1] + 2 * (1 - t) * t * ctrl[1] + t ** 2 * end[1]
        pts.append((x, y))
    return pts


def _spark_points():
    pts = []
    for p0, ctrl, end in SPARK_SEGMENTS:
        seg = _quad(p0, ctrl, end, 16)
        if pts:
            seg = seg[1:]
        pts.extend(seg)
    return pts


SPARK_PATH = _spark_points()


def _scale(points, size: int):
    factor = size * SUPERSAMPLE / VIEWPORT
    return [(x * factor, y * factor) for x, y in points]


def _polygon(draw: ImageDraw.ImageDraw, points, size: int, color) -> None:
    draw.polygon(_scale(points, size), fill=color)


def _mark(draw: ImageDraw.ImageDraw, size: int) -> None:
    _polygon(draw, A_PATH, size, ALABASTER)
    _polygon(draw, ARROW_PATH, size, SIGNAL_LIME)
    _polygon(draw, SPARK_PATH, size, SIGNAL_LIME)


def render(size: int, round_icon: bool = False) -> Image.Image:
    """Anti-aliased icon: matte background plus the brand mark."""
    canvas = size * SUPERSAMPLE
    image = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    if round_icon:
        draw.ellipse((0, 0, canvas - 1, canvas - 1), fill=MATTE_CARBON)
    else:
        draw.rectangle((0, 0, canvas, canvas), fill=MATTE_CARBON)
    _mark(draw, size)
    return image.resize((size, size), Image.LANCZOS)


def main() -> None:
    densities = {
        "mdpi": 48,
        "hdpi": 72,
        "xhdpi": 96,
        "xxhdpi": 144,
        "xxxhdpi": 192,
    }
    for density, size in densities.items():
        target = RES / f"mipmap-{density}"
        target.mkdir(parents=True, exist_ok=True)
        render(size).save(target / "ic_launcher.png")
        render(size, round_icon=True).save(target / "ic_launcher_round.png")
        print(f"mipmap-{density}: {size}x{size}")

    playstore = ROOT / "app" / "src" / "main" / "ic_launcher-playstore.png"
    render(512).save(playstore)
    print("Play Store: 512x512 -> app/src/main/ic_launcher-playstore.png")


if __name__ == "__main__":
    main()
