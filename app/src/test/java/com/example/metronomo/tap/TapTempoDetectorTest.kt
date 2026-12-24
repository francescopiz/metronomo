package com.example.metronomo.tap

import com.example.metronomo.model.MetronomeDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TapTempoDetectorTest {

    @Test
    fun firstTapReturnsNullAndSecondTapComputes120Bpm() {
        var now = 1000L
        val detector = TapTempoDetector { now }

        assertNull(detector.onTap())
        now += 500L
        assertEquals(120, detector.onTap())
    }

    @Test
    fun resetsSequenceAfterInactivityTimeout() {
        var now = 1000L
        val detector = TapTempoDetector { now }

        assertNull(detector.onTap())
        now += 500L
        assertEquals(120, detector.onTap())

        // Wait > 2.8 seconds: sequence must reset so next tap returns null
        now += 3000L
        assertNull(detector.onTap())

        now += 1000L
        assertEquals(60, detector.onTap())
    }

    @Test
    fun rejectsOutlierIntervalWhenEnoughSamplesPresent() {
        var now = 0L
        val detector = TapTempoDetector { now }

        // Steady 120 BPM (500ms intervals) with one 900ms accidental hesitation
        val steps = listOf(0L, 500L, 500L, 900L, 500L, 500L)
        var lastBpm: Int? = null
        for (step in steps) {
            now += step
            lastBpm = detector.onTap()
        }

        // Outlier 900ms should be rejected, leaving 500ms -> 120 BPM
        assertEquals(120, lastBpm)
    }

    @Test
    fun clampsDetectedBpmWithin1To400() {
        var now = 0L
        val detector = TapTempoDetector { now }

        assertNull(detector.onTap())
        now += 130L // ~461 BPM -> clamped to 400
        assertEquals(400, detector.onTap())

        detector.reset()
        assertNull(detector.onTap())
        now += 2700L // ~22 BPM
        assertEquals(22, detector.onTap())

        assertEquals(1, MetronomeDefaults.clampBpm(0))
        assertEquals(1, MetronomeDefaults.clampBpm(1))
        assertEquals(400, MetronomeDefaults.clampBpm(400))
        assertEquals(400, MetronomeDefaults.clampBpm(450))
    }
}
