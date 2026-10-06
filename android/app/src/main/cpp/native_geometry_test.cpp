// Included only in explicit developer test builds; never in the normal APK.
#include <jni.h>
#include <android/log.h>
#define main photoGeometryTestMain
#include "../../../../../test/native_photo_geometry_test.cpp"
#undef main

extern "C" JNIEXPORT void JNICALL
Java_com_scan3d_structura_NativePhotoGeometryTest_run(JNIEnv* env,jclass) {
    try {
        photoGeometryTestMain();
        __android_log_print(ANDROID_LOG_INFO,"NativePhotoGeometryTest","Synthetic geometry checks passed");
    } catch(const std::exception& error) {
        env->ThrowNew(env->FindClass("java/lang/AssertionError"),error.what());
    }
}
