"""Builds docs/screenshots/hero.png: five 1080x2400 screenshots side by side in simple phone frames.

    python tools/hero/compose.py home.png page.png menu.png settings.png tabs.png

Any argument can be "keep:N" to reuse phone N (0-4) from the current hero.png unchanged.
Take the screenshots in Ark's OLED black theme with Ark pink, demo-mode status bar at 12:00.
"""
import sys
from PIL import Image, ImageDraw

OUT = "docs/screenshots/hero.png"
W, H = 2400, 1056
X0, PITCH, Y0 = 42, 468, 42            # first phone's outer corner, distance between phones
BORDER, OUTER_R, INNER_R = 6, 48, 42    # frame width and corner radii
SCREEN = (432, 960)                     # 1080x2400 at 0.4
FRAME = (40, 44, 52)


def rounded_mask(size, r):
    m = Image.new("L", size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), r, fill=255)
    return m


def phone(shot):
    ow, oh = SCREEN[0] + 2 * BORDER, SCREEN[1] + 2 * BORDER
    p = Image.new("RGBA", (ow, oh), (0, 0, 0, 0))
    ImageDraw.Draw(p).rounded_rectangle((0, 0, ow - 1, oh - 1), OUTER_R, fill=FRAME + (255,))
    s = Image.open(shot).convert("RGB").resize(SCREEN, Image.LANCZOS)
    p.paste(s, (BORDER, BORDER), rounded_mask(SCREEN, INNER_R))
    return p


def main(args):
    old = Image.open(OUT).convert("RGB")
    out = Image.new("RGB", (W, H), (0, 0, 0))
    ow, oh = SCREEN[0] + 2 * BORDER, SCREEN[1] + 2 * BORDER
    for i, a in enumerate(args):
        x = X0 + i * PITCH
        if a.startswith("keep:"):
            n = int(a[5:]); sx = X0 + n * PITCH
            out.paste(old.crop((sx - 4, 0, sx + ow + 4, H)), (x - 4, 0))
        else:
            out.paste(phone(a), (x, Y0), phone(a))
    out.save(OUT, optimize=True)
    print("wrote", OUT)


if __name__ == "__main__":
    if len(sys.argv) != 6:
        sys.exit(__doc__)
    main(sys.argv[1:])
