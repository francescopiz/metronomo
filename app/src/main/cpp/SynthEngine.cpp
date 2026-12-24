#include "SynthEngine.h"

#include <algorithm>
#include <cmath>

namespace metronomo {

namespace {
constexpr float kTwoPi = 6.2831853071795864769f;

inline float fastTanh(float x) noexcept {
    const float clamped = std::clamp(x, -3.0f, 3.0f);
    const float x2 = clamped * clamped;
    return clamped * (27.0f + x2) / (27.0f + 9.0f * x2);
}
} // namespace

void SynthEngine::setSampleRate(int32_t sampleRate) noexcept {
    mSampleRate = std::max(8000, sampleRate);
}

void SynthEngine::reset() noexcept {
    mMode1 = {};
    mMode2 = {};
    mImpulseEnv = 0.0f;
    mImpulseDecay = 0.0f;
    mImpulseGain = 0.0f;
    mRampSamplesRemaining = 0;
    mRampTotalSamples = 1;
    mHoldSamplesRemaining = 0;
    mActiveSamplesRemaining = 0;
}

void SynthEngine::initMode(
    Mode& mode,
    float freqHz,
    float decayTimeSec,
    float gain,
    int32_t sampleRate
) noexcept {
    const float w = kTwoPi * freqHz / static_cast<float>(sampleRate);
    mode.cosW = std::cos(w);
    mode.sinW = std::sin(w);
    mode.re = 1.0f;
    mode.im = 0.0f;
    mode.env = 1.0f;
    const float totalSamples = std::max(1.0f, decayTimeSec * static_cast<float>(sampleRate));
    mode.decay = std::exp(-6.907755f / totalSamples);
    mode.gain = gain;
}

void SynthEngine::trigger(SoundType type, bool accented) noexcept {
    const float accentGain = accented ? 1.0f : 0.78f;
    const float sr = static_cast<float>(mSampleRate);

    switch (type) {
        case SoundType::CLICK: {
            // High-presence click tuned for S25 Ultra speaker peak (1.8-3.5 kHz)
            const float baseFreq = accented ? 2200.0f : 1520.0f;
            initMode(mMode1, baseFreq, 0.016f, 1.05f * accentGain, mSampleRate);
            initMode(mMode2, baseFreq * 1.75f, 0.010f, 0.65f * accentGain, mSampleRate);
            mImpulseEnv = 1.0f;
            mImpulseDecay = std::exp(-6.907755f / std::max(1.0f, 0.0015f * sr));
            mImpulseGain = 0.45f * accentGain;
            mRampTotalSamples = std::max(1, static_cast<int32_t>(0.0003f * sr));
            mRampSamplesRemaining = mRampTotalSamples;
            mHoldSamplesRemaining = static_cast<int32_t>(0.0025f * sr);
            mActiveSamplesRemaining = static_cast<int32_t>(0.022f * sr);
            break;
        }
        case SoundType::WOODBLOCK: {
            const float f1 = accented ? 1180.0f : 860.0f;
            const float f2 = f1 * 1.52f;
            initMode(mMode1, f1, 0.040f, 1.15f * accentGain, mSampleRate);
            initMode(mMode2, f2, 0.026f, 0.70f * accentGain, mSampleRate);
            mImpulseEnv = 1.0f;
            mImpulseDecay = std::exp(-6.907755f / std::max(1.0f, 0.0020f * sr));
            mImpulseGain = 0.28f * accentGain;
            mRampTotalSamples = std::max(1, static_cast<int32_t>(0.0005f * sr));
            mRampSamplesRemaining = mRampTotalSamples;
            mHoldSamplesRemaining = static_cast<int32_t>(0.0035f * sr);
            mActiveSamplesRemaining = static_cast<int32_t>(0.048f * sr);
            break;
        }
        case SoundType::SINE: {
            const float freq = accented ? 1567.98f : 1046.50f; // G6 / C6
            initMode(mMode1, freq, 0.036f, 1.45f * accentGain, mSampleRate);
            mMode2 = {};
            mImpulseEnv = 0.0f;
            mImpulseDecay = 0.0f;
            mImpulseGain = 0.0f;
            mRampTotalSamples = std::max(1, static_cast<int32_t>(0.0012f * sr));
            mRampSamplesRemaining = mRampTotalSamples;
            mHoldSamplesRemaining = static_cast<int32_t>(0.0035f * sr);
            mActiveSamplesRemaining = static_cast<int32_t>(0.042f * sr);
            break;
        }
    }
}

float SynthEngine::renderSample() noexcept {
    if (mActiveSamplesRemaining <= 0) {
        return 0.0f;
    }
    --mActiveSamplesRemaining;

    const bool holding = mHoldSamplesRemaining > 0;
    if (holding) {
        --mHoldSamplesRemaining;
    }

    // Advance mode 1 phasor
    const float nextRe1 = mMode1.re * mMode1.cosW - mMode1.im * mMode1.sinW;
    const float nextIm1 = mMode1.re * mMode1.sinW + mMode1.im * mMode1.cosW;
    mMode1.re = nextRe1;
    mMode1.im = nextIm1;
    float out = nextIm1 * mMode1.env * mMode1.gain;
    if (!holding) {
        mMode1.env *= mMode1.decay;
    }

    // Advance mode 2 phasor if active
    if (mMode2.gain > 0.0f) {
        const float nextRe2 = mMode2.re * mMode2.cosW - mMode2.im * mMode2.sinW;
        const float nextIm2 = mMode2.re * mMode2.sinW + mMode2.im * mMode2.cosW;
        mMode2.re = nextRe2;
        mMode2.im = nextIm2;
        out += nextIm2 * mMode2.env * mMode2.gain;
        if (!holding) {
            mMode2.env *= mMode2.decay;
        }
    }

    // Initial transient
    if (mImpulseEnv > 0.0001f) {
        out += mImpulseEnv * mImpulseGain;
        mImpulseEnv *= mImpulseDecay;
    }

    // Short linear attack ramp to prevent speaker pop
    if (mRampSamplesRemaining > 0) {
        const float ramp = static_cast<float>(mRampTotalSamples - mRampSamplesRemaining + 1) /
                           static_cast<float>(mRampTotalSamples);
        out *= ramp;
        --mRampSamplesRemaining;
    }

    // Soft-clipping limiter maximizes RMS loudness without harsh 0 dBFS clipping
    return std::clamp(fastTanh(out), -0.98f, 0.98f);
}

} // namespace metronomo
