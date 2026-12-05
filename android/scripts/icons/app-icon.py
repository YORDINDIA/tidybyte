"""Builds the Android adaptive launcher icon from the iOS app icon.

Run from android/: python3 -I scripts/icons/app-icon.py
The iOS art goes in the background layer at the size that keeps every card inside the 66 dp safe zone of the
108 dp canvas. The iOS background is a vertical linear gradient, so it is extended to fill the larger canvas.
The tinted iOS variant becomes the themed (monochrome) layer: its luminance is the alpha.
"""
from pathlib import Path

from PIL import Image

IOS = Path("../ios/Tidybyte/Resources/Assets.xcassets/AppIcon.appiconset")
OUT = Path("app/src/main/res/mipmap-xxxhdpi")
CANVAS = 1506  # 920 px card extent / (66 / 108)
SIDE = 432  # 108 dp at xxxhdpi
TOP, BOTTOM = (236, 239, 243), (220, 226, 233)

art = Image.open(IOS / "icon_1024.png").convert("RGB")
offset = (CANVAS - art.width) // 2


def row(y: int) -> tuple:
    t = (y - offset) / (art.height - 1)
    return tuple(round(a + (b - a) * t) for a, b in zip(TOP, BOTTOM))


background = Image.new("RGB", (CANVAS, CANVAS))
for y in range(CANVAS):
    background.paste(row(y), (0, y, CANVAS, y + 1))
background.paste(art, (offset, offset))

tinted = Image.open(IOS / "icon_1024_tinted.png").convert("L")
mono_alpha = Image.new("L", (CANVAS, CANVAS), 0)
mono_alpha.paste(tinted, (offset, offset))
mono = Image.new("RGBA", (CANVAS, CANVAS), (255, 255, 255, 0))
mono.putalpha(mono_alpha)

OUT.mkdir(parents=True, exist_ok=True)
background.resize((SIDE, SIDE), Image.LANCZOS).save(OUT / "ic_launcher_background.png", optimize=True)
mono.resize((SIDE, SIDE), Image.LANCZOS).save(OUT / "ic_launcher_monochrome.png", optimize=True)

# Seam check: the pasted art's border must match the extended gradient.
edge = max(abs(a - b) for x in range(0, art.width, 8) for y in (0, art.height - 1)
           for a, b in zip(art.getpixel((x, y)), row(y + offset)))
assert edge <= 2, f"seam {edge}"
print("ok", OUT)
