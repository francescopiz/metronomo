package com.example.metronomo.model

import android.content.Context
import android.content.SharedPreferences

class MetronomePrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadBpm(): Int =
        MetronomeDefaults.clampBpm(prefs.getInt(KEY_BPM, MetronomeDefaults.DEFAULT_BPM))

    fun saveBpm(bpm: Int) {
        prefs.edit().putInt(KEY_BPM, MetronomeDefaults.clampBpm(bpm)).apply()
    }

    fun loadSound(): SoundPreset =
        SoundPreset.fromOrdinal(prefs.getInt(KEY_SOUND, SoundPreset.CLICK.ordinal))

    fun saveSound(sound: SoundPreset) {
        prefs.edit().putInt(KEY_SOUND, sound.ordinal).apply()
    }

    fun loadMeter(): MeterPreset =
        MeterPreset.fromOrdinal(prefs.getInt(KEY_METER, MeterPreset.FOUR_FOUR.ordinal))

    fun saveMeter(meter: MeterPreset) {
        prefs.edit().putInt(KEY_METER, meter.ordinal).apply()
    }

    fun hasAskedNotificationPermission(): Boolean =
        prefs.getBoolean(KEY_ASKED_NOTIF_PERM, false)

    fun markNotificationPermissionAsked() {
        prefs.edit().putBoolean(KEY_ASKED_NOTIF_PERM, true).apply()
    }

    private companion object {
        const val PREFS_NAME = "metronomo_prefs"
        const val KEY_BPM = "bpm"
        const val KEY_SOUND = "sound"
        const val KEY_METER = "meter"
        const val KEY_ASKED_NOTIF_PERM = "asked_notif_perm"
    }
}
