#ifndef STRUCTURA_MESHER_TEST
#define STRUCTURA_MESHER_TEST
#endif
#include "../android/app/src/main/cpp/photo_reconstruction.cpp"
#include <cassert>
#include <iostream>
#include "../android/app/src/main/cpp/cap_codes.h"

void checkCapMarkers() {
    auto draw=[](int id) {
        Mat image(200,200,CV_8U,cv::Scalar(255));double r=56;
        cv::circle(image,{100,100},r,cv::Scalar(0),-1,cv::LINE_AA);
        cv::circle(image,{100,100},r*.86,cv::Scalar(255),-1,cv::LINE_AA);
        cv::circle(image,{100,100},r*.18,cv::Scalar(0),-1,cv::LINE_AA);
        for(int bit=0;bit<20;++bit)if(kCapCodes[id]>>bit&1) {
            cv::Point p(100+r*.58*std::cos(bit*2*CV_PI/20),100+r*.58*std::sin(bit*2*CV_PI/20));
            cv::circle(image,p,std::round(r*.07),cv::Scalar(0),-1,cv::LINE_AA);
        }
        return image;
    };
    for(int id=0;id<49;++id) {
        auto image=draw(id);auto found=detectCapMarkers(image);
        if(found.size()!=1 || found[0].id!=id)throw std::runtime_error("Circular marker failed: "+std::to_string(id));
        for(double angle:{17.,83.,161.}) {
            Mat transformed;auto affine=cv::getRotationMatrix2D({100,100},angle,.8);
            cv::warpAffine(image,transformed,affine,image.size(),cv::INTER_LINEAR,cv::BORDER_CONSTANT,cv::Scalar(255));
            auto rotated=detectCapMarkers(transformed);
            if(rotated.size()!=1 || rotated[0].id!=id)throw std::runtime_error("Rotated circular marker failed: "+std::to_string(id));
        }
        Mat mirror;cv::flip(image,mirror,1);assert(detectCapMarkers(mirror).empty());
        Mat affine,decoded;cv::Matx<double,2,3> transform(.68,.12,20,0,.86,10);
        cv::warpAffine(image,affine,Mat(transform),image.size(),cv::INTER_LINEAR,cv::BORDER_CONSTANT,cv::Scalar(255));
        cv::GaussianBlur(affine,affine,{3,3},.5);std::vector<uint8_t> jpeg;
        cv::imencode(".jpg",affine,jpeg,{cv::IMWRITE_JPEG_QUALITY,90});decoded=cv::imdecode(jpeg,cv::IMREAD_GRAYSCALE);
        auto angled=detectCapMarkers(decoded);
        if(angled.size()!=1 || angled[0].id!=id)throw std::runtime_error("Affine JPEG cap marker failed: "+std::to_string(id));
    }
    Mat duplicates(200,400,CV_8U,cv::Scalar(255));draw(12).copyTo(duplicates(cv::Rect(0,0,200,200)));draw(12).copyTo(duplicates(cv::Rect(200,0,200,200)));
    assert(detectCapMarkers(duplicates).empty());assert(detectCapMarkers(Mat(200,200,CV_8U,cv::Scalar(255))).empty());
    // Explicit IDs triangulate under calibrated motion; repeated identical
    // camera poses must fail rather than creating a synthetic head.
    std::vector<View> views(4);
    for(int i=0;i<4;++i) {
        auto& v=views[i];v.R=Matx33d::eye();v.t=Vec3d(-i*.02,0,0);v.K=Matx33d(400,0,320,0,400,240,0,0,1);
        for(int id=0;id<24;id+=2) {
            Vec3d p((id%6-3)*.012,(id/6-2)*.012,.4+.005*(id%3));auto px=project(v,p);
            v.capMarkers.push_back({id,cv::Point2f(px),cv::RotatedRect(cv::Point2f(px),{40,40},0),0});
        }
    }
    auto tracks=capTracks(views);std::set<int> ids,regions;auto center=capTarget(tracks,ids,regions);
    assert(tracks.size()==12 && ids.size()==12 && regions.size()==4 && std::abs(center[2]-.405)<1e-5);
    auto mask=capRegionMask({640,480},views[0].capMarkers);assert(cv::countNonZero(mask)>100 && !mask.at<uint8_t>(0,0));
    Mat wide(1000,1920,CV_8U,cv::Scalar(255));draw(12).copyTo(wide(cv::Rect(900,400,200,200)));
    auto scaled=detectCapMarkersForCapture(wide);
    assert(scaled.size()==1 && scaled[0].id==12);
    assert(cv::norm(scaled[0].center-cv::Point2f(1000,500))<1);
    for(auto& v:views)v.t=Vec3d(0,0,0);
    assert(capTracks(views).empty());bool rejected=false;try {capTarget({},ids,regions);}catch(const std::runtime_error&){rejected=true;}assert(rejected);
    std::cout<<"49 circular IDs, rotation, reflection rejection, duplicates and calibrated cap tracks passed.\n";
}

int main() {
    checkCapMarkers();
    auto axial=rayDepthInterval(Vec3d(0,0,0),Vec3d(0,0,1),Vec3d(0,0,.2),.04,.08,.5);
    assert(std::abs(axial[0]-.16)<1e-9 && std::abs(axial[1]-.24)<1e-9);
    auto side=rayDepthInterval(Vec3d(0,0,0),Vec3d(.3,0,1),Vec3d(0,0,.2),.04,.08,.5);
    assert(side[0]==0 && side[1]==0); // entirely misses target; no disparity may win
    auto partialRay=rayDepthInterval(Vec3d(0,0,0),Vec3d(.2,0,1),Vec3d(0,0,.2),.04,.08,.5);
    assert(std::abs(partialRay[0]-.16)<1e-9 && std::abs(partialRay[1]-.2)<1e-9);
    auto behind=rayDepthInterval(Vec3d(0,0,.3),Vec3d(0,0,1),Vec3d(0,0,.2),.04,.08,.5);
    assert(behind[0]==0 && behind[1]==0);
    auto inside=rayDepthInterval(Vec3d(0,0,.2),Vec3d(0,0,-1),Vec3d(0,0,.2),.04,.001,.5);
    assert(std::abs(inside[0]-.001)<1e-9 && std::abs(inside[1]-.04)<1e-9);
    // A sparse but verified measurement has a pixel footprint in fusion.
    // Missing pixels and foreground/background discontinuities stay empty.
    Mat sparse=Mat::zeros(9,9,CV_32F);sparse.at<float>(4,4)=.3f;
    assert(sampleSurfaceDepth(sparse,4.1,4.1)==0);
    assert(std::abs(sampleFusionDepth(sparse,4.1,4.1)-.3f)<1e-6);
    assert(sampleFusionDepth(sparse,5.1,4.1)==0);
    sparse.at<float>(4,5)=.5f;
    assert(sampleFusionDepth(sparse,4.1,4.1)==0);
    TSDFVolume denoised(-.02,.02,-.02,.02,-.02,.02,.002);
    double beforeError=0,afterError=0;int denoisedCount=0;
    for(int z=0;z<denoised.D;++z)for(int y=0;y<denoised.H;++y)for(int x=0;x<denoised.W;++x) {
        int i=denoised.idx(x,y,z);
        float ideal=(denoised.minZ+z*denoised.res)/denoised.truncDist;
        denoised.sdf[i]=ideal+((x+y+z)%2?.08f:-.08f);denoised.weight[i]=5;
    }
    int hole=denoised.idx(denoised.W/2,denoised.H/2,denoised.D/2);
    denoised.weight[hole]=0;denoised.sdf[hole]=1;
    auto original=denoised.sdf;
    regularizePhotoVolume(denoised);
    for(int z=2;z<denoised.D-2;++z)for(int y=2;y<denoised.H-2;++y)for(int x=2;x<denoised.W-2;++x) {
        int i=denoised.idx(x,y,z);if(denoised.weight[i]==0)continue;
        float ideal=(denoised.minZ+z*denoised.res)/denoised.truncDist;
        beforeError+=std::pow(original[i]-ideal,2);afterError+=std::pow(denoised.sdf[i]-ideal,2);++denoisedCount;
    }
    assert(denoisedCount>100 && afterError<beforeError*.5);
    assert(denoised.weight[hole]==0 && denoised.sdf[hole]==1);
    // A single missing voxel inside a measured plane can be interpolated, but
    // two adjacent missing voxels and a real through-aperture cannot grow shut.
    TSDFVolume gaps(-.02,.02,-.02,.02,-.02,.02,.002);
    gaps.colors.assign(gaps.sdf.size(),0xff785634);
    for(int z=0;z<gaps.D;++z)for(int y=0;y<gaps.H;++y)for(int x=0;x<gaps.W;++x) {
        int id=gaps.idx(x,y,z);gaps.weight[id]=4;
        gaps.sdf[id]=(gaps.minZ+z*gaps.res)/gaps.truncDist;
    }
    int gx=gaps.W/2,gy=gaps.H/2,gz=gaps.D/2;
    int isolated=gaps.idx(gx,gy,gz),pairA=gaps.idx(gx-5,gy,gz),pairB=gaps.idx(gx-4,gy,gz);
    for(int id:{isolated,pairA,pairB}) {gaps.weight[id]=0;gaps.sdf[id]=1;}
    assert(interpolateIsolatedMeasuredGaps(gaps)==1);
    assert(std::abs(gaps.sdf[isolated]-(gaps.minZ+gz*gaps.res)/gaps.truncDist)<1e-6);
    assert(gaps.colors[isolated]==0xff785634 && gaps.weight[isolated]==1);
    assert(gaps.weight[pairA]==0 && gaps.weight[pairB]==0);
    for(int z=0;z<gaps.D;++z)for(int y=gy-2;y<=gy+2;++y)for(int x=gx-2;x<=gx+2;++x)
        gaps.weight[gaps.idx(x,y,z)]=0;
    assert(interpolateIsolatedMeasuredGaps(gaps)==0);
    // A measured table surrounds the target, while its reflection lies below
    // the plane. Neither a small box top nor a missing/one-sided floor may
    // trigger a cut. Nothing is fitted to a generic head or box shape.
    std::vector<float> table;
    for(int z=-40;z<=40;++z)for(int x=-40;x<=40;++x) {
        table.insert(table.end(),{x*.003f,-.05f+float(.0002*std::sin(x+z)),z*.003f});
        if(std::abs(x)<9 && std::abs(z)<9)table.insert(table.end(),{x*.003f,-.09f,z*.003f});
    }
    auto floor=measuredSupportPlane(table,Vec3d(0,0,0),.3,.003);
    assert(floor.valid && std::abs(floor.offset+.05)<.001 && floor.samples>600);
    assert(floor.above(Vec3d(0,.02,0)) && !floor.above(Vec3d(0,-.09,0)));
    assert(!measuredSupportPlane(table,Vec3d(0,-.045,0),.3,.003).valid); // thin target
    // A hollow/shallow object's aimed centre can lie below the tabletop. The
    // fallback requires a separate measured raised object, in all quadrants.
    assert(!measuredSupportPlane(table,Vec3d(0,-.055,0),.3,.003).valid);
    auto shallow=table;
    for(int z=-15;z<=15;++z)for(int x=-15;x<=15;++x)
        shallow.insert(shallow.end(),{x*.002f,-.038f,z*.002f});
    auto shallowFloor=measuredSupportPlane(shallow,Vec3d(0,-.055,0),.3,.003);
    assert(shallowFloor.valid && std::abs(shallowFloor.offset+.05)<.001);
    assert(shallowFloor.above(Vec3d(0,-.038,0)) && !shallowFloor.above(Vec3d(0,-.05,0)));
    std::vector<float> narrow;
    for(int z=-15;z<=15;++z)for(int x=-15;x<=15;++x)narrow.insert(narrow.end(),{x*.002f,-.05f,z*.002f});
    assert(!measuredSupportPlane(narrow,Vec3d(0,0,0),.3,.003).valid);
    std::vector<float> oneSide;
    for(int z=-40;z<=40;++z)for(int x=0;x<=40;++x)oneSide.insert(oneSide.end(),{x*.003f,-.05f,z*.003f});
    assert(!measuredSupportPlane(oneSide,Vec3d(0,0,0),.3,.003).valid);
    for(int z=-15;z<=15;++z)for(int x=-15;x<=15;++x)
        oneSide.insert(oneSide.end(),{x*.002f,-.038f,z*.002f});
    assert(!measuredSupportPlane(oneSide,Vec3d(0,-.055,0),.3,.003).valid);
    View segmentedView;segmentedView.R=Matx33d::eye();segmentedView.t=Vec3d(0,0,0);
    segmentedView.K=Matx33d(100,0,50,0,100,50,0,0,1);
    segmentedView.gray=Mat::zeros(100,100,CV_32F);
    segmentedView.rgb=Mat(100,100,CV_8UC3,cv::Scalar(20,20,20));
    segmentedView.depth=Mat(100,100,CV_32F,cv::Scalar(.2f));
    cv::circle(segmentedView.rgb,{50,50},25,cv::Scalar(220,120,40),-1);
    Mat supported=segmentedView.depth.clone();SupportPlane maskFloor{Vec3d(0,-1,0),-.055,.003,1000,true};
    bool applied=false;int rejectedPixels=isolateObjectImage(segmentedView,supported,maskFloor,Vec3d(0,0,.2),.3,applied);
    assert(applied && rejectedPixels>1000);
    assert(supported.at<float>(50,50)==.2f && supported.at<float>(45,45)==.2f);
    assert(supported.at<float>(80,5)==0); // measured support, not merely dark RGB
    supported=segmentedView.depth.clone();
    // Unoccupied image edges provide background only when no measured support
    // plane is present. A measured object touching the frame is not hard-cut.
    segmentedView.depth.row(0).setTo(0);segmentedView.depth.row(99).setTo(0);
    segmentedView.depth.col(0).setTo(0);segmentedView.depth.col(99).setTo(0);
    supported=segmentedView.depth.clone();
    assert(isolateObjectImage(segmentedView,supported,SupportPlane{},Vec3d(0,0,.2),.3,applied)>1000 && applied);
    assert(supported.at<float>(50,50)==.2f && supported.at<float>(40,5)==0);
    segmentedView.depth.setTo(.2f);supported=segmentedView.depth.clone();
    assert(isolateObjectImage(segmentedView,supported,SupportPlane{},Vec3d(0,0,.2),.3,applied)==0 && !applied);
    supported=segmentedView.depth.clone();
    assert(isolateObjectImage(segmentedView,supported,SupportPlane{},Vec3d(1,0,.2),.3,applied)==0 && !applied);
    // A dark raised shell with white contents is not the same as a dark table.
    // A valid two-view checked depth must survive colour segmentation even
    // where its RGB is identical to the measured background support.
    View hollow;hollow.R=Matx33d(1,0,0,0,0,1,0,-1,0);hollow.t=Vec3d(0,0,.25);
    hollow.K=Matx33d(140,0,50,0,140,50,0,0,1);
    hollow.gray=Mat::zeros(100,100,CV_32F);
    hollow.rgb=Mat(100,100,CV_8UC3,cv::Scalar(30,30,30));
    hollow.depth=Mat(100,100,CV_32F,cv::Scalar(.25f));
    cv::circle(hollow.depth,{50,50},25,cv::Scalar(.225),-1);
    cv::circle(hollow.rgb,{50,50},10,cv::Scalar(235,235,235),-1);
    auto hollowChecked=hollow.depth.clone();SupportPlane tabletop{Vec3d(0,1,0),0,.003,1000,true};
    assert(isolateObjectImage(hollow,hollowChecked,tabletop,Vec3d(0,-.006,0),.25,applied)>1000 && applied);
    assert(hollowChecked.at<float>(50,50)>.22f);
    assert(hollowChecked.at<float>(50,70)>.22f); // dark raised rim
    assert(hollowChecked.at<float>(50,85)==0); // same RGB, measured table
    // Segmentation preserves geometry but never supplies missing measurements.
    hollowChecked.at<float>(50,70)=0;
    isolateObjectImage(hollow,hollowChecked,tabletop,Vec3d(0,-.006,0),.25,applied);
    assert(hollowChecked.at<float>(50,70)==0);
    hollow.depth.at<float>(50,70)=.25f; // initial stereo confused rim with table
    hollowChecked.at<float>(50,70)=.225f; // corrected by independent views
    isolateObjectImage(hollow,hollowChecked,tabletop,Vec3d(0,-.006,0),.25,applied);
    assert(hollowChecked.at<float>(50,70)>.22f);
    std::cout<<"Measured support removal, reflection exclusion and conservative floor rejection passed.\n";
    // The first eight views see background/blank faces. Printed foreground in
    // later views must still seed the selection, without weakening support.
    std::vector<View> lateViews(16);
    for(auto& camera:lateViews) {
        camera.R=Matx33d::eye();camera.t=Vec3d(0,0,0);
        camera.rgb=Mat::zeros(480,640,CV_8UC3);
    }
    std::vector<Track> lateTracks;
    for(int j=0;j<12;++j) {
        Track track{Vec3d(0,0,.24+(j%3)*.001),{}};
        for(int i=9;i<16;++i)track.obs.push_back({i,{320.+j,240.}});
        lateTracks.push_back(track);
    }
    Vec3d lateCenter;int lateSeed=-1,lateSupport=0;double lateDepth=0;
    assert(estimateFeatureTarget(lateViews,lateTracks,lateCenter,lateSeed,lateDepth,lateSupport));
    assert(lateSeed==9 && lateSupport==12 && std::abs(lateCenter[2]-.241)<.002);
    lateTracks.resize(7);lateSeed=-1;
    assert(!estimateFeatureTarget(lateViews,lateTracks,lateCenter,lateSeed,lateDepth,lateSupport));
    // Noisy/repeated feature matches must not rewrite a metric AR camera path.
    // These observations deliberately demand a large correction in one view.
    std::vector<View> posed(5);
    for(int i=0;i<5;++i) {
        auto& camera=posed[i];camera.K=Matx33d(400,0,320,0,400,240,0,0,1);
        camera.R=camera.initialR=Matx33d::eye();
        camera.t=camera.initialT=Vec3d(-i*.02,0,0);
        camera.rvec=camera.initialRv=Vec3d(0,0,0);
    }
    std::vector<Track> noisy;
    for(int j=0;j<80;++j) {
        Track track{Vec3d((j%10-5)*.012,(j/10-4)*.012,.25+(j%3)*.01),{}};
        for(int i=0;i<5;++i) {
            auto pixel=project(posed[i],track.point);
            if(i==3)pixel+=cv::Point2d(60+5*std::sin(j),25);
            track.obs.push_back({i,pixel});
        }
        noisy.push_back(track);
    }
    // Match unions may contain a repeated label in one photograph. A majority
    // of correct calibrated rays must recover the true point and discard that
    // observation BEFORE it can drag the camera to the 25 mm correction limit.
    std::vector<Track> supportedTracks;
    for(const auto& track:noisy) {
        Track recovered;assert(supportedFeatureTrack(posed,track.obs,recovered));
        assert(cv::norm(recovered.point-track.point)<1e-8);
        assert(recovered.obs.size()==4);
        for(const auto& o:recovered.obs)assert(o.view!=3);
        supportedTracks.push_back(std::move(recovered));
    }
    refine(posed,supportedTracks);
    for(const auto& camera:posed)assert(cv::norm(camera.center()+camera.initialR.t()*camera.initialT)<1e-8);
    auto stationary=posed;
    for(auto& camera:stationary)camera.t=Vec3d(0,0,0);
    Track rejectedTrack;
    assert(!supportedFeatureTrack(stationary,noisy.front().obs,rejectedTrack));
    auto impossible=noisy.front().obs;
    for(size_t i=0;i<impossible.size();++i)impossible[i].pixel+=cv::Point2d(i*83,i*i*51);
    assert(!supportedFeatureTrack(posed,impossible,rejectedTrack));
    std::cout<<"Robust feature initialization recovers metric truth, rejects repeated-label outliers and zero-baseline unions.\n";
    refine(posed,noisy);
    for(auto& camera:posed) {
        assert(cv::norm(camera.center()+camera.initialR.t()*camera.initialT)<=.0250001);
        assert(cv::norm(rodrigues(camera.R*camera.initialR.t()))<=.0500001);
    }
    std::vector<View> aimed(24);
    for(int i=0;i<24;++i) {
        auto& camera=aimed[i];double angle=i*2*CV_PI/24;
        Vec3d origin(.3*std::cos(angle),0,.3*std::sin(angle));
        Vec3d forward=-origin/cv::norm(origin),up(0,-1,0);
        Vec3d right=up.cross(forward);right/=cv::norm(right);up=forward.cross(right);
        camera.R=Matx33d(right[0],right[1],right[2],up[0],up[1],up[2],forward[0],forward[1],forward[2]);
        camera.t=-camera.R*origin;camera.K=Matx33d(400,0,320,0,400,240,0,0,1);
        camera.rgb=Mat::zeros(480,640,CV_8UC3);
    }
    Vec3d aim;
    assert(estimateAimTarget(aimed,.15,aim));assert(cv::norm(aim)<.00001);
    for(auto& camera:aimed){camera.R=Matx33d::eye();camera.t=Vec3d(0,0,0);}
    assert(!estimateAimTarget(aimed,.15,aim));
    // Revisiting a viewpoint much later still provides a geometric stereo pair.
    std::vector<View> revisits(14);
    for(int i=0;i<14;++i) {
        auto& camera=revisits[i];camera.R=Matx33d::eye();
        camera.K=Matx33d(400,0,320,0,400,240,0,0,1);
        camera.rgb=Mat::zeros(480,640,CV_8UC3);camera.t=Vec3d(0,0,0);
        camera.time=i*5000;
    }
    revisits[12].t=Vec3d(-.025,0,0);revisits[13].t=Vec3d(.025,0,0);
    auto partners=neighbors(revisits,0,Vec3d(0,0,.25));
    assert(partners.size()==2 && std::find(partners.begin(),partners.end(),12)!=partners.end());
    assert(std::find(partners.begin(),partners.end(),13)!=partners.end());
    // Interpolation must preserve discontinuities and missing measurements.
    Mat localDepth(4,4,CV_32F,cv::Scalar(.2f));
    assert(std::abs(sampleSurfaceDepth(localDepth,1.5,1.5)-.2)<1e-6);
    localDepth.at<float>(2,2)=.4f;assert(sampleSurfaceDepth(localDepth,1.5,1.5)==0);
    localDepth.setTo(0);localDepth.at<float>(1,1)=.2f;
    assert(sampleSurfaceDepth(localDepth,1.5,1.5)==0);
    // A photographed plane with camera translation has metric depth; rotating
    // in place has no triangulation baseline and must not generate a surface.
    std::vector<View> views(3);
    for(int i=0;i<3;++i) {
        auto& v=views[i];v.K=Matx33d(400,0,320,0,400,240,0,0,1);v.R=Matx33d::eye();
        v.t=Vec3d((i==1?-.025:i==2?.025:0),0,0);v.time=i*500;
        v.rgb=Mat::zeros(480,640,CV_8UC3);v.gray=Mat(240,320,CV_32F);
        auto k=smallK(v);auto C=v.center();
        for(int y=0;y<240;++y)for(int x=0;x<320;++x) {
            double X=(x-k(0,2))*.2/k(0,0)+C[0],Y=(y-k(1,2))*.2/k(1,1);
            v.gray.at<float>(y,x)=float(.5+.12*std::sin(800*X)+.1*std::cos(570*Y)+.08*std::sin(1300*X+900*Y));
        }
        cv::boxFilter(v.gray,v.mean,-1,{7,7});cv::boxFilter(v.gray.mul(v.gray),v.variance,-1,{7,7});v.variance-=v.mean.mul(v.mean);
    }
    Mat d=stereo(views,0,.14,.30,Vec3d(0,0,.2),.1);std::vector<double> values;
    for(int y=40;y<200;++y)for(int x=55;x<265;++x)if(d.at<float>(y,x)>0)values.push_back(d.at<float>(y,x));
    assert(values.size()>5000);assert(std::abs(median(values)-.2)<.004);
    Vec3d visibleFace(0,0,.2),nearCentre(0,0,.03);
    assert(cv::countNonZero(stereo(views,0,.14,.30,nearCentre,.25))==0);
    auto visible=stereo(views,0,.14,.30,nearCentre,.25,&visibleFace);
    assert(cv::countNonZero(visible)>5000);
    for(auto& v:views)v.t=Vec3d(0,0,0);
    assert(cv::countNonZero(stereo(views,0,.14,.30,Vec3d(0,0,.2),.1))==0);

    // A supported planar hole may be regularised, but outside its measured hull
    // and at a textured hole the provider must preserve missing depth.
    auto& v=views[0];v.depth=Mat::zeros(240,320,CV_32F);v.variance=Mat::zeros(240,320,CV_32F);
    for(int y=50;y<190;++y)for(int x=80;x<240;++x)
        if(!(x>=130 && x<190 && y>=100 && y<140))v.depth.at<float>(y,x)=.2f;
    v.variance.at<float>(120,160)=.01f;
    int filled=completeMeasuredPlanes(v,Vec3d(0,0,.2),.1);
    assert(filled>1500);assert(v.depth.at<float>(115,150)>.19f);
    assert(v.depth.at<float>(120,160)==0);assert(v.depth.at<float>(20,20)==0);
    // Global completion needs measured support from three viewpoints and
    // consistent photo colours. It must never invent an opposite box face.
    std::vector<float> planePoints;std::vector<int> planeViews;
    for(int i=0;i<3;++i) {
        views[i].t=Vec3d((i-1)*.01,0,0);
        views[i].rgb=Mat(480,640,CV_8UC3,cv::Scalar(80,120,180));
        views[i].depth=Mat(240,320,CV_32F,cv::Scalar(.2f));
        for(int y=0;y<40;++y)for(int x=0;x<40;++x) {
            planePoints.insert(planePoints.end(),{float((x-20)*.002),float((y-20)*.002),.2f});
            planeViews.push_back(i);
        }
    }
    std::vector<uint8_t> empty(16);uint32_t header[4]={0x53544D31,0,0,3};std::memcpy(empty.data(),header,16);
    int patches=0;auto completed=planarPatches(empty,views,planePoints,planeViews,.002f,patches);
    uint32_t count=0,indices=0;std::memcpy(&count,completed.data()+4,4);std::memcpy(&indices,completed.data()+8,4);
    assert(patches==1 && indices>3000);
    for(uint32_t i=0;i<count;++i) {
        float p[3];std::memcpy(p,completed.data()+16+i*12,12);
        assert(std::abs(p[2]-.2f)<.0001f);
        assert(std::abs(p[0])<=.041f && std::abs(p[1])<=.041f);
    }
    for(uint32_t i=0;i<indices;++i) {
        uint32_t index;std::memcpy(&index,completed.data()+16+count*28+i*4,4);assert(index<count);
    }
    // Its centroid lies on the fitted plane, but the measured face slopes
    // through that plane. Planar completion must not erase this curved rim.
    std::vector<uint8_t> rim(16+3*28+3*4);
    const uint32_t rimHeader[4]={0x53544D31,3,3,3},rimIndex[3]={0,2,1};
    const float rimPosition[9]={-.003f,-.003f,.198f,.003f,-.003f,.198f,0,.003f,.204f};
    const float rimNormal[9]={0,0,-1,0,0,-1,0,0,-1};const uint32_t rimColor[3]={0xff303030,0xff303030,0xff303030};
    std::memcpy(rim.data(),rimHeader,16);std::memcpy(rim.data()+16,rimPosition,36);
    std::memcpy(rim.data()+52,rimNormal,36);std::memcpy(rim.data()+88,rimColor,12);std::memcpy(rim.data()+100,rimIndex,12);
    patches=0;auto retainedRim=planarPatches(rim,views,planePoints,planeViews,.002f,patches);
    assert(patches==1);uint32_t rimVertices=0,rimIndices=0;
    std::memcpy(&rimVertices,retainedRim.data()+4,4);std::memcpy(&rimIndices,retainedRim.data()+8,4);
    bool retained=false;
    for(uint32_t i=0;i<rimIndices;i+=3) {
        uint32_t face[3];std::memcpy(face,retainedRim.data()+16+rimVertices*28+i*4,12);
        if(face[0]==0 && face[1]==2 && face[2]==1)retained=true;
    }
    assert(retained);
    for(auto& view:views)view.depth.setTo(.1f); // another surface occludes the plane
    patches=0;auto rejected=planarPatches(empty,views,planePoints,planeViews,.002f,patches);
    std::memcpy(&indices,rejected.data()+8,4);assert(patches==0 && indices==0);
    for(auto& view:views)view.depth.setTo(0); // matching colour, no measured surface
    patches=0;auto unknown=planarPatches(empty,views,planePoints,planeViews,.002f,patches);
    std::memcpy(&indices,unknown.data()+8,4);assert(patches==0 && indices==0);
    for(auto& view:views)view.depth.setTo(.2f);
    std::fill(planeViews.begin(),planeViews.end(),0);
    patches=0;assert(planarPatches(empty,views,planePoints,planeViews,.002f,patches)==empty);

    // Every viewpoint, including the last/backside, must contribute after a
    // dense early face would have exhausted the old 200k-point global cap.
    std::vector<float> sampledPoints;std::vector<uint32_t> sampledColors;std::vector<int> sampledViews;
    Mat dense(240,320,CV_32F,cv::Scalar(.2f));
    for(int i=0;i<160;++i) {
        assert(appendCheckedSamples(views[0],dense,240*320,i,1250,
               sampledPoints,sampledColors,sampledViews)==1250);
    }
    assert(sampledViews.size()==200000 && sampledPoints.size()==600000);
    assert(sampledViews.front()==0 && sampledViews.back()==159);
    for(int i=0;i<160;++i)assert(std::count(sampledViews.begin(),sampledViews.end(),i)==1250);
    auto k=smallK(views[0]);
    assert(sampledPoints[1]<-.10f && sampledPoints[1249*3+1]>.10f); // both ends of the image
    sampledPoints.clear();sampledColors.clear();sampledViews.clear();
    assert(appendCheckedSamples(views[0],Mat::zeros(240,320,CV_32F),0,0,1250,
           sampledPoints,sampledColors,sampledViews)==0);
    // A measured curved surface, integrated from independent analytic camera
    // depth maps. No planar completion, sphere fit, or hole filling is used.
    const double radius=.055;
    TSDFVolume sphere(-.066f,.066f,-.066f,.066f,-.066f,.066f,.0025f);
    sphere.colors.assign(sphere.sdf.size(),0xff808080);
    for(int row=0;row<3;++row)for(int i=0;i<12;++i) {
        double angle=i*2*CV_PI/12,elevation=(row-1)*.55;
        Vec3d origin(.25*std::cos(elevation)*std::cos(angle),.25*std::sin(elevation),.25*std::cos(elevation)*std::sin(angle));
        View camera;Vec3d forward=-origin/cv::norm(origin),up(0,-1,0);
        Vec3d right=up.cross(forward);right/=cv::norm(right);up=forward.cross(right);
        camera.R=Matx33d(right[0],right[1],right[2],up[0],up[1],up[2],forward[0],forward[1],forward[2]);
        camera.t=-camera.R*origin;camera.K=Matx33d(250,0,160,0,250,120,0,0,1);
        camera.rgb=Mat(240,320,CV_8UC3,cv::Scalar(90,130,170));camera.gray=Mat::zeros(48,64,CV_32F);
        Mat measured=Mat::zeros(48,64,CV_32F);auto calibration=smallK(camera);
        for(int y=0;y<48;++y)for(int x=0;x<64;++x) {
            auto direction=camera.R.t()*Vec3d((x-calibration(0,2))/calibration(0,0),(y-calibration(1,2))/calibration(1,1),1);
            double a=direction.dot(direction),b=2*origin.dot(direction),c=origin.dot(origin)-radius*radius;
            double discriminant=b*b-4*a*c;if(discriminant<=0)continue;
            measured.at<float>(y,x)=float((-b-std::sqrt(discriminant))/(2*a));
        }
        integrate(sphere,camera,measured);
    }
    auto curved=meshVolume(sphere);uint32_t curvedVertices=0,curvedIndices=0;
    std::memcpy(&curvedVertices,curved.data()+4,4);std::memcpy(&curvedIndices,curved.data()+8,4);
    assert(curvedVertices>1500 && curvedIndices>4500);
    double squared=0,maximum=0;
    for(uint32_t i=0;i<curvedVertices;++i) {
        float position[3];std::memcpy(position,curved.data()+16+i*12,12);
        double error=std::abs(cv::norm(Vec3d(position[0],position[1],position[2]))-radius);
        squared+=error*error;maximum=std::max(maximum,error);
    }
    double rms=std::sqrt(squared/curvedVertices);
    assert(rms<.0025 && maximum<.006);
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO,"NativePhotoGeometryTest",
        "Ideal synthetic sphere: %u vertices; radial RMS %.3f mm; maximum %.3f mm (not phone accuracy)",
        curvedVertices,rms*1000,maximum*1000);
#endif
    std::cout<<"Synthetic measured sphere: "<<curvedVertices<<" vertices, radial RMS "<<rms*1000<<" mm, max "<<maximum*1000<<" mm.\n";
    // A fully observed analytic field must have a closed, conforming surface:
    // every triangle edge appears exactly twice across cube/tetra boundaries.
    TSDFVolume exact(-.06f,.06f,-.06f,.06f,-.06f,.06f,.004f);
    for(int z=0;z<exact.D;++z)for(int y=0;y<exact.H;++y)for(int x=0;x<exact.W;++x) {
        int id=exact.idx(x,y,z);
        exact.sdf[id]=float(.04-cv::norm(Vec3d(exact.minX+x*exact.res,exact.minY+y*exact.res,exact.minZ+z*exact.res)));
        exact.weight[id]=1;
    }
    auto closed=meshVolume(exact);uint32_t closedVertices=0,closedIndices=0;
    std::memcpy(&closedVertices,closed.data()+4,4);std::memcpy(&closedIndices,closed.data()+8,4);
    std::map<uint64_t,int> edgeCounts;
    for(uint32_t i=0;i<closedIndices;i+=3) {
        uint32_t face[3];std::memcpy(face,closed.data()+16+closedVertices*24+i*4,12);
        for(int j=0;j<3;++j) {
            assert(face[j]<closedVertices && face[j]!=face[(j+1)%3]);
            uint32_t a=std::min(face[j],face[(j+1)%3]),b=std::max(face[j],face[(j+1)%3]);
            ++edgeCounts[(uint64_t(a)<<32)|b];
        }
    }
    assert(!edgeCounts.empty());for(auto edge:edgeCounts)assert(edge.second==2);
    for(uint32_t i=0;i<closedVertices;++i) {
        float p[3],normal[3];std::memcpy(p,closed.data()+16+i*12,12);
        std::memcpy(normal,closed.data()+16+closedVertices*12+i*12,12);
        assert(Vec3d(p[0],p[1],p[2]).dot(Vec3d(normal[0],normal[1],normal[2]))>0);
    }
    // Re-extract a changed field: stale cell/vertex indices must not create
    // invalid triangles after a section becomes unobserved.
    for(int z=0;z<sphere.D;++z)for(int y=0;y<sphere.H;++y)for(int x=sphere.W/2;x<sphere.W;++x)
        sphere.weight[sphere.idx(x,y,z)]=0;
    auto partial=meshVolume(sphere);uint32_t partialVertices=0,partialIndices=0;
    std::memcpy(&partialVertices,partial.data()+4,4);std::memcpy(&partialIndices,partial.data()+8,4);
    for(uint32_t i=0;i<partialIndices;++i) {
        uint32_t index;std::memcpy(&index,partial.data()+16+partialVertices*28+i*4,4);
        assert(index<partialVertices);
    }
    // The environment point-depth path uses the same extractor, but a different
    // integrator. Revisited measurements remain bounded and preserve scale.
    TSDFVolume room(-.06f,.06f,-.06f,.06f,.17f,.23f,.005f);
    float point[3]={0,0,.2f},origin[3]={0,0,0};
    for(int i=0;i<100;++i)room.addPointsAsTSDF(point,1,origin);
    assert(*std::max_element(room.weight.begin(),room.weight.end())<=65);
    for(int y=-20;y<=20;++y)for(int x=-20;x<=20;++x) {
        float measured[3]={x*.0025f,y*.0025f,.2f};
        float camera[3]={measured[0],measured[1],0};
        room.addPointsAsTSDF(measured,1,camera);
    }
    point[0]=std::numeric_limits<float>::quiet_NaN();room.addPointsAsTSDF(point,1,origin);
    auto roomMesh=meshVolume(room);uint32_t roomVertices=0,roomIndices=0;
    std::memcpy(&roomVertices,roomMesh.data()+4,4);std::memcpy(&roomIndices,roomMesh.data()+8,4);
    assert(roomVertices>100 && roomIndices>300);
    for(uint32_t i=0;i<roomVertices;++i) {
        float position[3];std::memcpy(position,roomMesh.data()+16+i*12,12);
        assert(std::abs(position[2]-.2f)<.001);
    }
    std::cout<<"Known depth, revisited stereo partners, zero baseline, supported planar completion and occlusion rejection passed.\n";
    return 0;
}
