#include "tsdf_volume.h"
#include <array>
#include <cstring>
#include <unordered_map>
#include <unordered_set>

namespace {
using V = std::array<float,3>;
V minus(const V& a,const V& b) { return {a[0]-b[0],a[1]-b[1],a[2]-b[2]}; }
V cross(const V& a,const V& b) { return {a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]}; }
float dot(const V& a,const V& b) { return a[0]*b[0]+a[1]*b[1]+a[2]*b[2]; }
struct TriangleHash {
    size_t operator()(const std::array<uint32_t,3>& face) const {
        return (size_t(face[0])*73856093)^(size_t(face[1])*19349663)^(size_t(face[2])*83492791);
    }
};
}

// Conforming marching tetrahedra. Each triangle is interpolated strictly inside
// a tetrahedron with four observed corners; unknown space is never made solid.
// Unlike a dual cell/quad extractor, a missing adjacent cell cannot erase a
// locally supported surface. Shared grid-edge vertices keep faces connected.
std::vector<uint8_t> meshVolume(TSDFVolume& volume) {
    constexpr int tets[6][4]={{0,1,3,7},{0,3,2,7},{0,2,6,7},{0,6,4,7},{0,4,5,7},{0,5,1,7}};
    constexpr size_t maxVertices=200000,maxTriangles=300000;
    std::vector<V> vertices,normals;
    std::vector<uint32_t> colors,indices;
    std::unordered_map<uint64_t,uint32_t> edges;
    std::unordered_set<std::array<uint32_t,3>,TriangleHash> faces;
    const bool colored=!volume.colors.empty();bool capped=false;
    for(int z=0;z<volume.D-1 && !capped;++z)for(int y=0;y<volume.H-1 && !capped;++y)for(int x=0;x<volume.W-1 && !capped;++x) {
        int grid[8];float distance[8];V position[8];bool observed[8];
        bool inside=false,outside=false;
        for(int c=0;c<8;++c) {
            int cx=x+(c&1),cy=y+((c>>1)&1),cz=z+((c>>2)&1);
            grid[c]=volume.idx(cx,cy,cz);distance[c]=volume.sdf[grid[c]];
            observed[c]=volume.weight[grid[c]]>0 && std::isfinite(distance[c]);
            // Canonicalise a near-zero grid value once, for every incident
            // edge. Snapping by edge alpha produces incompatible vertices
            // when edges have different gradients at that same grid point.
            if(observed[c] && std::abs(distance[c])<1e-7f)distance[c]=0;
            position[c]={volume.minX+cx*volume.res,volume.minY+cy*volume.res,volume.minZ+cz*volume.res};
            if(observed[c]) { if(distance[c]<0)inside=true;else outside=true; }
        }
        if(!inside || !outside)continue;
        auto edgeVertex=[&](int a,int b)->uint32_t {
            float alpha=std::clamp(distance[a]/(distance[a]-distance[b]),0.f,1.f);
            uint64_t key=(uint64_t(std::min(grid[a],grid[b]))<<32)|uint32_t(std::max(grid[a],grid[b]));
            // All incident edges meeting an exact zero share the grid vertex.
            if(distance[a]==0)key=(uint64_t(1)<<63)|uint32_t(grid[a]);
            else if(distance[b]==0)key=(uint64_t(1)<<63)|uint32_t(grid[b]);
            auto existing=edges.find(key);if(existing!=edges.end())return existing->second;
            if(vertices.size()>=maxVertices) { capped=true;return UINT32_MAX; }
            uint32_t index=uint32_t(vertices.size());edges[key]=index;
            V point;for(int axis=0;axis<3;++axis)point[axis]=position[a][axis]+alpha*(position[b][axis]-position[a][axis]);
            vertices.push_back(point);normals.push_back({0,0,0});
            if(colored) {
                uint32_t color=0xff000000;
                for(int channel=0;channel<3;++channel) {
                    float ca=float((volume.colors[grid[a]]>>(channel*8))&255),cb=float((volume.colors[grid[b]]>>(channel*8))&255);
                    color|=uint32_t(std::round(ca+alpha*(cb-ca)))<<(channel*8);
                }
                colors.push_back(color);
            }
            return index;
        };
        auto emit=[&](uint32_t a,uint32_t b,uint32_t c,const V& outward) {
            if(capped || a==b || b==c || a==c)return;
            V normal=cross(minus(vertices[b],vertices[a]),minus(vertices[c],vertices[a]));
            if(dot(normal,normal)<1e-20f)return;
            if(dot(normal,outward)<0) { std::swap(b,c);for(float& value:normal)value=-value; }
            std::array<uint32_t,3> key{a,b,c};std::sort(key.begin(),key.end());
            if(!faces.insert(key).second)return;
            if(indices.size()/3>=maxTriangles) { capped=true;return; }
            indices.insert(indices.end(),{a,b,c});
            for(uint32_t v:{a,b,c})for(int axis=0;axis<3;++axis)normals[v][axis]+=normal[axis];
        };
        for(auto& tet:tets) {
            bool valid=true;for(int c:tet)if(!observed[c])valid=false;
            if(!valid)continue;
            int negative[4],positive[4],n=0,p=0;V outward{0,0,0};
            for(int c:tet) {
                if(distance[c]<0)negative[n++]=c;else positive[p++]=c;
            }
            if(n==0 || p==0)continue;
            for(int axis=0;axis<3;++axis) {
                for(int i=0;i<n;++i)outward[axis]+=position[negative[i]][axis]/n;
                for(int i=0;i<p;++i)outward[axis]-=position[positive[i]][axis]/p;
            }
            if(n==1 || p==1) {
                int single=n==1?negative[0]:positive[0];const int* others=n==1?positive:negative;
                uint32_t a=edgeVertex(single,others[0]),b=edgeVertex(single,others[1]),c=edgeVertex(single,others[2]);
                emit(a,b,c,outward);
            } else {
                uint32_t a=edgeVertex(negative[0],positive[0]),b=edgeVertex(negative[0],positive[1]);
                uint32_t c=edgeVertex(negative[1],positive[0]),d=edgeVertex(negative[1],positive[1]);
                emit(a,b,d,outward);emit(a,d,c,outward);
            }
            if(capped)break;
        }
    }
    // Remove unused vertices created by collapsed/duplicate zero crossings.
    std::vector<int> remap(vertices.size(),-1);std::vector<V> compact,unit;
    std::vector<uint32_t> compactColors;
    for(uint32_t& index:indices) {
        if(remap[index]<0) {
            remap[index]=int(compact.size());compact.push_back(vertices[index]);
            V normal=normals[index];float length=std::sqrt(dot(normal,normal));
            if(length>0)for(float& value:normal)value/=length;
            unit.push_back(normal);if(colored)compactColors.push_back(colors[index]);
        }
        index=uint32_t(remap[index]);
    }
    uint32_t count=uint32_t(compact.size()),flags=(colored?3:1)|(capped?4:0);
    std::vector<uint8_t> blob(16+count*(colored?28:24)+indices.size()*4);
    uint32_t header[4]={0x53544D31,count,uint32_t(indices.size()),flags};std::memcpy(blob.data(),header,16);
    size_t offset=16;
    for(auto& point:compact){std::memcpy(blob.data()+offset,point.data(),12);offset+=12;}
    for(auto& normal:unit){std::memcpy(blob.data()+offset,normal.data(),12);offset+=12;}
    if(colored && !compactColors.empty()){std::memcpy(blob.data()+offset,compactColors.data(),compactColors.size()*4);offset+=compactColors.size()*4;}
    if(!indices.empty())std::memcpy(blob.data()+offset,indices.data(),indices.size()*4);
    return blob;
}
