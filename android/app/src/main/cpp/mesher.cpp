#include <jni.h>
#include <string>
#include <android/log.h>
#include <vector>
#include <cmath>
#include <unordered_map>

#define LOG_TAG "StructuraMesher"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

class VoxelMesher {
public:
    int W, H, D;
    float minX, minY, minZ;
    float res;
    std::vector<bool> grid;

    VoxelMesher(float mnX, float mxX, float mnY, float mxY, float mnZ, float mxZ, float resolution) {
        res = resolution;
        minX = mnX - res * 2;
        minY = mnY - res * 2;
        minZ = mnZ - res * 2;
        float maxX = mxX + res * 2;
        float maxY = mxY + res * 2;
        float maxZ = mxZ + res * 2;

        W = std::ceil((maxX - minX) / res);
        H = std::ceil((maxY - minY) / res);
        D = std::ceil((maxZ - minZ) / res);

        LOGI("Grid dimensions: %d x %d x %d", W, H, D);
        grid.assign(W * H * D, false);
    }

    inline int getIndex(int x, int y, int z) {
        return x + y * W + z * W * H;
    }

    inline bool isActive(int x, int y, int z) {
        if (x < 0 || x >= W || y < 0 || y >= H || z < 0 || z >= D) return false;
        return grid[getIndex(x, y, z)];
    }

    void addPoints(const float* points, int count) {
        for (int i = 0; i < count; i++) {
            float px = points[i * 3];
            float py = points[i * 3 + 1];
            float pz = points[i * 3 + 2];

            int ix = std::round((px - minX) / res);
            int iy = std::round((py - minY) / res);
            int iz = std::round((pz - minZ) / res);

            if (ix >= 0 && ix < W && iy >= 0 && iy < H && iz >= 0 && iz < D) {
                grid[getIndex(ix, iy, iz)] = true;
            }
        }
    }

    void addFace(std::vector<float>& vertices, std::vector<float>& normals, std::vector<uint32_t>& indices, 
                 float cx, float cy, float cz, int faceIdx) {
        float r = res * 0.5f;
        uint32_t baseIdx = vertices.size() / 3;

        // 6 faces: 0:-X, 1:+X, 2:-Y, 3:+Y, 4:-Z, 5:+Z
        float nx = 0, ny = 0, nz = 0;
        float v[4][3];

        if (faceIdx == 0) { // -X
            nx = -1;
            v[0][0] = -r; v[0][1] = -r; v[0][2] = -r;
            v[1][0] = -r; v[1][1] = -r; v[1][2] =  r;
            v[2][0] = -r; v[2][1] =  r; v[2][2] =  r;
            v[3][0] = -r; v[3][1] =  r; v[3][2] = -r;
        } else if (faceIdx == 1) { // +X
            nx = 1;
            v[0][0] = r; v[0][1] = -r; v[0][2] =  r;
            v[1][0] = r; v[1][1] = -r; v[1][2] = -r;
            v[2][0] = r; v[2][1] =  r; v[2][2] = -r;
            v[3][0] = r; v[3][1] =  r; v[3][2] =  r;
        } else if (faceIdx == 2) { // -Y
            ny = -1;
            v[0][0] = -r; v[0][1] = -r; v[0][2] = -r;
            v[1][0] =  r; v[1][1] = -r; v[1][2] = -r;
            v[2][0] =  r; v[2][1] = -r; v[2][2] =  r;
            v[3][0] = -r; v[3][1] = -r; v[3][2] =  r;
        } else if (faceIdx == 3) { // +Y
            ny = 1;
            v[0][0] = -r; v[0][1] = r; v[0][2] =  r;
            v[1][0] =  r; v[1][1] = r; v[1][2] =  r;
            v[2][0] =  r; v[2][1] = r; v[2][2] = -r;
            v[3][0] = -r; v[3][1] = r; v[3][2] = -r;
        } else if (faceIdx == 4) { // -Z
            nz = -1;
            v[0][0] =  r; v[0][1] = -r; v[0][2] = -r;
            v[1][0] = -r; v[1][1] = -r; v[1][2] = -r;
            v[2][0] = -r; v[2][1] =  r; v[2][2] = -r;
            v[3][0] =  r; v[3][1] =  r; v[3][2] = -r;
        } else if (faceIdx == 5) { // +Z
            nz = 1;
            v[0][0] = -r; v[0][1] = -r; v[0][2] = r;
            v[1][0] =  r; v[1][1] = -r; v[1][2] = r;
            v[2][0] =  r; v[2][1] =  r; v[2][2] = r;
            v[3][0] = -r; v[3][1] =  r; v[3][2] = r;
        }

        for (int i = 0; i < 4; i++) {
            vertices.push_back(cx + v[i][0]);
            vertices.push_back(cy + v[i][1]);
            vertices.push_back(cz + v[i][2]);
            normals.push_back(nx);
            normals.push_back(ny);
            normals.push_back(nz);
        }

        indices.push_back(baseIdx);
        indices.push_back(baseIdx + 1);
        indices.push_back(baseIdx + 2);
        indices.push_back(baseIdx);
        indices.push_back(baseIdx + 2);
        indices.push_back(baseIdx + 3);
    }
};

static VoxelMesher* activeMesher = nullptr;

extern "C" JNIEXPORT void JNICALL
Java_com_sinhaankur_structura_PointMesher_init(JNIEnv* env, jobject /* this */, 
        jfloat minX, jfloat maxX, jfloat minY, jfloat maxY, jfloat minZ, jfloat maxZ, jfloat resolution) {
    if (activeMesher) delete activeMesher;
    activeMesher = new VoxelMesher(minX, maxX, minY, maxY, minZ, maxZ, resolution);
}

extern "C" JNIEXPORT void JNICALL
Java_com_sinhaankur_structura_PointMesher_addPoints(JNIEnv* env, jobject /* this */, jfloatArray pointsArray, jint count) {
    if (!activeMesher) return;
    jfloat* points = env->GetFloatArrayElements(pointsArray, nullptr);
    activeMesher->addPoints(points, count);
    env->ReleaseFloatArrayElements(pointsArray, points, JNI_ABORT);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_sinhaankur_structura_PointMesher_extractMesh(JNIEnv* env, jobject /* this */) {
    if (!activeMesher) {
        return env->NewByteArray(0);
    }

    std::vector<float> vertices;
    std::vector<float> normals;
    std::vector<uint32_t> indices;

    int dx[] = {-1, 1, 0, 0, 0, 0};
    int dy[] = {0, 0, -1, 1, 0, 0};
    int dz[] = {0, 0, 0, 0, -1, 1};

    for (int z = 0; z < activeMesher->D; z++) {
        for (int y = 0; y < activeMesher->H; y++) {
            for (int x = 0; x < activeMesher->W; x++) {
                if (activeMesher->isActive(x, y, z)) {
                    float cx = activeMesher->minX + x * activeMesher->res;
                    float cy = activeMesher->minY + y * activeMesher->res;
                    float cz = activeMesher->minZ + z * activeMesher->res;

                    for (int f = 0; f < 6; f++) {
                        if (!activeMesher->isActive(x + dx[f], y + dy[f], z + dz[f])) {
                            activeMesher->addFace(vertices, normals, indices, cx, cy, cz, f);
                        }
                    }
                }
            }
        }
    }

    uint32_t vCount = vertices.size() / 3;
    uint32_t iCount = indices.size();
    uint32_t flags = 0x1; // has normals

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
