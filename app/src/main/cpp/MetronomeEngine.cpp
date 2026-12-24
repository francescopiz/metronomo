#include "MetronomeEngine.h"

#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <poll.h>
#include <sys/eventfd.h>
#include <unistd.h>

namespace metronomo {

namespace {
constexpr const char* kLogTag = "MetronomoEngine";
constexpr int32_t kMinBpm = 1;
constexpr int32_t kMaxBpm = 400;

int32_t clampBpm(int32_t bpm) noexcept {
    return std::clamp(bpm, kMinBpm, kMaxBpm);
}

int32_t clampSound(int32_t sound) noexcept {
    return std::clamp(sound, 0, 2);
}

int32_t clampBeats(int32_t beats) noexcept {
    return std::clamp(beats, 1, 12);
}

aaudio_data_callback_result_t onAudioReadyTrampoline(
    AAudioStream* /*stream*/,
    void* userData,
    void* audioData,
    int32_t numFrames
) {
    return static_cast<MetronomeEngine*>(userData)->onAudioReady(audioData, numFrames);
}

void onStreamErrorTrampoline(
    AAudioStream* /*stream*/,
    void* userData,
    aaudio_result_t error
) {
    static_cast<MetronomeEngine*>(userData)->onStreamError(error);
}
} // namespace

MetronomeEngine::~MetronomeEngine() {
    stop();
}

void MetronomeEngine::setJavaVm(JavaVM* vm) noexcept {
    mJavaVm = vm;
}

bool MetronomeEngine::start(int32_t bpm, int32_t soundType, int32_t beatsPerMeasure) {
    std::lock_guard<std::mutex> lock(mStreamMutex);

    mBpm.store(clampBpm(bpm), std::memory_order_release);
    mSoundType.store(clampSound(soundType), std::memory_order_release);
    mBeatsPerMeasure.store(clampBeats(beatsPerMeasure), std::memory_order_release);

    if (mIsPlaying.load(std::memory_order_acquire) && mStream != nullptr) {
        return true;
    }

    // Beat 0 fires on sample 0 of the first callback
    mCurrentBeatIndex = 0;
    mFramesUntilNextBeat = 0.0;
    mBeatGeneration = 0;
    mLatestBeatPacked.store(0, std::memory_order_release);
    mRestartRequested.store(false, std::memory_order_release);
    mSynth.reset();

    if (mEventFd < 0) {
        mEventFd = ::eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    }

    if (mEventFd >= 0 && !mNotifyThread.joinable()) {
        mNotifyStop.store(false, std::memory_order_release);
        mNotifyThread = std::thread(&MetronomeEngine::notifyLoop, this);
    }

    mIsPlaying.store(true, std::memory_order_release);
    if (!openAndStartStreamLocked()) {
        mIsPlaying.store(false, std::memory_order_release);
        stopNotifyThread();
        return false;
    }
    return true;
}

void MetronomeEngine::stop() {
    mIsPlaying.store(false, std::memory_order_release);
    mRestartRequested.store(false, std::memory_order_release);

    AAudioStream* streamToClose = nullptr;
    {
        std::lock_guard<std::mutex> lock(mStreamMutex);
        streamToClose = mStream;
        mStream = nullptr;
    }

    if (streamToClose != nullptr) {
        AAudioStream_requestStop(streamToClose);
        AAudioStream_close(streamToClose);
    }

    stopNotifyThread();
    mSynth.reset();
}

bool MetronomeEngine::openAndStartStreamLocked() {
    AAudioStreamBuilder* builder = nullptr;
    aaudio_result_t result = AAudio_createStreamBuilder(&builder);
    if (result != AAUDIO_OK || builder == nullptr) {
        __android_log_print(
            ANDROID_LOG_ERROR,
            kLogTag,
            "AAudio_createStreamBuilder failed: %s",
            AAudio_convertResultToText(result)
        );
        return false;
    }

    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_EXCLUSIVE);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
    AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_SONIFICATION);
    AAudioStreamBuilder_setDataCallback(builder, onAudioReadyTrampoline, this);
    AAudioStreamBuilder_setErrorCallback(builder, onStreamErrorTrampoline, this);

    AAudioStream* stream = nullptr;
    result = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);

    if (result != AAUDIO_OK || stream == nullptr) {
        __android_log_print(
            ANDROID_LOG_ERROR,
            kLogTag,
            "AAudioStreamBuilder_openStream failed: %s",
            AAudio_convertResultToText(result)
        );
        return false;
    }

    // 4 bursts (~8-16ms) halves CPU audio wakeups while preserving instant BPM changes
    const int32_t framesPerBurst = AAudioStream_getFramesPerBurst(stream);
    const int32_t capacity = AAudioStream_getBufferCapacityInFrames(stream);
    if (framesPerBurst > 0 && capacity > 0) {
        const int32_t targetBuffer = std::min(capacity, framesPerBurst * 4);
        AAudioStream_setBufferSizeInFrames(stream, targetBuffer);
    }

    mSampleRate = std::max(8000, AAudioStream_getSampleRate(stream));
    mChannelCount = std::max(1, AAudioStream_getChannelCount(stream));
    mCachedBpm = mBpm.load(std::memory_order_acquire);
    mSamplesPerBeat = (static_cast<double>(mSampleRate) * 60.0) / static_cast<double>(mCachedBpm);
    mSynth.setSampleRate(mSampleRate);

    result = AAudioStream_requestStart(stream);
    if (result != AAUDIO_OK) {
        __android_log_print(
            ANDROID_LOG_ERROR,
            kLogTag,
            "AAudioStream_requestStart failed: %s",
            AAudio_convertResultToText(result)
        );
        AAudioStream_close(stream);
        return false;
    }

    mStream = stream;
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Started AAudio stream: sampleRate=%d ch=%d burst=%d perf=%d sharing=%d",
        mSampleRate,
        mChannelCount,
        framesPerBurst,
        static_cast<int>(AAudioStream_getPerformanceMode(stream)),
        static_cast<int>(AAudioStream_getSharingMode(stream))
    );
    return true;
}

void MetronomeEngine::stopNotifyThread() {
    mNotifyStop.store(true, std::memory_order_release);
    if (mEventFd >= 0) {
        uint64_t wake = 1;
        (void)::write(mEventFd, &wake, sizeof(wake));
    }
    if (mNotifyThread.joinable()) {
        mNotifyThread.join();
    }
    if (mEventFd >= 0) {
        ::close(mEventFd);
        mEventFd = -1;
    }
}

void MetronomeEngine::setBpm(int32_t bpm) noexcept {
    mBpm.store(clampBpm(bpm), std::memory_order_release);
}

void MetronomeEngine::setSoundType(int32_t soundType) noexcept {
    mSoundType.store(clampSound(soundType), std::memory_order_release);
}

void MetronomeEngine::setBeatsPerMeasure(int32_t beatsPerMeasure) noexcept {
    mBeatsPerMeasure.store(clampBeats(beatsPerMeasure), std::memory_order_release);
}

void MetronomeEngine::setBeatListener(JNIEnv* env, jobject listener) {
    std::lock_guard<std::mutex> lock(mListenerMutex);
    if (mListenerGlobalRef != nullptr) {
        env->DeleteGlobalRef(mListenerGlobalRef);
        mListenerGlobalRef = nullptr;
        mOnBeatMethodId = nullptr;
    }
    if (listener != nullptr) {
        jclass cls = env->GetObjectClass(listener);
        jmethodID mid = env->GetMethodID(cls, "onBeat", "(I)V");
        env->DeleteLocalRef(cls);
        if (mid != nullptr) {
            mListenerGlobalRef = env->NewGlobalRef(listener);
            mOnBeatMethodId = mid;
            mHasListener.store(true, std::memory_order_release);
            return;
        }
    }
    mHasListener.store(false, std::memory_order_release);
}

void MetronomeEngine::clearBeatListener(JNIEnv* env) {
    std::lock_guard<std::mutex> lock(mListenerMutex);
    mHasListener.store(false, std::memory_order_release);
    if (mListenerGlobalRef != nullptr) {
        env->DeleteGlobalRef(mListenerGlobalRef);
        mListenerGlobalRef = nullptr;
        mOnBeatMethodId = nullptr;
    }
}

aaudio_data_callback_result_t MetronomeEngine::onAudioReady(
    void* audioData,
    int32_t numFrames
) {
    auto* out = static_cast<float*>(audioData);
    if (out == nullptr || numFrames <= 0) {
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    const int32_t currentBpm = mBpm.load(std::memory_order_acquire);
    if (currentBpm != mCachedBpm) {
        const double newSamplesPerBeat =
            (static_cast<double>(mSampleRate) * 60.0) / static_cast<double>(currentBpm);
        if (mSamplesPerBeat > 0.0) {
            mFramesUntilNextBeat *= (newSamplesPerBeat / mSamplesPerBeat);
        }
        mFramesUntilNextBeat = std::clamp(mFramesUntilNextBeat, 0.0, newSamplesPerBeat);
        mSamplesPerBeat = newSamplesPerBeat;
        mCachedBpm = currentBpm;
    }

    const int32_t beatsPerMeasure = mBeatsPerMeasure.load(std::memory_order_acquire);
    const auto soundType = static_cast<SoundType>(mSoundType.load(std::memory_order_acquire));
    const int32_t channels = mChannelCount;

    int32_t framePos = 0;
    while (framePos < numFrames) {
        if (mFramesUntilNextBeat < 0.5) {
            if (mCurrentBeatIndex >= beatsPerMeasure) {
                mCurrentBeatIndex %= beatsPerMeasure;
            }
            const int32_t triggeredBeat = mCurrentBeatIndex;
            const bool accented = (beatsPerMeasure > 1 && triggeredBeat == 0);
            mSynth.trigger(soundType, accented);

            mCurrentBeatIndex = (triggeredBeat + 1) % beatsPerMeasure;
            mFramesUntilNextBeat += mSamplesPerBeat;

            if (mHasListener.load(std::memory_order_relaxed) && mEventFd >= 0) {
                ++mBeatGeneration;
                const uint64_t packed = (static_cast<uint64_t>(mBeatGeneration) << 8) |
                                        static_cast<uint64_t>(triggeredBeat & 0xFF);
                mLatestBeatPacked.store(packed, std::memory_order_release);
                uint64_t sig = 1;
                (void)::write(mEventFd, &sig, sizeof(sig));
            }
        }

        const int32_t framesToNext = static_cast<int32_t>(std::llround(mFramesUntilNextBeat));
        const int32_t chunk = std::min(numFrames - framePos, std::max(1, framesToNext));

        // Zero-CPU fast path between clicks
        if (mSynth.isSilent()) {
            std::memset(
                out + static_cast<size_t>(framePos) * static_cast<size_t>(channels),
                0,
                static_cast<size_t>(chunk) * static_cast<size_t>(channels) * sizeof(float)
            );
        } else if (channels == 1) {
            for (int32_t i = 0; i < chunk; ++i) {
                out[framePos + i] = mSynth.renderSample();
            }
        } else {
            for (int32_t i = 0; i < chunk; ++i) {
                const float sample = mSynth.renderSample();
                const int32_t base = (framePos + i) * channels;
                for (int32_t ch = 0; ch < channels; ++ch) {
                    out[base + ch] = sample;
                }
            }
        }

        framePos += chunk;
        mFramesUntilNextBeat -= static_cast<double>(chunk);
    }

    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

void MetronomeEngine::onStreamError(aaudio_result_t error) {
    __android_log_print(
        ANDROID_LOG_WARN,
        kLogTag,
        "AAudio stream error: %s",
        AAudio_convertResultToText(error)
    );
    if (!mIsPlaying.load(std::memory_order_acquire) || mEventFd < 0) {
        return;
    }
    mRestartRequested.store(true, std::memory_order_release);
    uint64_t wake = 1;
    (void)::write(mEventFd, &wake, sizeof(wake));
}

void MetronomeEngine::notifyLoop() {
    if (mJavaVm == nullptr || mEventFd < 0) {
        return;
    }

    JNIEnv* env = nullptr;
    if (mJavaVm->AttachCurrentThread(&env, nullptr) != JNI_OK || env == nullptr) {
        return;
    }

    uint64_t lastSeenPacked = 0;
    pollfd pfd{};
    pfd.fd = mEventFd;
    pfd.events = POLLIN;

    while (!mNotifyStop.load(std::memory_order_acquire)) {
        const int ready = ::poll(&pfd, 1, -1);
        if (mNotifyStop.load(std::memory_order_acquire)) {
            break;
        }
        if (ready <= 0) {
            continue;
        }

        uint64_t drained = 0;
        (void)::read(mEventFd, &drained, sizeof(drained));

        // Handle audio device hot-swap (headphones / Bluetooth) outside AAudio callback thread
        if (mRestartRequested.exchange(false, std::memory_order_acq_rel) &&
            mIsPlaying.load(std::memory_order_acquire)) {
            std::lock_guard<std::mutex> lock(mStreamMutex);
            if (mIsPlaying.load(std::memory_order_acquire)) {
                if (mStream != nullptr) {
                    AAudioStream_requestStop(mStream);
                    AAudioStream_close(mStream);
                    mStream = nullptr;
                }
                if (!openAndStartStreamLocked()) {
                    mIsPlaying.store(false, std::memory_order_release);
                }
            }
        }

        const uint64_t packed = mLatestBeatPacked.load(std::memory_order_acquire);
        if (packed == lastSeenPacked || packed == 0) {
            continue;
        }
        lastSeenPacked = packed;
        const int32_t beatIndex = static_cast<int32_t>(packed & 0xFF);

        std::lock_guard<std::mutex> lock(mListenerMutex);
        if (mListenerGlobalRef != nullptr && mOnBeatMethodId != nullptr) {
            env->CallVoidMethod(mListenerGlobalRef, mOnBeatMethodId, beatIndex);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            }
        }
    }

    mJavaVm->DetachCurrentThread();
}

} // namespace metronomo
