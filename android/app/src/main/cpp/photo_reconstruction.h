#pragma once
#include <string>
#include <functional>

// Portable, local CPU reconstruction. Input photos/intrinsics/poses are provided
// by ARCore or ARKit; there is no network or desktop service in this engine.
// Throws on insufficient evidence; never substitutes an inferred primitive.
void reconstructPhotos(const std::string& input, const std::string& output,
                       float selectionSize, const std::function<void(int,int)>& progress = {},
                       bool completePlanarSurfaces = false, bool headMode = false,
                       bool refinePoses = true, bool reviewFusion = false,
                       bool prepareTexture = false);
