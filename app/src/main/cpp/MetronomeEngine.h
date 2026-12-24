#pragma once

#include "SynthEngine.h"

#include <aaudio/AAudio.h>
#include <atomic>
#include <cstdint>
#include <jni.h>
#include <mutex>
#include <thread>

namespace metronomo {

class MetronomeEngine final {
public:
    MetronomeEngine() = default;
    ~MetronomeEngine();

    MetronomeEngine(const MetronomeEngine&) = delete;
    MetronomeEngine& operator=(const MetronomeEngine&) = delete;

    void setJavaVm(JavaVM* vm) noexcept;

    bool start(int32_t bpm, int32_t soundType, int32_t beatsPerMeasure);
    void stop();

    void setBpm(int32_t bpm) noexcept;
    void setSoundType(int32_t soundType) noexcept;
    void setBeatsPerMeasure(int32_t beatsPerMeasure) noexcept;

    void setBeatListener(JNIEnv* env, jobject listener);
    void clearBeatListener(JNIEnv* env);

    bool isPlaying() const noexcept { return mIsPlaying.load(std::memory_order_acquire); }

    aaudio_data_callback_result_t onAudioReady(void* audioData, int32_t numFrames);
    void onStreamError(aaudio_result_t error);

private:
    bool openAndStartStreamLocked();
    void stopNotifyThread();
    void notifyLoop();

    // Control parameters (lock-free, read in audio callback)
    std::atomic<bool> mIsPlaying{false};
    std::atomic<int32_t> mBpm{120};
    std::atomic<int32_t> mSoundType{0};
    std::atomic<int32_t> mBeatsPerMeasure{4};

    // Audio-thread-only timing and synthesis state
    int32_t mSampleRate = 48000;
    int32_t mChannelCount = 1;
    int32_t mCachedBpm = 120;
    double mSamplesPerBeat = 24000.0;
    double mFramesUntilNextBeat = 0.0;
    int32_t mCurrentBeatIndex = 0;
    SynthEngine mSynth;

    // Stream lifecycle
    std::mutex mStreamMutex;
    AAudioStream* mStream = nullptr;

    // Non-RT eventfd worker for UI beat updates and stream disconnect recovery
    int mEventFd = -1;
    std::atomic<bool> mNotifyStop{false};
    std::atomic<bool> mRestartRequested{false};
    std::atomic<bool> mHasListener{false};
    std::atomic<uint64_t> mLatestBeatPacked{0};
    uint32_t mBeatGeneration = 0;
    std::thread mNotifyThread;

    std::mutex mListenerMutex;
    JavaVM* mJavaVm = nullptr;
    jobject mListenerGlobalRef = nullptr;
    jmethodID mOnBeatMethodId = nullptr;
};

} // namespace metronomo
