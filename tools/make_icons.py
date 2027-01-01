#!/usr/bin/env python3
"""Regenerate Hermes launcher PNGs from the single H + refresh-arc geometry."""
import math
from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent / "app/src/main/res"
GOLD = (0xD4, 0xAF, 0x37, 255)
NAVY = (0x0B, 0x12, 0x20, 255)
WHITE = (255, 255, 255, 255)
SS = 4  # supersample

def glyph_polygons():
    polys = []
    # stems
    polys.append([(33, 24), (41, 24), (41, 84), (33, 84)])
    polys.append([(67, 24), (75, 24), (75, 84), (67, 84)])
    # refresh arc band: outer 200..340 deg, inner back 340..200
    pts = []
    for deg in range(200, 341, 2):
        a = math.radians(deg)
        pts.append((54 + 24 * math.cos(a), 62 + 24 * math.sin(a)))
    for deg in range(340, 199, -2):
        a = math.radians(deg)
        pts.append((54 + 16 * math.cos(a), 62 + 16 * math.sin(a)))
    polys.append(pts)
    # arrowhead
    polys.append([(72, 50), (86, 60), (73, 65)])
    return polys

def draw_glyph(img, scale, color, offset=0.0):
    d = ImageDraw.Draw(img)
    for poly in glyph_polygons():
        pts = [((x + offset) * scale, (y + offset) * scale) for x, y in poly]
        d.polygon(pts, fill=color)

def render(size_px, foreground):
    S = size_px * SS
    scale = S / 108.0
    if foreground:
        img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        draw_glyph(img, scale, GOLD if foreground == "color" else WHITE)
    else:
        img = Image.new("RGBA", (S, S), NAVY)
        draw_glyph(img, scale, GOLD)
    return img.resize((size_px, size_px), Image.LANCZOS)

def legacy_icon(size_px):
    S = size_px * SS
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill=NAVY)
    scale = S / 108.0
    draw_glyph(img, scale, GOLD)
    return img.resize((size_px, size_px), Image.LANCZOS)

def save(img, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    img.save(path)

DPI = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
for name, mult in DPI.items():
    layer_px = int(108 * mult)
    save(render(layer_px, "color"), ROOT / f"drawable-{name}/ic_launcher_foreground.png")
    save(render(layer_px, "mono"), ROOT / f"drawable-{name}/ic_launcher_monochrome.png")
    bg = Image.new("RGBA", (layer_px, layer_px), NAVY)
    save(bg, ROOT / f"drawable-{name}/ic_launcher_background.png")
    save(legacy_icon(int(48 * mult)), ROOT / f"mipmap-{name}/ic_launcher.png")
    save(legacy_icon(int(48 * mult)), ROOT / f"mipmap-{name}/ic_launcher_round.png")

# Preview sheet for review (48dp and 108dp at 4x)
prev = Image.new("RGBA", (1600, 640), (20, 24, 34, 255))
big = render(432, "color")
bg = Image.new("RGBA", (432, 432), NAVY); bg.alpha_composite(big)
prev.paste(bg, (40, 100))
for i, d in enumerate([192, 96, 48]):
    ic = legacy_icon(d)
    prev.alpha_composite(ic, (540 + i * 220, 220 + (192 - d) // 2))
mono = render(432, "mono")
prev.alpha_composite(mono, (1100, 100))
save(prev, ROOT.parents[3] / "docs/icon-preview.png")
print("icons regenerated")
