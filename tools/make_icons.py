#!/usr/bin/env python3
"""Zeichnet das App-Symbol (Bordeaux, weißer Notizzettel mit Zeilen und Stift) für Android und Mac."""
import os
from PIL import Image, ImageDraw

here = os.path.dirname(os.path.abspath(__file__))
root = os.path.join(here, "..")
S = 1024
BD, BD2, AC = (0x5E, 0x1A, 0x2B), (0x4A, 0x12, 0x20), (0xC9, 0x56, 0x6E)


def draw(size, rounded=True):
    k = 4
    s = size * k
    im = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    u = s / S
    m = 100 * u if rounded else 0
    r = 210 * u
    d.rounded_rectangle([m, m, s - m, s - m], radius=r, fill=BD2)
    d.rounded_rectangle([m, m, s - m, s - m - 26 * u], radius=r, fill=BD)
    # Zettel
    d.rounded_rectangle([290 * u, 230 * u, 734 * u, 800 * u], radius=48 * u, fill="white")
    # Zeilen
    for i, (y, ln) in enumerate([(340, 300), (430, 330), (520, 260), (610, 300)]):
        d.rounded_rectangle([360 * u, y * u, (360 + ln) * u, y * u + 34 * u], radius=17 * u,
                            fill=AC if i == 0 else (0x5E, 0x1A, 0x2B, 70))
    # Häkchen-Kästchen unten
    d.rounded_rectangle([360 * u, 690 * u, 412 * u, 742 * u], radius=10 * u, outline=BD, width=int(10 * u))
    d.line([(372 * u, 716 * u), (384 * u, 730 * u), (404 * u, 700 * u)], fill=BD, width=int(10 * u))
    d.rounded_rectangle([440 * u, 699 * u, 640 * u, 733 * u], radius=17 * u, fill=(0x5E, 0x1A, 0x2B, 70))
    return im.resize((size, size), Image.LANCZOS)


if __name__ == "__main__":
    for name, px in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
        p = os.path.join(root, "android", "res", "drawable-" + name)
        os.makedirs(p, exist_ok=True)
        draw(px).save(os.path.join(p, "ic_launcher.png"))
    big = draw(1024)
    big.save(os.path.join(root, "mac", "AppIcon.icns"),
             sizes=[(16, 16), (32, 32), (64, 64), (128, 128), (256, 256), (512, 512), (1024, 1024)])
    big.save(os.path.join(here, "icon-preview.png"))
    print("Symbole geschrieben")
