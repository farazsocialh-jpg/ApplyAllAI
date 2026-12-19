#!/usr/bin/env python3
"""Rasterise the ApplyAllAI Sky Blue Paper Plane mark into every Android/Play PNG.

The geometry matches the adaptive-icon vectors in
``app/src/main/res/drawable/ic_launcher_foreground.xml``: a white
crossbar-free "A", a 4-facet sky blue paper plane and a 4-point AI spark.

Design tokens
  background  GitHub Dimmed  #0D1117
  letterform  White          #FFFFFF
  plane light Sky Blue       #58A6FF
  plane mid   Blue           #388BFD
  plane deep  Deep Blue      #1F6FEB

Usage (Pillow is the only dependency; nothing is added to the Gradle build):
    python3 scripts/generate_icons.py
"""

from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app" / "src" / "main" / "res"
STORE = ROOT / "store"

BACKGROUND = (0x0D, 0x11, 0x17, 255)
WHITE = (0xFF, 0xFF, 0xFF, 255)
SKY_LIGHT = (0x58, 0xA6, 0xFF, 255)
SKY_MID = (0x38, 0x8B, 0xFD, 255)
SKY_DEEP = (0x1F, 0x6F, 0xEB, 255)

VIEWPORT = 108.0
SUPERSAMPLE = 4

A_PATH = [(49.0, 28.0), (59.0, 28.0), (83.0, 78.0), (71.0, 78.0),
          (54.0, 42.0), (37.0, 78.0), (25.0, 78.0)]
PLANE_LEFT = [(54.0, 52.0), (42.0, 76.0), (51.0, 73.0)]
PLANE_RIGHT = [(54.0, 52.0), (66.0, 76.0), (57.0, 73.0)]
PLANE_INNER_LEFT = [(54.0, 52.0), (51.0, 73.0), (54.0, 79.0)]
PLANE_INNER_RIGHT = [(54.0, 52.0), (54.0, 79.0), (57.0, 73.0)]
PLANE_SILHOUETTE = [(54.0, 52.0), (66.0, 76.0), (57.0, 73.0),
                    (54.0, 79.0), (51.0, 73.0), (42.0, 76.0)]

SPARK_SEGMENTS = [
    ((76.0, 28.0), (76.0, 36.0), (84.0, 36.0)),
    ((84.0, 36.0), (76.0, 36.0), (76.0, 44.0)),
    ((76.0, 44.0), (76.0, 36.0), (68.0, 36.0)),
    ((68.0, 36.0), (76.0, 36.0), (76.0, 28.0)),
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
    _polygon(draw, A_PATH, size, WHITE)
    _polygon(draw, PLANE_LEFT, size, SKY_LIGHT)
    _polygon(draw, PLANE_RIGHT, size, SKY_LIGHT)
    _polygon(draw, PLANE_INNER_LEFT, size, SKY_MID)
    _polygon(draw, PLANE_INNER_RIGHT, size, SKY_DEEP)
    _polygon(draw, SPARK_PATH, size, SKY_LIGHT)


def render(size: int, round_icon: bool = False) -> Image.Image:
    """Anti-aliased icon: dark background plus the paper-plane mark."""
    canvas = size * SUPERSAMPLE
    image = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    if round_icon:
        draw.ellipse((0, 0, canvas - 1, canvas - 1), fill=BACKGROUND)
    else:
        draw.rectangle((0, 0, canvas, canvas), fill=BACKGROUND)
    _mark(draw, size)
    return image.resize((size, size), Image.LANCZOS)


def render_feature_graphic(width: int = 1024, height: int = 500) -> Image.Image:
    """Play Store feature graphic: brand mark left, wordmark right."""
    scale = 4
    canvas = Image.new("RGBA", (width * scale, height * scale), BACKGROUND)
    draw = ImageDraw.Draw(canvas)
    mark_size = 340 * scale
    mark = render(340, round_icon=False).resize((mark_size, mark_size), Image.LANCZOS)
    canvas.alpha_composite(mark, (70 * scale, (height - 340) // 2 * scale))
    try:
        font = ImageFont.load_default(size=92 * scale)
    except TypeError:
        font = ImageFont.load_default()
    draw.text((460 * scale, 170 * scale), "ApplyAllAI", fill=WHITE, font=font)
    try:
        small = ImageFont.load_default(size=38 * scale)
    except TypeError:
        small = ImageFont.load_default()
    draw.text((464 * scale, 290 * scale), "Your job radar", fill=SKY_LIGHT, font=small)
    return canvas.resize((width, height), Image.LANCZOS).convert("RGB")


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
        render(size).convert("RGB").save(target / "ic_launcher.png")
        render(size, round_icon=True).save(target / "ic_launcher_round.png")
        print(f"mipmap-{density}: {size}x{size}")

    playstore = ROOT / "app" / "src" / "main" / "ic_launcher-playstore.png"
    render(512).convert("RGB").save(playstore)
    print("Play Store icon: 512x512 -> app/src/main/ic_launcher-playstore.png")

    STORE.mkdir(parents=True, exist_ok=True)
    render(512).convert("RGB").save(STORE / "playstore-icon-512.png")
    print("Play Store icon: 512x512 -> store/playstore-icon-512.png")

    render_feature_graphic(1024, 500).save(STORE / "feature-graphic-1024x500.png")
    print("Feature graphic: 1024x500 -> store/feature-graphic-1024x500.png")


if __name__ == "__main__":
    main()
