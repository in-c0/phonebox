// Stands in for libcarry.so in the emulator check: it loads, and has no model. Never part of a release.
#include <jni.h>
#define F(r, n) JNIEXPORT r JNICALL Java_carry_Native_##n
static jbyteArray none(JNIEnv *e) { return (*e)->NewByteArray(e, 0); }
F(jbyteArray, backends)(JNIEnv *e, jclass c, jbyteArray d) { return none(e); }
F(jlong, load)(JNIEnv *e, jclass c, jbyteArray m, jbyteArray p, jbyteArray s, jbyteArray v, jboolean g, jint t, jint i, jobjectArray r) { return 0; }
F(void, free)(JNIEnv *e, jclass c, jlong h) {}
F(void, cancel)(JNIEnv *e, jclass c, jlong h) {}
F(jboolean, step)(JNIEnv *e, jclass c, jlong h, jbyteArray u, jbyteArray i, jint w, jint t, jbyteArray p, jint m, jboolean k, jobjectArray r) { return JNI_FALSE; }
F(jlong, sttLoad)(JNIEnv *e, jclass c, jbyteArray p) { return 0; }
F(void, sttFree)(JNIEnv *e, jclass c, jlong h) {}
F(jbyteArray, sttLang)(JNIEnv *e, jclass c, jlong h, jfloatArray p, jint t) { return none(e); }
F(jbyteArray, stt)(JNIEnv *e, jclass c, jlong h, jfloatArray p, jbyteArray l, jint t) { return none(e); }
