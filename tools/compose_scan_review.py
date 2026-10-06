"""Arrange production-viewer screenshots; no photo reconstruction or geometry edits."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

root = Path(__file__).resolve().parents[1] / 'build/capture-diagnostics'
font = ImageFont.truetype('C:/Windows/Fonts/arial.ttf', 24)
small = ImageFont.truetype('C:/Windows/Fonts/arial.ttf', 18)
canvas = Image.new('RGB', (1440, 1590), '#101319')
draw = ImageDraw.Draw(canvas)
draw.text((25, 18), 'd1 / b2: saved models vs on-phone reconstruction', font=font, fill='white')
draw.text((25, 52), 'Same production renderer and source-camera bearing; auto-fit scale varies.', font=small, fill='#bfc8d6')
rows = [
    ('d1', 'scan_20261005_012944', 'reconstruction_1791185648828', 'phone-replay-1791188995835'),
    ('b2', 'scan_20261005_013237', 'reconstruction_1791185501812', 'phone-replay-1791190391007'),
]
for row, (name, scan, old, new) in enumerate(rows):
    for col, (directory, label) in enumerate([(old, 'Previous saved geometry'), (new, 'Rebuilt geometry (480 px stereo)')]):
        x, y = col * 720, 90 + row * 745
        draw.text((x + 20, y), f'{name}: {label}', font=font, fill='white')
        picture = Image.open(root / scan / directory / 'viewer-solid.png').convert('RGB')
        picture.thumbnail((710, 700))
        canvas.paste(picture, (x + (720-picture.width)//2, y + 37))
draw.text((25, 1560), 'Body holes remain. These captures do not establish complete surface coverage or clinical accuracy.', font=small, fill='#ffcb85')
output = root / 'd1-b2-render-comparison.png'
canvas.save(output)
print(output)

base = root / 'scan_20261005_014228' / 'reconstruction_1791190054914'
box = Image.new('RGB', (1440, 815), '#101319')
draw = ImageDraw.Draw(box)
draw.text((20, 14), 'box2: latest saved model, viewed from a source camera', font=font, fill='white')
for col, mode in enumerate(['points', 'solid']):
    draw.text((col*720 + 20, 55), f'{mode.capitalize()}: holes exist in measured geometry', font=small, fill='#ffcb85')
    picture = Image.open(base / f'viewer-{mode}.png').convert('RGB')
    picture.thumbnail((710, 700))
    box.paste(picture, (col*720 + (720-picture.width)//2, 88))
box.save(root / 'box2-points-surface-review.png')
