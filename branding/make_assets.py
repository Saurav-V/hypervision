#!/usr/bin/env python3
"""
Builds HyperVision's app artwork from hypervision-logo.svg:

  * the Android TV banner (logo + HYPER / VISION in Righteous, cream with an amber-then-coral
    drop shadow, on a retro poster background) at 640x360 and 960x540 (2x, for sharpness)
  * the adaptive launcher icon: foreground (logo) and background (navy + stars), at 2x for TVs
  * Google Play extras: 512x512 icon and 1280x720 TV banner

Amber sparkles are scattered at random (fixed seed, so reruns match) wherever the logo and
lettering aren't. Needs Inkscape, plus Python with fonttools and pillow:

    python3 -m venv .venv && .venv/bin/pip install fonttools pillow
    .venv/bin/python branding/make_assets.py
"""
from __future__ import annotations

import math
import random
import re
import subprocess
import tempfile
from pathlib import Path

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont
from PIL import Image, ImageFilter

HERE = Path(__file__).resolve().parent
RES = HERE.parent / "app/src/main/res"
OUT = HERE / "out"
INKSCAPE = "/Applications/Inkscape.app/Contents/MacOS/inkscape"

NAVY = "#0F1424"
CREAM = "#F2F0EA"
AMBER = "#FFC43D"
CORAL = "#FF6B4A"
OUTLINE = "#0A0E1A"
TURQUOISE = "#2FC4D0"
RAYS = "#16203C"          # sunburst, just lighter than the navy
DOTS = "#22305A"          # halftone dots
SHADOW_WEIGHT = 0.5       # how much the lettering's drop shadow counts when placing it

# The logo's drawing is centred on (250, 250) of its 500 x 500 frame; the tip of the
# satellite's trail is the farthest point, 220 units out.
LOGO_C = 250.0
LOGO_R = 220.0

SVG_HEAD = (
    '<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" '
    'xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape" '
    'xmlns:sodipodi="http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd" '
    'width="{w}" height="{h}" viewBox="0 0 {w} {h}">'
)


def logo_inner() -> str:
    src = (HERE / "hypervision-logo.svg").read_text()
    body = src.split("</sodipodi:namedview>", 1)[1]
    return body.rsplit("</svg>", 1)[0]


LOGO = logo_inner()


def logo_at(cx: float, cy: float, scale: float) -> str:
    """The logo with its centre at (cx, cy), scaled by `scale` (frame units -> px)."""
    size = 500 * scale
    x, y = cx - LOGO_C * scale, cy - LOGO_C * scale
    return (f'<svg x="{x:.2f}" y="{y:.2f}" width="{size:.2f}" height="{size:.2f}" '
            f'viewBox="0 0 500 500" overflow="visible">{LOGO}</svg>')


def text_path(text: str, font_file: Path, size: float):
    """Outline of `text` in the given font, with its baseline at y = 0. Returns (d, width)."""
    font = TTFont(font_file)
    gs = font.getGlyphSet()
    cmap = font.getBestCmap()
    upm = font["head"].unitsPerEm
    k = size / upm
    pen = SVGPathPen(gs)
    x = 0.0
    for ch in text:
        g = cmap[ord(ch)]
        gs[g].draw(TransformPen(pen, (k, 0, 0, -k, x, 0)))
        x += font["hmtx"][g][0] * k
    return pen.getCommands(), x


def sparkle(x: float, y: float, r: float) -> str:
    """A four-point sparkle, the same shape the guide uses."""
    i = r * 0.26
    pts = [(x, y - r), (x + i, y - i), (x + r, y), (x + i, y + i),
           (x, y + r), (x - i, y + i), (x - r, y), (x - i, y - i)]
    return "M" + "L".join(f"{a:.2f},{b:.2f}" for a, b in pts) + "Z"


def render(svg: str, png: Path, w: int, h: int, background: str | None = None):
    with tempfile.NamedTemporaryFile("w", suffix=".svg", delete=False) as f:
        f.write(svg)
        tmp = f.name
    args = [INKSCAPE, tmp, "--export-type=png", f"--export-filename={png}",
            f"--export-width={w}", f"--export-height={h}"]
    if background:
        args += [f"--export-background={background}", "--export-background-opacity=1"]
    subprocess.run(args, check=True, capture_output=True)
    Path(tmp).unlink()


def ink_box(w, h, part):
    """Pixel bounds (left, top, right, bottom) of what `part` actually draws on a w x h canvas."""
    probe = OUT / "_box.png"
    render(SVG_HEAD.format(w=w, h=h) + part + "</svg>", probe, w, h)
    box = Image.open(probe).getchannel("A").point(lambda a: 255 if a > 8 else 0).getbbox()
    probe.unlink()
    return box


def stars(w, h, mask_svg, count, r_range, seed, allowed=lambda x, y: True, clearance=6):
    """Random amber sparkles that keep clear of everything drawn in `mask_svg`."""
    probe = OUT / f"_mask_{seed}.png"
    render(mask_svg, probe, w, h)
    alpha = Image.open(probe).getchannel("A").point(lambda a: 255 if a > 8 else 0)
    alpha = alpha.filter(ImageFilter.MaxFilter(2 * int(clearance) + 1))
    probe.unlink()
    px = alpha.load()
    rnd = random.Random(seed)
    placed, tries = [], 0
    while len(placed) < count and tries < 20000:
        tries += 1
        # Mostly small stars, a few bigger ones.
        r = r_range[0] + (r_range[1] - r_range[0]) * rnd.random() ** 2.2
        x, y = rnd.uniform(r, w - r), rnd.uniform(r, h - r)
        if not allowed(x, y):
            continue
        if any(px[int(min(w - 1, max(0, x + dx))), int(min(h - 1, max(0, y + dy)))]
               for dx in (-r, 0, r) for dy in (-r, 0, r)):
            continue
        if any(math.hypot(x - a, y - b) < (r + c) * 2.2 for a, b, c in placed):
            continue
        placed.append((x, y, r))
    paths = []
    for x, y, r in placed:
        opacity = 0.55 + 0.45 * rnd.random()
        paths.append(f'<path d="{sparkle(x, y, r)}" fill="{AMBER}" fill-opacity="{opacity:.2f}"/>')
    return "".join(paths)


# ---- banner --------------------------------------------------------------------------

def banner_svg(w=1280, h=720, font: Path | None = None) -> str:
    s = w / 1280
    logo_scale = 1.24 * s
    logo_c = (340 * s, 368 * s)                     # keeps the trail ~100px from the edge
    # The name on two lines, HYPER over VISION, set as one block that fills the space
    # right of the logo. VISION is nudged right, like a stacked sign.
    font = font or HERE / "Righteous-Regular.ttf"
    d1, w1 = text_path("HYPER", font, 100)
    d2, w2 = text_path("VISION", font, 100)
    left, right = 648 * s, 1140 * s
    indent = 0.12                                   # VISION's offset, as a fraction of its size
    k = (right - left) / max(w1, w2 + indent * 100) # px per 100 font units
    size = 100 * k
    lead = 1.04 * size                              # baseline to baseline
    y1 = 360 * s - 0.09 * size                      # first baseline; block sits on the logo's centre line
    y2 = y1 + lead
    tilt = -5                                       # rising slightly, like a sign

    def sign(d, x, y, shadow=True):
        # Cream letters on a stepped two-colour shadow: amber just behind, coral behind that.
        step = lambda i: f"{9 * i * s / k:.2f} {10.5 * i * s / k:.2f}"
        return (f'<g transform="translate({x:.2f} {y:.2f}) scale({k:.4f})">'
                + (f'<path d="{d}" fill="{CORAL}" transform="translate({step(2)})"/>'
                   f'<path d="{d}" fill="{AMBER}" transform="translate({step(1)})"/>' if shadow else "")
                + f'<path d="{d}" fill="{CREAM}"/></g>')

    cx, cy = (left + right) / 2, (y1 + y2) / 2
    def lettering(shadow=True):
        return (f'<g transform="rotate({tilt} {cx:.2f} {cy:.2f})">'
                + sign(d1, left, y1, shadow)
                + sign(d2, right - w2 * k, y2, shadow)
                + '</g>')
    word = lettering()
    logo = logo_at(*logo_c, logo_scale)
    # Place the lettering by what it actually draws (tilt included): its right edge as far
    # from the right side as the logo is from the left, and its middle level with the
    # logo's middle. The shadow reads lighter than the cream letters, so it only counts
    # for SHADOW_WEIGHT of its extent (0 = cream letters only, 1 = shadow in full).
    lx0, ly0, _, ly1 = ink_box(w, h, logo)
    full = ink_box(w, h, word)
    face = ink_box(w, h, lettering(shadow=False))
    wx0, wy0, wx1, wy1 = (f + SHADOW_WEIGHT * (g - f) for f, g in zip(face, full))
    dx = (w - lx0) - wx1
    dy = (ly0 + ly1) / 2 - (wy0 + wy1) / 2
    word = f'<g transform="translate({dx:.2f} {dy:.2f})">{word}</g>'
    sky = stars(w, h, SVG_HEAD.format(w=w, h=h) + logo + word + "</svg>",
                count=34, r_range=(4 * s, 15 * s), seed=1958, clearance=10 * s)

    # Poster treatment: sunburst rays from behind the globe, a corner of halftone dots,
    # glows behind the globe and stars, and a vignette. (No print grain: it barely shows at
    # TV size, lightens the navy, and nearly doubles the PNGs' size.)
    gx, gy = logo_c
    rays = ""
    for i in range(18):
        a0 = i * 2 * math.pi / 18
        a1 = a0 + math.pi / 18
        R = 1500 * s
        rays += (f'<path d="M{gx:.1f},{gy:.1f} L{gx + R * math.cos(a0):.1f},{gy + R * math.sin(a0):.1f} '
                 f'L{gx + R * math.cos(a1):.1f},{gy + R * math.sin(a1):.1f}Z"/>')
    defs = f"""<defs>
<filter id="starGlow" x="-100%" y="-100%" width="300%" height="300%"><feGaussianBlur stdDeviation="{4 * s:.2f}"/></filter>
<filter id="globeGlow" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="{22 * s:.2f}"/></filter>
<radialGradient id="raysFade" cx="{gx:.1f}" cy="{gy:.1f}" r="{760 * s:.1f}" gradientUnits="userSpaceOnUse">
  <stop offset="0" stop-color="#fff" stop-opacity="0.9"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient>
<mask id="raysMask"><rect width="{w}" height="{h}" fill="url(#raysFade)"/></mask>
<pattern id="dots" width="{9 * s:.2f}" height="{9 * s:.2f}" patternUnits="userSpaceOnUse" patternTransform="rotate(30)">
  <circle cx="{4.5 * s:.2f}" cy="{4.5 * s:.2f}" r="{1.6 * s:.2f}" fill="{DOTS}"/></pattern>
<radialGradient id="dotsFade" cx="{1180 * s:.1f}" cy="{80 * s:.1f}" r="{560 * s:.1f}" gradientUnits="userSpaceOnUse">
  <stop offset="0" stop-color="#fff"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient>
<mask id="dotsMask"><rect width="{w}" height="{h}" fill="url(#dotsFade)"/></mask>
<radialGradient id="vignette" cx="{w / 2}" cy="{h / 2}" r="{820 * s:.1f}" gradientUnits="userSpaceOnUse">
  <stop offset="0.55" stop-color="#000" stop-opacity="0"/><stop offset="1" stop-color="#000" stop-opacity="0.45"/></radialGradient>
</defs>"""
    return (SVG_HEAD.format(w=w, h=h) + defs
            + f'<rect width="{w}" height="{h}" fill="{NAVY}"/>'
            + f'<g fill="{RAYS}" mask="url(#raysMask)">{rays}</g>'
            + f'<rect width="{w}" height="{h}" fill="url(#dots)" mask="url(#dotsMask)"/>'
            + f'<g filter="url(#starGlow)" opacity="0.9">{sky}</g>' + sky
            + f'<circle cx="{gx:.1f}" cy="{gy:.1f}" r="{205 * s:.1f}" fill="{TURQUOISE}" opacity="0.35" filter="url(#globeGlow)"/>'
            + logo + word
            + f'<rect width="{w}" height="{h}" fill="url(#vignette)"/>'
            + "</svg>")


# ---- launcher icon (adaptive: 108dp canvas, 66dp safe circle, 72dp visible) ----------

ICON = 432          # 108dp at xxxhdpi; other densities are scaled from this


def icon_fg_svg() -> str:
    scale = 132 / LOGO_R                          # farthest point lands on the 66dp safe circle
    return SVG_HEAD.format(w=ICON, h=ICON) + logo_at(ICON / 2, ICON / 2, scale) + "</svg>"


def icon_bg_svg() -> str:
    c = ICON / 2
    # Keep stars inside a circle within the 72dp visible area, so every launcher mask
    # (circle, squircle, rounded square) shows them whole.
    inside = 144 - 14
    sky = stars(ICON, ICON, icon_fg_svg(), count=12, r_range=(5, 12), seed=1962,
                allowed=lambda x, y: math.hypot(x - c, y - c) < inside,
                clearance=8)
    return (SVG_HEAD.format(w=ICON, h=ICON) + f'<rect width="{ICON}" height="{ICON}" fill="{NAVY}"/>'
            + sky + "</svg>")


def play_icon_svg(n=512) -> str:
    # Play shows the whole square (rounded corners only), so the logo can be larger.
    art = logo_at(n / 2, n / 2, (n * 0.43) / LOGO_R)
    sky = stars(n, n, SVG_HEAD.format(w=n, h=n) + art + "</svg>", count=16,
                r_range=(5, 14), seed=1964, clearance=8,
                allowed=lambda x, y: 20 < x < n - 20 and 20 < y < n - 20)
    return (SVG_HEAD.format(w=n, h=n) + f'<rect width="{n}" height="{n}" fill="{NAVY}"/>'
            + sky + art + "</svg>")


def main():
    OUT.mkdir(exist_ok=True)

    banner = banner_svg()
    (OUT / "banner.svg").write_text(banner)
    render(banner, OUT / "play-tv-banner-1280x720.png", 1280, 720)
    # Twice the nominal 160x90dp size per density: Google TV picks the xhdpi file on a
    # 1080p-UI device (the Streamer included), then enlarges the card when it's focused and
    # again when the TV upscales to 4K. A 320x180 banner turns soft; the extra pixels keep
    # it sharp, and the launcher scales it to the card either way. No xxxhdpi copy: the
    # 960x540 one already covers 4K-UI TVs, and big PNGs add weight.
    for folder, (bw, bh) in {"drawable-xhdpi": (640, 360), "drawable-xxhdpi": (960, 540)}.items():
        (RES / folder).mkdir(exist_ok=True)
        render(banner, RES / folder / "banner.png", bw, bh)

    fg, bg = icon_fg_svg(), icon_bg_svg()
    (OUT / "icon-foreground.svg").write_text(fg)
    (OUT / "icon-background.svg").write_text(bg)
    # Twice the nominal 108dp per density, for the same reason as the banner: Google TV
    # shows the round icon large and the 4K upscale softens it. TVs are xhdpi or above,
    # so there are no mdpi/hdpi copies.
    for folder, px in {"mipmap-xhdpi": 432, "mipmap-xxhdpi": 648, "mipmap-xxxhdpi": 864}.items():
        (RES / folder).mkdir(exist_ok=True)
        render(fg, RES / folder / "ic_launcher_foreground.png", px, px)
        render(bg, RES / folder / "ic_launcher_background.png", px, px)

    play = play_icon_svg()
    (OUT / "play-icon.svg").write_text(play)
    render(play, OUT / "play-icon-512.png", 512, 512)
    print("done")


if __name__ == "__main__":
    main()
