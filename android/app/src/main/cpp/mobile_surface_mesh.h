#pragma once
#include <fstream>
#include <cstdint>
#include <cmath>
#include <string>
#include <stdexcept>
namespace structura {
template<class Mesh> void loadMobileGeometry(Mesh& mesh, const std::string& output) {
    std::ifstream in(output+"/photo_mesh.stm1", std::ios::binary | std::ios::ate);
    const auto bytes=in.tellg(); in.seekg(0);
    uint32_t h[4]{}; in.read(reinterpret_cast<char*>(h),sizeof(h));
    if (!in || h[0]!=0x53544d31 || h[1]<3 || h[1]>2000000 || h[2]<3 ||
        h[2]>12000000 || h[2]%3 || (h[3]&~3u))
        throw std::runtime_error("Invalid mobile geometry header");
    const uint64_t expected=16+uint64_t(h[1])*(12+((h[3]&1)?12:0)+((h[3]&2)?4:0))+uint64_t(h[2])*4;
    if (uint64_t(bytes)!=expected) throw std::runtime_error("Truncated mobile geometry");
    mesh.Release(); mesh.vertices.resize(h[1]);mesh.faces.resize(h[2]/3);
    for(auto& p:mesh.vertices) {
        float v[3]; in.read(reinterpret_cast<char*>(v),sizeof(v));
        if(!std::isfinite(v[0]) || !std::isfinite(v[1]) || !std::isfinite(v[2]))
            throw std::runtime_error("Nonfinite mobile geometry");
        p=typename Mesh::Vertex(v[0],v[1],v[2]);
    }
    in.seekg(uint64_t(h[1])*(((h[3]&1)?12:0)+((h[3]&2)?4:0)),std::ios::cur);
    for(auto& f:mesh.faces)for(int i=0;i<3;++i) {
        uint32_t index;in.read(reinterpret_cast<char*>(&index),4);
        if(index>=h[1])throw std::runtime_error("Invalid mobile face index");f[i]=index;
    }
    if(!in)throw std::runtime_error("Cannot read mobile geometry");
}
}
