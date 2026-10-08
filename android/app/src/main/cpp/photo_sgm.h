#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <stdexcept>
#include <vector>

namespace structura {
// Preserve all depth hypotheses and the four SGM paths. Store each pixel's
// hypotheses together while evaluating paths, avoiding strided cache misses.
inline std::vector<float> aggregatePackedPhotoCosts(const std::vector<float>& costs,
        const float* gray, int width, int height, int levels) {
    if(width<=0 || height<=0 || levels<=0 || !gray || costs.size()!=size_t(width)*height*levels)
        throw std::runtime_error("Invalid stereo cost volume");
    const int pixels=width*height;
    std::vector<float> sum(costs.size(),0);
    std::vector<float> previous(levels),current(levels);
    for(const auto direction:std::array<std::array<int,2>,4>{{{1,0},{-1,0},{0,1},{0,-1}}}) {
        const bool horizontal=direction[0]!=0;
        const int lines=horizontal?height:width,length=horizontal?width:height;
        for(int line=0;line<lines;++line) {
            std::fill(previous.begin(),previous.end(),0.f);float lastGray=0;
            for(int step=0;step<length;++step) {
                const int coordinate=(direction[0]<0 || direction[1]<0)?length-1-step:step;
                const int x=horizontal?coordinate:line,y=horizontal?line:coordinate,p=y*width+x;
                const float intensity=gray[p],minimum=*std::min_element(previous.begin(),previous.end());
                const float p2=.025f+.25f/(1+40*std::abs(intensity-lastGray));
                const auto offset=size_t(p)*levels;
                for(int d=0;d<levels;++d) {
                    float value=previous[d];
                    if(d>0)value=std::min(value,previous[d-1]+.025f);
                    if(d+1<levels)value=std::min(value,previous[d+1]+.025f);
                    value=std::min(value,minimum+p2);
                    current[d]=costs[offset+d]+(step?value-minimum:0);
                    sum[offset+d]+=current[d]*.25f;
                }
                previous.swap(current);lastGray=intensity;
            }
        }
    }
    return sum;
}

// Legacy depth-major entry point for regression comparison and existing tools.
// Production stereo constructs pixel-major costs directly: only input + output
// volumes are live and neither full-volume transpose is needed.
inline std::vector<float> aggregatePhotoCosts(const std::vector<float>& costs,
        const float* gray, int width, int height, int levels) {
    if(width<=0 || height<=0 || levels<=0 || !gray || costs.size()!=size_t(width)*height*levels)
        throw std::runtime_error("Invalid stereo cost volume");
    const int pixels=width*height;
    constexpr int tile=32;
    std::vector<float> packed(costs.size());
    for(int start=0;start<pixels;start+=tile)
        for(int d=0;d<levels;++d)
            for(int p=start;p<std::min(start+tile,pixels);++p)
                packed[size_t(p)*levels+d]=costs[size_t(d)*pixels+p];
    auto sum=aggregatePackedPhotoCosts(packed,gray,width,height,levels);
    for(int start=0;start<pixels;start+=tile)
        for(int d=0;d<levels;++d)
            for(int p=start;p<std::min(start+tile,pixels);++p)
                packed[size_t(d)*pixels+p]=sum[size_t(p)*levels+d];
    return packed;
}
}
