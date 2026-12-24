package com.example.metronomo.model

enum class SoundPreset(val id: Int, val label: String) {
    CLICK(0, "Click"),
    WOODBLOCK(1, "Wood"),
    SINE(2, "Tono");

    companion object {
        fun fromOrdinal(ordinal: Int): SoundPreset =
            entries.getOrElse(ordinal) { CLICK }
    }
}

enum class MeterPreset(val beatsPerMeasure: Int, val label: String) {
    NONE(1, "No acc."),
    TWO_FOUR(2, "2/4"),
    THREE_FOUR(3, "3/4"),
    FOUR_FOUR(4, "4/4"),
    SIX_EIGHT(6, "6/8");

    companion object {
        fun fromOrdinal(ordinal: Int): MeterPreset =
            entries.getOrElse(ordinal) { FOUR_FOUR }
    }
}

object MetronomeDefaults {
    const val MIN_BPM = 1
    const val MAX_BPM = 400
    const val DEFAULT_BPM = 120

    fun clampBpm(bpm: Int): Int = bpm.coerceIn(MIN_BPM, MAX_BPM)
}
