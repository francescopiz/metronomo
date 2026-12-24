package com.example.metronomo.tap

import android.os.SystemClock
import com.example.metronomo.model.MetronomeDefaults
import kotlin.math.roundToInt

/**
 * Computes BPM from user taps using a moving window of recent intervals,
 * median-based outlier rejection, and automatic reset on inactivity.
 */
class TapTempoDetector(
    private val timeProviderMs: () -> Long = SystemClock::elapsedRealtime
) {
    private val timestampsMs = ArrayList<Long>(MAX_TAPS)

    fun onTap(): Int? {
        val nowMs = timeProviderMs()
        if (timestampsMs.isNotEmpty() && (nowMs - timestampsMs.last()) > RESET_TIMEOUT_MS) {
            timestampsMs.clear()
        }

        // Ignore accidental ultra-fast double bounce (< 120 ms -> > 500 BPM)
        if (timestampsMs.isNotEmpty() && (nowMs - timestampsMs.last()) < MIN_TAP_INTERVAL_MS) {
            return null
        }

        timestampsMs.add(nowMs)
        if (timestampsMs.size > MAX_TAPS) {
            timestampsMs.removeAt(0)
        }

        if (timestampsMs.size < 2) {
            return null
        }

        val intervals = ArrayList<Double>(timestampsMs.size - 1)
        for (i in 1 until timestampsMs.size) {
            val delta = (timestampsMs[i] - timestampsMs[i - 1]).toDouble()
            if (delta > 0.0) {
                intervals.add(delta)
            }
        }
        if (intervals.isEmpty()) {
            return null
        }

        val validIntervals = filterOutliers(intervals)
        val meanMs = validIntervals.sum() / validIntervals.size
        if (meanMs <= 0.0) {
            return null
        }

        val rawBpm = (60_000.0 / meanMs).roundToInt()
        return MetronomeDefaults.clampBpm(rawBpm)
    }

    fun reset() {
        timestampsMs.clear()
    }

    private fun filterOutliers(intervals: List<Double>): List<Double> {
        if (intervals.size < 4) {
            return intervals
        }
        val sorted = intervals.sorted()
        val mid = sorted.size / 2
        val median = if (sorted.size % 2 == 0) {
            (sorted[mid - 1] + sorted[mid]) * 0.5
        } else {
            sorted[mid]
        }

        val lower = median * (1.0 - OUTLIER_TOLERANCE)
        val upper = median * (1.0 + OUTLIER_TOLERANCE)
        val filtered = intervals.filter { it in lower..upper }
        return if (filtered.size >= 2) filtered else intervals
    }

    companion object {
        const val MAX_TAPS = 8
        const val RESET_TIMEOUT_MS = 2800L
        const val MIN_TAP_INTERVAL_MS = 120L
        const val OUTLIER_TOLERANCE = 0.35
    }
}
