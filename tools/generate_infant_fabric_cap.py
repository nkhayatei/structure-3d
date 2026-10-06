"""One roll layout plus selectable full-scale size pages and a sewing guide.
Sizing is nominal circumference, not a WHO-approved garment or patient fit.
"""
import math,json
from pathlib import Path
from reportlab.pdfgen import canvas
from reportlab.lib.units import mm
from generate_fabric_cap import ROOT,REGIONS,text,marker,glyph,positions,draw_panel,width_at

SIZES=list(range(32,53,2))
SEAM,HEM,CROWN=6,10,14

def geometry(size):
    half_width=size*10/16
    # Assumed neutral shape: forehead-over-crown-back arc = C/2. This is not
    # supplied by WHO and must be checked during actual prototype fitting.
    target_height=size*10/4
    body_height=target_height-CROWN
    angle=math.acos(2*math.pi*CROWN/(size*10))
    height=body_height/(2*angle/math.pi)
    assert abs(16*width_at(body_height,height,half_width)-2*math.pi*CROWN)<1e-7
    assert abs(2*(body_height+CROWN)-size*10/2)<1e-7
    layout=positions(height,half_width,size,size/2,body_height)
    return height,body_height,half_width,layout

def cap_block(c,x,y,size):
    # Each block is exactly 400 x 400 mm; lower-left origin x/y.
    c.saveState();c.translate(x,y)
    text(c,14,383,f'C{size} | nominal finished circumference {size} cm',13,True)
    text(c,14,375,f'Assumed crown arc {size/2:g} cm | side/top seam 6 mm | lower hem 10 mm',8)
    text(c,14,368,'Cut ONE of each panel + ONE crown disk. Do not mix sizes. Print ACTUAL SIZE.',7)
    height,body_height,half_width,layout=geometry(size)
    cell=2*(half_width+SEAM)+15
    for panel in range(8):
        row,col=divmod(panel,4)
        ox=15+cell*(col+.5)
        oy=185 if row==0 else 35
        draw_panel(c,ox,oy,panel,height,half_width,SEAM,HEM,layout,CODES,body_height,f'C{size}')
        text(c,ox,oy+body_height+SEAM+5,f'{panel+1}. {REGIONS[panel]}',7,True,True)
    # Structural crown panel: stitches replace, rather than cover, eight seams.
    px,py=365,349
    c.setStrokeColor('#8B8B8B');c.setLineWidth(.22);c.circle(px,py,CROWN+SEAM,stroke=1,fill=0)
    c.setStrokeColor('#5198AB');c.setDash(2,1.3);c.circle(px,py,CROWN,stroke=1,fill=0);c.setDash()
    marker(c,px,py,20,CODES[48]);glyph(c,px,py+25,8,5)
    for panel in range(8):
        angle=math.pi/2-panel*math.tau/8
        c.setStrokeColor('#8B8B8B');c.line(px+19*math.cos(angle),py+19*math.sin(angle),px+22*math.cos(angle),py+22*math.sin(angle))
        text(c,px+25*math.cos(angle),py+25*math.sin(angle)-.8,str(panel+1),4.5,center=True)
    text(c,px,py-30,f'C{size} CROWN ID48',6,True,True)
    text(c,px,py-35,'Cut 40 mm / stitch 28 mm',5,center=True)
    c.setStrokeColor('#111111');c.setLineWidth(.25);c.rect(15,10,100,10,stroke=1,fill=0)
    text(c,15,23,'100 mm x 10 mm - check AFTER printing / ink fixation',6)
    text(c,125,14,'Grey: CUT | Blue dash: SEW | Brown dot: two 5 mm hem folds',6)
    c.restoreState()

OUTPUT=ROOT/'output/pdf'
OUTPUT.mkdir(parents=True,exist_ok=True)
CODES=json.loads((ROOT/'assets/head_cap/sc20_dictionary.json').read_text(encoding='utf8'))['codes']
pattern=OUTPUT/'head-cap-infant-fabric-roll.pdf'
c=canvas.Canvas(str(pattern),pagesize=(800*mm,2460*mm))
c.setTitle('SC20 fabric cap fitting prototypes C32-C52 - actual size')
c.scale(mm,mm)
text(c,15,2441,'SC20 | INFANT CAP SIZE FAMILY | 800 x 2460 mm ROLL LAYOUT',18,True)
text(c,15,2429,'100% ACTUAL SIZE | C32-C52 nominal sizes | 6 mm side/top allowance + 10 mm hem | Individual size pages follow',9)
text(c,15,2419,'Choose by measured circumference and test fit. One average cap does not fit birth to 24 months. Prototype, not clinical.',8)
for i,size in enumerate(SIZES):
    row,col=divmod(i,2);cap_block(c,col*400,2400-(row+1)*400,size)
c.showPage()
for size in SIZES:
    c.setPageSize((400*mm,400*mm));c.scale(mm,mm);cap_block(c,0,0,size);c.showPage()
c.save()

guide=OUTPUT/'head-cap-infant-print-sew-guide.pdf'
g=canvas.Canvas(str(guide),pagesize=(210*mm,297*mm));g.setTitle('SC20 infant fabric print and sew guide');g.scale(mm,mm)
text(g,14,280,'PRINTING / SIZE / STRETCH',16,True)
lines=[
  'Pattern PDF page 1: all eleven sizes on one 800 x 2460 mm roll sheet.',
  'Pages 2-12: one size each on a 400 x 400 mm sheet, C32 to C52.',
  'Print PAGE 1 for the complete set OR the selected individual page, not both.',
  'Size is nominal finished circumference; choose using a physical head measurement.',
  'Use the same size code on all eight gores AND the crown disk.',
  'WHO median circumference at birth: girls 33.9 cm, boys 34.5 cm.',
  'At 24 months: girls 47.2 cm, boys 48.3 cm. One average size cannot fit all.',
  'These are growth references, not a cap certification or a fit guarantee.',
  'The prototype crown arc is assumed C/2. WHO does not specify this arc.',
  'Measure the actual forehead-over-crown-to-back arc; modify and test if needed.',
  'Print on matte white fabric at 100% / ACTUAL SIZE. Disable Fit and Shrink.',
  'Measure the 100 mm gauge after printing, heat fixation, washing and drying.',
  'The finished OUTER fabric face must match the PDF, not be mirrored.',
  'A transfer printer handles any intermediate paper mirroring internally.',
  'Side and crown allowance: 6 mm. Lower double-fold hem allowance: 10 mm.',
  'Black circle sizes vary by size; each has a full 2 mm white border.',
  'Stretch can deform codes and produce folds, slip or uneven contact.',
  'AR camera poses supply metric scale; nominal printed code size is not a ruler.',
  'This is a zero-negative-ease prototype: no unknown stretch percentage assumed.',
  'Fabric stretch/recovery/shrinkage must be measured before tightening the pattern.',
  'Keep codes flat, circles complete and seams/folds outside their white borders.',
  'A code counts only when actually detected; age never supplies missing points.',
  'The scan is the OUTER fabric surface, affected by cloth thickness and wrinkles.',
  'Fit first on a sized mannequin. This is not a validated infant clinical garment.',
]
y=265
for line in lines:text(g,14,y,line,9);y-=8
text(g,14,57,'WHO source: Head circumference-for-age, girls/boys percentile tables, birth-5 years.',8)
text(g,14,49,'https://www.who.int/tools/child-growth-standards/standards/head-circumference-for-age',7)
text(g,14,32,'Do not use age alone to force a cap fit or to diagnose a head shape.',10,True)
g.showPage();g.scale(mm,mm)
text(g,14,280,'CUT AND SEW / CROWN ASSEMBLY',16,True)
instructions=[
  '1. Verify printed dimensions first. Cut each grey SOLID outline once.',
  '2. The blue DASHED lines are the sewing lines; do not cut them.',
  '3. Place printed faces together; keep pins in the seam allowance.',
  '4. Join labels S0-S7 and match single/double/triple marks.',
  '5. Join F-FR-R-BR-B-BL-L-FL, then close FL to F. Leave the lower opening.',
  '6. The short top edges form a crown opening; DO NOT gather the gores to a point.',
  '7. Align crown numbers 1-8 with the corresponding gore centres.',
  '8. Sew crown to the top edges on the blue 28 mm-diameter seam circle.',
  '   Crown CUT diameter is 40 mm. This is a structural panel, not a loose overlay.',
  '   Eight top seam lengths together equal the crown sewing circumference.',
  '9. Distribute each eighth of the crown evenly; keep ID48 unwrinkled.',
  '10. Finish seams flat; avoid a bulky seam pressing against the head.',
  '11. Fold 5 mm at the lower brown dotted line, then 5 mm at the upper one.',
  '12. Stitch the blue hem line, 4 mm above the finished lower edge.',
  '13. Turn out, inspect every code, check fit on a sized mannequin.',
  'Do not add a tight chin strap, cords, pins or detachable small parts for infant use.',
  'The face and ears remain free. Material and patient fit need specialist review.',
  'Scan one stationary capped target at a time. Every code ID occurs once per cap.',
]
y=263
for line in instructions:text(g,14,y,line,9);y-=9
# Region map and a structural crown diagram, drawn at illustration scale.
cx,cy=53,57
g.setStrokeColor('#B6C6CF');g.circle(cx,cy,26,stroke=1,fill=0)
for i,region in enumerate(REGIONS):
    a=math.pi/2-i*math.tau/8;x=cx+20*math.cos(a);y=cy+20*math.sin(a)
    glyph(g,x,y,i,4);text(g,x,y-5,str(i+1),6,center=True)
glyph(g,cx,cy,8,6);text(g,cx,cy-7,'ID48',6,center=True)
for i,region in enumerate(REGIONS):text(g,97,86-i*7,f'{i+1}. {region}',8)
text(g,14,18,'Outer cap shape is a fitting prototype; clinical measurement and motion compensation are unvalidated.',7)
g.showPage();g.save()
manifest={'sizesCm':SIZES,'rollMm':[800,2460],'individualMm':[400,400],
          'sideTopAllowanceMm':6,'lowerHemMm':10,'crownCutDiameterMm':40,'crownSeamDiameterMm':28,
          'shapeAssumption':'arcCm=circumferenceCm/2, neutral fit prototype, no negative ease',
          'pages':{str(size):i+2 for i,size in enumerate(SIZES)},
          'markersPerCap':49,'clinicalValidated':False,
          'markerDiameterMm':{str(size):[round(p[2],5) for p in geometry(size)[3]] for size in SIZES}}
(OUTPUT/'head-cap-infant-dimensions.json').write_text(json.dumps(manifest,indent=2),encoding='utf8')
print(pattern);print(guide);print(json.dumps(manifest,indent=2))
