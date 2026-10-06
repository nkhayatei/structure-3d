"""Compare saved production-viewer images; no source-photo reconstruction."""
import argparse
import json
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('models', nargs='+', help='LABEL=absolute_model_directory')
parser.add_argument('--out', required=True)
args = parser.parse_args()
models = [entry.split('=', 1) for entry in args.models]
width = 640
sheet = Image.new('RGB', (width * len(models), 1460), 'white')
draw = ImageDraw.Draw(sheet)
font = ImageFont.truetype('C:/Windows/Fonts/segoeui.ttf', 23)
small = ImageFont.truetype('C:/Windows/Fonts/segoeui.ttf', 19)
draw.text((20, 10), 'bbb: saved geometry in the production viewer', fill='black', font=font)
draw.text((20, 43), 'All reconstruction on S24 Ultra; incomplete surfaces remain', fill='black', font=small)
for column, (label, path) in enumerate(models):
    directory = Path(path)
    report = json.loads((directory / 'photo_report.json').read_text())
    for row, name in enumerate(['viewer-solid.png', 'viewer-points.png']):
        image = Image.open(directory / name).convert('RGB').resize((width - 16, width - 16))
        sheet.paste(image, (column * width + 8, 150 + row * 664))
    draw.text((column * width + 10, 85), label, fill='black', font=font)
    draw.text((column * width + 10, 116), f"{report['triangles']:,} triangles; voxel {report['voxelSizeMeters'] * 1000:g} mm", fill='black', font=small)
    draw.text((column * width + 10, 786), 'Measured point cloud', fill='black', font=small)
out = Path(args.out)
out.parent.mkdir(parents=True, exist_ok=True)
sheet.save(out)
print(out.resolve())
