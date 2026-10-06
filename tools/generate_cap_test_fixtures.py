"""Crop production-detector fixtures from unchanged final vector PDF renders.

Render pages 2 and 12 at 3000 px with Poppler first. These are synthetic prints,
not patient photos. Keep the 1500 px C32 crop to record undersampling separately.
"""
from pathlib import Path
from PIL import Image

root = Path(__file__).resolve().parents[1]
assets = root / 'android/app/src/androidTest/assets'

for size, page in [(32, 2), (52, 12)]:
    source = root / f'build/infant-test-c{size}-{page:02}.png'
    im = Image.open(source).convert('RGB')
    px = im.width / 400
    cell = size * 10 / 8 + 12 + 15
    half_width = size * 10 / 16
    body_height = size * 10 / 4 - 14
    def crop(left, bottom, right, top):
        return im.crop(tuple(round(v * px) for v in
                             (left, 400 - top, right, 400 - bottom)))
    for panel in range(8):
        row, col = divmod(panel, 4)
        ox = 15 + cell * (col + .5)
        oy = 185 if row == 0 else 35
        tile = crop(ox - half_width - 12, oy - 13,
                    ox + half_width + 12, oy + body_height + 16)
        tile.save(assets / f'infant-c{size}-panel{panel}.png')
    crop(340, 324, 390, 374).save(assets / f'infant-c{size}-crown.png')
