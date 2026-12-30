// Stands in for Android's libjnigraphics on a computer, over the Bitmap in parity/java.
#include <jni.h>
#include <stdint.h>

typedef struct { uint32_t width, height, stride; int32_t format; uint32_t flags; } AndroidBitmapInfo;

static jint number(JNIEnv *env, jobject b, const char *name) {
    return (*env)->GetIntField(env, b, (*env)->GetFieldID(env, (*env)->GetObjectClass(env, b), name, "I"));
}

static void count(JNIEnv *env, jobject b, int by) {
    jfieldID f = (*env)->GetFieldID(env, (*env)->GetObjectClass(env, b), "locks", "I");
    (*env)->SetIntField(env, b, f, (*env)->GetIntField(env, b, f) + by);
}

int AndroidBitmap_getInfo(JNIEnv *env, jobject b, AndroidBitmapInfo *info) {
    *info = (AndroidBitmapInfo){number(env, b, "w"), number(env, b, "h"), number(env, b, "stride"), number(env, b, "format"), 0};
    return 0;
}

int AndroidBitmap_lockPixels(JNIEnv *env, jobject b, void **pixels) {
    if (number(env, b, "w") == 13) return -3;   // a bitmap that can't be locked, for the tests
    jfieldID f = (*env)->GetFieldID(env, (*env)->GetObjectClass(env, b), "pixels", "Ljava/nio/ByteBuffer;");
    *pixels = (*env)->GetDirectBufferAddress(env, (*env)->GetObjectField(env, b, f));
    count(env, b, 1);
    return 0;
}

int AndroidBitmap_unlockPixels(JNIEnv *env, jobject b) { count(env, b, -1); return 0; }
