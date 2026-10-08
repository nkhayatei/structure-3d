#include "photo_reconstruction.h"
#include "tsdf_volume.h"
#include "photo_sgm.h"
#include "cap_markers.h"
#include <opencv2/calib3d.hpp>
#include <opencv2/features2d.hpp>
#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>
#include <array>
#include <fstream>
#include <numeric>
#include <map>
#include <set>
#include <stdexcept>
#include <chrono>
#include <sstream>
#include <cstring>
#ifdef STRUCTURA_OPENMVS_INPUT
#define _USE_OPENCV
#define _INTERFACE_NAMESPACE StructuraMvsInput
#include <MVS/Interface.h>
#undef _INTERFACE_NAMESPACE
#undef _USE_OPENCV
#endif
#ifdef __ANDROID__
#include <jni.h>
#endif

namespace {
using cv::Mat; using cv::Matx33d; using cv::Vec3d;
struct View {
    std::string sourcePath;
    cv::Size sourceSize;
    Mat rgb, gray, mean, variance, descriptors, depth, capMask;
    std::vector<CapMarker> capMarkers;
    Matx33d K, R, initialR;
    Vec3d t, rvec, initialT, initialRv;
    std::vector<cv::KeyPoint> keys;
    double time;
    Vec3d center() const { return -R.t()*t; }
};
struct Observation { int view; cv::Point2d pixel; };
struct Track { Vec3d point; std::vector<Observation> obs; int capId=-1; };
template<class T> T read(std::istream& in) {
    T v; in.read(reinterpret_cast<char*>(&v),sizeof(v));
    if (!in) throw std::runtime_error("Incomplete photo input");
    return v;
}
template<class T> void write(std::ostream& out, const T& v) {
    out.write(reinterpret_cast<const char*>(&v),sizeof(v));
}
Matx33d rotation(const Vec3d& rv) { Mat r; cv::Rodrigues(rv,r); return Matx33d(r); }
Vec3d rodrigues(const Matx33d& r) { Mat rv; cv::Rodrigues(Mat(r),rv); return Vec3d(rv); }
cv::Point2d project(const View& v, const Vec3d& p) {
    auto c=v.R*p+v.t;
    return {v.K(0,0)*c[0]/c[2]+v.K(0,2), v.K(1,1)*c[1]/c[2]+v.K(1,2)};
}
Matx33d smallK(const View& v) {
    auto k=v.K; double s=double(v.gray.cols)/v.rgb.cols;
    k(0,0)*=s;k(1,1)*=s;k(0,2)=(k(0,2)+.5)*s-.5;k(1,2)=(k(1,2)+.5)*s-.5;
    return k;
}
bool contains(const Vec3d& p,const Vec3d& c,double half) {
    return std::isfinite(p[0]) && std::isfinite(p[1]) && std::isfinite(p[2]) &&
        std::abs(p[0]-c[0])<=half && std::abs(p[1]-c[1])<=half && std::abs(p[2]-c[2])<=half;
}
double median(std::vector<double> v) {
    if (v.empty()) throw std::runtime_error("No reliable target measurements");
    auto it=v.begin()+v.size()/2; std::nth_element(v.begin(),it,v.end());return *it;
}
std::vector<View> load(const std::string& input,bool headMode=false) {
    std::ifstream in(input,std::ios::binary);
    if (read<uint32_t>(in)!=0x31504853) throw std::runtime_error("Invalid photo input");
    uint32_t count=read<uint32_t>(in);
    if (count<3 || count>160) throw std::runtime_error("Between 3 and 160 posed photos required");
    std::vector<View> views;
    for (uint32_t i=0;i<count;++i) {
        auto length=read<uint32_t>(in);
        if (!length || length>4096) throw std::runtime_error("Invalid photo path");
        std::string path(length,'\0'); in.read(path.data(),length);
        View v;v.time=read<double>(in);
        double fx=read<float>(in),fy=read<float>(in),cx=read<float>(in),cy=read<float>(in);
        v.K=Matx33d(fx,0,cx,0,fy,cy,0,0,1);
        for (double& x:v.R.val) x=read<float>(in);
        for (double& x:v.t.val) x=read<float>(in);
        v.initialR=v.R;v.initialT=v.t;v.rvec=v.initialRv=rodrigues(v.R);
        v.rgb=cv::imread(path,cv::IMREAD_COLOR|cv::IMREAD_IGNORE_ORIENTATION);
        if (v.rgb.empty() || fx<=0 || fy<=0) throw std::runtime_error("Photo or calibration missing");
        if (v.rgb.cols>1920 || v.rgb.rows>1440) throw std::runtime_error("Photo resolution exceeds capture limit");
        v.sourcePath=path;v.sourceSize=v.rgb.size();
        if(headMode)v.capMarkers=detectCapMarkersForCapture(v.rgb);
        const int featureWidth=headMode?640:1280;
        if (v.rgb.cols>featureWidth) {
            int originalRows=v.rgb.rows;
            double s=double(featureWidth)/v.rgb.cols;cv::resize(v.rgb,v.rgb,{featureWidth,int(std::round(v.rgb.rows*s))});
            double sy=double(v.rgb.rows)/originalRows;
            for(auto& marker:v.capMarkers) {
                marker.center.x=(marker.center.x+.5)*s-.5;
                marker.center.y=(marker.center.y+.5)*sy-.5;
                marker.ellipse.center=marker.center;
                marker.ellipse.size.width*=s;marker.ellipse.size.height*=s;
            }
            v.K(0,0)*=s;v.K(1,1)*=s;v.K(0,2)=(cx+.5)*s-.5;v.K(1,2)=(cy+.5)*s-.5;
        }
        if(headMode)v.capMask=capRegionMask(v.rgb.size(),v.capMarkers);
        Mat gray;cv::cvtColor(v.rgb,gray,cv::COLOR_BGR2GRAY);
        // The 320px working image discarded fine texture (including embossed
        // paper) before matching. Keep more of the measured object image;
        // marker-head capture stays on its separately validated resolution.
        const int stereoWidth=headMode?320:std::min(640,gray.cols);
        cv::resize(gray,v.gray,{stereoWidth,int(std::round(double(stereoWidth)*gray.rows/gray.cols))});
        v.gray.convertTo(v.gray,CV_32F,1./255);
        cv::boxFilter(v.gray,v.mean,-1,{7,7});
        cv::boxFilter(v.gray.mul(v.gray),v.variance,-1,{7,7});v.variance-=v.mean.mul(v.mean);
        views.push_back(std::move(v));
    }
    return views;
}
// A union of pairwise matches can contain one repeated label or a drifting
// observation. Do not triangulate that entire union and then ask camera bundle
// adjustment to explain errors of 50-100 pixels. Find a calibrated-ray consensus
// first; its metric baseline and cheirality are required independently of SIFT.
bool supportedFeatureTrack(const std::vector<View>& views,const std::vector<Observation>& observations,Track& result) {
    if(observations.size()<3)return false;
    auto triangulate=[&](const std::vector<Observation>& selected,Vec3d& point) {
        Mat A(int(selected.size())*2,4,CV_64F);int row=0;
        for(const auto& o:selected) {
            const auto& v=views[o.view];cv::Matx<double,3,4> ext;
            for(int r=0;r<3;++r){for(int c=0;c<3;++c)ext(r,c)=v.R(r,c);ext(r,3)=v.t[r];}
            const auto P=v.K*ext;
            for(int c=0;c<4;++c){A.at<double>(row,c)=o.pixel.x*P(2,c)-P(0,c);A.at<double>(row+1,c)=o.pixel.y*P(2,c)-P(1,c);}row+=2;
        }
        Mat h;cv::SVD::solveZ(A,h);const double w=h.at<double>(3);
        if(!std::isfinite(w) || std::abs(w)<1e-10)return false;
        point=Vec3d(h.at<double>(0)/w,h.at<double>(1)/w,h.at<double>(2)/w);
        return std::isfinite(point[0]) && std::isfinite(point[1]) && std::isfinite(point[2]);
    };
    struct Pair {size_t a,b;double angle;};std::vector<Pair> pairs;
    for(size_t a=0;a<observations.size();++a)for(size_t b=a+1;b<observations.size();++b) {
        const auto& va=views[observations[a].view];const auto& vb=views[observations[b].view];
        if(cv::norm(va.center()-vb.center())<.008)continue;
        auto ray=[&](const View& v,const cv::Point2d& p) {
            Vec3d d=v.R.t()*Vec3d((p.x-v.K(0,2))/v.K(0,0),(p.y-v.K(1,2))/v.K(1,1),1);
            return d/cv::norm(d);
        };
        double angle=std::acos(std::clamp(ray(va,observations[a].pixel).dot(ray(vb,observations[b].pixel)),-1.,1.));
        if(angle>=.01)pairs.push_back({a,b,angle});
    }
    std::sort(pairs.begin(),pairs.end(),[](const auto& a,const auto& b){return a.angle>b.angle;});
    std::vector<Observation> best;double bestError=1e9;
    const size_t hypotheses=std::min(size_t(32),pairs.size());
    for(size_t i=0;i<hypotheses;++i) {
        // Sample the ranked range: a single bad pixel must not monopolize all
        // of the apparently widest-angle pairs.
        const auto& pair=pairs[hypotheses>1?i*(pairs.size()-1)/(hypotheses-1):0];
        Vec3d point;if(!triangulate({observations[pair.a],observations[pair.b]},point))continue;
        std::vector<Observation> inliers;double error=0;
        for(const auto& o:observations) {
            const auto& v=views[o.view];const double z=(v.R*point+v.t)[2];
            if(z<=.05 || z>3)continue;
            const double e=cv::norm(project(v,point)-o.pixel);
            if(e<=8){inliers.push_back(o);error+=e*e;}
        }
        if(inliers.size()>best.size() || (inliers.size()==best.size() && error<bestError)) {
            best=std::move(inliers);bestError=error;
        }
    }
    if(best.size()<3 || best.size()*5<observations.size()*3)return false;
    Vec3d point;if(!triangulate(best,point))return false;
    best.erase(std::remove_if(best.begin(),best.end(),[&](const auto& o) {
        const auto& v=views[o.view];const double z=(v.R*point+v.t)[2];
        return z<=.05 || z>3 || cv::norm(project(v,point)-o.pixel)>8;
    }),best.end());
    if(best.size()<3 || best.size()*5<observations.size()*3 || !triangulate(best,point))return false;
    result={point,std::move(best)};return true;
}

std::vector<Track> features(std::vector<View>& views,bool robust=true) {
    auto sift=cv::SIFT::create(2000);
    std::vector<int> offsets(1,0);
    for (auto& v:views) {
        Mat g;cv::cvtColor(v.rgb,g,cv::COLOR_BGR2GRAY);
        sift->detectAndCompute(g,v.capMask,v.keys,v.descriptors);
        offsets.push_back(offsets.back()+int(v.keys.size()));
    }
    std::vector<int> parent(offsets.back());std::iota(parent.begin(),parent.end(),0);
    std::vector<std::set<int>> members(parent.size());
    for (int i=0;i<int(views.size());++i) for(int j=offsets[i];j<offsets[i+1];++j) members[j].insert(i);
    auto find=[&](int x) {while(parent[x]!=x){parent[x]=parent[parent[x]];x=parent[x];}return x;};
    cv::BFMatcher matcher(cv::NORM_L2);
    for(int i=0;i<int(views.size());++i) {
        std::vector<std::pair<double,int>> candidates;
        for(int j=i+1;j<int(views.size());++j) {
            double dist=cv::norm(views[i].center()-views[j].center());
            double dot=views[i].R.row(2).dot(views[j].R.row(2));
            if(j-i<=4 || (dist<.18 && dot>.85)) candidates.push_back({std::min(double(j-i),10+dist*100),j});
        }
        std::sort(candidates.begin(),candidates.end());
        if(candidates.size()>12)candidates.resize(12);
        for(auto candidate:candidates) {
            int j=candidate.second;if(views[i].descriptors.empty() || views[j].descriptors.rows<2) continue;
            std::vector<std::vector<cv::DMatch>> matches;matcher.knnMatch(views[i].descriptors,views[j].descriptors,matches,2);
            std::vector<cv::DMatch> good;std::vector<cv::Point2f> a,b;
            for(auto& pair:matches) if(pair.size()==2 && pair[0].distance<.7f*pair[1].distance) {
                auto m=pair[0];good.push_back(m);a.push_back(views[i].keys[m.queryIdx].pt);b.push_back(views[j].keys[m.trainIdx].pt);
            }
            if(good.size()<15)continue;
            Mat mask;cv::findFundamentalMat(a,b,cv::FM_RANSAC,1.5,.999,mask);
            if(mask.empty())continue;
            for(int n=0;n<int(good.size());++n) if(mask.at<uint8_t>(n)) {
                int ra=find(offsets[i]+good[n].queryIdx),rb=find(offsets[j]+good[n].trainIdx);
                if(ra==rb)continue;
                bool conflict=false;for(int view:members[ra]) if(members[rb].count(view)) conflict=true;
                if(conflict)continue;
                parent[rb]=ra;members[ra].insert(members[rb].begin(),members[rb].end());members[rb].clear();
            }
        }
    }
    std::map<int,std::vector<Observation>> grouped;
    for(int i=0;i<int(views.size());++i) for(int k=0;k<int(views[i].keys.size());++k)
        grouped[find(offsets[i]+k)].push_back({i,views[i].keys[k].pt});
    std::vector<Track> tracks;
    for(auto& group:grouped) {
        auto& obs=group.second;if(obs.size()<3)continue;
        if(robust) {
            Track track;if(supportedFeatureTrack(views,obs,track))tracks.push_back(std::move(track));
            continue;
        }
        Mat A(int(obs.size())*2,4,CV_64F);int row=0;
        for(auto& o:obs) {
            auto& v=views[o.view];cv::Matx<double,3,4> ext;
            for(int r=0;r<3;++r){for(int c=0;c<3;++c)ext(r,c)=v.R(r,c);ext(r,3)=v.t[r];}
            auto P=v.K*ext;
            for(int c=0;c<4;++c){A.at<double>(row,c)=o.pixel.x*P(2,c)-P(0,c);A.at<double>(row+1,c)=o.pixel.y*P(2,c)-P(1,c);}row+=2;
        }
        Mat h;cv::SVD::solveZ(A,h);double w=h.at<double>(3);
        if(std::abs(w)<1e-10)continue;
        Vec3d X(h.at<double>(0)/w,h.at<double>(1)/w,h.at<double>(2)/w);
        std::vector<double> errors;int positive=0;
        for(auto& o:obs){auto& v=views[o.view];errors.push_back(cv::norm(project(v,X)-o.pixel));positive+=(v.R*X+v.t)[2]>.05;}
        if(positive<int(obs.size()*.9) || median(errors)>50)continue;
        Track track{X,{}};for(int i=0;i<int(obs.size());++i)if(errors[i]<100)track.obs.push_back(obs[i]);
        if(track.obs.size()>=3)tracks.push_back(std::move(track));
    }
    return tracks;
}

// Unique printed IDs supply explicit correspondences, independently of SIFT.
// The AR trajectory retains metric scale; cloth stretch is never a ruler.
std::vector<Track> capTracks(const std::vector<View>& views) {
    std::map<int,std::vector<Observation>> grouped;
    for(int i=0;i<int(views.size());++i)for(auto& m:views[i].capMarkers)grouped[m.id].push_back({i,m.center});
    std::vector<Track> tracks;
    for(auto& group:grouped) {
        auto& obs=group.second;if(obs.size()<3)continue;
        double baseline=0;
        for(auto& a:obs)for(auto& b:obs)baseline=std::max(baseline,cv::norm(views[a.view].center()-views[b.view].center()));
        if(baseline<.015)continue;
        Mat A(obs.size()*2,4,CV_64F);int row=0;
        for(auto& o:obs) {
            auto& v=views[o.view];cv::Matx<double,3,4> ext;
            for(int r=0;r<3;++r){for(int c=0;c<3;++c)ext(r,c)=v.R(r,c);ext(r,3)=v.t[r];}
            auto P=v.K*ext;
            for(int c=0;c<4;++c){A.at<double>(row,c)=o.pixel.x*P(2,c)-P(0,c);A.at<double>(row+1,c)=o.pixel.y*P(2,c)-P(1,c);}row+=2;
        }
        Mat h;cv::SVD::solveZ(A,h);double w=h.at<double>(3);if(std::abs(w)<1e-10)continue;
        Vec3d point(h.at<double>(0)/w,h.at<double>(1)/w,h.at<double>(2)/w);
        Track track{point,{},group.first};std::vector<double> errors;
        for(auto& o:obs) {
            auto& v=views[o.view];double z=(v.R*point+v.t)[2],error=cv::norm(project(v,point)-o.pixel);
            if(z>.08 && z<2 && error<4){track.obs.push_back(o);errors.push_back(error);}
        }
        if(track.obs.size()>=3 && track.obs.size()>=obs.size()*.8 && median(errors)<2.5)tracks.push_back(std::move(track));
    }
    return tracks;
}

Vec3d capTarget(const std::vector<Track>& tracks,std::set<int>& ids,std::set<int>& regions) {
    Vec3d lo(1e9,1e9,1e9),hi(-1e9,-1e9,-1e9);
    ids.clear();regions.clear();
    for(auto& t:tracks)if(t.capId>=0 && t.obs.size()>=3) {
        ids.insert(t.capId);regions.insert(t.capId==48?8:t.capId/6);
        for(int axis=0;axis<3;++axis){lo[axis]=std::min(lo[axis],t.point[axis]);hi[axis]=std::max(hi[axis],t.point[axis]);}
    }
    if(ids.size()<12 || regions.size()<4)throw std::runtime_error("Head cap requires 12 consistent SC20 IDs across at least four regions and three views per ID");
    return (lo+hi)*.5;
}

// AR poses carry metric scale. Pixel residuals must not be allowed to stretch
// the camera path by metres to fit a few bad/repeated printed-photo matches.
constexpr double rotationPriorWeight=2500;
constexpr double translationPriorWeight=10000;
constexpr double maxCameraCorrection=.025;
constexpr double maxRotationCorrection=.05;
// Capture asks the owner to keep the stationary target on the central marker.
// Intersect those observed viewing rays to place the selection, not to create
// surfaces. Reject parallel rays and inconsistent aims; stereo still measures
// every published surface independently.
bool estimateAimTarget(const std::vector<View>& vs,double size,Vec3d& result) {
    if(vs.size()<6)return false;
    std::vector<Vec3d> origins,directions;
    for(auto& v:vs) {
        Vec3d ray((v.rgb.cols*.5-v.K(0,2))/v.K(0,0),
                  (v.rgb.rows*.5-v.K(1,2))/v.K(1,1),1);
        auto direction=v.R.t()*ray;direction/=cv::norm(direction);
        origins.push_back(v.center());directions.push_back(direction);
    }
    double spread=0;for(auto& origin:origins)spread=std::max(spread,cv::norm(origin-origins[0]));
    if(spread<.025)return false;
    std::vector<double> weights(vs.size(),1);
    for(int iteration=0;iteration<8;++iteration) {
        Matx33d A=Matx33d::zeros();Vec3d b(0,0,0);
        for(size_t i=0;i<vs.size();++i) {
            auto projector=Matx33d::eye()-directions[i]*directions[i].t();
            A+=weights[i]*projector;b+=weights[i]*(projector*origins[i]);
        }
        Mat singular;cv::SVD::compute(Mat(A),singular);
        if(singular.at<double>(2)<singular.at<double>(0)*.001)return false;
        result=A.inv(cv::DECOMP_SVD)*b;
        for(size_t i=0;i<vs.size();++i) {
            auto delta=result-origins[i];double distance=cv::norm(delta-directions[i]*delta.dot(directions[i]));
            weights[i]=std::min(1.,.02/std::max(distance,.0001));
        }
    }
    int agree=0;double limit=std::min(.05,std::max(.015,size*.2));
    for(size_t i=0;i<vs.size();++i) {
        auto delta=result-origins[i];double depth=delta.dot(directions[i]);
        if(depth>.08 && depth<2 && cv::norm(delta-directions[i]*depth)<limit)++agree;
    }
    return agree>=int(vs.size()*.6);
}
// Foreground texture may become visible only after the owner moves around the
// object. Do not reject a whole capture just because its first eight views have
// no supported foreground cluster. Keep the same depth/support requirements.
bool estimateFeatureTarget(const std::vector<View>& vs,const std::vector<Track>& tracks,
                           Vec3d& center,int& seed,double& depth,int& support) {
    for(int i=0;i<int(vs.size());++i) {
        std::vector<double> depths;
        for(auto& track:tracks)for(auto& o:track.obs)if(o.view==i &&
            std::abs(o.pixel.x-vs[i].rgb.cols*.5)<vs[i].rgb.cols*.25 &&
            std::abs(o.pixel.y-vs[i].rgb.rows*.5)<vs[i].rgb.rows*.25) {
            double z=(vs[i].R*track.point+vs[i].t)[2];
            if(z>.08 && z<2)depths.push_back(z);
        }
        if(depths.size()<8)continue;
        std::sort(depths.begin(),depths.end());
        for(double candidate:depths) {
            std::vector<double> cluster;
            for(double z:depths)if(std::abs(z-candidate)<std::max(.012,candidate*.08))cluster.push_back(z);
            if(cluster.size()<8)continue;
            depth=median(cluster);support=int(cluster.size());seed=i;
            center=vs[i].R.t()*(Vec3d(0,0,depth)-vs[i].t);
            return true;
        }
    }
    return false;
}
double cost(const std::vector<View>& vs,const std::vector<Track>& ts) {
    double sum=0;
    for(auto& track:ts) for(auto& o:track.obs) {
        auto& v=vs[o.view];auto c=v.R*track.point+v.t;
        if(c[2]<=.01){sum+=10000;continue;}
        double e=cv::norm(project(v,track.point)-o.pixel);sum+=4*(std::sqrt(1+e*e/4)-1);
    }
    for(int i=1;i<int(vs.size());++i)sum+=.5*(rotationPriorWeight*cv::norm(vs[i].rvec-vs[i].initialRv,cv::NORM_L2SQR)+translationPriorWeight*cv::norm(vs[i].t-vs[i].initialT,cv::NORM_L2SQR));
    return sum;
}
void refine(std::vector<View>& vs,std::vector<Track>& ts) {
    if(ts.size()<40)throw std::runtime_error("Too few multi-view feature tracks");
    int n=int(vs.size()-1)*6;double damping=.01,oldCost=cost(vs,ts);
    using M63=cv::Matx<double,6,3>;using V6=cv::Vec<double,6>;
    for(int iteration=0;iteration<40;++iteration) {
        Mat S=Mat::zeros(n,n,CV_64F),rhs=Mat::zeros(n,1,CV_64F);
        std::vector<Mat> dR(vs.size());
        for(int i=0;i<int(vs.size());++i){Mat r,j;cv::Rodrigues(vs[i].rvec,r,j);dR[i]=j.rows==3?j.t():j;}
        struct PointStep { Matx33d inv;Vec3d g;std::vector<std::pair<int,M63>> cross; };
        std::vector<PointStep> steps;steps.reserve(ts.size());
        for(auto& track:ts) {
            Matx33d V=Matx33d::zeros();Vec3d gp(0,0,0);std::vector<std::pair<int,M63>> crosses;
            for(auto& o:track.obs) {
                auto& v=vs[o.view];Vec3d c=v.R*track.point+v.t;if(c[2]<=.01)continue;
                double iz=1/c[2];cv::Matx<double,2,3> J(v.K(0,0)*iz,0,-v.K(0,0)*c[0]*iz*iz,0,v.K(1,1)*iz,-v.K(1,1)*c[1]*iz*iz);
                auto pixel=project(v,track.point);cv::Vec2d residual(pixel.x-o.pixel.x,pixel.y-o.pixel.y);
                double weight=1/std::sqrt(1+residual.dot(residual)/4);
                auto Jp=J*v.R;V+=weight*(Jp.t()*Jp);gp+=weight*(Jp.t()*residual);
                if(o.view==0)continue;
                cv::Matx<double,2,6> Jc;
                for(int axis=0;axis<3;++axis) {
                    Vec3d dr(0,0,0);
                    for(int r=0;r<3;++r)for(int col=0;col<3;++col)dr[r]+=dR[o.view].at<double>(r*3+col,axis)*track.point[col];
                    cv::Vec2d value=J*dr;
                    for(int r=0;r<2;++r){Jc(r,axis)=value[r];Jc(r,axis+3)=J(r,axis);}
                }
                int off=(o.view-1)*6;auto H=weight*(Jc.t()*Jc);auto g=weight*(Jc.t()*residual);
                for(int a=0;a<6;++a){rhs.at<double>(off+a)-=g[a];for(int b=0;b<6;++b)S.at<double>(off+a,off+b)+=H(a,b);}
                crosses.push_back({off,weight*(Jc.t()*Jp)});
            }
            for(int a=0;a<3;++a)V(a,a)+=damping*(1+V(a,a));
            auto inv=V.inv(cv::DECOMP_SVD);
            for(auto& a:crosses) {
                auto B=a.second*inv;auto g=B*gp;
                for(int r=0;r<6;++r)rhs.at<double>(a.first+r)+=g[r];
                for(auto& b:crosses){auto H=B*b.second.t();for(int r=0;r<6;++r)for(int c=0;c<6;++c)S.at<double>(a.first+r,b.first+c)-=H(r,c);}
            }
            steps.push_back({inv,gp,std::move(crosses)});
        }
        for(int i=1;i<int(vs.size());++i)for(int a=0;a<6;++a) {
            int ix=(i-1)*6+a;double w=a<3?rotationPriorWeight:translationPriorWeight;
            double prior=a<3?vs[i].rvec[a]-vs[i].initialRv[a]:vs[i].t[a-3]-vs[i].initialT[a-3];
            rhs.at<double>(ix)-=w*prior;S.at<double>(ix,ix)+=w+damping*(1+S.at<double>(ix,ix));
        }
        Mat delta;if(!cv::solve(S,rhs,delta,cv::DECOMP_CHOLESKY)){damping*=10;continue;}
        auto oldViews=vs;std::vector<Vec3d> oldPoints;oldPoints.reserve(ts.size());
        for(int i=1;i<int(vs.size());++i){for(int a=0;a<3;++a){vs[i].rvec[a]+=delta.at<double>((i-1)*6+a);vs[i].t[a]+=delta.at<double>((i-1)*6+a+3);}vs[i].R=rotation(vs[i].rvec);}
        for(int i=0;i<int(ts.size());++i) {
            oldPoints.push_back(ts[i].point);auto g=steps[i].g;
            for(auto& b:steps[i].cross){V6 d;for(int a=0;a<6;++a)d[a]=delta.at<double>(b.first+a);g+=b.second.t()*d;}
            ts[i].point-=steps[i].inv*g;
        }
        bool withinCapture=true;
        for(auto& v:vs) {
            auto deltaRotation=rodrigues(v.R*v.initialR.t());
            if(cv::norm(v.center()+v.initialR.t()*v.initialT)>maxCameraCorrection ||
                cv::norm(deltaRotation)>maxRotationCorrection)withinCapture=false;
        }
        double newCost=withinCapture?cost(vs,ts):std::numeric_limits<double>::infinity();
        if(!std::isfinite(newCost) || newCost>=oldCost) {vs=std::move(oldViews);for(int i=0;i<int(ts.size());++i)ts[i].point=oldPoints[i];damping*=5;}
        else {double gain=(oldCost-newCost)/oldCost;oldCost=newCost;damping=std::max(1e-6,damping*.5);if(gain<1e-5)break;}
    }
    for(auto& track:ts) {
        track.obs.erase(std::remove_if(track.obs.begin(),track.obs.end(),[&](auto& o){return (vs[o.view].R*track.point+vs[o.view].t)[2]<.05 || cv::norm(project(vs[o.view],track.point)-o.pixel)>2.5;}),track.obs.end());
    }
    ts.erase(std::remove_if(ts.begin(),ts.end(),[](auto& t){return t.obs.size()<3;}),ts.end());
}

// Select overlapping stereo partners by geometry, including revisited views.
// Temporal adjacency is not an overlap test, particularly in a 360-degree orbit.
std::vector<int> neighbors(const std::vector<View>& vs,int i,const Vec3d& target) {
    std::vector<std::pair<double,int>> ns;
    auto ray=target-vs[i].center();double distance=cv::norm(ray);
    if(distance<.08)return {};
    ray/=distance;
    for(int j=0;j<int(vs.size());++j) {
        if(i==j)continue;
        double baseline=cv::norm(vs[i].center()-vs[j].center());
        if(baseline<std::max(.008,distance*.025) || baseline>std::min(.35,distance*.4))continue;
        if(vs[i].R.row(2).dot(vs[j].R.row(2))<.8)continue;
        auto c=vs[j].R*target+vs[j].t;if(c[2]<.08)continue;
        auto p=project(vs[j],target);
        if(p.x<0 || p.y<0 || p.x>=vs[j].rgb.cols || p.y>=vs[j].rgb.rows)continue;
        auto other=target-vs[j].center();double length=cv::norm(other);if(length<.08)continue;
        double angle=std::acos(std::clamp(ray.dot(other/length),-1.,1.));
        if(angle<.02 || angle>.35)continue;
        double score=std::abs(angle-.09)+.001*std::min(30.,std::abs(vs[i].time-vs[j].time)/1000.);
        ns.push_back({score,j});
    }
    std::sort(ns.begin(),ns.end());std::vector<int> result;
    for(auto candidate:ns) {
        bool duplicate=false;
        for(int chosen:result)if(cv::norm(vs[chosen].center()-vs[candidate.second].center())<std::max(.004,distance*.015))duplicate=true;
        if(!duplicate)result.push_back(candidate.second);
        if(result.size()==3)break;
    }
    return result;
}

// Interpolate only a locally supported surface, never across a depth edge or
// across an unmeasured hole. Three of four corners must supply measured depth.
float sampleSurfaceDepth(const Mat& depth,double u,double v) {
    int x=int(std::floor(u)),y=int(std::floor(v));
    if(x<0 || y<0 || x+1>=depth.cols || y+1>=depth.rows)return 0;
    float minimum=1e9f,maximum=0;double sum=0,weight=0;int support=0;
    for(int dy=0;dy<=1;++dy)for(int dx=0;dx<=1;++dx) {
        float d=depth.at<float>(y+dy,x+dx);if(!std::isfinite(d) || d<=0)continue;
        ++support;minimum=std::min(minimum,d);maximum=std::max(maximum,d);
        double w=(dx?u-x:1-(u-x))*(dy?v-y:1-(v-y));sum+=w*d;weight+=w;
    }
    if(support<3 || weight<.5 || maximum-minimum>std::max(.004f,minimum*.02f))return 0;
    return float(sum/weight);
}

// Semi-global matching propagates measured disparities across low-texture
// regions while adapting its continuity penalty at image edges. It never adds
// geometry behind an unobserved view; multi-view checks still follow this step.
std::vector<float> aggregateReference(const std::vector<float>& costs,const Mat& gray,int levels) {
    int W=gray.cols,H=gray.rows,N=W*H;std::vector<float> sum(costs.size(),0);
    std::vector<float> previous(levels),current(levels);
    for(auto direction:std::array<cv::Point,4>{{{1,0},{-1,0},{0,1},{0,-1}}}) {
        bool horizontal=direction.x!=0;int lines=horizontal?H:W,length=horizontal?W:H;
        for(int line=0;line<lines;++line) {
            std::fill(previous.begin(),previous.end(),0.f);float lastGray=0;
            for(int step=0;step<length;++step) {
                int coordinate=(direction.x<0 || direction.y<0)?length-1-step:step;
                int x=horizontal?coordinate:line,y=horizontal?line:coordinate,p=y*W+x;
                float intensity=gray.ptr<float>()[p],minimum=*std::min_element(previous.begin(),previous.end());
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

std::vector<float> aggregate(const std::vector<float>& costs,const Mat& gray,int levels) {
    return structura::aggregatePhotoCosts(costs,gray.ptr<float>(),gray.cols,gray.rows,levels);
}

// Intersect a calibrated image ray with the selected world volume before
// evaluating disparities. A best match outside the volume must not suppress
// a second, physically admissible surface inside it.
cv::Vec2d rayDepthInterval(const Vec3d& origin,const Vec3d& direction,const Vec3d& center,double half,double nearZ,double farZ) {
    if(!std::isfinite(nearZ) || !std::isfinite(farZ) || nearZ<=0 || farZ<=nearZ || half<=0)return {0,0};
    for(int axis=0;axis<3;++axis) {
        if(!std::isfinite(origin[axis]) || !std::isfinite(direction[axis]))return {0,0};
        const double low=center[axis]-half,high=center[axis]+half;
        if(std::abs(direction[axis])<1e-12) {
            if(origin[axis]<low || origin[axis]>high)return {0,0};
        } else {
            double a=(low-origin[axis])/direction[axis],b=(high-origin[axis])/direction[axis];
            if(a>b)std::swap(a,b);nearZ=std::max(nearZ,a);farZ=std::min(farZ,b);
            if(farZ<=nearZ)return {0,0};
        }
    }
    return {nearZ,farZ};
}

Mat stereo(const std::vector<View>& vs,int i,double nearZ,double farZ,const Vec3d& center,double half,const Vec3d* partnerTarget=nullptr) {
    auto& v=vs[i];auto ns=neighbors(vs,i,partnerTarget?*partnerTarget:center);Mat depth=Mat::zeros(v.gray.size(),CV_32F);if(ns.size()<2)return depth;
    auto ki=smallK(v);const int levels=96, pixels=v.gray.rows*v.gray.cols;
    std::vector<float> costs(levels*pixels,2);std::array<double,levels> depths;
    std::vector<cv::Vec2d> admissible(pixels);
    const auto origin=v.center();
    for(int y=0;y<v.gray.rows;++y)for(int x=0;x<v.gray.cols;++x) {
        auto direction=v.R.t()*Vec3d((x-ki(0,2))/ki(0,0),(y-ki(1,2))/ki(1,1),1);
        admissible[y*v.gray.cols+x]=rayDepthInterval(origin,direction,center,half,nearZ,farZ);
    }
    std::vector<Matx33d> rotations;std::vector<Vec3d> translations;
    for(int j:ns){auto r=vs[j].R*v.R.t();rotations.push_back(r);translations.push_back(vs[j].t-r*v.t);}
    for(int d=0;d<levels;++d) {
        double z=1/(1/farZ+double(d)/(levels-1)*(1/nearZ-1/farZ));depths[d]=z;
        std::vector<Mat> correlations;
        for(int n=0;n<int(ns.size());++n) {
            Matx33d rt=rotations[n];for(int r=0;r<3;++r)rt(r,2)+=translations[n][r]/z;
            auto H=smallK(vs[ns[n]])*rt*ki.inv();Mat warped,mean,var,cov,corr,valid;
            cv::warpPerspective(vs[ns[n]].gray,warped,Mat(H),v.gray.size(),cv::INTER_LINEAR|cv::WARP_INVERSE_MAP,cv::BORDER_CONSTANT,-5);
            cv::boxFilter(warped,mean,-1,{7,7});cv::boxFilter(warped.mul(warped),var,-1,{7,7});var-=mean.mul(mean);
            cv::boxFilter(v.gray.mul(warped),cov,-1,{7,7});cov-=v.mean.mul(mean);
            Mat denominator=v.variance.mul(var);cv::max(denominator,1e-8,denominator);cv::sqrt(denominator,denominator);cv::divide(cov,denominator,corr);
            // NCC becomes undefined on a uniform printed panel. Use intensity
            // agreement there, then SGM + geometric checks rather than deleting
            // every low-gradient pixel or forcing a box-shaped fill.
            for(int p=0;p<pixels;++p)if(v.variance.ptr<float>()[p]<.0005f || var.ptr<float>()[p]<.0005f)
                corr.ptr<float>()[p]=1-std::min(2.f,std::abs(v.mean.ptr<float>()[p]-mean.ptr<float>()[p])*5);
            cv::compare(warped,0,valid,cv::CMP_GE);cv::erode(valid,valid,Mat::ones(7,7,CV_8U));corr.setTo(-1,~valid);correlations.push_back(corr);
        }
        for(int p=0;p<pixels;++p) {
            float& out=costs[size_t(p)*levels+d];
            if(admissible[p][0]<=0 || z<admissible[p][0] || z>admissible[p][1]) {
                out=2;continue;
            }
            float a=correlations[0].ptr<float>()[p],b=correlations[1].ptr<float>()[p];
            if(correlations.size()==3){float c=correlations[2].ptr<float>()[p];out=1-(a+b+c-std::min({a,b,c}))*.5f;}else out=1-(a+b)*.5f;
        }
    }
    auto smooth=structura::aggregatePackedPhotoCosts(costs,v.gray.ptr<float>(),v.gray.cols,v.gray.rows,levels);
    for(int p=0;p<pixels;++p) {
        if(admissible[p][0]<=0)continue;
        int best=0;for(int d=1;d<levels;++d)if(smooth[size_t(p)*levels+d]<smooth[size_t(p)*levels+best])best=d;
        float first=smooth[size_t(p)*levels+best],second=2;
        for(int d=0;d<levels;++d)if(std::abs(d-best)>2)second=std::min(second,smooth[size_t(p)*levels+d]);
        if(costs[size_t(p)*levels+best]>.3 || second<first+.005f)continue;
        // Refine the inverse-depth peak rather than quantising the entire
        // surface onto 96 planes. A range endpoint has no two-sided evidence.
        if(best==0 || best==levels-1)continue;
        double left=smooth[size_t(p)*levels+best-1],right=smooth[size_t(p)*levels+best+1];
        double curvature=left+right-2*first;
        double shift=curvature>1e-6?std::clamp(.5*(left-right)/curvature,-.5,.5):0;
        double z=1/(1/farZ+(best+shift)/(levels-1)*(1/nearZ-1/farZ));
        int y=p/v.gray.cols,x=p%v.gray.cols;
        Vec3d world=v.R.t()*(Vec3d((x-ki(0,2))*z/ki(0,0),(y-ki(1,2))*z/ki(1,1),z)-v.t);
        if(contains(world,center,half))depth.ptr<float>()[p]=float(z);
    }
    return depth;
}

// Regularise a measured planar patch, bounded by its measured image hull. This
// can complete the plain printed panels of a box without assuming six faces or
// synthesising an unseen backside. Filled pixels still need agreement in other
// photos before they enter the TSDF. Curved/high-texture regions stay untouched.
int completeMeasuredPlanes(View& v,const Vec3d& center,double half) {
    auto k=smallK(v);
    struct Sample { Vec3d camera;cv::Point pixel; };
    std::vector<Sample> samples;
    for(int y=0;y<v.depth.rows;y+=2)for(int x=0;x<v.depth.cols;x+=2) {
        double z=v.depth.at<float>(y,x);if(z>0)samples.push_back({Vec3d((x-k(0,2))*z/k(0,0),(y-k(1,2))*z/k(1,1),z),{x,y}});
    }
    cv::RNG random(0x53504831);int filled=0;
    for(int patch=0;patch<4 && samples.size()>=150;++patch) {
        std::vector<int> best;
        for(int trial=0;trial<220;++trial) {
            auto a=samples[random.uniform(0,int(samples.size()))].camera;
            auto b=samples[random.uniform(0,int(samples.size()))].camera;
            auto c=samples[random.uniform(0,int(samples.size()))].camera;
            auto n=(b-a).cross(c-a);double length=cv::norm(n);if(length<1e-7)continue;n/=length;
            if(std::abs(n[2])<.15)continue;double d=n.dot(a);
            std::vector<int> inliers;
            for(int s=0;s<int(samples.size());++s)if(std::abs(n.dot(samples[s].camera)-d)<.003)inliers.push_back(s);
            if(inliers.size()>best.size())best=std::move(inliers);
        }
        if(best.size()<150)break;
        Mat data(int(best.size()),3,CV_64F);std::vector<cv::Point> pixels;
        for(int i=0;i<int(best.size());++i){for(int j=0;j<3;++j)data.at<double>(i,j)=samples[best[i]].camera[j];pixels.push_back(samples[best[i]].pixel);}
        cv::PCA pca(data,Mat(),cv::PCA::DATA_AS_ROW);
        Vec3d n(pca.eigenvectors.at<double>(2,0),pca.eigenvectors.at<double>(2,1),pca.eigenvectors.at<double>(2,2));
        Vec3d mean(pca.mean.at<double>(0,0),pca.mean.at<double>(0,1),pca.mean.at<double>(0,2));double d=n.dot(mean);
        std::vector<cv::Point> hull;cv::convexHull(pixels,hull);double area=cv::contourArea(hull);
        double rms=std::sqrt(pca.eigenvalues.at<double>(2));
        if(hull.size()>=3 && area>500 && area<v.depth.total()*.75 && best.size()*4/area>.12 && rms<.0025) {
            Mat mask=Mat::zeros(v.depth.size(),CV_8U);cv::fillConvexPoly(mask,hull,255);cv::erode(mask,mask,Mat::ones(3,3,CV_8U));
            for(int y=0;y<mask.rows;++y)for(int x=0;x<mask.cols;++x) {
                if(!mask.at<uint8_t>(y,x) || v.depth.at<float>(y,x)>0 || v.variance.at<float>(y,x)>.0005f)continue;
                Vec3d ray((x-k(0,2))/k(0,0),(y-k(1,2))/k(1,1),1);double denominator=n.dot(ray);
                if(std::abs(denominator)<1e-6)continue;double z=d/denominator;if(z<.08 || z>2)continue;
                auto world=v.R.t()*(ray*z-v.t);if(!contains(world,center,half))continue;
                v.depth.at<float>(y,x)=float(z);++filled;
            }
        }
        std::vector<uint8_t> remove(samples.size(),0);for(int i:best)remove[i]=1;
        std::vector<Sample> remaining;for(int i=0;i<int(samples.size());++i)if(!remove[i])remaining.push_back(samples[i]);samples=std::move(remaining);
    }
    return filled;
}

// Fusion samples a measured pixel footprint. Requiring three valid bilinear
// corners here erased isolated, already multi-view-verified measurements. The
// point cloud retained those pixels, explaining its much denser appearance.
// Use the nearest measured pixel only within half a pixel in both axes; never
// search across a missing pixel or interpolate across an occlusion boundary.
float sampleFusionDepth(const Mat& depth,double u,double v) {
    float interpolated=sampleSurfaceDepth(depth,u,v);
    if(interpolated>0)return interpolated;
    int x=int(std::round(u)),y=int(std::round(v));
    if(x<0 || y<0 || x>=depth.cols || y>=depth.rows)return 0;
    float d=depth.at<float>(y,x);
    if(!std::isfinite(d) || d<=0)return 0;
    for(int dy=-1;dy<=1;++dy)for(int dx=-1;dx<=1;++dx) {
        int nx=x+dx,ny=y+dy;if(nx<0 || ny<0 || nx>=depth.cols || ny>=depth.rows)continue;
        float other=depth.at<float>(ny,nx);
        if(other>0 && std::abs(other-d)>std::max(.004f,d*.02f))return 0;
    }
    return d;
}

// Bilateral denoising of observed TSDF values, before extraction. Unknown
// voxels remain unknown and keep zero weight; no holes or hidden faces are
// filled. The range kernel limits smoothing across measured sharp edges.
void regularizePhotoVolume(TSDFVolume& volume) {
    auto filtered=volume.sdf;
    for(int z=1;z<volume.D-1;++z)for(int y=1;y<volume.H-1;++y)for(int x=1;x<volume.W-1;++x) {
        int i=volume.idx(x,y,z);if(volume.weight[i]<=0)continue;
        float center=volume.sdf[i];double sum=0,total=0;int support=0;
        for(int dz=-1;dz<=1;++dz)for(int dy=-1;dy<=1;++dy)for(int dx=-1;dx<=1;++dx) {
            int j=volume.idx(x+dx,y+dy,z+dz);if(volume.weight[j]<=0)continue;
            float delta=volume.sdf[j]-center;
            double w=std::min(8.f,volume.weight[j])*std::exp(-.5*(dx*dx+dy*dy+dz*dz)-delta*delta/.125);
            sum+=w*volume.sdf[j];total+=w;++support;
        }
        if(support>=12 && total>0)filtered[i]=float(sum/total);
    }
    volume.sdf.swap(filtered);
}

void integrate(TSDFVolume& volume,const View& v,const Mat& depth,bool measuredFootprint=false) {
    auto k=smallK(v);
    for(int z=0;z<volume.D;++z)for(int y=0;y<volume.H;++y)for(int x=0;x<volume.W;++x) {
        Vec3d world(volume.minX+x*volume.res,volume.minY+y*volume.res,volume.minZ+z*volume.res);auto c=v.R*world+v.t;if(c[2]<.05)continue;
        double u=k(0,0)*c[0]/c[2]+k(0,2),row=k(1,1)*c[1]/c[2]+k(1,2);
        float d=measuredFootprint?sampleFusionDepth(depth,u,row):sampleSurfaceDepth(depth,u,row);if(d<=0)continue;
        float sdf=float(c[2])-d;if(std::abs(sdf)>volume.truncDist)continue;
        int index=volume.idx(x,y,z);float old=volume.weight[index],w=std::min(old,32.f);
        volume.sdf[index]=(volume.sdf[index]*w+sdf/volume.truncDist)/(w+1);volume.weight[index]=w+1;
        int ru=std::clamp(int(std::round((u+.5)*v.rgb.cols/depth.cols-.5)),0,v.rgb.cols-1);
        int rv=std::clamp(int(std::round((row+.5)*v.rgb.rows/depth.rows-.5)),0,v.rgb.rows-1);
        auto rgb=v.rgb.at<cv::Vec3b>(rv,ru);uint32_t color=volume.colors[index],updated=0xff000000;
        for(int ch=0;ch<3;++ch){int value=int(((color>>(8*ch))&255)*w+rgb[2-ch])/(w+1);updated|=uint32_t(value)<<(8*ch);}volume.colors[index]=updated;
    }
}

// Repair only isolated missing samples inside a repeatedly measured TSDF band.
// All six direct neighbours must be observed in >=3 views; three independent
// bracket interpolations must agree. A single pass cannot grow into a large
// unseen area, an aperture, or the unobserved underside of an object.
int interpolateIsolatedMeasuredGaps(TSDFVolume& volume) {
    const auto originalWeight=volume.weight;
    int repaired=0;
    for(int z=1;z<volume.D-1;++z)for(int y=1;y<volume.H-1;++y)for(int x=1;x<volume.W-1;++x) {
        int id=volume.idx(x,y,z);if(originalWeight[id]>0)continue;
        int neighbors[6]={volume.idx(x-1,y,z),volume.idx(x+1,y,z),
            volume.idx(x,y-1,z),volume.idx(x,y+1,z),volume.idx(x,y,z-1),volume.idx(x,y,z+1)};
        bool supported=true;float estimates[3];
        for(int axis=0;axis<3;++axis) {
            int a=neighbors[axis*2],b=neighbors[axis*2+1];
            if(originalWeight[a]<3 || originalWeight[b]<3 ||
               std::abs(volume.sdf[a]-volume.sdf[b])>.75f){supported=false;break;}
            estimates[axis]=(volume.sdf[a]+volume.sdf[b])*.5f;
        }
        if(!supported)continue;
        auto range=std::minmax_element(estimates,estimates+3);
        if(*range.second-*range.first>.15f)continue;
        float value=(estimates[0]+estimates[1]+estimates[2])/3;
        if(!std::isfinite(value) || std::abs(value)>.8f)continue;
        volume.sdf[id]=value;volume.weight[id]=1;
        if(!volume.colors.empty()) {
            uint32_t color=0xff000000;
            for(int channel=0;channel<3;++channel) {
                int sum=0;for(int n:neighbors)sum+=(volume.colors[n]>>(channel*8))&255;
                color|=uint32_t(sum/6)<<(channel*8);
            }
            volume.colors[id]=color;
        }
        ++repaired;
    }
    return repaired;
}
void save(const std::string& file,const std::vector<uint8_t>& data) {
    std::ofstream out(file,std::ios::binary);out.write(reinterpret_cast<const char*>(data.data()),data.size());if(!out)throw std::runtime_error("Could not save reconstructed model");
}

// A fixed global budget must not discard the end of a 360-degree scan. Sample
// each view evenly across its accepted pixels; all depth still enters the TSDF.
int appendCheckedSamples(const View& view,const Mat& checked,int accepted,int viewId,int budget,
                         std::vector<float>& points,std::vector<uint32_t>& colors,std::vector<int>& sourceViews) {
    const int keep=std::min(accepted,budget);if(keep<=0)return 0;
    auto k=smallK(view);int ordinal=0,saved=0;
    auto target=[&] {return int((2ull*saved+1)*uint64_t(accepted)/(2ull*keep));};
    for(int y=0;y<checked.rows;++y)for(int x=0;x<checked.cols;++x) {
        float z=checked.at<float>(y,x);if(!std::isfinite(z) || z<=0)continue;
        if(saved==keep || ordinal++!=target())continue;
        auto world=view.R.t()*(Vec3d((x-k(0,2))*z/k(0,0),(y-k(1,2))*z/k(1,1),z)-view.t);
        for(double value:world.val)points.push_back(float(value));
        auto rgb=view.rgb.at<cv::Vec3b>(std::min(view.rgb.rows-1,int((y+.5)*view.rgb.rows/checked.rows)),
                                      std::min(view.rgb.cols-1,int((x+.5)*view.rgb.cols/checked.cols)));
        colors.push_back(0xff000000|uint32_t(rgb[0])<<16|uint32_t(rgb[1])<<8|rgb[2]);
        sourceViews.push_back(viewId);++saved;
    }
    return saved;
}

struct SupportPlane {
    Vec3d normal{0,1,0};double offset=0,clearance=0;int samples=0;
    bool valid=false;
    bool above(const Vec3d& p) const {return !valid || normal.dot(p)>offset+clearance;}
};

// A tabletop and its mirror image are valid stereo matches too. Isolate an
// upright target only when a measured, near-horizontal surface surrounds it.
// Gravity is the AR world's +Y axis. Incomplete support and the cap/head
// provider deliberately receive no automatic floor cut.
SupportPlane measuredSupportPlane(const std::vector<float>& points,const Vec3d& center,
                                  double selection,double resolution) {
    SupportPlane result;const double band=std::max(.0025,resolution);
    std::map<int,std::vector<Vec3d>> bins;
    for(size_t i=0;i+2<points.size();i+=3) {
        Vec3d p(points[i],points[i+1],points[i+2]);
        if(p[1]>=center[1]-.02 || p[1]<center[1]-selection*.5)continue;
        bins[int(std::floor(p[1]/band))].push_back(p);
    }
    std::vector<std::pair<int,int>> candidates;
    for(auto& bin:bins)if(bin.second.size()>=300)candidates.push_back({-int(bin.second.size()),bin.first});
    std::sort(candidates.begin(),candidates.end());
    for(auto candidate:candidates) {
        std::vector<Vec3d> patch;
        for(int delta=-1;delta<=1;++delta) {
            auto found=bins.find(candidate.second+delta);
            if(found!=bins.end())patch.insert(patch.end(),found->second.begin(),found->second.end());
        }
        Mat coordinates(int(patch.size()),3,CV_64F);
        for(int i=0;i<int(patch.size());++i)for(int axis=0;axis<3;++axis)coordinates.at<double>(i,axis)=patch[i][axis];
        cv::PCA fit(coordinates,Mat(),cv::PCA::DATA_AS_ROW);
        Vec3d n(fit.eigenvectors.at<double>(2,0),fit.eigenvectors.at<double>(2,1),fit.eigenvectors.at<double>(2,2));
        if(n[1]<0)n=-n;if(n[1]<.985)continue;
        Vec3d mean(fit.mean.at<double>(0,0),fit.mean.at<double>(0,1),fit.mean.at<double>(0,2));
        double d=n.dot(mean);if(n.dot(center)-d<.02)continue;
        // Require measured far-field support in all four quadrants, spanning
        // most of the selection. The top of a narrow box cannot pass this.
        int quadrants[4]={};int support=0;
        Vec3d lo(1e9,1e9,1e9),hi(-1e9,-1e9,-1e9);
        for(auto& p:patch)if(std::abs(n.dot(p)-d)<=band) {
            ++support;for(int axis:{0,2}){lo[axis]=std::min(lo[axis],p[axis]);hi[axis]=std::max(hi[axis],p[axis]);}
            auto relative=p-center;
            if(std::hypot(relative[0],relative[2])>selection*.25)
                ++quadrants[(relative[0]>0?1:0)+(relative[2]>0?2:0)];
        }
        if(support<600 || hi[0]-lo[0]<selection*.65 || hi[2]-lo[2]<selection*.65)continue;
        if(*std::min_element(quadrants,quadrants+4)<20)continue;
        if(std::sqrt(fit.eigenvalues.at<double>(2))>band)continue;
        result={n,d,band,support,true};return result;
    }
    // The aim is a selection guide, not a measured object centre. For a shallow
    // or hollow object it can intersect near/below the tabletop. Recover only
    // a broad measured surrounding plane with an independently measured raised
    // central object. Neither a bare table nor the object's narrow top qualifies.
    std::vector<Vec3d> surrounding;
    for(size_t i=0;i+2<points.size();i+=3) {
        Vec3d p(points[i],points[i+1],points[i+2]);auto d=p-center;
        double radius=std::hypot(d[0],d[2]);
        if(radius>selection*.27 && radius<selection*.72 &&
           std::abs(d[1])<selection*.35)surrounding.push_back(p);
    }
    if(surrounding.size()<600)return result;
    std::vector<Vec3d> subset;int stride=std::max(1,int(surrounding.size()/4000));
    for(size_t i=0;i<surrounding.size();i+=stride)subset.push_back(surrounding[i]);
    cv::RNG random(0x53465032);Vec3d bestNormal;double bestOffset=0;int bestCount=0;
    for(int trial=0;trial<300;++trial) {
        auto a=subset[random.uniform(0,int(subset.size()))],b=subset[random.uniform(0,int(subset.size()))],c=subset[random.uniform(0,int(subset.size()))];
        auto n=(b-a).cross(c-a);double length=cv::norm(n);if(length<1e-8)continue;
        n/=length;if(n[1]<0)n=-n;if(n[1]<.985)continue;double offset=n.dot(a);int count=0;
        for(auto p:subset)if(std::abs(n.dot(p)-offset)<band)++count;
        if(count>bestCount){bestCount=count;bestNormal=n;bestOffset=offset;}
    }
    if(bestCount<300 || bestCount<int(subset.size()*.35))return result;
    std::vector<Vec3d> inliers;
    for(auto p:surrounding)if(std::abs(bestNormal.dot(p)-bestOffset)<band)inliers.push_back(p);
    Mat coordinates(int(inliers.size()),3,CV_64F);
    for(int i=0;i<int(inliers.size());++i)for(int axis=0;axis<3;++axis)coordinates.at<double>(i,axis)=inliers[i][axis];
    cv::PCA fit(coordinates,Mat(),cv::PCA::DATA_AS_ROW);
    Vec3d n(fit.eigenvectors.at<double>(2,0),fit.eigenvectors.at<double>(2,1),fit.eigenvectors.at<double>(2,2));
    if(n[1]<0)n=-n;if(n[1]<.985 || std::sqrt(fit.eigenvalues.at<double>(2))>band)return result;
    Vec3d mean(fit.mean.at<double>(0,0),fit.mean.at<double>(0,1),fit.mean.at<double>(0,2));double offset=n.dot(mean);
    int quadrants[4]={},raisedQuadrants[4]={};int support=0,raised=0;
    Vec3d lo(1e9,1e9,1e9),hi(-1e9,-1e9,-1e9);
    for(auto p:surrounding)if(std::abs(n.dot(p)-offset)<band) {
        ++support;auto d=p-center;++quadrants[(d[0]>0?1:0)+(d[2]>0?2:0)];
        for(int axis:{0,2}){lo[axis]=std::min(lo[axis],p[axis]);hi[axis]=std::max(hi[axis],p[axis]);}
    }
    if(support<600 || hi[0]-lo[0]<selection*.65 || hi[2]-lo[2]<selection*.65 ||
       *std::min_element(quadrants,quadrants+4)<20)return result;
    for(size_t i=0;i+2<points.size();i+=3) {
        Vec3d p(points[i],points[i+1],points[i+2]);auto d=p-center;double height=n.dot(p)-offset;
        if(std::hypot(d[0],d[2])<selection*.28 && height>std::max(.008,band*3) && height<selection*.5) {
            ++raised;++raisedQuadrants[(d[0]>0?1:0)+(d[2]>0?2:0)];
        }
    }
    if(raised<200 || *std::min_element(raisedQuadrants,raisedQuadrants+4)<10)return result;
    return {n,offset,band,support,true};
}

int removeSupportDepth(const View& v,Mat& checked,const SupportPlane& plane) {
    if(!plane.valid)return 0;auto k=smallK(v);int removed=0;
    for(int y=0;y<checked.rows;++y)for(int x=0;x<checked.cols;++x) {
        float& z=checked.at<float>(y,x);if(z<=0)continue;
        auto world=v.R.t()*(Vec3d((x-k(0,2))*z/k(0,0),(y-k(1,2))*z/k(1,1),z)-v.t);
        if(!plane.above(world)){z=0;++removed;}
    }
    return removed;
}

// Use measured foreground/background seeds to follow RGB object boundaries.
// This only rejects depth: labels never generate a surface or bridge a hole.
// A support plane adds seeds when available. Otherwise verified target pixels
// and an unoccupied image border supply them. The caller excludes head scans.
int isolateObjectImage(const View& v,Mat& checked,const SupportPlane& plane,
                       const Vec3d& center,double selection,bool& applied) {
    applied=false;auto k=smallK(v);auto target=v.R*center+v.t;
    if(target[2]<.08)return 0;
    double targetX=k(0,0)*target[0]/target[2]+k(0,2),targetY=k(1,1)*target[1]/target[2]+k(1,2);
    if(targetX<0 || targetY<0 || targetX>=checked.cols || targetY>=checked.rows)return 0;
    Mat labels(checked.size(),CV_8U,cv::Scalar(cv::GC_PR_BGD));
    int foreground=0,background=0;
    for(int y=0;y<checked.rows;++y)for(int x=0;x<checked.cols;++x) {
        float z=checked.at<float>(y,x),raw=v.depth.at<float>(y,x);
        bool border=x==0 || y==0 || x==checked.cols-1 || y==checked.rows-1;
        if(raw<=0) {
            if(border){labels.at<uint8_t>(y,x)=cv::GC_BGD;++background;}
            continue;
        }
        const float seedDepth=z>0?z:raw;
        auto world=v.R.t()*(Vec3d((x-k(0,2))*seedDepth/k(0,0),(y-k(1,2))*seedDepth/k(1,1),seedDepth)-v.t);
        if(plane.valid && plane.normal.dot(world)<=plane.offset+plane.clearance) {
            labels.at<uint8_t>(y,x)=cv::GC_BGD;++background;continue;
        }
        if(z<=0)continue;
        world=v.R.t()*(Vec3d((x-k(0,2))*z/k(0,0),(y-k(1,2))*z/k(1,1),z)-v.t);
        const bool above=!plane.valid || plane.normal.dot(world)>plane.offset+plane.clearance+.003;
        const double distance=cv::norm(world-center);
        if(above && distance<selection*.55)labels.at<uint8_t>(y,x)=cv::GC_PR_FGD;
        // The aim can be inside the object while measurements lie on its
        // visible shell. Seed its central ray footprint with verified depth
        // bounded in 3D, never an infinite vertical cylinder.
        const double rayRadius=std::hypot((x-targetX)*target[2]/k(0,0),(y-targetY)*target[2]/k(1,1));
        // Colour is not evidence against an independently measured raised
        // surface. Centre-only seeds model the white contents of a hollow
        // target but can classify its dark rim as background. Protect bounded
        // raised target depth as foreground too; a measured table remains
        // background and no missing depth is generated by these seeds.
        const bool raisedTarget=plane.valid && distance<selection*.42 &&
            plane.normal.dot(world)>plane.offset+plane.clearance+std::max(.008,selection*.03);
        if(above && distance<selection*.55 && (rayRadius<selection*.06 || raisedTarget)) {
            labels.at<uint8_t>(y,x)=cv::GC_FGD;++foreground;
        }
    }
    if(foreground<std::max(30,checked.cols/8) || background<100)return 0;
    // Matching needs fine texture, while RGB foreground classification does
    // not need a 480px max-flow graph for every frame. Bound that graph on the
    // phone without lowering stereo resolution or changing measured depth.
    int width=std::min(256,checked.cols);
    cv::Size maskSize(width,int(std::round(double(width)*checked.rows/checked.cols)));
    Mat image,smallLabels,backgroundModel,foregroundModel;
    cv::resize(v.rgb,image,maskSize,0,0,cv::INTER_AREA);
    cv::resize(labels,smallLabels,maskSize,0,0,cv::INTER_NEAREST);
    if(cv::countNonZero(smallLabels==cv::GC_FGD)<16 || cv::countNonZero(smallLabels==cv::GC_BGD)<40)return 0;
    cv::grabCut(image,smallLabels,{},backgroundModel,foregroundModel,2,cv::GC_INIT_WITH_MASK);
    Mat fullLabels;cv::resize(smallLabels,fullLabels,checked.size(),0,0,cv::INTER_NEAREST);
    // Preserve the exact measured foreground seeds through mask resampling.
    fullLabels.setTo(cv::GC_FGD,labels==cv::GC_FGD);
    fullLabels.setTo(cv::GC_BGD,labels==cv::GC_BGD);labels=fullLabels;
    applied=true;int removed=0;
    for(int y=0;y<checked.rows;++y)for(int x=0;x<checked.cols;++x) {
        auto label=labels.at<uint8_t>(y,x);
        if((label==cv::GC_BGD || label==cv::GC_PR_BGD) && checked.at<float>(y,x)>0) {
            checked.at<float>(y,x)=0;++removed;
        }
    }
    return removed;
}

// Reconstruct bounded planar patches from multi-view measurements. A patch is
// accepted only inside the convex support hull and with colour/depth agreement
// in at least two source photos. No opposite/hidden face or cuboid is generated.
std::vector<uint8_t> planarPatches(const std::vector<uint8_t>& blob,const std::vector<View>& vs,
                                 const std::vector<float>& points,const std::vector<int>& sourceViews,
                                 float resolution,int& patchCount) {
    std::vector<Vec3d> samples;std::vector<int> ids;
    int stride=std::max(1,int(sourceViews.size()/6000));
    for(int i=0;i<int(sourceViews.size());i+=stride){samples.push_back(Vec3d(points[i*3],points[i*3+1],points[i*3+2]));ids.push_back(i);}
    struct Patch {Vec3d origin,normal,u,v;std::vector<cv::Point2f> hull;std::vector<int> views;
        std::vector<int> grid;int W=0,H=0;float minU=0,minV=0,step=0;bool active=false;};
    std::vector<Patch> patches;cv::RNG random(0x53465031);
    for(int pass=0;pass<6 && samples.size()>=200;++pass) {
        std::vector<int> best;
        for(int trial=0;trial<400;++trial) {
            auto a=samples[random.uniform(0,int(samples.size()))],b=samples[random.uniform(0,int(samples.size()))],c=samples[random.uniform(0,int(samples.size()))];
            auto n=(b-a).cross(c-a);double len=cv::norm(n);if(len<1e-7)continue;n/=len;double d=n.dot(a);
            std::vector<int> support;for(int i=0;i<int(samples.size());++i)if(std::abs(n.dot(samples[i])-d)<.0025)support.push_back(i);
            if(support.size()>best.size())best=std::move(support);
        }
        if(best.size()<200)break;
        Mat data(int(best.size()),3,CV_64F);std::set<int> observed;
        for(int i=0;i<int(best.size());++i){for(int j=0;j<3;++j)data.at<double>(i,j)=samples[best[i]][j];observed.insert(sourceViews[ids[best[i]]]);}
        cv::PCA pca(data,Mat(),cv::PCA::DATA_AS_ROW);
        Patch patch;
        for(int j=0;j<3;++j){patch.origin[j]=pca.mean.at<double>(0,j);patch.normal[j]=pca.eigenvectors.at<double>(2,j);patch.u[j]=pca.eigenvectors.at<double>(0,j);}
        patch.v=patch.normal.cross(patch.u);
        if(patch.normal.dot(vs[*observed.begin()].center()-patch.origin)<0){patch.normal=-patch.normal;patch.v=-patch.v;}
        std::vector<cv::Point2f> uv;for(int i:best){auto d=samples[i]-patch.origin;uv.emplace_back(float(d.dot(patch.u)),float(d.dot(patch.v)));}
        cv::convexHull(uv,patch.hull);double area=cv::contourArea(patch.hull);
        if(observed.size()>=3 && area>.0008 && std::sqrt(pca.eigenvalues.at<double>(2))<.002)
            {patch.views.assign(observed.begin(),observed.end());patches.push_back(std::move(patch));}
        std::vector<uint8_t> remove(samples.size(),0);for(int i:best)remove[i]=1;
        std::vector<Vec3d> remaining;std::vector<int> nextIds;for(int i=0;i<int(samples.size());++i)if(!remove[i]){remaining.push_back(samples[i]);nextIds.push_back(ids[i]);}
        samples=std::move(remaining);ids=std::move(nextIds);
    }
    if(patches.empty())return blob;
    uint32_t n=0,m=0,flags=0;std::memcpy(&n,blob.data()+4,4);std::memcpy(&m,blob.data()+8,4);std::memcpy(&flags,blob.data()+12,4);
    if((flags&3)!=3)return blob;
    std::vector<float> xyz(n*3),normal(n*3);std::vector<uint32_t> rgb(n),index(m);
    std::memcpy(xyz.data(),blob.data()+16,n*12);std::memcpy(normal.data(),blob.data()+16+n*12,n*12);
    std::memcpy(rgb.data(),blob.data()+16+n*24,n*4);std::memcpy(index.data(),blob.data()+16+n*28,m*4);
    auto sampleColor=[&](const Patch& patch,const Vec3d& p,uint32_t& color) {
        std::vector<std::pair<double,int>> candidates;
        for(int i:patch.views) {auto delta=vs[i].center()-p;double facing=patch.normal.dot(delta)/cv::norm(delta);if(facing>.25)candidates.push_back({-facing,i});}
        std::sort(candidates.begin(),candidates.end());std::vector<cv::Vec3b> colors;
        for(auto candidate:candidates) {
            auto& v=vs[candidate.second];auto c=v.R*p+v.t;if(c[2]<.08)continue;auto uv=project(v,p);
            int x=int(std::round(uv.x)),y=int(std::round(uv.y));if(x<1 || y<1 || x>=v.rgb.cols-1 || y>=v.rgb.rows-1)continue;
            auto k=smallK(v);
            float depth=sampleSurfaceDepth(v.depth,k(0,0)*c[0]/c[2]+k(0,2),k(1,1)*c[1]/c[2]+k(1,2));
            // Matching colour in an unmeasured pixel is not plane evidence.
            // The old zero-depth branch accepted it and extended convex-hull
            // patches into background/holes, producing large flat wings.
            if(depth<=0 || std::abs(depth-c[2])>std::max(.003,c[2]*.015))continue;
            auto pixel=v.rgb.at<cv::Vec3b>(y,x);
            bool agrees=colors.empty() || cv::norm(cv::Vec3d(pixel)-cv::Vec3d(colors.front()))<65;
            if(agrees)colors.push_back(pixel);if(colors.size()==3)break;
        }
        if(colors.size()<2)return false;
        cv::Vec3d avg(0,0,0);for(auto c:colors)avg+=cv::Vec3d(c);avg/=double(colors.size());
        color=0xff000000|uint32_t(avg[0])<<16|uint32_t(avg[1])<<8|uint32_t(avg[2]);return true;
    };
    std::vector<uint32_t> added;
    for(auto& patch:patches) {
        float minU=1e9,maxU=-1e9,minV=1e9,maxV=-1e9;
        for(auto p:patch.hull){minU=std::min(minU,p.x);maxU=std::max(maxU,p.x);minV=std::min(minV,p.y);maxV=std::max(maxV,p.y);}
        // Match measured voxel resolution. Oversampling the fitted plane adds
        // no geometry evidence and can trigger coarse Dart budget reduction,
        // erasing the very box edges and printed colours being preserved.
        float step=std::max(.002f,resolution);int W=int(std::ceil((maxU-minU)/step))+1,H=int(std::ceil((maxV-minV)/step))+1;
        if(W*H>100000)continue;std::vector<int> grid(W*H,-1);size_t before=added.size();
        for(int y=0;y<H;++y)for(int x=0;x<W;++x) {
            cv::Point2f uv(minU+x*step,minV+y*step);if(cv::pointPolygonTest(patch.hull,uv,false)<0)continue;
            auto p=patch.origin+patch.u*uv.x+patch.v*uv.y;uint32_t color;if(!sampleColor(patch,p,color))continue;
            grid[y*W+x]=int(rgb.size());for(double a:p.val)xyz.push_back(float(a));for(double a:patch.normal.val)normal.push_back(float(a));rgb.push_back(color);
        }
        for(int y=0;y<H-1;++y)for(int x=0;x<W-1;++x) {
            int a=grid[y*W+x],b=grid[y*W+x+1],c=grid[(y+1)*W+x+1],d=grid[(y+1)*W+x];
            if(a>=0 && b>=0 && c>=0)added.insert(added.end(),{uint32_t(a),uint32_t(b),uint32_t(c)});
            if(a>=0 && c>=0 && d>=0)added.insert(added.end(),{uint32_t(a),uint32_t(c),uint32_t(d)});
        }
        if(added.size()>before+300){++patchCount;patch.active=true;patch.grid=std::move(grid);patch.W=W;patch.H=H;patch.minU=minU;patch.minV=minV;patch.step=step;}
        else added.resize(before);
    }
    // Replace only coplanar faces fully covered by measured patch cells. A
    // centroid inside a patch does not establish coverage of a slanted rim or
    // a face crossing the boundary of a hole. Preserve those measured faces.
    std::vector<uint32_t> retained;
    for(size_t i=0;i<index.size();i+=3) {
        Vec3d face[3];
        for(int j=0;j<3;++j){uint32_t id=index[i+j];face[j]=Vec3d(xyz[id*3],xyz[id*3+1],xyz[id*3+2]);}
        auto faceNormal=(face[1]-face[0]).cross(face[2]-face[0]);double length=cv::norm(faceNormal);
        bool covered=false;
        for(auto& patch:patches) {
            if(!patch.active || length<1e-12 || std::abs(faceNormal.dot(patch.normal))/length<.965925826)continue;
            bool allCovered=true;
            for(auto p:face) {
                auto d=p-patch.origin;
                int x=int(std::floor((d.dot(patch.u)-patch.minU)/patch.step)),y=int(std::floor((d.dot(patch.v)-patch.minV)/patch.step));
                if(std::abs(d.dot(patch.normal))>=.0025 || x<0 || y<0 || x>=patch.W-1 || y>=patch.H-1 ||
                   patch.grid[y*patch.W+x]<0 || patch.grid[y*patch.W+x+1]<0 || patch.grid[(y+1)*patch.W+x]<0 || patch.grid[(y+1)*patch.W+x+1]<0) {
                    allCovered=false;break;
                }
            }
            if(allCovered){covered=true;break;}
        }
        if(!covered)retained.insert(retained.end(),index.begin()+i,index.begin()+i+3);
    }
    retained.insert(retained.end(),added.begin(),added.end());n=uint32_t(rgb.size());m=uint32_t(retained.size());
    std::vector<uint8_t> result(16+n*28+m*4);uint32_t header[4]={0x53544D31,n,m,flags};
    std::memcpy(result.data(),header,16);std::memcpy(result.data()+16,xyz.data(),n*12);std::memcpy(result.data()+16+n*12,normal.data(),n*12);
    std::memcpy(result.data()+16+n*24,rgb.data(),n*4);std::memcpy(result.data()+16+n*28,retained.data(),m*4);return result;
}
}

#ifdef STRUCTURA_OPENMVS_INPUT
void exportOpenMvsInput(const std::vector<View>& views, const std::vector<Track>& tracks, const Vec3d& center, float size, const std::string& outputPath, bool aim) {
        StructuraMvsInput::Interface scene;
        for(size_t i=0;i<views.size();++i) {
            const auto& view=views[i];
            StructuraMvsInput::Interface::Platform platform;
            platform.name="Structura metric RGB";
            StructuraMvsInput::Interface::Platform::Camera camera;
            camera.name="ARCore calibrated physical camera";
            camera.width=view.sourceSize.width;camera.height=view.sourceSize.height;
            camera.K=view.K;
            const double sx=double(view.sourceSize.width)/view.rgb.cols,sy=double(view.sourceSize.height)/view.rgb.rows;
            camera.K(0,0)*=sx;camera.K(1,1)*=sy;
            camera.K(0,2)=(camera.K(0,2)+.5)*sx-.5;camera.K(1,2)=(camera.K(1,2)+.5)*sy-.5;
            camera.R=Matx33d::eye();camera.C={0,0,0};
            platform.cameras.push_back(camera);
            auto c=view.center();platform.poses.emplace_back(view.R,cv::Point3d(c[0],c[1],c[2]));
            scene.platforms.push_back(platform);
            StructuraMvsInput::Interface::Image image;
            image.name=view.sourcePath;image.platformID=i;image.cameraID=0;image.poseID=0;image.ID=i;
            scene.images.push_back(image);
        }
        size_t targetTracks=0;
        for(const auto& track:tracks) {
            if(track.obs.size()<3)continue;
            StructuraMvsInput::Interface::Vertex vertex;
            vertex.X={float(track.point[0]),float(track.point[1]),float(track.point[2])};
            std::set<uint32_t> unique;
            for(const auto& o:track.obs)if(unique.insert(o.view).second)vertex.views.push_back({uint32_t(o.view),0});
            if(vertex.views.size()>=3) {
                if(contains(track.point,center,size*.5))++targetTracks;
                // OpenMVS uses the full calibrated scene to score view overlap.
                // Crop the fused surface to the ROI, not the sparse SfM anchors.
                scene.vertices.push_back(vertex);
            }
        }
        if(targetTracks<40)throw std::runtime_error("OpenMVS input has too few target feature tracks");
        scene.obb.ptMin={center[0]-size*.5,center[1]-size*.5,center[2]-size*.5};
        scene.obb.ptMax={center[0]+size*.5,center[1]+size*.5,center[2]+size*.5};
        if(!StructuraMvsInput::ARCHIVE::SerializeSave(scene,outputPath+"/scene.mvs"))throw std::runtime_error("Cannot write calibrated OpenMVS input");
        std::ofstream report(outputPath+"/openmvs_input.json");
        report<<"{\"frames\":"<<views.size()<<",\"tracks\":"<<scene.vertices.size()<<",\"targetTracks\":"<<targetTracks<<",\"sparseCrop\":false,\"surfaceCrop\":true,\"space\":\"ARWorldMeters\",\"selectionMeters\":"<<size<<",\"targetSeed\":\""<<(aim?"captureAim":"photoFeatures")<<"\",\"center\":["<<center[0]<<","<<center[1]<<","<<center[2]<<"],\"clinicalValidated\":false}";
        if(!report)throw std::runtime_error("Cannot write OpenMVS input report");
}
#endif

void reconstructPhotos(const std::string& input,const std::string& output,float selectionSize,const std::function<void(int,int)>& progress,bool completePlanarSurfaces,bool headMode,bool refinePoses,bool reviewFusion,bool prepareTexture) {
    if(!std::isfinite(selectionSize) || selectionSize<.1 || selectionSize>1)throw std::runtime_error("Invalid object selection");
    auto started=std::chrono::steady_clock::now();cv::setNumThreads(2);auto vs=load(input,headMode);
    if(headMode) {
        completePlanarSurfaces=false;
    }
    std::set<int> capIds,capRegions;
    auto codedTracks=headMode?capTracks(vs):std::vector<Track>{};
    Vec3d codedCenter;if(headMode)codedCenter=capTarget(codedTracks,capIds,capRegions);
    Vec3d captureAimCentre;
    bool captureAim=!headMode && estimateAimTarget(vs,selectionSize,captureAimCentre);
    // The aim locates the selection; it does not verify subpixel photo
    // alignment. Refine supported feature tracks against bounded metric AR
    // priors even for a centred target, before attempting dense stereo.
    auto tracks=features(vs,!headMode);tracks.insert(tracks.end(),codedTracks.begin(),codedTracks.end());int initialTracks=int(tracks.size());
    std::vector<double> initialTargetDepths;
    for(auto& track:tracks)for(auto& o:track.obs)if(o.view==0 &&
        std::abs(o.pixel.x-vs[0].rgb.cols*.5)<vs[0].rgb.cols*.25 &&
        std::abs(o.pixel.y-vs[0].rgb.rows*.5)<vs[0].rgb.rows*.25) {
        double z=(vs[0].R*track.point+vs[0].t)[2];
        if(z>.08 && z<2)initialTargetDepths.push_back(z);
    }
    double initialTargetMedian=initialTargetDepths.empty()?0:median(initialTargetDepths);
    const bool refineCameraPoses=headMode || refinePoses;
    if(refineCameraPoses && (tracks.size()>=40 || !captureAim))refine(vs,tracks);
    if(headMode)codedCenter=capTarget(tracks,capIds,capRegions);
    if(headMode) {
        std::ofstream landmarks(output+"/photo_cap_landmarks.json");
        landmarks<<"{\"family\":\"SC20-v1\",\"space\":\"ARWorldMeters\",\"clinicalValidated\":false,\"points\":[";bool comma=false;
        for(auto& t:tracks)if(t.capId>=0) {
            if(comma)landmarks<<",";comma=true;
            landmarks<<"{\"id\":"<<t.capId<<",\"region\":"<<(t.capId==48?8:t.capId/6)<<",\"views\":"<<t.obs.size()<<",\"xyz\":["<<t.point[0]<<","<<t.point[1]<<","<<t.point[2]<<"]}";
        }
        landmarks<<"]}";
    }
    if(captureAim) {
        Vec3d refinedAim;
        if(estimateAimTarget(vs,selectionSize,refinedAim))captureAimCentre=refinedAim;
    }
    double maxPoseShift=0,initialPath=0,refinedPath=0;
    for(int i=0;i<int(vs.size());++i) {
        Vec3d original=-vs[i].initialR.t()*vs[i].initialT;
        maxPoseShift=std::max(maxPoseShift,cv::norm(vs[i].center()-original));
        if(i>0) {
            initialPath+=cv::norm(original+vs[i-1].initialR.t()*vs[i-1].initialT);
            refinedPath+=cv::norm(vs[i].center()-vs[i-1].center());
        }
    }
    for(auto& v:vs){v.descriptors.release();v.keys.clear();}
    std::ofstream debug(output+"/photo_features.json");
    debug<<"{\"initialTracks\":"<<initialTracks<<",\"refinedTracks\":"<<tracks.size()<<",\"targetDepthsByView\":[";
    for(int i=0;i<std::min(8,int(vs.size()));++i) {
        if(i)debug<<",";debug<<"[";bool comma=false;
        for(auto& t:tracks)for(auto& o:t.obs)if(o.view==i && std::abs(o.pixel.x-vs[i].rgb.cols*.5)<vs[i].rgb.cols*.25 && std::abs(o.pixel.y-vs[i].rgb.rows*.5)<vs[i].rgb.rows*.25) {
            if(comma)debug<<",";debug<<(vs[i].R*t.point+vs[i].t)[2];comma=true;
        }
        debug<<"]";
    }
    debug<<"]}";debug.close();
    // Seed from triangulated target features, never a possibly wrong raw-depth
    // background pixel. Reject a broad/inconsistent target depth distribution.
    int seed=-1;Vec3d center;double seedDepth=0;int targetTracks=0;
    if(headMode) {
        center=codedCenter;targetTracks=capIds.size();
        for(int i=0;i<int(vs.size());++i)if(vs[i].capMarkers.size()>=3 && (vs[i].R*center+vs[i].t)[2]>.08) {
            seed=i;seedDepth=(vs[i].R*center+vs[i].t)[2];break;
        }
    } else if(!captureAim)estimateFeatureTarget(vs,tracks,center,seed,seedDepth,targetTracks);
    bool aimSeed=false;
    if(captureAim) {
        center=captureAimCentre;
        std::vector<double> depths;for(auto& view:vs)depths.push_back((view.R*center+view.t)[2]);
        double typical=median(depths),best=1e9;
        for(int i=0;i<int(vs.size());++i)if(std::abs(depths[i]-typical)<best) {
            best=std::abs(depths[i]-typical);seed=i;seedDepth=depths[i];
        }
        aimSeed=true;
    }
    if(seed<0)throw std::runtime_error("The target has too few consistent photo matches or viewing rays");
    double half=selectionSize*.5;
    // The selection centre can be near a camera while a different measured
    // face in the same volume remains visible. In that case select partners
    // around a supported central photo feature, instead of rejecting the
    // whole view solely because the volume centre is closer than 8 cm.
    std::vector<Vec3d> partnerTargets(vs.size(),center);
    for(int i=0;i<int(vs.size());++i)if(neighbors(vs,i,center).size()<2) {
        std::vector<std::pair<double,Vec3d>> samples;
        for(auto& track:tracks)if(contains(track.point,center,half))for(auto& o:track.obs)if(o.view==i &&
            std::abs(o.pixel.x-vs[i].rgb.cols*.5)<vs[i].rgb.cols*.25 &&
            std::abs(o.pixel.y-vs[i].rgb.rows*.5)<vs[i].rgb.rows*.25) {
            double z=(vs[i].R*track.point+vs[i].t)[2];
            if(z>.08 && z<2)samples.push_back({z,track.point});
        }
        std::sort(samples.begin(),samples.end(),[](auto& a,auto& b){return a.first<b.first;});
        for(auto& sample:samples) {
            Vec3d sum(0,0,0);int support=0;
            for(auto& other:samples)if(std::abs(sample.first-other.first)<std::max(.012,sample.first*.08)) {
                sum+=other.second;++support;
            }
            if(support>=8 && neighbors(vs,i,sum/support).size()>=2) {
                partnerTargets[i]=sum/support;break;
            }
        }
    }
    int planarFillPixels=0;std::vector<int> partnerCounts,rawDepthCounts;
    for(int i=0;i<int(vs.size());++i) {
        double nearZ=1e9,farZ=0;
        for(int a=-1;a<=1;a+=2)for(int b=-1;b<=1;b+=2)for(int c=-1;c<=1;c+=2) {
            double z=(vs[i].R*(center+Vec3d(a*half,b*half,c*half))+vs[i].t)[2];nearZ=std::min(nearZ,z);farZ=std::max(farZ,z);
        }
        vs[i].depth=farZ>.08?stereo(vs,i,std::max(.08,nearZ),farZ,center,half,&partnerTargets[i]):Mat::zeros(vs[i].gray.size(),CV_32F);
        if(headMode) {
            Mat mask;cv::resize(vs[i].capMask,mask,vs[i].gray.size(),0,0,cv::INTER_NEAREST);
            vs[i].depth.setTo(0,mask==0);
        }
        partnerCounts.push_back(int(neighbors(vs,i,partnerTargets[i]).size()));
        rawDepthCounts.push_back(cv::countNonZero(vs[i].depth));
        if(completePlanarSurfaces)planarFillPixels+=completeMeasuredPlanes(vs[i],center,half);
        if(progress)progress(i+1,int(vs.size()));
    }
    float res=std::clamp(selectionSize/100,.002f,.008f);TSDFVolume volume(float(center[0]-half),float(center[0]+half),float(center[1]-half),float(center[1]+half),float(center[2]-half),float(center[2]+half),res);
    if(volume.W==0)throw std::runtime_error("Not enough memory for reconstruction");
    volume.colors.assign(volume.sdf.size(),0xff808080);
    std::vector<float> points;std::vector<uint32_t> colors;std::vector<int> sourceViews;int usedViews=0,sampledViews=0;
    std::vector<Mat> checkedDepths(vs.size());
    std::vector<int> acceptedByView;const int sampleBudget=200000/int(vs.size());
    for(int i=0;i<int(vs.size());++i) {
        auto& v=vs[i];auto k=smallK(v);auto ns=neighbors(vs,i,partnerTargets[i]);Mat checked=Mat::zeros(v.depth.size(),CV_32F);int accepted=0;
        if(ns.size()<2){acceptedByView.push_back(0);continue;}
        for(int y=0;y<v.depth.rows;++y)for(int x=0;x<v.depth.cols;++x) {
            float z=v.depth.at<float>(y,x);if(!std::isfinite(z) || z<=0)continue;
            Vec3d world=v.R.t()*(Vec3d((x-k(0,2))*z/k(0,0),(y-k(1,2))*z/k(1,1),z)-v.t);int agreement=0;
            std::vector<double> consistentDepths{z};
            for(int j:ns) {
                auto c=vs[j].R*world+vs[j].t;if(c[2]<=0)continue;auto kj=smallK(vs[j]);
                double u=kj(0,0)*c[0]/c[2]+kj(0,2),row=kj(1,1)*c[1]/c[2]+kj(1,2);
                float other=sampleSurfaceDepth(vs[j].depth,u,row);
                if(other<=0 || std::abs(other-c[2])>std::max(.003,c[2]*.02))continue;
                auto measured=vs[j].R.t()*(Vec3d((u-kj(0,2))*other/kj(0,0),(row-kj(1,2))*other/kj(1,1),other)-vs[j].t);
                auto returned=v.R*measured+v.t;if(returned[2]<=0)continue;
                double rx=k(0,0)*returned[0]/returned[2]+k(0,2),ry=k(1,1)*returned[1]/returned[2]+k(1,2);
                if(std::hypot(rx-x,ry-y)>1.5)continue;
                ++agreement;consistentDepths.push_back(returned[2]);
            }
            if(agreement<2)continue;
            float refined=float(median(consistentDepths));
            auto refinedWorld=v.R.t()*(Vec3d((x-k(0,2))*refined/k(0,0),(y-k(1,2))*refined/k(1,1),refined)-v.t);
            if(!contains(refinedWorld,center,half))continue;
            checked.at<float>(y,x)=refined;++accepted;
        }
        acceptedByView.push_back(accepted);
        if(appendCheckedSamples(v,checked,accepted,i,sampleBudget,points,colors,sourceViews)>0)++sampledViews;
        checkedDepths[i]=std::move(checked);
    }
    const auto support=headMode?SupportPlane{}:measuredSupportPlane(points,center,selectionSize,res);
    int supportRemoved=0,foregroundRemoved=0,foregroundViews=0;
    points.clear();colors.clear();sourceViews.clear();sampledViews=0;
    for(int i=0;i<int(vs.size());++i) {
        if(checkedDepths[i].empty())continue;
        supportRemoved+=removeSupportDepth(vs[i],checkedDepths[i],support);
        bool segmented=false;
        if(!headMode)foregroundRemoved+=isolateObjectImage(vs[i],checkedDepths[i],support,center,selectionSize,segmented);
        if(segmented)++foregroundViews;
        const int accepted=cv::countNonZero(checkedDepths[i]);acceptedByView[i]=accepted;
        if(appendCheckedSamples(vs[i],checkedDepths[i],accepted,i,sampleBudget,points,colors,sourceViews)>0)++sampledViews;
        // Planar completion must see the isolated surface too; otherwise it
        // can reintroduce the table that was removed before TSDF integration.
        vs[i].depth=checkedDepths[i];
        if(accepted>100){++usedViews;integrate(volume,vs[i],checkedDepths[i],!headMode);}
    }
    // Keep the marker-head path unchanged until a real cap scan is available.
    if(!headMode)regularizePhotoVolume(volume);
    int interpolatedVoxels=headMode?0:interpolateIsolatedMeasuredGaps(volume);
    auto mesh=meshVolume(volume);int planarPatchesCount=0;
    if(completePlanarSurfaces)mesh=planarPatches(mesh,vs,points,sourceViews,res,planarPatchesCount);
    uint32_t vertices=0,indices=0,meshFlags=0;if(mesh.size()>=16){std::memcpy(&vertices,mesh.data()+4,4);std::memcpy(&indices,mesh.data()+8,4);std::memcpy(&meshFlags,mesh.data()+12,4);}
    // Acquisition facts, not an accuracy score. Camera coverage cannot prove
    // unseen surfaces, and touching the selection boundary can mean clipping.
    std::vector<double> bearings;
    for(int i=0;i<int(vs.size());++i)if(acceptedByView[i]>100) {
        auto offset=vs[i].center()-center;
        if(std::hypot(offset[0],offset[2])>.01)bearings.push_back(std::atan2(offset[0],offset[2]));
    }
    std::sort(bearings.begin(),bearings.end());double largestGap=2*CV_PI;
    if(bearings.size()>1) {
        largestGap=bearings.front()+2*CV_PI-bearings.back();
        for(size_t i=1;i<bearings.size();++i)largestGap=std::max(largestGap,bearings[i]-bearings[i-1]);
    }
    int boundarySamples=0;
    for(size_t i=0;i<points.size();i+=3) {
        bool boundary=false;
        for(int axis=0;axis<3;++axis)if(std::abs(points[i+axis]-center[axis])>half-2*res)boundary=true;
        if(boundary)++boundarySamples;
    }
    std::ofstream report(output+"/photo_report.json");
    auto elapsed=std::chrono::duration<double>(std::chrono::steady_clock::now()-started).count();
    report<<"{\"provider\":\"onDevicePhotos\",\"frames\":"<<vs.size()<<",\"tracks\":"<<tracks.size()<<",\"targetTracks\":"<<targetTracks<<",\"seedDepthMeters\":"<<seedDepth<<",\"viewsWithDepth\":"<<usedViews<<",\"planarFillPixels\":"<<planarFillPixels<<",\"planarPatches\":"<<planarPatchesCount<<",\"completePlanarSurfaces\":"<<(completePlanarSurfaces?"true":"false")<<",\"points\":"<<colors.size()<<",\"vertices\":"<<vertices<<",\"triangles\":"<<indices/3<<",\"seconds\":"<<elapsed<<",\"center\":["<<center[0]<<","<<center[1]<<","<<center[2]<<"],\"selectionMeters\":"<<selectionSize;
    report<<",\"targetSeed\":\""<<(aimSeed?"captureAim":"photoFeatures")<<"\",\"targetSeedView\":"<<seed<<",\"initialTargetDepthMedian\":"<<initialTargetMedian<<",\"maxPoseRefinementShiftMeters\":"<<maxPoseShift
          <<",\"poseRefinementEnabled\":"<<(refineCameraPoses?"true":"false")
          <<",\"initialCameraPathMeters\":"<<initialPath<<",\"refinedCameraPathMeters\":"<<refinedPath;
    report<<",\"sampling\":\"perViewStratified\",\"sampledViews\":"<<sampledViews<<",\"acceptedPointsByView\":[";
    for(size_t i=0;i<acceptedByView.size();++i){if(i)report<<",";report<<acceptedByView[i];}
    report<<"],\"schemaVersion\":6,\"featureInitialization\":\""<<(headMode?"legacyCapTracks":"calibratedRayConsensus8px")<<"\",\"stereoPartners\":\"geometricRevisits\",\"subpixelDepth\":true"
          <<",\"stereoImageWidth\":"<<vs[0].gray.cols<<",\"stereoImageHeight\":"<<vs[0].gray.rows
          <<",\"stereoSearchDomain\":\"calibratedRayVolumeIntersection\""
          <<",\"voxelSizeMeters\":"<<res<<",\"fusionSampling\":\""<<(headMode?"supportedBilinear":"measuredPixelFootprint")<<"\",\"surfaceDenoising\":"<<(!headMode?"true":"false")<<",\"largestSupportedViewGapDegrees\":"<<largestGap*180/CV_PI
          <<",\"selectionBoundaryFraction\":"<<(colors.empty()?0:double(boundarySamples)/colors.size())
          <<",\"interpolatedVoxels\":"<<interpolatedVoxels<<",\"gapInterpolationMaxSpanMeters\":"<<(headMode?0:2*res)
          <<",\"surfaceExtraction\":\"observedMarchingTetrahedra\",\"meshTruncated\":"<<((meshFlags&4)?"true":"false");
    report<<",\"supportPlaneRemoved\":"<<(support.valid?"true":"false")<<",\"supportRejectedDepthPixels\":"<<supportRemoved;
    report<<",\"foregroundMethod\":\"measuredTargetGrabCut\",\"foregroundMaskedViews\":"<<foregroundViews
          <<",\"foregroundMaskWidth\":"<<std::min(256,vs[0].gray.cols)
          <<",\"foregroundRejectedDepthPixels\":"<<foregroundRemoved;
    if(support.valid)report<<",\"supportPlane\":{\"normal\":["<<support.normal[0]<<","<<support.normal[1]<<","<<support.normal[2]
        <<"],\"offsetMeters\":"<<support.offset<<",\"clearanceMeters\":"<<support.clearance<<",\"samples\":"<<support.samples<<"}";
    report<<",\"stereoPartnerCounts\":[";for(size_t i=0;i<partnerCounts.size();++i){if(i)report<<",";report<<partnerCounts[i];}
    report<<"],\"rawDepthPointsByView\":[";for(size_t i=0;i<rawDepthCounts.size();++i){if(i)report<<",";report<<rawDepthCounts[i];}
    report<<"],\"cameraTargetDistanceMeters\":[";for(size_t i=0;i<vs.size();++i){if(i)report<<",";report<<cv::norm(vs[i].center()-center);}
    report<<"],\"scanKind\":\""<<(headMode?"head":"object")<<"\",\"clinicalValidated\":false";
    if(headMode) {
        report<<",\"markerFamily\":\"SC20-v1\",\"stationaryTargetRequired\":true,\"surface\":\"outerFabricCap\",\"supportedCapIds\":[";
        bool comma=false;for(int id:capIds){if(comma)report<<",";report<<id;comma=true;}
        report<<"],\"supportedCapRegions\":[";comma=false;for(int region:capRegions){if(comma)report<<",";report<<region;comma=true;}
        report<<"],\"markerCountsByView\":[";for(size_t i=0;i<vs.size();++i){if(i)report<<",";report<<vs[i].capMarkers.size();}report<<"]";
    }
    report<<"}";report.close();
    // These gates prevent an empty/noisy handful of matches being published as
    // a completed surface. They do not establish unseen-face/360 coverage.
    if(usedViews<3 || colors.size()<1000 || indices<900)throw std::runtime_error("Not enough consistent photo depth to make an object surface");
    save(output+"/photo_mesh.stm1",mesh);
    std::ofstream cloud(output+"/photo_cloud.stc1",std::ios::binary);write(cloud,uint32_t(0x53544331));write(cloud,uint32_t(colors.size()));write(cloud,uint32_t(1));
    cloud.write(reinterpret_cast<char*>(points.data()),points.size()*4);cloud.write(reinterpret_cast<char*>(colors.data()),colors.size()*4);
    if(!cloud)throw std::runtime_error("Could not save photo cloud");
#ifdef STRUCTURA_OPENMVS_INPUT
    if(prepareTexture && !headMode)exportOpenMvsInput(vs,tracks,center,selectionSize,output,aimSeed);
#else
    if(prepareTexture)throw std::runtime_error("Photo texture backend is unavailable");
#endif
    // Explicit developer comparison. Reuse measured depth on the phone; no
    // extra geometry fitting, stereo reruns or changes to the published model.
    if(reviewFusion && !headMode) {
        struct Variant {const char* name;float voxel,band;bool denoise;};
        const Variant variants[]={{"coarse",.004f,4,true},{"short-band",res,1.5f,true},
                                  {"coarse-short-band",.004f,1.5f,true},{"unsmoothed",res,4,false}};
        for(const auto& variant:variants) {
            TSDFVolume alternative(float(center[0]-half),float(center[0]+half),float(center[1]-half),float(center[1]+half),float(center[2]-half),float(center[2]+half),variant.voxel);
            if(alternative.W==0)throw std::runtime_error("Not enough memory for fusion comparison");
            alternative.truncDist=alternative.res*variant.band;
            alternative.colors.assign(alternative.sdf.size(),0xff808080);
            for(size_t i=0;i<vs.size();++i)if(!checkedDepths[i].empty() && acceptedByView[i]>100)
                integrate(alternative,vs[i],checkedDepths[i],true);
            if(variant.denoise)regularizePhotoVolume(alternative);
            int filled=interpolateIsolatedMeasuredGaps(alternative);
            auto alternativeMesh=meshVolume(alternative);
            std::string folder=output+"/fusion-"+variant.name;
            save(folder+"/photo_mesh.stm1",alternativeMesh);
            std::ofstream metadata(folder+"/fusion_settings.json");
            metadata<<"{\"voxelSizeMeters\":"<<alternative.res<<",\"truncationMeters\":"<<alternative.truncDist
                    <<",\"surfaceDenoising\":"<<(variant.denoise?"true":"false")
                    <<",\"interpolatedVoxels\":"<<filled<<",\"gapInterpolationMaxSpanMeters\":"<<2*alternative.res<<"}";
        }
    }
}

#ifdef __ANDROID__
extern "C" JNIEXPORT jdoubleArray JNICALL Java_com_scan3d_structura_PhotoReconstructor_stereoAggregationRuntimeInfo(JNIEnv* env,jclass) {
    try {
        Mat gray(480,640,CV_32F);
        std::vector<float> costs(size_t(640)*480*96);
        uint32_t state=7901;
        auto random=[&] {state=1664525u*state+1013904223u;return float(state>>8)*(2.f/16777216.f);};
        for(int p=0;p<640*480;++p)gray.ptr<float>()[p]=random();
        for(auto& cost:costs)cost=random();
        auto start=std::chrono::steady_clock::now();
        auto reference=aggregateReference(costs,gray,96);
        auto middle=std::chrono::steady_clock::now();
        auto packed=aggregate(costs,gray,96);
        auto end=std::chrono::steady_clock::now();
        if(reference!=packed)throw std::runtime_error("SGM aggregation changed depth costs");
        jdouble seconds[2]={std::chrono::duration<double>(middle-start).count(),std::chrono::duration<double>(end-middle).count()};
        jdoubleArray result=env->NewDoubleArray(2);
        if(result)env->SetDoubleArrayRegion(result,0,2,seconds);
        return result;
    }catch(const std::exception& e){env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());return nullptr;}
}
extern "C" JNIEXPORT void JNICALL Java_com_scan3d_structura_PhotoReconstructor_prepareOpenMvsNative(JNIEnv* env,jclass,jstring input,jstring output,jfloat size) {
    const char* in=env->GetStringUTFChars(input,nullptr);if(!in)return;
    std::string inputPath(in);env->ReleaseStringUTFChars(input,in);
    const char* out=env->GetStringUTFChars(output,nullptr);if(!out)return;
    std::string outputPath(out);env->ReleaseStringUTFChars(output,out);
    try {
#ifdef STRUCTURA_OPENMVS_INPUT
        if(!std::isfinite(size) || size<.1 || size>1)throw std::runtime_error("Invalid object selection");
        auto views=load(inputPath,false);auto tracks=features(views);
        Vec3d center;bool aim=estimateAimTarget(views,size,center);
        if(tracks.size()>=40)refine(views,tracks);
        int seed=-1,count=0;double seedDepth=0;
        if(!aim)estimateFeatureTarget(views,tracks,center,seed,seedDepth,count);
        else {Vec3d revised;if(estimateAimTarget(views,size,revised))center=revised;}
        exportOpenMvsInput(views,tracks,center,size,outputPath,aim);
#else
        throw std::runtime_error("Build the OpenMVS Android dependencies before enabling this prototype");
#endif
    } catch(const std::exception& e) {if(!env->ExceptionCheck())env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());}
}
extern "C" JNIEXPORT void JNICALL Java_com_scan3d_structura_PhotoReconstructor_reconstructNative(JNIEnv* env,jclass,jstring input,jstring output,jfloat size,jobject callback,jboolean planar,jboolean head,jboolean refinePoses,jboolean reviewFusion,jboolean prepareTexture) {
    const char* in=env->GetStringUTFChars(input,nullptr);const char* out=env->GetStringUTFChars(output,nullptr);
    std::string inputPath(in),outputPath(out);env->ReleaseStringUTFChars(input,in);env->ReleaseStringUTFChars(output,out);
    jmethodID method=callback?env->GetMethodID(env->GetObjectClass(callback),"onProgress","(II)V"):nullptr;
    try {reconstructPhotos(inputPath,outputPath,size,[&](int n,int total){if(method)env->CallVoidMethod(callback,method,n,total);},planar,head,refinePoses,reviewFusion,prepareTexture);}
    catch(const std::exception& e){if(!env->ExceptionCheck())env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());}
}
#endif
