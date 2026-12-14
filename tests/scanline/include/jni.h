#pragma once
#include <cstdint>
#define JNIEXPORT
#define JNICALL
using jint = int32_t;
using jlong = int64_t;
using jclass = void*;
using jobject = void*;
using jmethodID = void*;
using jlongArray = void*;
using jstring = const char*;
struct JNIEnv {
    const char* GetStringUTFChars(jstring s,void*) {return s;}
    void ReleaseStringUTFChars(jstring,const char*) {}
    jclass FindClass(const char*) {return nullptr;}
    jmethodID GetMethodID(jclass,const char*,const char*) {return nullptr;}
    bool CallBooleanMethod(jobject,jmethodID,jlong,jlong) {return true;}
    bool ExceptionCheck() {return false;}
    void ThrowNew(jclass,const char*) {}
    jlongArray NewLongArray(jint) {return nullptr;}
    void SetLongArrayRegion(jlongArray,jint,jint,const jlong*) {}
    jstring NewStringUTF(const char* value) {return value;}
};
