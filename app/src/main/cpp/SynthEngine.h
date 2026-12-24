#pragma once

#include <cstdint>

namespace metronomo {

enum class SoundType : int32_t {
    CLICK = 0,
    WOODBLOCK = 1,
    SINE = 2
};

/**
 * Real-time safe procedural sound synthesizer for metronome beats.
 * Zero heap allocations, zero locks, zero transcendental calls inside renderSample().
 */
class SynthEngine {
public:
    void setSampleRate(int32_t sampleRate) noexcept;
    void trigger(SoundType type, bool accented) noexcept;
    void reset() noexcept;
    bool isSilent() const noexcept { return mActiveSamplesRemaining <= 0; }
    float renderSample() noexcept;

private:
    struct Mode {
        float cosW = 1.0f;
        float sinW = 0.0f;
        float re = 0.0f;
        float im = 0.0f;
        float env = 0.0f;
        float decay = 0.0f;
        float gain = 0.0f;
    };

    static void initMode(
        Mode& mode,
        float freqHz,
        float decayTimeSec,
        float gain,
        int32_t sampleRate
    ) noexcept;

    int32_t mSampleRate = 48000;
    Mode mMode1{};
    Mode mMode2{};
    float mImpulseEnv = 0.0f;
    float mImpulseDecay = 0.0f;
    float mImpulseGain = 0.0f;
    int32_t mRampSamplesRemaining = 0;
    int32_t mRampTotalSamples = 1;
    int32_t mHoldSamplesRemaining = 0;
    int32_t mActiveSamplesRemaining = 0;
};

} // namespace metronomo
