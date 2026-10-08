"""Inspect already-computed phone models; this never reconstructs a surface."""
import argparse, json, struct
from pathlib import Path
import numpy as np

def load(root):
    data=(root/'photo_mesh.stm1').read_bytes()
    magic,n,m,flags=struct.unpack_from('<4I',data)
    assert magic==0x53544d31 and m%3==0
    vertices=np.frombuffer(data,'<f4',n*3,16).reshape(-1,3)
    offset=16+n*12+(n*12 if flags&1 else 0)+(n*4 if flags&2 else 0)
    faces=np.frombuffer(data,'<u4',m,offset).reshape(-1,3)
    assert np.isfinite(vertices).all() and faces.max()<n and len(data)==offset+m*4
    lengths=np.linalg.norm(vertices[faces]-vertices[faces[:,[1,2,0]]],axis=2)
    uv=(root/'photo_uv.suv1').read_bytes()
    magic,nfaces,atlases=struct.unpack_from('<3I',uv)
    assert magic==0x31565553 and nfaces==len(faces) and len(uv)==12+nfaces*28
    assert np.isfinite(np.frombuffer(uv,'<f4',nfaces*6,12)).all()
    assert np.frombuffer(uv,'<u4',nfaces,12+nfaces*24).max()<atlases
    report=json.loads((root/'photo_report.json').read_text())
    return vertices,faces,lengths,report

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('baseline',type=Path);parser.add_argument('candidate',type=Path)
    args=parser.parse_args()
    old,oldfaces,oldedges,oldreport=load(args.baseline)
    new,newfaces,newedges,newreport=load(args.candidate)
    # Bitwise equality establishes coordinate preservation for a cleanup replay;
    # a fresh multithreaded PatchMatch reconstruction is stochastic and different.
    rows=lambda v:np.ascontiguousarray(v).view('V12').ravel()
    retained=np.isin(rows(new),rows(old))
    comparison={
        'baselineSeconds':oldreport['totalSeconds'],
        'candidateSeconds':newreport['totalSeconds'],
        'baselineTriangles':len(oldfaces),'candidateTriangles':len(newfaces),
        'baselineMaxEdgeMm':float(oldedges.max()*1000),
        'candidateMaxEdgeMm':float(newedges.max()*1000),
        'candidateVerticesWithUnchangedBaselineCoordinates':int(retained.sum()),
        'candidateVertices':len(new),
        'allCandidateCoordinatesUnchanged':bool(retained.all()),
        'removedStretchedFaces':newreport.get('removedStretchedFaces'),
        'depthActivePixelRatio':newreport.get('depthActivePixelRatio'),
        'candidateSpanMeters':np.ptp(new,axis=0).tolist(),
        'validMeshAndPhotoUv':True,
        'freshReconstruction':not newreport.get('restoredUnrefinedGeometry',False),
    }
    (args.candidate/'comparison-analysis.json').write_text(json.dumps(comparison,indent=2))
    print(json.dumps(comparison,indent=2))

if __name__=='__main__':main()
