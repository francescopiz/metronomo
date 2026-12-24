package com.example.metronomo.audio

object NativeMetronome {

    init {
        System.loadLibrary("metronomo")
    }

    fun interface BeatListener {
        fun onBeat(beatIndex: Int)
    }

    fun start(bpm: Int, soundType: Int, beatsPerMeasure: Int): Boolean =
        nativeStart(bpm, soundType, beatsPerMeasure)

    fun stop() = nativeStop()

    fun setBpm(bpm: Int) = nativeSetBpm(bpm)

    fun setSoundType(soundType: Int) = nativeSetSoundType(soundType)

    fun setBeatsPerMeasure(beatsPerMeasure: Int) = nativeSetBeatsPerMeasure(beatsPerMeasure)

    fun setBeatListener(listener: BeatListener) = nativeSetBeatListener(listener)

    fun clearBeatListener() = nativeClearBeatListener()

    private external fun nativeStart(bpm: Int, soundType: Int, beatsPerMeasure: Int): Boolean
    private external fun nativeStop()
    private external fun nativeSetBpm(bpm: Int)
    private external fun nativeSetSoundType(soundType: Int)
    private external fun nativeSetBeatsPerMeasure(beatsPerMeasure: Int)
    private external fun nativeSetBeatListener(listener: BeatListener)
    private external fun nativeClearBeatListener()
}
