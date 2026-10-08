"""Sample vertex distances between phone outputs; not a physical accuracy test."""
import argparse, heapq, json
from pathlib import Path
import numpy as np
from compare_openmvs_models import load

class Tree:
    def __init__(self,points):
        self.points=points
        self.nodes=[]
        self.root=self.build(np.arange(len(points)))
    def build(self,ids):
        p=self.points[ids];lo=p.min(0);hi=p.max(0)
        index=len(self.nodes);self.nodes.append(None)
        if len(ids)<=32:self.nodes[index]=(lo,hi,ids,None,None)
        else:
            axis=int(np.argmax(hi-lo));mid=len(ids)//2
            order=np.argpartition(p[:,axis],mid)
            left=self.build(ids[order[:mid]]);right=self.build(ids[order[mid:]])
            self.nodes[index]=(lo,hi,None,left,right)
        return index
    def nearest(self,point):
        queue=[(0.,self.root)];best=float('inf')
        while queue:
            lower,index=heapq.heappop(queue)
            if lower>=best:break
            lo,hi,ids,left,right=self.nodes[index]
            if ids is not None:
                diff=self.points[ids]-point
                best=min(best,float(np.einsum('ij,ij->i',diff,diff).min()))
            else:
                for child in (left,right):
                    lo,hi,_,_,_=self.nodes[child]
                    delta=np.maximum(np.maximum(lo-point,point-hi),0)
                    bound=float(delta@delta)
                    if bound<best:heapq.heappush(queue,(bound,child))
        return np.sqrt(best)

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('baseline',type=Path);parser.add_argument('candidate',type=Path)
    args=parser.parse_args()
    old,_,_,_=load(args.baseline);new,_,_,_=load(args.candidate)
    rng=np.random.default_rng(20261007)
    result={}
    for label,query,reference in [('baselineToCandidate',old,new),('candidateToBaseline',new,old)]:
        ids=rng.choice(len(query),min(8000,len(query)),replace=False)
        tree=Tree(reference)
        distance=np.array([tree.nearest(p) for p in query[ids]])*1000
        result[label]={'sampledVertices':len(ids),'medianMm':float(np.median(distance)),
            'p95Mm':float(np.percentile(distance,95)),'p99Mm':float(np.percentile(distance,99)),
            'within3Mm':float((distance<=3).mean())}
    result['physicalAccuracyMeasured']=False
    result['metric']='sampled vertex-to-vertex distance, not surface/clinical accuracy'
    (args.candidate/'surface-sample-comparison.json').write_text(json.dumps(result,indent=2))
    print(json.dumps(result,indent=2))

if __name__=='__main__':main()
