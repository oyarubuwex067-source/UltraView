#pragma once
#include <cstdint>
#define JNIEXPORT
#define JNICALL
using jint = int32_t;
using jlong = int64_t;
using jclass = void*;
using jobject = void*;
using jstring = const char*;
struct JNIEnv { const char* NewStringUTF(const char* s) { return s; } };
