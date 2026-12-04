#!/usr/bin/env python3
"""Render 星选 TV's launcher icon + Android TV banner from tools/brand/*.svg, and convert the editorial hero art.

The artwork follows the tvOS App Store look the app's pages use: a top-lit systemBlue gradient with one white,
lifted glyph — a shopping bag (the store) carrying a faceted star (星选) — plus the 星选 TV wordmark (Geist for "TV") on the banner.
tools/brand/gen_svg.py writes the SVGs (python3 tools/brand/gen_svg.py tools/brand app/src/main/res/font/geist.ttf).
SVGs are rendered with macOS Quick Look (`qlmanage`), which always
outputs a square image: banner.svg therefore draws its 640x360 banner in the top part of a 640x640 canvas.
Usage:  python3 tools/make_brand.py [hero.png]
"""
import os, subprocess, sys, tempfile
from PIL import Image, ImageDraw

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
RES = os.path.join(ROOT, "app", "src", "main", "res")
BRAND = os.path.join(ROOT, "tools", "brand")
RENDER = 1280


def render(svg):
    out = tempfile.mkdtemp()
    subprocess.run(["qlmanage", "-t", "-s", str(RENDER), "-o", out, svg], check=True, capture_output=True)
    return Image.open(os.path.join(out, os.path.basename(svg) + ".png")).convert("RGBA")


def icon_master():
    im = render(os.path.join(BRAND, "icon.svg"))
    # Quick Look paints a white page behind the SVG: cut the corners back out along the icon's rounded square
    # (x/y 3..105, rx 24 in the 108-unit viewBox).
    k = im.width / 108
    mask = Image.new("L", im.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((3 * k, 3 * k, 105 * k - 1, 105 * k - 1), 24 * k, fill=255)
    im.putalpha(mask)
    return im


def banner_master():
    im = render(os.path.join(BRAND, "banner.svg"))
    return im.crop((0, 0, im.width, im.width * 360 // 640)).convert("RGB")


def main():
    icon = icon_master()
    for folder, px in (("mipmap-mdpi", 48), ("mipmap-hdpi", 72), ("mipmap-xhdpi", 96), ("mipmap-xxhdpi", 144), ("mipmap-xxxhdpi", 192)):
        os.makedirs(os.path.join(RES, folder), exist_ok=True)
        icon.resize((px, px), Image.LANCZOS).save(os.path.join(RES, folder, "ic_launcher.png"))
    os.makedirs(os.path.join(RES, "drawable-xhdpi"), exist_ok=True)
    banner_master().resize((640, 360), Image.LANCZOS).save(os.path.join(RES, "drawable-xhdpi", "banner.png"))
    if len(sys.argv) > 1:  # hero art rendered from the design canvas (qlmanage PNG of the SVG)
        src = Image.open(sys.argv[1]).convert("RGB")
        w = src.width
        hero = src.crop((0, 0, w, int(w * 1000 / 1920))).resize((1920, 1000), Image.LANCZOS)
        os.makedirs(os.path.join(ROOT, "app", "src", "main", "assets", "hero"), exist_ok=True)
        hero.save(os.path.join(ROOT, "app", "src", "main", "assets", "hero", "moonlight.jpg"), quality=86)
    print("ok")


main()
