#include "mobile_surface_mesh.h"
#include <vector>
#include <array>
#include <iostream>
#include <limits>
#include <cstring>
#include <filesystem>
struct FixtureMesh {
    struct Vertex {
        float x,y,z;
        Vertex():x(0),y(0),z(0){}
        Vertex(float a,float b,float c):x(a),y(b),z(c){}
    };
    std::vector<Vertex> vertices;
    std::vector<std::array<unsigned,3>> faces;
    void Release(){vertices.clear();faces.clear();}
};
void check(bool condition){if(!condition)throw std::runtime_error("Reader regression");}
int main() {
    const std::string directory="build/mobile-mesh-fixture";
    check(std::filesystem::create_directory(directory));
    const std::string path=directory+"/photo_mesh.stm1";
    auto write=[&](uint32_t flags,float last,uint32_t index,bool truncate) {
        std::ofstream out(path,std::ios::binary);
        uint32_t h[4]={0x53544d31,3,3,flags};out.write((char*)h,16);
        float xyz[9]={0,0,0,.1f,0,0,0,.1f,last};out.write((char*)xyz,36);
        if(flags&1)out.write((char*)xyz,36);
        if(flags&2){uint32_t colors[3]={1,2,3};out.write((char*)colors,12);}
        uint32_t face[3]={0,1,index};out.write((char*)face,truncate?8:12);
    };
    FixtureMesh mesh;
    for(auto flags:{0u,1u,2u,3u}) {
        write(flags,0,2,false);structura::loadMobileGeometry(mesh,directory);
        check(mesh.vertices.size()==3 && mesh.faces.size()==1);
        check(mesh.vertices[1].x==.1f && mesh.vertices[2].y==.1f);
        check(mesh.faces[0][2]==2);
    }
    auto rejects=[&] {try{structura::loadMobileGeometry(mesh,directory);return false;}catch(const std::runtime_error&){return true;}};
    write(3,0,2,true);check(rejects());
    write(3,0,3,false);check(rejects());
    write(3,std::numeric_limits<float>::quiet_NaN(),2,false);check(rejects());
    write(4,0,2,false);check(rejects());
    std::remove(path.c_str());
    std::filesystem::remove(directory);
    std::cout<<"Mobile geometry reader passed: positions/topology preserved, flags 0..3, truncated/nonfinite/out-of-range rejected\n";
}
