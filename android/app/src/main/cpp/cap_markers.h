#pragma once
#include <opencv2/core.hpp>
#include <vector>

struct CapMarker {
    int id;
    cv::Point2f center;
    cv::RotatedRect ellipse;
    int correctedBits;
};
// SC20-v1 circular dot codes. The nominal cloth diameter is not metric scale.
std::vector<CapMarker> detectCapMarkers(const cv::Mat& image);
// Read small printed codes before the stereo images are reduced to 640 px.
// Detection is bounded to 1280 px width; returned coordinates remain in input space.
std::vector<CapMarker> detectCapMarkersForCapture(const cv::Mat& image);
cv::Mat capRegionMask(cv::Size size,const std::vector<CapMarker>& markers);
