#pragma once
#include <vector>
#include <cstdint>
#include <cmath>
#include <algorithm>
#ifdef __ANDROID__
#include <android/log.h>
#define TSDF_LOG(...) __android_log_print(ANDROID_LOG_INFO, "StructuraMesher", __VA_ARGS__)
#else
#define TSDF_LOG(...) ((void)0)
#endif

class TSDFVolume {
public:
    int W, H, D;
    float minX, minY, minZ, res;
    float truncDist;
    std::vector<float> sdf;
    std::vector<float> weight;

    // Allocated only by the photo provider; depth-only scans keep STM1 flags=1.
    std::vector<uint32_t> colors;

    TSDFVolume(float mnX, float mxX, float mnY, float mxY, float mnZ, float mxZ, float resolution) {
        res = resolution;
        truncDist = res * 4.0f; // Truncation distance (e.g. 4 voxels)
        
        minX = mnX - truncDist;
        minY = mnY - truncDist;
        minZ = mnZ - truncDist;
        float maxX = mxX + truncDist;
        float maxY = mxY + truncDist;
        float maxZ = mxZ + truncDist;

        W = std::ceil((maxX - minX) / res);
        H = std::ceil((maxY - minY) / res);
        D = std::ceil((maxZ - minZ) / res);

        if (W < 4) W = 4;
        if (H < 4) H = 4;
        if (D < 4) D = 4;

        TSDF_LOG("TSDF Grid: %d x %d x %d (Memory: %d MB)", W, H, D, (W*H*D*8) / 1024 / 1024);
        
        // Cap size to prevent native OOM on low-end devices
        if (W * H * (long long)D > 10000000LL) {
            TSDF_LOG("Grid too large, downscaling resolution.");
            float scale = std::cbrt(10000000.0 / (W * H * (double)D));
            W *= scale; H *= scale; D *= scale;
            res /= scale;
            truncDist = res * 4.0f;
        }

        try {
            sdf.assign(W * H * D, 1.0f); // Default is solid space (1.0)
            weight.assign(W * H * D, 0.0f);

        } catch (...) {
            TSDF_LOG("OOM in TSDFVolume! Disabling mesher.");
            W = H = D = 0;
        }
    }

    inline int idx(int x, int y, int z) const {
        return x + y * W + z * W * H;
    }

    void addPointsAsTSDF(const float* points, int count, const float* cameraPosOrigins) {
        
        for (int i = 0; i < count; i++) {
            float px = points[i * 3];
            float py = points[i * 3 + 1];
            float pz = points[i * 3 + 2];
            if(!std::isfinite(px) || !std::isfinite(py) || !std::isfinite(pz) ||
               !std::isfinite(cameraPosOrigins[i*3]) || !std::isfinite(cameraPosOrigins[i*3+1]) ||
               !std::isfinite(cameraPosOrigins[i*3+2]))continue;

            int cx = std::round((px - minX) / res);
            int cy = std::round((py - minY) / res);
            int cz = std::round((pz - minZ) / res);
            
            float rx = px - cameraPosOrigins[i * 3];
            float ry = py - cameraPosOrigins[i * 3 + 1];
            float rz = pz - cameraPosOrigins[i * 3 + 2];
            float rLen = std::sqrt(rx*rx + ry*ry + rz*rz);
            if (rLen < 0.0001f) continue;
            rx /= rLen; ry /= rLen; rz /= rLen;

            int radius = std::ceil(truncDist / res);
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        int ix = cx + dx;
                        int iy = cy + dy;
                        int iz = cz + dz;
                        if (ix >= 0 && ix < W && iy >= 0 && iy < H && iz >= 0 && iz < D) {
                            float vx = minX + ix * res;
                            float vy = minY + iy * res;
                            float vz = minZ + iz * res;
                            
                            float dxp = vx - px;
                            float dyp = vy - py;
                            float dzp = vz - pz;
                            float signedDist = (dxp * rx + dyp * ry + dzp * rz);
                            // A depth pixel observes a narrow ray, not an 8 cm
                            // patch of a plane. Wide lateral splats smear box
                            // edges into the support/background surface.
                            const float lateralSquared = dxp*dxp + dyp*dyp + dzp*dzp
                                                         - signedDist*signedDist;
                            const float rayRadius = res * 1.5f;
                            if (lateralSquared > rayRadius * rayRadius) continue;
                            
                            if (signedDist >= -truncDist && signedDist <= truncDist) {
                                float sdfVal = signedDist / truncDist;
                                
                                int vIdx = idx(ix, iy, iz);
                                float oldSdf = sdf[vIdx];
                                float oldWeight = std::min(weight[vIdx],64.0f);
                                
                                float newWeight = oldWeight + 1.0f;
                                float newSdf = (oldSdf * oldWeight + sdfVal) / newWeight;
                                
                                sdf[vIdx] = newSdf;
                                weight[vIdx] = newWeight;
                            }
                        }
                    }
                }
            }
        }
    }

    float getSDF(int x, int y, int z) const {
        if (x < 0 || x >= W || y < 0 || y >= H || z < 0 || z >= D) return 1.0f; // Out of bounds is solid
        return sdf[idx(x, y, z)];
    }
};


std::vector<uint8_t> meshVolume(TSDFVolume& volume);
