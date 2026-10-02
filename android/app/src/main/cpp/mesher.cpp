#include <jni.h>
#include <string>
#include <android/log.h>
#include <vector>
#include <cmath>
#include <algorithm>

#define LOG_TAG "StructuraMesher"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

class TSDFVolume {
public:
    int W, H, D;
    float minX, minY, minZ, res;
    float truncDist;
    std::vector<float> sdf;
    std::vector<float> weight;
    std::vector<int> vertexIndices;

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

        LOGI("TSDF Grid: %d x %d x %d (Memory: %d MB)", W, H, D, (W*H*D*12) / 1024 / 1024);
        
        // Cap size to prevent native OOM on low-end devices
        if (W * H * (long long)D > 10000000LL) {
            LOGI("Grid too large, downscaling resolution.");
            float scale = std::cbrt(10000000.0 / (W * H * (double)D));
            W *= scale; H *= scale; D *= scale;
            res /= scale;
        }

        try {
            sdf.assign(W * H * D, 1.0f);
            weight.assign(W * H * D, 0.0f);
            vertexIndices.assign(W * H * D, -1);
        } catch (...) {
            LOGI("OOM in TSDFVolume! Disabling mesher.");
            W = H = D = 0;
        }
    }

    inline int idx(int x, int y, int z) const {
        return x + y * W + z * W * H;
    }

    // Instead of splatting gaussian blobs, we should properly fuse rays.
    // However, since we only receive raw point clouds (not depth maps) from Kotlin,
    // we must approximate TSDF fusion using the points as surface samples.
    // For each point, we carve free space in front of it and add a surface crossing at the point.
    void addPointsAsTSDF(const float* points, int count, const float* cameraPos) {
        // Since raycasting every pixel through the grid from Kotlin is too slow,
        // we approximate by splatting a distance field locally around each point.
        // To prevent "ghosting", we update with a weighted running average (TSDF update rule).
        
        for (int i = 0; i < count; i++) {
            float px = points[i * 3];
            float py = points[i * 3 + 1];
            float pz = points[i * 3 + 2];

            int cx = std::round((px - minX) / res);
            int cy = std::round((py - minY) / res);
            int cz = std::round((pz - minZ) / res);
            
            // Vector from camera to point (ray direction)
            float rx = px - cameraPos[0];
            float ry = py - cameraPos[1];
            float rz = pz - cameraPos[2];
            float rLen = std::sqrt(rx*rx + ry*ry + rz*rz);
            if (rLen < 0.0001f) continue;
            rx /= rLen; ry /= rLen; rz /= rLen;

            // We update voxels in a small neighborhood around the point.
            // Ideally, we'd traverse the ray, but a local window is much faster for mobile.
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
                            
                            // Distance from voxel to the plane defined by the point and ray direction
                            float dxp = vx - px;
                            float dyp = vy - py;
                            float dzp = vz - pz;
                            float signedDist = (dxp * rx + dyp * ry + dzp * rz); // Projected distance
                            
                            // Only update if within truncation band
                            if (signedDist >= -truncDist && signedDist <= truncDist) {
                                float sdfVal = signedDist / truncDist; // Normalized to [-1, 1]
                                
                                int vIdx = idx(ix, iy, iz);
                                float oldSdf = sdf[vIdx];
                                float oldWeight = weight[vIdx];
                                
                                // Standard TSDF weighted average update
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
        if (x < 0 || x >= W || y < 0 || y >= H || z < 0 || z >= D) return 1.0f;
        return sdf[idx(x, y, z)];
    }
};

static TSDFVolume* activeMesher = nullptr;

extern "C" JNIEXPORT void JNICALL
Java_com_sinhaankur_structura_PointMesher_init(JNIEnv* env, jobject, jfloat minX, jfloat maxX, jfloat minY, jfloat maxY, jfloat minZ, jfloat maxZ, jfloat resolution) {
    if (activeMesher) delete activeMesher;
    activeMesher = new TSDFVolume(minX, maxX, minY, maxY, minZ, maxZ, resolution);
}

extern "C" JNIEXPORT void JNICALL
Java_com_sinhaankur_structura_PointMesher_addPoints(JNIEnv* env, jobject, jfloatArray pointsArray, jint count, jfloatArray cameraPosArray) {
    if (!activeMesher) return;
    jfloat* points = env->GetFloatArrayElements(pointsArray, nullptr);
    jfloat* cameraPos = nullptr;
    if (cameraPosArray != nullptr) {
        cameraPos = env->GetFloatArrayElements(cameraPosArray, nullptr);
    }
    float defaultCam[3] = {0,0,0}; // Fallback if no camera provided
    activeMesher->addPointsAsTSDF(points, count, cameraPos ? cameraPos : defaultCam);
    
    env->ReleaseFloatArrayElements(pointsArray, points, JNI_ABORT);
    if (cameraPosArray && cameraPos) {
        env->ReleaseFloatArrayElements(cameraPosArray, cameraPos, JNI_ABORT);
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_sinhaankur_structura_PointMesher_extractMesh(JNIEnv* env, jobject) {
    if (!activeMesher) return env->NewByteArray(0);

    // ISO level for TSDF is 0.0 (the surface)
    float ISO = 0.0f;
    std::vector<float> vertices;
    std::vector<float> normals;
    std::vector<uint32_t> indices;

    // 1. Generate vertices for active voxels
    const int MAX_VERTICES = 200000;
    for (int z = 1; z < activeMesher->D - 2; z++) {
        for (int y = 1; y < activeMesher->H - 2; y++) {
            for (int x = 1; x < activeMesher->W - 2; x++) {
                
                if (vertices.size() / 3 >= MAX_VERTICES) goto cap_reached;
                
                // Only consider voxels that have been observed (weight > 0)
                if (activeMesher->weight[activeMesher->idx(x,y,z)] == 0.0f) continue;
                
                // Check if voxel corners cross ISO
                bool hasInside = false; // SDF < 0
                bool hasOutside = false; // SDF > 0
                for (int dz = 0; dz <= 1; dz++) {
                    for (int dy = 0; dy <= 1; dy++) {
                        for (int dx = 0; dx <= 1; dx++) {
                            if (activeMesher->getSDF(x+dx, y+dy, z+dz) < ISO) hasInside = true;
                            else hasOutside = true;
                        }
                    }
                }

                if (hasInside && hasOutside) { // Surface crosses this voxel
                    int vIdx = vertices.size() / 3;
                    activeMesher->vertexIndices[activeMesher->idx(x, y, z)] = vIdx;
                    
                    // Centroid vertex (Surface Nets)
                    vertices.push_back(activeMesher->minX + (x + 0.5f) * activeMesher->res);
                    vertices.push_back(activeMesher->minY + (y + 0.5f) * activeMesher->res);
                    vertices.push_back(activeMesher->minZ + (z + 0.5f) * activeMesher->res);
                    
                    // Normal by central difference of SDF
                    float nx = activeMesher->getSDF(x+1, y, z) - activeMesher->getSDF(x-1, y, z);
                    float ny = activeMesher->getSDF(x, y+1, z) - activeMesher->getSDF(x, y-1, z);
                    float nz = activeMesher->getSDF(x, y, z+1) - activeMesher->getSDF(x, y, z-1);
                    float len = std::sqrt(nx*nx + ny*ny + nz*nz);
                    if (len > 0.0001f) { nx /= len; ny /= len; nz /= len; }
                    normals.push_back(nx); normals.push_back(ny); normals.push_back(nz);
                }
            }
        }
    }
cap_reached:

    const int MAX_INDICES = 900000;
    auto emitQuad = [&](int v1, int v2, int v3, int v4, bool flip) {
        if (v1 < 0 || v2 < 0 || v3 < 0 || v4 < 0) return;
        if (indices.size() >= MAX_INDICES) return;
        if (flip) {
            indices.push_back(v1); indices.push_back(v3); indices.push_back(v2);
            indices.push_back(v1); indices.push_back(v4); indices.push_back(v3);
        } else {
            indices.push_back(v1); indices.push_back(v2); indices.push_back(v3);
            indices.push_back(v1); indices.push_back(v3); indices.push_back(v4);
        }
    };

    for (int z = 1; z < activeMesher->D - 2; z++) {
        for (int y = 1; y < activeMesher->H - 2; y++) {
            for (int x = 1; x < activeMesher->W - 2; x++) {
                
                if (indices.size() >= MAX_INDICES) goto indices_cap_reached;
                
                // Only consider voxels that have been observed
                if (activeMesher->weight[activeMesher->idx(x,y,z)] == 0.0f) continue;
                
                float d0 = activeMesher->getSDF(x, y, z);
                
                // X-edge (shared by voxels (x,y,z), (x,y-1,z), (x,y,z-1), (x,y-1,z-1))
                float dx = activeMesher->getSDF(x+1, y, z);
                if ((d0 < ISO) != (dx < ISO)) {
                    int v1 = activeMesher->vertexIndices[activeMesher->idx(x, y, z)];
                    int v2 = activeMesher->vertexIndices[activeMesher->idx(x, y-1, z)];
                    int v3 = activeMesher->vertexIndices[activeMesher->idx(x, y-1, z-1)];
                    int v4 = activeMesher->vertexIndices[activeMesher->idx(x, y, z-1)];
                    emitQuad(v1, v2, v3, v4, d0 < ISO);
                }
                
                // Y-edge
                float dy = activeMesher->getSDF(x, y+1, z);
                if ((d0 < ISO) != (dy < ISO)) {
                    int v1 = activeMesher->vertexIndices[activeMesher->idx(x, y, z)];
                    int v2 = activeMesher->vertexIndices[activeMesher->idx(x, y, z-1)];
                    int v3 = activeMesher->vertexIndices[activeMesher->idx(x-1, y, z-1)];
                    int v4 = activeMesher->vertexIndices[activeMesher->idx(x-1, y, z)];
                    emitQuad(v1, v2, v3, v4, d0 < ISO);
                }
                
                // Z-edge
                float dz = activeMesher->getSDF(x, y, z+1);
                if ((d0 < ISO) != (dz < ISO)) {
                    int v1 = activeMesher->vertexIndices[activeMesher->idx(x, y, z)];
                    int v2 = activeMesher->vertexIndices[activeMesher->idx(x-1, y, z)];
                    int v3 = activeMesher->vertexIndices[activeMesher->idx(x-1, y-1, z)];
                    int v4 = activeMesher->vertexIndices[activeMesher->idx(x, y-1, z)];
                    emitQuad(v1, v2, v3, v4, d0 < ISO);
                }
            }
        }
    }
indices_cap_reached:

    uint32_t vCount = vertices.size() / 3;
    uint32_t iCount = indices.size();
    uint32_t flags = 0x1; // normals

    int size = 16 + vCount * 12 + vCount * 12 + iCount * 4;
    std::vector<uint8_t> buffer(size);

    uint32_t* ptr = reinterpret_cast<uint32_t*>(buffer.data());
    ptr[0] = 0x53544D31; // STM1
    ptr[1] = vCount;
    ptr[2] = iCount;
    ptr[3] = flags;

    float* fPtr = reinterpret_cast<float*>(&ptr[4]);
    for (size_t i = 0; i < vertices.size(); i++) fPtr[i] = vertices[i];
    fPtr += vertices.size();
    for (size_t i = 0; i < normals.size(); i++) fPtr[i] = normals[i];

    uint32_t* iPtr = reinterpret_cast<uint32_t*>(fPtr);
    for (size_t i = 0; i < indices.size(); i++) iPtr[i] = indices[i];

    jbyteArray result = env->NewByteArray(size);
    env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(buffer.data()));

    delete activeMesher;
    activeMesher = nullptr;

    return result;
}
