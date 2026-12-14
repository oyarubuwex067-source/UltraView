#pragma once
#include <jni.h>
#include <vector>
constexpr int ANDROID_BITMAP_RESULT_SUCCESS = 0;
constexpr int ANDROID_BITMAP_FORMAT_RGBA_8888 = 1;
struct AndroidBitmapInfo { uint32_t width,height,stride; int32_t format; uint32_t flags; };
struct TestBitmap { AndroidBitmapInfo info; std::vector<uint8_t> bytes; };
inline int AndroidBitmap_getInfo(JNIEnv*,jobject p,AndroidBitmapInfo* i){ *i=static_cast<TestBitmap*>(p)->info; return 0; }
inline int AndroidBitmap_lockPixels(JNIEnv*,jobject p,void** out){ *out=static_cast<TestBitmap*>(p)->bytes.data(); return 0; }
inline int AndroidBitmap_unlockPixels(JNIEnv*,jobject){return 0;}
