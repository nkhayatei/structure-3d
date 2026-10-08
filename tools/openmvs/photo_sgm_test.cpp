#include "photo_sgm.h"
#include <chrono>
#include <iostream>
#include <random>
#include <cstring>
std::vector<float> reference(const std::vector<float>& costs,const float* gray,int W,int H,int levels) {
    int N=W*H;std::vector<float> sum(costs.size(),0);
    std::vector<float> previous(levels),current(levels);
    for(auto direction:std::array<std::array<int,2>,4>{{{1,0},{-1,0},{0,1},{0,-1}}}) {
        bool horizontal=direction[0]!=0;int lines=horizontal?H:W,length=horizontal?W:H;
        for(int line=0;line<lines;++line) {
            std::fill(previous.begin(),previous.end(),0.f);float lastGray=0;
            for(int step=0;step<length;++step) {
                int coordinate=(direction[0]<0 || direction[1]<0)?length-1-step:step;
                int x=horizontal?coordinate:line,y=horizontal?line:coordinate,p=y*W+x;
                float intensity=gray[p],minimum=*std::min_element(previous.begin(),previous.end());
                float p2=.025f+.25f/(1+40*std::abs(intensity-lastGray));
                for(int d=0;d<levels;++d) {
                    float value=previous[d];
                    if(d>0)value=std::min(value,previous[d-1]+.025f);
                    if(d+1<levels)value=std::min(value,previous[d+1]+.025f);
                    value=std::min(value,minimum+p2);
                    current[d]=costs[d*N+p]+(step?value-minimum:0);sum[d*N+p]+=current[d]*.25f;
                }
                previous.swap(current);lastGray=intensity;
            }
        }
    }
    return sum;
}
int main() {
    std::mt19937 rng(7901);std::uniform_real_distribution<float> random(0,2);
    for(int trial=0;trial<60;++trial) {
        int W=1+rng()%33,H=1+rng()%35,D=1+rng()%97;
        std::vector<float> gray(W*H),costs(W*H*D);
        for(auto& v:gray)v=trial%3?random(rng):0;
        for(auto& v:costs)v=trial%5?random(rng):2;
        auto before=reference(costs,gray.data(),W,H,D);
        auto after=structura::aggregatePhotoCosts(costs,gray.data(),W,H,D);
        if(std::memcmp(before.data(),after.data(),before.size()*sizeof(float)))throw std::runtime_error("SGM changed measurements");
        std::vector<float> packed(costs.size());
        for(int p=0;p<W*H;++p)for(int d=0;d<D;++d)packed[size_t(p)*D+d]=costs[size_t(d)*W*H+p];
        auto direct=structura::aggregatePackedPhotoCosts(packed,gray.data(),W,H,D);
        for(int p=0;p<W*H;++p)for(int d=0;d<D;++d)
            if(direct[size_t(p)*D+d]!=before[size_t(d)*W*H+p])throw std::runtime_error("Direct packed SGM changed measurements");
    }
    int W=640,H=480,D=96;
    std::vector<float> gray(W*H),costs(W*H*D);
    for(auto& v:gray)v=random(rng);for(auto& v:costs)v=random(rng);
    auto start=std::chrono::steady_clock::now();auto before=reference(costs,gray.data(),W,H,D);
    auto middle=std::chrono::steady_clock::now();auto after=structura::aggregatePhotoCosts(costs,gray.data(),W,H,D);
    auto end=std::chrono::steady_clock::now();
    if(std::memcmp(before.data(),after.data(),before.size()*sizeof(float)))throw std::runtime_error("Large SGM changed measurements");
    std::vector<float> packed(costs.size());
    for(int p=0;p<W*H;++p)for(int d=0;d<D;++d)packed[size_t(p)*D+d]=costs[size_t(d)*W*H+p];
    auto directStart=std::chrono::steady_clock::now();
    auto direct=structura::aggregatePackedPhotoCosts(packed,gray.data(),W,H,D);
    auto directEnd=std::chrono::steady_clock::now();
    for(int p=0;p<W*H;++p)for(int d=0;d<D;++d)
        if(direct[size_t(p)*D+d]!=before[size_t(d)*W*H+p])throw std::runtime_error("Large direct SGM changed measurements");
    std::cout<<"SGM bitwise equivalent: 60 random/flat/degenerate fixtures and 640x480x96. Host seconds reference="
             <<std::chrono::duration<double>(middle-start).count()<<" packed="<<std::chrono::duration<double>(end-middle).count()
             <<" direct="<<std::chrono::duration<double>(directEnd-directStart).count()
             <<" volumeBytesBefore="<<3*costs.size()*sizeof(float)
             <<" volumeBytesDirect="<<2*costs.size()*sizeof(float)<<"\n";
}
