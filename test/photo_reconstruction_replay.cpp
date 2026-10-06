// Host replay of the production engine; no alternative reconstruction path.
#include "../android/app/src/main/cpp/photo_reconstruction.h"
#include <iostream>
#include <exception>
int main(int argc,char** argv) {
    if(argc!=4){std::cerr<<"input.sph1 output-directory selection-metres\n";return 2;}
    try {
        reconstructPhotos(argv[1],argv[2],std::stof(argv[3]),[](int n,int total){if(n%8==0 || n==total)std::cout<<"Depth views "<<n<<"/"<<total<<std::endl;});
        std::cout<<"Reconstruction finished; inspect photo_report.json and geometry.\n";
        return 0;
    } catch(const std::exception& e){std::cerr<<"Reconstruction rejected: "<<e.what()<<"\n";return 1;}
}
