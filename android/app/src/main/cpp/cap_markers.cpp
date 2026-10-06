#include "cap_markers.h"
#include "cap_codes.h"
#include <opencv2/imgproc.hpp>
#include <algorithm>
#include <cmath>
#include <map>
#ifdef __ANDROID__
#include <jni.h>
#include <opencv2/imgcodecs.hpp>
#endif

namespace {
constexpr int bits=20;
constexpr uint32_t mask=(1u<<bits)-1;
uint32_t rotate(uint32_t value,int n) { return ((value<<n)|(value>>(bits-n)))&mask; }
cv::Point2f at(const cv::RotatedRect& e,double radius,double theta) {
    double a=e.angle*CV_PI/180,x=e.size.width*.5*radius*std::cos(theta),y=e.size.height*.5*radius*std::sin(theta);
    return {float(e.center.x+x*std::cos(a)-y*std::sin(a)),float(e.center.y+x*std::sin(a)+y*std::cos(a))};
}
double pixel(const cv::Mat& gray,const cv::Point2f& p) {
    int x=int(std::floor(p.x)),y=int(std::floor(p.y));
    if(x<0 || y<0 || x+1>=gray.cols || y+1>=gray.rows)return -1;
    double u=p.x-x,v=p.y-y;
    return (1-u)*(1-v)*gray.at<uint8_t>(y,x)+u*(1-v)*gray.at<uint8_t>(y,x+1)+
           (1-u)*v*gray.at<uint8_t>(y+1,x)+u*v*gray.at<uint8_t>(y+1,x+1);
}
}

std::vector<CapMarker> detectCapMarkers(const cv::Mat& image) {
    if(image.empty())return {};
    cv::Mat gray;if(image.channels()==1)gray=image;else cv::cvtColor(image,gray,cv::COLOR_BGR2GRAY);
    cv::Mat threshold;cv::adaptiveThreshold(gray,threshold,255,cv::ADAPTIVE_THRESH_GAUSSIAN_C,cv::THRESH_BINARY_INV,31,7);
    std::vector<std::vector<cv::Point>> contours;
    cv::findContours(threshold,contours,cv::RETR_LIST,cv::CHAIN_APPROX_NONE);
    std::map<int,std::vector<CapMarker>> found;
    for(auto& contour:contours) {
        if(contour.size()<24)continue;
        auto ellipse=cv::fitEllipse(contour);double small=std::min(ellipse.size.width,ellipse.size.height),large=std::max(ellipse.size.width,ellipse.size.height);
        if(small<24 || large>260 || small/large<.4)continue;
        double expected=CV_PI*small*large/4,area=cv::contourArea(contour);
        if(area/expected<.86 || area/expected>1.12)continue;
        double black=0,white=0;bool valid=true;
        for(int i=0;i<bits;++i) {
            double a=pixel(gray,at(ellipse,.94,i*2*CV_PI/bits)),b=pixel(gray,at(ellipse,.78,i*2*CV_PI/bits));
            if(a<0 || b<0){valid=false;break;}black+=a/bits;white+=b/bits;
        }
        if(!valid || white-black<65 || pixel(gray,ellipse.center)>black+(white-black)*.35)continue;
        double mid=(white+black)*.5;int border=0,quiet=0;
        for(int i=0;i<bits;++i) {
            if(pixel(gray,at(ellipse,.94,i*2*CV_PI/bits))<mid)++border;
            if(pixel(gray,at(ellipse,1.12,i*2*CV_PI/bits))>mid)++quiet;
        }
        if(border<18 || quiet<18)continue;
        int best=3,bestId=-1,second=bits;double bestConfidence=0;
        for(int phase=0;phase<32;++phase) {
            double offset=phase*2*CV_PI/(bits*32);uint32_t code=0;double confidence=1;
            for(int bit=0;bit<bits;++bit) {
                double angle=offset+bit*2*CV_PI/bits;
                double value=pixel(gray,at(ellipse,.58,angle));
                confidence=std::min(confidence,std::abs(value-mid)/(white-black));
                if(value<mid)code|=1u<<bit;
            }
            if(confidence<.20)continue;
            for(int turns=0;turns<bits;++turns) {
                auto spun=rotate(code,turns);
                for(int id=0;id<64;++id) {
                    int distance=__builtin_popcount(spun^kCapCodes[id]);
                    if(id==bestId) { if(distance<best || (distance==best && confidence>bestConfidence)) {best=distance;bestConfidence=confidence;}continue; }
                    if(distance<best) {second=best;best=distance;bestId=id;bestConfidence=confidence;}
                    else second=std::min(second,distance);
                }
            }
        }
        if(bestId<0 || best>1 || second-best<2 || bestId>48)continue;
        found[bestId].push_back({bestId,ellipse.center,ellipse,best});
    }
    std::vector<CapMarker> result;
    for(auto& group:found) {
        auto& candidates=group.second;
        std::sort(candidates.begin(),candidates.end(),[](auto& a,auto& b){return a.ellipse.size.area()>b.ellipse.size.area();});
        bool ambiguous=false;
        for(size_t i=1;i<candidates.size();++i)if(cv::norm(candidates[i].center-candidates[0].center)>
            std::max(candidates[i].ellipse.size.width,candidates[0].ellipse.size.width)*.4)ambiguous=true;
        // Duplicate IDs at distinct locations are never accepted as a match.
        if(!ambiguous)result.push_back(candidates[0]);
    }
    return result;
}

std::vector<CapMarker> detectCapMarkersForCapture(const cv::Mat& image) {
    if(image.empty())return {};
    if(image.cols<=1280)return detectCapMarkers(image);
    cv::Mat reduced;cv::resize(image,reduced,{1280,int(std::round(image.rows*1280./image.cols))});
    auto result=detectCapMarkers(reduced);
    float sx=float(image.cols)/reduced.cols,sy=float(image.rows)/reduced.rows;
    for(auto& marker:result) {
        marker.center.x=(marker.center.x+.5f)*sx-.5f;
        marker.center.y=(marker.center.y+.5f)*sy-.5f;
        marker.ellipse.center=marker.center;
        // A float rounding difference of at most one row is immaterial to masks.
        marker.ellipse.size.width*=sx;marker.ellipse.size.height*=sx;
    }
    return result;
}

cv::Mat capRegionMask(cv::Size size,const std::vector<CapMarker>& markers) {
    cv::Mat mask=cv::Mat::zeros(size,CV_8U);if(markers.size()<3)return mask;
    std::vector<cv::Point> centers;float radius=0;
    for(auto& marker:markers) { centers.push_back(marker.center);radius=std::max(radius,std::max(marker.ellipse.size.width,marker.ellipse.size.height)*.6f); }
    std::vector<cv::Point> hull;cv::convexHull(centers,hull);
    if(hull.size()<3 || cv::contourArea(hull)<100)return mask;
    cv::fillConvexPoly(mask,hull,255);int r=std::min(60,int(std::ceil(radius)));
    cv::dilate(mask,mask,cv::getStructuringElement(cv::MORPH_ELLIPSE,{r*2+1,r*2+1}));
    return mask;
}

#ifdef __ANDROID__
extern "C" JNIEXPORT jintArray JNICALL Java_com_scan3d_structura_HeadCapMarkers_detectNative(JNIEnv* env,jclass,jbyteArray jpeg) {
    std::vector<int> ids;
    try {
        std::vector<uint8_t> bytes(env->GetArrayLength(jpeg));
        env->GetByteArrayRegion(jpeg,0,bytes.size(),reinterpret_cast<jbyte*>(bytes.data()));
        auto image=cv::imdecode(bytes,cv::IMREAD_GRAYSCALE|cv::IMREAD_IGNORE_ORIENTATION);
        for(auto& marker:detectCapMarkersForCapture(image))ids.push_back(marker.id);
    } catch(const std::exception&) { /* Marker failure must not discard a captured photo. */ }
    auto result=env->NewIntArray(ids.size());
    if(result && !ids.empty())env->SetIntArrayRegion(result,0,ids.size(),ids.data());
    return result;
}
#endif
