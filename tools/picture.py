#!/usr/bin/env python3
"""Rounds a screenshot's corners for the README:  tools/picture.py in.png docs/out.webp   (needs Pillow)"""
import sys
from PIL import Image, ImageDraw

im = Image.open(sys.argv[1]).convert("RGB")
im = im.resize((1600, round(im.height * 1600 / im.width)), Image.LANCZOS)
mask = Image.new("L", (im.width * 4, im.height * 4))
ImageDraw.Draw(mask).rounded_rectangle((0, 0, mask.width - 1, mask.height - 1), 44 * 4, 255)
im.putalpha(mask.resize(im.size, Image.LANCZOS))
im.save(sys.argv[2], quality=90, method=6)
