// The Kotlin side of Meta's Hey Muse runner (dev.aurapilot.WakeWord).
#include <jni.h>
#include <stdint.h>
#include "ww_runner.h"

// How close the last sound fed came to the wake word: the best mean of five scores in a row, as the detector uses.
// One detector runs at a time.
static float recent[5], best;
static int at;
static void on_score(void *ctx, float p) {
    recent[at++ % 5] = p;
    float mean = (recent[0] + recent[1] + recent[2] + recent[3] + recent[4]) / 5;
    if (mean > best) best = mean;
}

JNIEXPORT jlong JNICALL Java_dev_aurapilot_WakeWord_create(JNIEnv *env, jobject self, jint sensitivity) {
    ww_config_t config = {.sample_rate_hz = 16000, .sensitivity = (ww_sensitivity_t)sensitivity};
    ww_runner_t *runner = ww_runner_create(&config);
    for (int i = 0; i < 5; i++) recent[i] = 0;
    if (runner) ww_runner_set_score_hook(runner, on_score, 0);
    return (jlong)(intptr_t)runner;
}

// 1 on a wake, 0 otherwise, -1 when the runner failed.
JNIEXPORT jint JNICALL Java_dev_aurapilot_WakeWord_feed(JNIEnv *env, jobject self, jlong handle, jshortArray pcm, jint size) {
    ww_runner_t *runner = (ww_runner_t *)(intptr_t)handle;
    int16_t samples[1600];
    if (size < 0 || size > 1600) return -1;
    (*env)->GetShortArrayRegion(env, pcm, 0, size, samples);
    if ((*env)->ExceptionCheck(env)) return -1;
    best = 0;
    ww_event_t event = ww_runner_feed(runner, samples, (size_t)size);
    return ww_runner_ok(runner) ? event == WW_EVENT_WAKE : -1;
}

JNIEXPORT jfloat JNICALL Java_dev_aurapilot_WakeWord_best(JNIEnv *env, jobject self) { return best; }

JNIEXPORT void JNICALL Java_dev_aurapilot_WakeWord_destroy(JNIEnv *env, jobject self, jlong handle) {
    ww_runner_destroy((ww_runner_t *)(intptr_t)handle);
}
