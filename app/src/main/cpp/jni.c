#include <jni.h>
#include "YouRecDenoiser.h"

JNIEXPORT jlong JNICALL Java_app_editz_Denoiser_create(JNIEnv *env, jclass c) {
    return (jlong) yr_denoiser_create();
}
JNIEXPORT void JNICALL Java_app_editz_Denoiser_destroy(JNIEnv *env, jclass c, jlong state) {
    yr_denoiser_destroy((void *) state);
}
// Processes one 480-sample frame of 48 kHz mono float audio in place.
JNIEXPORT void JNICALL Java_app_editz_Denoiser_process(JNIEnv *env, jclass c, jlong state, jfloatArray frame) {
    float in[480], out[480];
    if ((*env)->GetArrayLength(env, frame) != 480) return;
    (*env)->GetFloatArrayRegion(env, frame, 0, 480, in);
    yr_denoiser_process((void *) state, in, out);
    (*env)->SetFloatArrayRegion(env, frame, 0, 480, out);
}
