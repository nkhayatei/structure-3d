"""Full-scale vector fabric printing layout; SC20 outer-face orientation.

Keeps the existing app dictionary unchanged. The gores are a fitting prototype,
not a personal fit inferred from a scan or a clinical garment specification.
"""
import argparse
import json
import math
from pathlib import Path
from reportlab.pdfgen import canvas
from reportlab.lib.units import mm
from reportlab.pdfbase.pdfmetrics import stringWidth

ROOT = Path(__file__).resolve().parents[1]
REGIONS = ['F / FRONT', 'FR / FRONT RIGHT', 'R / RIGHT', 'BR / BACK RIGHT',
           'B / BACK', 'BL / BACK LEFT', 'L / LEFT', 'FL / FRONT LEFT']
INK = '#12293F'
CUT = '#8B8B8B'
STITCH = '#5198AB'


def width_at(y, height, half_width):
    return half_width * math.cos(math.pi * y / (2 * height))


def boundary_distance(x, y, height, half_width):
    # Distance to both seam curves and the finished lower edge, in mm.
    best = y
    for side in [-1, 1]:
        previous = (side * half_width, 0.)
        for i in range(1, 401):
            yy = height * i / 400
            current = (side * width_at(yy, height, half_width), yy)
            dx, dy = current[0] - previous[0], current[1] - previous[1]
            t = max(0., min(1., ((x-previous[0])*dx+(y-previous[1])*dy)/(dx*dx+dy*dy)))
            best = min(best, math.hypot(x-previous[0]-t*dx, y-previous[1]-t*dy))
            previous = current
    return best


def positions(height, half_width, circumference, arc, body_height=None):
    body_height = body_height or height
    # Keep the lowest quiet zones above the finished 5 mm double-fold hem.
    layout = [(-.45,.19,20),(.45,.19,20),(-.43,.42,20),(.43,.42,20),
              (0,.65,18),(0,.87,16)]
    scale = min(1., circumference/50, arc/25)
    result = []
    for fx, fy, nominal in layout:
        x, y = fx*half_width, fy*body_height
        diameter = min(nominal*scale, body_height*.2-5, 2*(min(body_height-y,boundary_distance(x,y,height,half_width))-3.2))
        if diameter < 6:
            raise ValueError('Too little clear area for six codes per gore; redesign layout for this size')
        result.append((x,y,diameter))
    for i,(x,y,d) in enumerate(result):
        assert boundary_distance(x,y,height,half_width) >= d/2+3.2-1e-7
        assert y-d/2-2 >= 6.2-1e-7
        for xx,yy,dd in result[:i]:
            if math.hypot(x-xx,y-yy) < (d+dd)/2+4+1-1e-7:
                raise ValueError('Marker white borders overlap; choose a different panel layout')
    return result


def glyph(c, x, y, index, size=6):
    r = size/2
    c.setStrokeColor('#111111'); c.setFillColor('#111111'); c.setLineWidth(.2)
    if index == 0:
        c.circle(x,y,r*.4,stroke=1,fill=0)
        for i in range(8):
            a=i*math.tau/8;c.line(x+r*.65*math.cos(a),y+r*.65*math.sin(a),x+r*math.cos(a),y+r*math.sin(a))
    elif index == 4:
        for dy in [-.5,0,.5]:
            p=c.beginPath();p.moveTo(x-r,y+dy*r)
            p.curveTo(x-r*.3,y+(dy+.4)*r,x+r*.3,y+(dy-.4)*r,x+r,y+dy*r);c.drawPath(p)
    else:
        shapes={1:[(-1,0),(0,1),(1,0),(0,-1)],2:[(0,1),(.65,0),(0,-1),(-.65,0)],
                3:[(-1,-1),(0,0),(-1,1),(1,0)],5:[(-1,-1),(-1,1),(1,1),(0,0),(1,-1)],
                6:[(0,1),(1,-1),(-1,-1)],7:[(-1,0),(0,1),(1,0),(0,-1)]}
        points = ([(math.cos(math.pi/2+i*math.tau/10)*(1 if i%2==0 else .4),
                    math.sin(math.pi/2+i*math.tau/10)*(1 if i%2==0 else .4)) for i in range(10)]
                  if index==8 else shapes[index])
        p=c.beginPath();p.moveTo(x+points[0][0]*r,y+points[0][1]*r)
        for px,py in points[1:]:p.lineTo(x+px*r,y+py*r)
        p.close();c.drawPath(p)
        if index==1:c.circle(x,y,r*.25,fill=1,stroke=0)
        if index==7:c.line(x-r*.4,y,x+r*.4,y);c.line(x,y-r*.4,x,y+r*.4)


def marker(c, x, y, diameter, code):
    r=diameter/2
    c.setFillColor('#FFFFFF');c.circle(x,y,r+2,fill=1,stroke=0)
    c.setFillColor('#000000');c.circle(x,y,r,fill=1,stroke=0)
    c.setFillColor('#FFFFFF');c.circle(x,y,r*.86,fill=1,stroke=0)
    c.setFillColor('#000000');c.circle(x,y,r*.18,fill=1,stroke=0)
    for bit in range(20):
        # PDF Y points upwards; this sign matches the app's image Y-down codebook.
        if code>>bit&1:c.circle(x+r*.58*math.cos(bit*math.tau/20),y-r*.58*math.sin(bit*math.tau/20),r*.07,fill=1,stroke=0)


def curve_points(height, half_width, offset, end=None):
    points=[]
    for i in range(201):
        y=(end or height)*i/200;w=width_at(y,height,half_width)
        slope=-half_width*math.pi/(2*height)*math.sin(math.pi*y/(2*height))
        norm=math.hypot(1,slope)
        points.append((w+offset/norm,y-offset*slope/norm))
    return points


def path(c, coordinates, close=False):
    p=c.beginPath();p.moveTo(*coordinates[0])
    for point in coordinates[1:]:p.lineTo(*point)
    if close:p.close()
    c.drawPath(p,stroke=1,fill=0)


def text(c,x,y,value,size=7,bold=False,center=False):
    c.setFillColor(INK);c.setFont('Helvetica-Bold' if bold else 'Helvetica',size/mm)
    (c.drawCentredString if center else c.drawString)(x,y,value)


def draw_panel(c, ox, oy, panel, height, half_width, seam, hem, layout, codes, body_height=None, size_label=''):
    c.saveState();c.translate(ox,oy)
    right=curve_points(height,half_width,seam,body_height)
    slope=half_width*math.pi/(2*height)
    apex=height+seam*math.hypot(1,slope)/slope
    outline=[(-half_width-seam,-hem),(-half_width-seam,0)]
    outline += [(-x,y) for x,y in right[1:]]
    if body_height is not None:
        # Intersect the normal-offset side with the 6 mm offset top seam.
        x,y=right[-1];m=(right[-1][0]-right[-2][0])/(right[-1][1]-right[-2][1])
        cut_x=x+m*(body_height+seam-y)
        outline += [(-cut_x,body_height+seam),(cut_x,body_height+seam)]
        outline += list(reversed(right)) + [(half_width+seam,-hem)]
        apex=body_height+seam
    else: outline += [(0,apex)] + list(reversed(right)) + [(half_width+seam,-hem)]
    c.setStrokeColor(CUT);c.setLineWidth(.22);c.setDash();path(c,outline,True)
    c.setStrokeColor(STITCH);c.setLineWidth(.2);c.setDash(2,1.3)
    side=curve_points(height,half_width,0,body_height)
    path(c,[(-x,y) for x,y in side]);path(c,side)
    if body_height is not None:c.line(-side[-1][0],body_height,side[-1][0],body_height)
    hem_width=width_at(4,height,half_width)
    c.line(-hem_width,4,hem_width,4)
    c.setDash(1,.8);c.setStrokeColor('#B1A282');c.line(-half_width-seam,-hem/2,half_width+seam,-hem/2)
    c.line(-half_width,0,half_width,0)
    c.setDash();text(c,0,-hem+2,f'{size_label} {REGIONS[panel]} | {panel*6:02d}-{panel*6+5:02d}',4.5,center=True)
    # Grain arrow ends below the codes, keeping every white border unmarked.
    c.setStrokeColor('#AAAAAA');c.line(0,3,0,10)
    c.line(0,10,-1,8);c.line(0,10,1,8)
    glyph(c,0,(body_height or height)*.24,panel,4)
    for side_sign,join in [(-1,(panel-1)%8),(1,panel)]:
        for count,fraction in enumerate([.25,.5,.75],start=1):
            y=(body_height or height)*fraction;w=width_at(y,height,half_width)
            slope=-half_width*math.pi/(2*height)*math.sin(math.pi*y/(2*height))
            norm=math.hypot(1,slope);nx=side_sign/norm;ny=-slope/norm
            xx=side_sign*w
            c.setStrokeColor(CUT);c.setLineWidth(.22)
            for k in range(count):
                yy=y+(k-(count-1)/2)*1.2
                c.line(xx+nx*(seam-2),yy+ny*(seam-2),xx+nx*(seam+2),yy+ny*(seam+2))
        text(c,side_sign*(half_width+seam+2),height*.42,f'S{join}',5,center=True)
    # Draw codes last: no helper line can cross a quiet zone.
    for j,(x,y,diameter) in enumerate(layout):
        marker(c,x,y,diameter,codes[panel*6+j])
        if j>=2:text(c,x,y-diameter/2-3.6,f'{panel*6+j:02d}',4.5,center=True)
    c.restoreState()
    return apex


def create(circumference, arc, seam, hem):
    codes=json.loads((ROOT/'assets/head_cap/sc20_dictionary.json').read_text(encoding='utf8'))['codes']
    height=arc*5;half_width=circumference*10/16
    layout=positions(height,half_width,circumference,arc)
    slope=half_width*math.pi/(2*height)
    apex=height+seam*math.hypot(1,slope)/slope
    cell_width=2*(half_width+seam)+15
    cell_height=apex+hem+24
    sheet_width=max(400,4*cell_width+30)
    sheet_height=max(500,2*cell_height+105)
    output=ROOT/'output/pdf';output.mkdir(exist_ok=True,parents=True)
    name=f'head-cap-fabric-{circumference:g}cm'
    c=canvas.Canvas(str(output/(name+'.pdf')),pagesize=(sheet_width*mm,sheet_height*mm))
    c.setTitle(f'SC20 full-size fabric pattern - {circumference:g} cm fitting prototype')
    c.scale(mm,mm)
    text(c,15,sheet_height-17,'SC20 | FULL-SIZE FABRIC PRINT + CUT + SEW',16,True)
    text(c,15,sheet_height-25,f'Circumference {circumference:g} cm | Front-over-crown-to-back arc {arc:g} cm | Side seam {seam:g} mm | Double-fold hem {hem:g} mm',9)
    text(c,15,sheet_height-32,f'PRINT 100% / ACTUAL SIZE | SHEET {sheet_width:g} x {sheet_height:g} mm | Cut each numbered panel ONCE',9,True)
    text(c,15,sheet_height-39,'50 cm sample is a mannequin fitting prototype; individual head dimensions and fabric shrinkage need checking.',8)
    for panel in range(8):
        row,col=divmod(panel,4)
        ox=15+cell_width*(col+.5)
        oy=sheet_height-52-cell_height*(row+1)+hem+7
        draw_panel(c,ox,oy,panel,height,half_width,seam,hem,layout,codes)
        text(c,ox,oy+apex+5,f'{panel+1}. {REGIONS[panel]}',8,True,True)
    # One crown overlay disk, sewn on after joining all gores. ID48 is unique.
    patch_x,patch_y=sheet_width-40,37
    c.setStrokeColor(CUT);c.setLineWidth(.22);c.circle(patch_x,patch_y,18,stroke=1,fill=0)
    c.setStrokeColor(STITCH);c.setDash(2,1.3);c.circle(patch_x,patch_y,14,stroke=1,fill=0);c.setDash()
    marker(c,patch_x,patch_y,20,codes[48]);glyph(c,patch_x,patch_y+23,8,5)
    text(c,patch_x,patch_y-24,'CROWN ID48 - cut ONE',7,True,True)
    # Independent 100 mm gauge outside the cutting pieces.
    c.setStrokeColor('#111111');c.setLineWidth(.3);c.rect(15,14,100,10,fill=0,stroke=1)
    for x in range(15,116,10):c.line(x,14,x,17)
    text(c,15,28,'100 mm x 10 mm scale check - measure AFTER fabric printing/fixing',7)
    text(c,135,38,'Grey solid: CUT',8,True)
    text(c,135,29,'Blue dashed: SEW / finished lower edge',8)
    text(c,135,20,f'Brown dotted: first hem fold ({hem/2:g} mm)',8)
    text(c,135,11,'Match seam labels S0-S7 and 1 / 2 / 3 notches. Finished outer face must NOT be mirrored.',7)
    c.showPage();c.save()
    guide=canvas.Canvas(str(output/(name+'-sewing-guide.pdf')),pagesize=(210*mm,297*mm));guide.scale(mm,mm)
    text(guide,15,279,'SC20 CAP | PRINTING AND SEWING',17,True)
    lines=[
        f'Size: circumference {circumference:g} cm; front-over-crown-to-back arc {arc:g} cm.',
        f'Full-size fabric file: {sheet_width:g} x {sheet_height:g} mm; side allowance {seam:g} mm.',
        f'Lower edge has {hem:g} mm allowance: fold {hem/2:g} mm, then fold again.',
        'This layout is a fitting prototype, not a fit derived from a measured 3D head.',
        '1. Use matte white fabric. Check shrinkage and final ink fixation before cutting.',
        '2. Print at ACTUAL SIZE / 100%. Disable Fit, Shrink, Crop and automatic tiling.',
        '3. The 100 mm gauge must measure exactly 100 mm after printing/fixing.',
        '4. Check the FINAL outer fabric face matches the PDF; it must not be mirrored.',
        '   A transfer printer may mirror its intermediate transfer paper, not the final cap.',
        '5. Cut every panel once on the grey solid outline. Do not cut the stitch line.',
        '6. Place printed faces together. Pin within seam allowances, away from codes.',
        '7. Join matching seam labels S0-S7; match the single/double/triple marks.',
        '   Order: F - FR - R - BR - B - BL - L - FL - back to F.',
        f'8. Sew the blue dashed side curves. The allowance is {seam:g} mm normal to the curve.',
        '9. Leave the lower opening free. Turn out, test on the sized mannequin and check fit.',
        '10. Finish the lower double-fold hem. Keep all circles clear of folds or seam puckers.',
        '11. Crown disk: cut the 36 mm disk once; turn 4 mm under to the 28 mm stitch circle.',
        '    Center it over the joined crown and stitch it securely, avoiding the coded circle.',
        '    It is an overlay patch, not a hole to cut out of the cap.',
        '12. The complete 2 mm white border around each code must remain flat and visible.',
        '    Do not redraw, duplicate, mirror or cover codes. ID48 occurs only on the crown disk.',
        'Main pieces carry IDs 00-47 and each region has a distinct visual symbol.',
        'Right/left refer to the wearer. Small IDs/glyphs guide assembly; circles carry the code.',
        'Some upper circles are smaller to stay clear of seams; the app reads the same IDs.',
        'Scan the cap OUTER surface on a stationary mannequin first. Moving head is unsupported.',
        'Cloth shape, wrinkles and thickness affect the model; this is not a skin measurement.',
        'This prototype is not clinically validated or a validated infant garment.',
    ]
    yy=264
    for line in lines:
        if stringWidth(line,'Helvetica',9)>180*mm:raise ValueError('Guide text exceeds page width')
        text(guide,15,yy,line,9);yy-=8
    assert yy>20
    guide.showPage();guide.save()
    manifest={'circumferenceCm':circumference,'arcCm':arc,'seamMm':seam,'hemMm':hem,
              'sheetMm':[sheet_width,sheet_height],'scale':1,'markerFamily':'SC20-v1',
              'markerIds':list(range(49)),'codebook':codes[:49],
              'panelMarkerLocalMm':[{'x':x,'y':y,'diameter':d} for x,y,d in layout],
              'clinicalValidated':False,'personalFitValidated':False}
    (output/(name+'-dimensions.json')).write_text(json.dumps(manifest,indent=2),encoding='utf8')
    print(json.dumps({k:v for k,v in manifest.items() if k not in ['codebook','markerIds']},indent=2))
    print(output/(name+'.pdf'));print(output/(name+'-sewing-guide.pdf'))


if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--circumference-cm',type=float,default=50)
    p.add_argument('--arc-cm',type=float,default=25);p.add_argument('--seam-mm',type=float,default=6)
    p.add_argument('--hem-mm',type=float,default=10);a=p.parse_args()
    if not all(math.isfinite(v) for v in vars(a).values()):raise ValueError('Finite dimensions required')
    if not (25<=a.circumference_cm<=65 and 16<=a.arc_cm<=40 and 4<=a.seam_mm<=10 and 8<=a.hem_mm<=16):
        raise ValueError('Dimensions outside fitting prototype bounds')
    create(a.circumference_cm,a.arc_cm,a.seam_mm,a.hem_mm)
