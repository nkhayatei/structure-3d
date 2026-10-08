"""Deterministic nine-view posed RGB fixture for the production engine (not phone accuracy)."""
import json, struct
from pathlib import Path
import numpy as np
from PIL import Image
root=Path(__file__).resolve().parents[2]/'build/engine-revision/synthetic-box'
root.mkdir(parents=True,exist_ok=True)
W,H=640,480
K=np.array([[600.,0.,319.5],[0.,600.,239.5],[0.,0.,1.]])
center=np.array([0.,0.,.35]);low=center-np.array([.06,.05,.05]);high=center+np.array([.06,.05,.05])
y,x=np.mgrid[:H,:W]
image_rays=np.stack(((x-K[0,2])/K[0,0],(y-K[1,2])/K[1,1],np.ones((H,W))),axis=-1)
records=[]
for i,cx in enumerate(np.linspace(-.04,.04,9)):
    C=np.array([cx,-.035,0.])
    z=center-C;z/=np.linalg.norm(z)
    right=np.cross(np.array([0.,1.,0.]),z);right/=np.linalg.norm(right)
    down=np.cross(z,right)
    R=np.stack((right,down,z));t=-R@C
    rays=image_rays@R
    a=(low-C)/np.where(np.abs(rays)>1e-12,rays,1e-12)
    b=(high-C)/np.where(np.abs(rays)>1e-12,rays,1e-12)
    entry=np.minimum(a,b).max(axis=-1);exit=np.maximum(a,b).min(axis=-1)
    hit=(exit>=np.maximum(entry,0))
    P=C+rays*entry[...,None]
    faces=np.argmin(np.minimum(abs(P-low),abs(P-high)),axis=-1)
    coords=np.floor((P-center)*1000/2.5).astype(np.int64)
    # Consistent physical print, with fine texture and broader stripe features.
    code=(coords[...,0]*73856093)^(coords[...,1]*19349663)^(coords[...,2]*83492791)
    tone=(code%150+45).astype(np.uint8)
    rgb=np.full((H,W,3),180,np.uint8)
    for ch in range(3):rgb[...,ch][hit]=np.clip(tone[hit].astype(int)+(ch-faces[hit])*15,0,255)
    path=root/f'frame_{i:05}.png';Image.fromarray(rgb).save(path)
    records.append((str(path.resolve()),i*300,K,R,t))
with (root/'photo_input.sph1').open('wb') as out:
    out.write(struct.pack('<II',0x31504853,len(records)))
    for path,time,k,r,t in records:
        data=path.encode();out.write(struct.pack('<I',len(data)));out.write(data)
        out.write(struct.pack('<d16f',time,k[0,0],k[1,1],k[0,2],k[1,2],*r.ravel(),*t))
(root/'truth.json').write_text(json.dumps({'kind':'synthetic static textured box','views':9,'center':center.tolist(),'low':low.tolist(),'high':high.tolist(),'selection':.18,'physicalAccuracyValidated':False}))
print(root/'photo_input.sph1')
