#include <jni.h>
#include <string>
#include <android/log.h>
#include <vector>
#include <cmath>
#include <algorithm>

#define LOG_TAG "StructuraMesher"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

class SurfaceNets {
public:
    int W, H, D;
    float minX, minY, minZ, res;
    std::vector<float> density;
    std::vector<int> vertexIndices;

    SurfaceNets(float mnX, float mxX, float mnY, float mxY, float mnZ, float mxZ, float resolution) {
        res = resolution;
        minX = mnX - res * 3;
        minY = mnY - res * 3;
        minZ = mnZ - res * 3;
        float maxX = mxX + res * 3;
        float maxY = mxY + res * 3;
        float maxZ = mxZ + res * 3;

        W = std::ceil((maxX - minX) / res);
        H = std::ceil((maxY - minY) / res);
        D = std::ceil((maxZ - minZ) / res);

        if (W < 4) W = 4;
        if (H < 4) H = 4;
        if (D < 4) D = 4;

        LOGI("TSDF Grid: %d x %d x %d", W, H, D);
        try {
            density.assign(W * H * D, 0.0f);
            vertexIndices.assign(W * H * D, -1);
        } catch (...) {
            LOGI("OOM in SurfaceNets! Disabling mesher.");
            W = H = D = 0;
        }
    }

    inline int idx(int x, int y, int z) {
        return x + y * W + z * W * H;
    }

    void addPoints(const float* points, int count) {
        // Splat points as Gaussian blobs
        for (int i = 0; i < count; i++) {
            float px = points[i * 3];
            float py = points[i * 3 + 1];
            float pz = points[i * 3 + 2];

            int cx = std::round((px - minX) / res);
            int cy = std::round((py - minY) / res);
            int cz = std::round((pz - minZ) / res);

            // 3x3x3 splat
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int ix = cx + dx;
                        int iy = cy + dy;
                        int iz = cz + dz;
                        if (ix >= 0 && ix < W && iy >= 0 && iy < H && iz >= 0 && iz < D) {
                            float distSq = dx*dx + dy*dy + dz*dz;
                            float weight = std::exp(-distSq * 0.5f);
                            int vIdx = idx(ix, iy, iz);
                            density[vIdx] = std::max(density[vIdx], weight);
                        }
                    }
                }
            }
        }
    }

    float getDensity(int x, int y, int z) {
        if (x < 0 || x >= W || y < 0 || y >= H || z < 0 || z >= D) return 0.0f;
        return density[idx(x, y, z)];
    }
};

static SurfaceNets* activeMesher = nullptr;

extern "C" JNIEXPORT void JNICALL
Java_com_sinhaankur_structura_PointMesher_init(JNIEnv* env, jobject, jfloat minX, jfloat maxX, jfloat minY, jfloat maxY, jfloat minZ, jfloat maxZ, jfloat resolution) {
    if (activeMesher) delete activeMesher;
    activeMesher = new SurfaceNets(minX, maxX, minY, maxY, minZ, maxZ, resolution);
}

extern "C" JNIEXPORT void JNICALL
Java_com_sinhaankur_structura_PointMesher_addPoints(JNIEnv* env, jobject, jfloatArray pointsArray, jint count) {
    if (!activeMesher) return;
    jfloat* points = env->GetFloatArrayElements(pointsArray, nullptr);
    activeMesher->addPoints(points, count);
    env->ReleaseFloatArrayElements(pointsArray, points, JNI_ABORT);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_sinhaankur_structura_PointMesher_extractMesh(JNIEnv* env, jobject) {
    if (!activeMesher) return env->NewByteArray(0);

    float ISO = 0.5f;
    std::vector<float> vertices;
    std::vector<float> normals;
    std::vector<uint32_t> indices;

    // 1. Generate vertices for active voxels
    for (int z = 1; z < activeMesher->D - 2; z++) {
        for (int y = 1; y < activeMesher->H - 2; y++) {
            for (int x = 1; x < activeMesher->W - 2; x++) {
                
                // Check if voxel corners cross ISO
                bool hasInside = false;
                bool hasOutside = false;
                for (int dz = 0; dz <= 1; dz++) {
                    for (int dy = 0; dy <= 1; dy++) {
                        for (int dx = 0; dx <= 1; dx++) {
                            if (activeMesher->getDensity(x+dx, y+dy, z+dz) > ISO) hasInside = true;
                            else hasOutside = true;
                        }
                    }
                }

                if (hasInside && hasOutside) { // Surface crosses this voxel
                    int vIdx = vertices.size() / 3;
                    activeMesher->vertexIndices[activeMesher->idx(x, y, z)] = vIdx;
                    
                    // Simple centroid vertex (Surface Nets)
                    vertices.push_back(activeMesher->minX + (x + 0.5f) * activeMesher->res);
                    vertices.push_back(activeMesher->minY + (y + 0.5f) * activeMesher->res);
                    vertices.push_back(activeMesher->minZ + (z + 0.5f) * activeMesher->res);
                    
                    // Normal by central difference of density
                    float nx = activeMesher->getDensity(x-1, y, z) - activeMesher->getDensity(x+1, y, z);
                    float ny = activeMesher->getDensity(x, y-1, z) - activeMesher->getDensity(x, y+1, z);
                    float nz = activeMesher->getDensity(x, y, z-1) - activeMesher->getDensity(x, y, z+1);
                    float len = std::sqrt(nx*nx + ny*ny + nz*nz);
                    if (len > 0.0001f) { nx /= len; ny /= len; nz /= len; }
                    normals.push_back(nx); normals.push_back(ny); normals.push_back(nz);
                }
            }
        }
    }

    // 2. Generate quads for grid edges that cross ISO
    auto emitQuad = [&](int v1, int v2, int v3, int v4, bool flip) {
        if (v1 < 0 || v2 < 0 || v3 < 0 || v4 < 0) return;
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
                
                float d0 = activeMesher->getDensity(x, y, z);
                
                // X-edge (shared by voxels (x,y,z), (x,y-1,z), (x,y,z-1), (x,y-1,z-1))
                float dx = activeMesher->getDensity(x+1, y, z);
                if ((d0 > ISO) != (dx > ISO)) {
                    int v1 = activeMesher->vertexIndices[activeMesher->idx(x, y, z)];
                    int v2 = activeMesher->vertexIndices[activeMesher->idx(x, y-1, z)];
                    int v3 = activeMesher->vertexIndices[activeMesher->idx(x, y-1, z-1)];
                    int v4 = activeMesher->vertexIndices[activeMesher->idx(x, y, z-1)];
                    emitQuad(v1, v2, v3, v4, d0 > ISO);
                }
                
                // Y-edge
                float dy = activeMesher->getDensity(x, y+1, z);
                if ((d0 > ISO) != (dy > ISO)) {
                    int v1 = activeMesher->vertexIndices[activeMesher->idx(x, y, z)];
                    int v2 = activeMesher->vertexIndices[activeMesher->idx(x, y, z-1)];
                    int v3 = activeMesher->vertexIndices[activeMesher->idx(x-1, y, z-1)];
                    int v4 = activeMesher->vertexIndices[activeMesher->idx(x-1, y, z)];
                    emitQuad(v1, v2, v3, v4, d0 > ISO);
                }
                
                // Z-edge
                float dz = activeMesher->getDensity(x, y, z+1);
                if ((d0 > ISO) != (dz > ISO)) {
                    int v1 = activeMesher->vertexIndices[activeMesher->idx(x, y, z)];
                    int v2 = activeMesher->vertexIndices[activeMesher->idx(x-1, y, z)];
                    int v3 = activeMesher->vertexIndices[activeMesher->idx(x-1, y-1, z)];
                    int v4 = activeMesher->vertexIndices[activeMesher->idx(x, y-1, z)];
                    emitQuad(v1, v2, v3, v4, d0 > ISO);
                }
            }
        }
    }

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
