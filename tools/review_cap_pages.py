from pathlib import Path
from PIL import Image, ImageDraw

root = Path(__file__).resolve().parents[1]
for group, pages in enumerate(([3, 4, 5, 6], [8, 9, 10, 11]), start=1):
    sheet = Image.new('RGB', (2400, 2460), 'white')
    draw = ImageDraw.Draw(sheet)
    for i, page in enumerate(pages):
        im = Image.open(root / f'build/infant-fabric-{page:02}.png').convert('RGB')
        im.thumbnail((1200, 1200))
        x, y = (i % 2) * 1200, (i // 2) * 1230
        draw.text((x + 10, y + 5), f'PDF page {page}', fill='black')
        sheet.paste(im, (x, y + 25))
    sheet.save(root / f'build/infant-review-{group}.png')
