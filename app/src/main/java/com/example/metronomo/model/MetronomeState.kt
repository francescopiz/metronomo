package com.example.metronomo.model

import android.os.Handler
import android.os.Looper

object MetronomeState {

    interface StateListener {
        fun onStateChanged(
            isPlaying: Boolean,
            bpm: Int,
            sound: SoundPreset,
            meter: MeterPreset
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<StateListener>(2)

    @Volatile
    var isPlaying: Boolean = false
        private set

    @Volatile
    var bpm: Int = MetronomeDefaults.DEFAULT_BPM
        private set

    @Volatile
    var sound: SoundPreset = SoundPreset.CLICK
        private set

    @Volatile
    var meter: MeterPreset = MeterPreset.FOUR_FOUR
        private set

    private var initialized = false

    private val dispatchRunnable = Runnable { notifyListenersOnMain() }

    fun initFromPrefs(prefs: MetronomePrefs) {
        if (initialized) return
        bpm = prefs.loadBpm()
        sound = prefs.loadSound()
        meter = prefs.loadMeter()
        initialized = true
    }

    fun setPlaying(playing: Boolean) {
        if (isPlaying == playing) return
        isPlaying = playing
        dispatchState()
    }

    fun setBpm(newBpm: Int) {
        val clamped = MetronomeDefaults.clampBpm(newBpm)
        if (bpm == clamped) return
        bpm = clamped
        dispatchState()
    }

    fun setSound(newSound: SoundPreset) {
        if (sound == newSound) return
        sound = newSound
        dispatchState()
    }

    fun setMeter(newMeter: MeterPreset) {
        if (meter == newMeter) return
        meter = newMeter
        dispatchState()
    }

    fun addListener(listener: StateListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
        listener.onStateChanged(isPlaying, bpm, sound, meter)
    }

    fun removeListener(listener: StateListener) {
        listeners.remove(listener)
    }

    private fun dispatchState() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            notifyListenersOnMain()
        } else {
            mainHandler.post(dispatchRunnable)
        }
    }

    private fun notifyListenersOnMain() {
        val p = isPlaying
        val b = bpm
        val s = sound
        val m = meter
        for (i in 0 until listeners.size) {
            listeners[i].onStateChanged(p, b, s, m)
        }
    }
}
