#!/usr/bin/env python3
# 程序化生成「流光」应用图标：白底 + 彩虹渐变光环 + 柔和外发光。
# 仓库不携带二进制图片；首次构建时由 build.sh 调用本脚本生成各密度 mipmap。
import os
import math
from PIL import Image, ImageDraw, ImageFilter

PAL = [(0x3D, 0x9B, 0xFF), (0x7B, 0x61, 0xFF), (0xFF, 0x4F, 0xC8),
       (0xFF, 0x6F, 0x8E), (0xFF, 0x9A, 0x7B), (0x2E, 0xE6, 0xD6)]


def pal_at(t):
    t = t % 1.0
    pos = t * len(PAL)
    i0 = int(pos) % len(PAL)
    i1 = (i0 + 1) % len(PAL)
    f = pos - math.floor(pos)
    s = 0.5 - 0.5 * math.cos(math.pi * f)
    return tuple(round(PAL[i0][k] + (PAL[i1][k] - PAL[i0][k]) * s) for k in range(3))


def make(size=1024):
    im = Image.new('RGB', (size, size), (255, 255, 255))
    ring = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(ring)
    cx = cy = size / 2
    r = size * 0.315
    w = size * 0.052
    steps = 720
    for i in range(steps):
        a0 = i * 360 / steps - 90
        a1 = (i + 1) * 360 / steps - 90 + 0.6
        col = pal_at(i / steps)
        d.arc([cx - r, cy - r, cx + r, cy + r], a0, a1, fill=col + (255,), width=int(w))
    glow = ring.filter(ImageFilter.GaussianBlur(size * 0.035))
    im.paste(glow, (0, 0), glow)
    im.paste(ring, (0, 0), ring)
    return im


if __name__ == '__main__':
    root = os.path.join(os.path.dirname(__file__), '..')
    base = make(1024)
    for d, s in {'mdpi': 48, 'hdpi': 72, 'xhdpi': 96, 'xxhdpi': 144, 'xxxhdpi': 192}.items():
        p = os.path.join(root, 'app', 'src', 'main', 'res', 'mipmap-' + d)
        os.makedirs(p, exist_ok=True)
        base.resize((s, s), Image.LANCZOS).save(os.path.join(p, 'ic_launcher.png'))
    print('icons generated')
