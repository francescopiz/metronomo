#include "MetronomeEngine.h"

#include <jni.h>

namespace {
metronomo::MetronomeEngine gEngine;
} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    gEngine.setJavaVm(vm);
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL
Java_com_example_metronomo_audio_NativeMetronome_nativeStart(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint bpm,
    jint soundType,
    jint beatsPerMeasure
) {
    return gEngine.start(bpm, soundType, beatsPerMeasure) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_example_metronomo_audio_NativeMetronome_nativeStop(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    gEngine.stop();
}

JNIEXPORT void JNICALL
Java_com_example_metronomo_audio_NativeMetronome_nativeSetBpm(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint bpm
) {
    gEngine.setBpm(bpm);
}

JNIEXPORT void JNICALL
Java_com_example_metronomo_audio_NativeMetronome_nativeSetSoundType(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint soundType
) {
    gEngine.setSoundType(soundType);
}

JNIEXPORT void JNICALL
Java_com_example_metronomo_audio_NativeMetronome_nativeSetBeatsPerMeasure(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint beatsPerMeasure
) {
    gEngine.setBeatsPerMeasure(beatsPerMeasure);
}

JNIEXPORT void JNICALL
Java_com_example_metronomo_audio_NativeMetronome_nativeSetBeatListener(
    JNIEnv* env,
    jobject /*thiz*/,
    jobject listener
) {
    gEngine.setBeatListener(env, listener);
}

JNIEXPORT void JNICALL
Java_com_example_metronomo_audio_NativeMetronome_nativeClearBeatListener(
    JNIEnv* env,
    jobject /*thiz*/
) {
    gEngine.clearBeatListener(env);
}

} // extern "C"
