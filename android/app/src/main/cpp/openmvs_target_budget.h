#pragma once
#include <MVS/Scene.h>
#include <cmath>
#include <vector>

namespace structura {
struct DepthSelection {
    std::vector<uint32_t> originalPoses;
    unsigned originalCalibrated=0;
    size_t references=0, targetTracks=0, allTargetTracks=0;
    double twoViewCoverage=1, threeViewCoverage=1;
    void restore(MVS::Scene& scene) const {
        if(originalPoses.empty()) return;
        for(size_t i=0;i<originalPoses.size();++i) scene.images[i].poseID=originalPoses[i];
        scene.nCalibratedImages=originalCalibrated;
    }
};
inline bool stableAnchorsSupportSelection(size_t stable, size_t total) {
    // Sparse captures must retain rare-view evidence too. The tt replay lost
    // measured regions when only 41% of target tracks could guide selection.
    return stable>=100 && total>0 && double(stable)/double(total)>=.6;
}
// Retain angular coverage and verified feature support instead of selecting
// every nth photo. All original photos return for final texture projection.
inline DepthSelection selectDepthReferences(MVS::Scene& scene) {
    DepthSelection result;result.references=scene.nCalibratedImages;
    const size_t n=scene.images.size();
    if(n<60 || !scene.IsBounded()) return result;
    std::vector<std::vector<size_t>> tracks(n);
    std::vector<unsigned> requirements;
    for(size_t p=0;p<scene.pointcloud.points.size();++p) {
        if(!scene.obb.Intersects(scene.pointcloud.points[p]))continue;
        std::vector<size_t> views;
        for(auto v:scene.pointcloud.pointViews[p]) if(v<n && scene.images[v].IsValid())views.push_back(v);
        if(views.size()<2)continue;
        ++result.allTargetTracks;
        // Isolated two/three-photo matches are useful sparse seeds, but forcing
        // all of them to survive makes almost every photo a depth reference.
        // Select with stable anchors verified in at least four original photos;
        // retain two selected rays for 99.5% of those anchors. Dense estimation
        // still uses five views and two geometric-consistency passes.
        if(views.size()<4)continue;
        size_t id=requirements.size();requirements.push_back(2);
        for(auto v:views)tracks[v].push_back(id);
    }
    result.targetTracks=requirements.size();
    if(!stableAnchorsSupportSelection(result.targetTracks,result.allTargetTracks))return result;
    const auto center=scene.obb.GetCenter();
    std::vector<SEACAVE::Point3> directions(n);
    for(size_t i=0;i<n;++i) {
        if(!scene.images[i].IsValid())continue;
        auto ray=scene.images[i].camera.C-SEACAVE::Point3(center[0],center[1],center[2]);
        const double length=cv::norm(ray);
        if(length<1e-6)return result;
        directions[i]=ray*(1./length);
    }
    std::vector<unsigned> support(requirements.size(),0);
    std::vector<bool> chosen(n,false);
    const size_t minimum=std::max(size_t(32),size_t(std::ceil(scene.nCalibratedImages*.5)));
    size_t selected=0;
    for(;selected<n;++selected) {
        size_t best=n;double bestScore=-1;
        for(size_t i=0;i<n;++i) {
            if(chosen[i] || !scene.images[i].IsValid())continue;
            double utility=0;
            for(auto p:tracks[i]) if(support[p]<requirements[p])utility+=support[p]==0?4:(support[p]==1?2:1);
            double nearest=2;
            if(selected)for(size_t j=0;j<n;++j)if(chosen[j])nearest=std::min(nearest,1.-directions[i].dot(directions[j]));
            double score=utility+requirements.size()*.2*nearest;
            if(score>bestScore) {bestScore=score;best=i;}
        }
        if(best==n)break;
        chosen[best]=true;for(auto p:tracks[best])++support[p];
        size_t two=0,three=0;
        for(size_t p=0;p<support.size();++p) {
            if(support[p]>=2)++two;
            if(support[p]>=3)++three;
        }
        result.twoViewCoverage=double(two)/support.size();
        result.threeViewCoverage=double(three)/support.size();
        bool angles=true;
        const double limit=1.-std::cos(8.*3.141592653589793/180.);
        for(size_t i=0;i<n && angles;++i)if(!chosen[i] && scene.images[i].IsValid()) {
            double nearest=2;
            for(size_t j=0;j<n;++j)if(chosen[j])nearest=std::min(nearest,1.-directions[i].dot(directions[j]));
            angles=nearest<=limit;
        }
        if(selected+1>=minimum && result.twoViewCoverage>=.995 && angles) {++selected;break;}
    }
    if(selected>=scene.nCalibratedImages)return result;
    result.originalCalibrated=scene.nCalibratedImages;
    result.originalPoses.reserve(n);
    for(size_t i=0;i<n;++i) {
        result.originalPoses.push_back(scene.images[i].poseID);
        if(!chosen[i])scene.images[i].poseID=NO_ID;
    }
    scene.nCalibratedImages=unsigned(selected);result.references=selected;
    for(size_t p=scene.pointcloud.points.size();p-->0;) {
        auto& views=scene.pointcloud.pointViews[p];
        MVS::PointCloud::ViewArr kept;
        MVS::PointCloud::WeightArr weights;
        const bool weighted=!scene.pointcloud.pointWeights.empty();
        for(size_t v=0;v<views.size();++v)if(views[v]<chosen.size() && chosen[views[v]]) {
            kept.push_back(views[v]);if(weighted)weights.push_back(scene.pointcloud.pointWeights[p][v]);
        }
        if(kept.size()<2)scene.pointcloud.RemovePoint(p);
        else {views=std::move(kept);if(weighted)scene.pointcloud.pointWeights[p]=std::move(weights);}
    }
    return result;
}
struct TargetBudget {
    double activePixelRatio = 1.;
    size_t masks = 0;
};
// Project the entire capture volume, not a silhouette guessed from the photos.
// Padding keeps NCC windows and the coarse pyramid away from the mask boundary.
// A camera inside/intersecting the volume uses the complete image safely.
inline cv::Mat projectedVolumeMask(const MVS::Image& image, const SEACAVE::OBB3f& box) {
    cv::Mat mask(int(image.height), int(image.width), CV_16UC1, cv::Scalar(255));
    SEACAVE::OBB3f::POINT corners[8]; box.GetCorners(corners);
    std::vector<cv::Point> projected;
    for (const auto& corner : corners) {
        const auto q = image.camera.ProjectPointRT3(SEACAVE::Point3(corner[0],corner[1],corner[2]));
        if (!std::isfinite(q.z) || q.z <= 1e-5) return mask;
        const auto p = image.camera.ProjectPoint(SEACAVE::Point3(corner[0],corner[1],corner[2]));
        if (!std::isfinite(p.x) || !std::isfinite(p.y) ||
            std::abs(p.x)>1e6 || std::abs(p.y)>1e6) return mask;
        projected.emplace_back(int(std::floor(p.x)),int(std::floor(p.y)));
        projected.emplace_back(int(std::ceil(p.x)),int(std::ceil(p.y)));
    }
    std::vector<cv::Point> hull;
    cv::convexHull(projected,hull);
    mask.setTo(0);
    cv::fillConvexPoly(mask,hull,cv::Scalar(255));
    const int padding = std::max(32, int(std::ceil(std::max(image.width,image.height)*.08)));
    cv::dilate(mask,mask,cv::getStructuringElement(cv::MORPH_RECT,cv::Size(padding*2+1,padding*2+1)));
    return mask;
}
inline TargetBudget prepareVolumeMasks(MVS::Scene& scene, const std::string& output) {
    TargetBudget budget;
    if (!scene.IsBounded()) return budget;
    for(const auto& image:scene.images)if(image.IsValid() && !image.maskName.empty())return budget;
    double pixels=0, active=0;
    for (size_t i=0;i<scene.images.size();++i) {
        auto& image=scene.images[i];
        if (!image.IsValid()) continue;
        const auto mask=projectedVolumeMask(image,scene.obb);
        image.maskName=output+"/roi-mask-"+std::to_string(i)+".png";
        if (!cv::imwrite(image.maskName,mask)) throw std::runtime_error("Cannot save capture-volume mask");
        pixels+=mask.total(); active+=cv::countNonZero(mask); ++budget.masks;
    }
    if (pixels>0) budget.activePixelRatio=active/pixels;
    return budget;
}
struct LongFaceCleanup { size_t removed=0; float threshold=0; };
// Graph-cut can bridge an unobserved boundary with an enormous triangle.
// Remove only extreme edges; retain measured vertex coordinates and do not
// close holes, smooth, decimate, or discard disconnected measured components.
inline LongFaceCleanup removeStretchedFaces(MVS::Mesh& mesh) {
    LongFaceCleanup result;
    if (mesh.faces.size()<100) return result;
    std::vector<float> lengths; lengths.reserve(mesh.faces.size()*3);
    for (const auto& face:mesh.faces) for(int k=0;k<3;++k)
        lengths.push_back(float(cv::norm(mesh.vertices[face[k]]-mesh.vertices[face[(k+1)%3]])));
    const size_t index=lengths.size()*95/100;
    std::nth_element(lengths.begin(),lengths.begin()+index,lengths.end());
    result.threshold=std::max(.01f,lengths[index]*6.f);
    MVS::Mesh::FaceIdxArr rejected;
    for (size_t i=0;i<mesh.faces.size();++i) {
        const auto& face=mesh.faces[i];
        for (int k=0;k<3;++k) {
            if (cv::norm(mesh.vertices[face[k]]-mesh.vertices[face[(k+1)%3]])>result.threshold) {
                rejected.push_back(i); break;
            }
        }
    }
    // A globally sparse mesh is not evidence of isolated stretched corners.
    if (rejected.size()>mesh.faces.size()/100) return result;
    result.removed=rejected.size();
    if (!rejected.empty()) {
        mesh.ListIncidenteFaces();
        mesh.RemoveFaces(rejected,true);
        mesh.RemoveUnreferencedVertices(true);
    }
    return result;
}
}
