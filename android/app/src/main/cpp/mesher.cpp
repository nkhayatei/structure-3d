#ifndef STRUCTURA_MESHER_TEST
#include <jni.h>
#include <android/log.h>
#endif
#include <string>
#include <cstdint>
#include <vector>
#include <cmath>
#include <algorithm>

#define LOG_TAG "StructuraMesher"
#ifdef STRUCTURA_MESHER_TEST
#define LOGI(...) ((void)0)
#else
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#endif

#include "tsdf_volume.h"

static TSDFVolume* activeMesher = nullptr;

#ifndef STRUCTURA_MESHER_TEST
extern "C" JNIEXPORT void JNICALL
Java_com_scan3d_structura_PointMesher_init(JNIEnv* env, jobject, jfloat minX, jfloat maxX, jfloat minY, jfloat maxY, jfloat minZ, jfloat maxZ, jfloat resolution) {
    if (activeMesher) delete activeMesher;
    activeMesher = new TSDFVolume(minX, maxX, minY, maxY, minZ, maxZ, resolution);
}

extern "C" JNIEXPORT void JNICALL
Java_com_scan3d_structura_PointMesher_addPoints(JNIEnv* env, jobject, jfloatArray pointsArray, jint count, jfloatArray cameraPosArray) {
    if (!activeMesher) return;
    jfloat* points = env->GetFloatArrayElements(pointsArray, nullptr);
    if (cameraPosArray != nullptr) {
        jfloat* cameraPos = env->GetFloatArrayElements(cameraPosArray, nullptr);
        activeMesher->addPointsAsTSDF(points, count, cameraPos);
        env->ReleaseFloatArrayElements(cameraPosArray, cameraPos, JNI_ABORT);
    } else {
        // Fallback: create an array of {0,0,0} for all points to avoid segfault
        std::vector<float> zeros(count * 3, 0.0f);
        activeMesher->addPointsAsTSDF(points, count, zeros.data());
    }
    
    env->ReleaseFloatArrayElements(pointsArray, points, JNI_ABORT);
}
#endif

static std::vector<uint8_t> extractMeshBlob() {
    if (!activeMesher) return {};
    auto blob = meshVolume(*activeMesher);
    delete activeMesher;
    activeMesher = nullptr;
    return blob;
}

#ifndef STRUCTURA_MESHER_TEST
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_scan3d_structura_PointMesher_extractMesh(JNIEnv* env, jobject) {
    const auto buffer = extractMeshBlob();
    jbyteArray result = env->NewByteArray(static_cast<jsize>(buffer.size()));
    if (result != nullptr && !buffer.empty()) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(buffer.size()),
                                reinterpret_cast<const jbyte*>(buffer.data()));
    }
    return result;
}
#endif
