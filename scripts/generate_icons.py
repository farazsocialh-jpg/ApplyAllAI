#!/usr/bin/env python3
"""Rasterise the ApplyAllAI launcher mark into every Android/Play PNG.

The geometry is shared with the adaptive-icon vectors in
``app/src/main/res/drawable/ic_launcher_foreground.xml`` so every surface shows
the same mark: a bold alabaster "A" with a signal-lime launch arrow nested in
its lower opening and a lime AI spark beside the apex. Coordinates below are in
the 108x108 adaptive viewport.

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

# "A": apex at top, two legs to the baseline.
A_LEGS = [(37.0, 78.0), (54.0, 30.0), (71.0, 78.0)]
A_LEGS_STROKE = 8.0
A_CROSSBAR = [(46.0, 62.0), (62.0, 62.0)]
A_CROSSBAR_STROKE = 6.5
# Launch arrow nested in the lower opening of the "A".
ARROW_STEM = [(54.0, 77.0), (54.0, 67.0)]
ARROW_HEAD = [(49.5, 72.0), (54.0, 67.0), (58.5, 72.0)]
ARROW_STROKE = 3.4
# Four-point AI spark in the upper-right negative space.
SPARK = [
    (80.0, 27.0), (81.8, 32.2), (87.0, 34.0), (81.8, 35.8),
    (80.0, 41.0), (78.2, 35.8), (73.0, 34.0), (78.2, 32.2),
]


def _scale(points, size: int):
    factor = size * SUPERSAMPLE / VIEWPORT
    return [(x * factor, y * factor) for x, y in points]


def _stroke(draw: ImageDraw.ImageDraw, points, width: float, size: int, color) -> None:
    scaled = _scale(points, size)
    w = max(1, round(width * size * SUPERSAMPLE / VIEWPORT))
    draw.line(scaled, fill=color, width=w, joint="curve")
    radius = w / 2.0
    for x, y in (scaled[0], scaled[-1]):
        draw.ellipse((x - radius, y - radius, x + radius, y + radius), fill=color)


def _mark(draw: ImageDraw.ImageDraw, size: int) -> None:
    _stroke(draw, A_LEGS, A_LEGS_STROKE, size, ALABASTER)
    _stroke(draw, A_CROSSBAR, A_CROSSBAR_STROKE, size, ALABASTER)
    _stroke(draw, ARROW_STEM, ARROW_STROKE, size, SIGNAL_LIME)
    _stroke(draw, ARROW_HEAD, ARROW_STROKE, size, SIGNAL_LIME)
    draw.polygon(_scale(SPARK, size), fill=SIGNAL_LIME)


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
