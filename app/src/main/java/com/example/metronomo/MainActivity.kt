package com.example.metronomo

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import com.example.metronomo.audio.NativeMetronome
import com.example.metronomo.model.MeterPreset
import com.example.metronomo.model.MetronomeDefaults
import com.example.metronomo.model.MetronomePrefs
import com.example.metronomo.model.MetronomeState
import com.example.metronomo.model.SoundPreset
import com.example.metronomo.service.MetronomeService
import com.example.metronomo.tap.TapTempoDetector

class MainActivity : Activity(), MetronomeState.StateListener {

    private lateinit var prefs: MetronomePrefs
    private val tapTempoDetector = TapTempoDetector()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var txtStatus: TextView
    private lateinit var beatDots: List<View>
    private lateinit var txtBpm: TextView
    private lateinit var seekBpm: SeekBar
    private lateinit var btnPlayStop: Button

    private lateinit var soundButtons: Map<SoundPreset, Button>
    private lateinit var meterButtons: Map<MeterPreset, Button>

    private var isSeeking = false
    private var pendingStartAfterPerm = false
    private var renderedDotCount = -1
    private var activeDotIndex = -1

    @Volatile
    private var pendingBeatIndex = -1

    // Single pre-allocated Runnable for zero GC churn on beats
    private val beatUiRunnable = Runnable {
        if (MetronomeState.isPlaying) {
            updateActiveBeatDot(pendingBeatIndex, MetronomeState.meter)
        }
    }

    private val beatListener = NativeMetronome.BeatListener { beatIndex ->
        pendingBeatIndex = beatIndex
        mainHandler.post(beatUiRunnable)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.main)
        val density = resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padTop = (12 * density).toInt()
        val padBottom = (20 * density).toInt()
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(bars.left + padH, bars.top + padTop, bars.right + padH, bars.bottom + padBottom)
            insets
        }

        prefs = MetronomePrefs(this)
        MetronomeState.initFromPrefs(prefs)

        bindViews()
        setupListeners()
    }

    override fun onStart() {
        super.onStart()
        MetronomeState.addListener(this)
        NativeMetronome.setBeatListener(beatListener)
    }

    override fun onStop() {
        NativeMetronome.clearBeatListener()
        mainHandler.removeCallbacks(beatUiRunnable)
        MetronomeState.removeListener(this)
        super.onStop()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_POST_NOTIFICATIONS && pendingStartAfterPerm) {
            pendingStartAfterPerm = false
            MetronomeService.start(this)
        }
    }

    override fun onStateChanged(
        isPlaying: Boolean,
        bpm: Int,
        sound: SoundPreset,
        meter: MeterPreset
    ) {
        txtStatus.setText(if (isPlaying) R.string.status_playing else R.string.status_idle)
        txtStatus.setTextColor(if (isPlaying) Color.WHITE else getColor(R.color.text_secondary))

        txtBpm.text = bpm.toString()
        if (!isSeeking) {
            seekBpm.progress = bpm - MetronomeDefaults.MIN_BPM
        }

        updateSoundSelection(sound)
        updateMeterSelection(meter)

        if (!isPlaying) {
            updateActiveBeatDot(-1, meter)
        } else if (renderedDotCount != meter.beatsPerMeasure) {
            updateActiveBeatDot(activeDotIndex, meter)
        }

        if (isPlaying) {
            btnPlayStop.setText(R.string.btn_stop)
            btnPlayStop.setTextColor(Color.WHITE)
            btnPlayStop.setBackgroundResource(R.drawable.bg_btn_stop)
        } else {
            btnPlayStop.setText(R.string.btn_start)
            btnPlayStop.setTextColor(Color.BLACK)
            btnPlayStop.setBackgroundResource(R.drawable.bg_btn_start)
        }
    }

    private fun bindViews() {
        txtStatus = findViewById(R.id.txtStatus)
        beatDots = listOf(
            findViewById(R.id.beatDot0),
            findViewById(R.id.beatDot1),
            findViewById(R.id.beatDot2),
            findViewById(R.id.beatDot3),
            findViewById(R.id.beatDot4),
            findViewById(R.id.beatDot5)
        )
        txtBpm = findViewById(R.id.txtBpm)
        seekBpm = findViewById(R.id.seekBpm)
        btnPlayStop = findViewById(R.id.btnPlayStop)

        soundButtons = mapOf(
            SoundPreset.CLICK to findViewById(R.id.btnSoundClick),
            SoundPreset.WOODBLOCK to findViewById(R.id.btnSoundWood),
            SoundPreset.SINE to findViewById(R.id.btnSoundSine)
        )

        meterButtons = mapOf(
            MeterPreset.NONE to findViewById(R.id.btnMeterNone),
            MeterPreset.TWO_FOUR to findViewById(R.id.btnMeter24),
            MeterPreset.THREE_FOUR to findViewById(R.id.btnMeter34),
            MeterPreset.FOUR_FOUR to findViewById(R.id.btnMeter44),
            MeterPreset.SIX_EIGHT to findViewById(R.id.btnMeter68)
        )
    }

    private fun setupListeners() {
        txtBpm.setOnClickListener { showBpmInputDialog() }

        seekBpm.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    updateBpm(MetronomeDefaults.MIN_BPM + progress, persist = false)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isSeeking = false
                prefs.saveBpm(MetronomeState.bpm)
            }
        })

        findViewById<Button>(R.id.btnMinus5).setOnClickListener { stepBpm(-5) }
        findViewById<Button>(R.id.btnMinus1).setOnClickListener { stepBpm(-1) }
        findViewById<Button>(R.id.btnPlus1).setOnClickListener { stepBpm(+1) }
        findViewById<Button>(R.id.btnPlus5).setOnClickListener { stepBpm(+5) }

        for ((preset, button) in soundButtons) {
            button.setOnClickListener {
                MetronomeState.setSound(preset)
                prefs.saveSound(preset)
                if (MetronomeState.isPlaying) {
                    NativeMetronome.setSoundType(preset.id)
                }
            }
        }

        for ((preset, button) in meterButtons) {
            button.setOnClickListener {
                MetronomeState.setMeter(preset)
                prefs.saveMeter(preset)
                if (MetronomeState.isPlaying) {
                    NativeMetronome.setBeatsPerMeasure(preset.beatsPerMeasure)
                }
                updateActiveBeatDot(-1, preset)
            }
        }

        findViewById<Button>(R.id.btnTap).setOnClickListener {
            val detected = tapTempoDetector.onTap()
            if (detected != null) {
                updateBpm(detected, persist = true)
            }
        }

        btnPlayStop.setOnClickListener {
            if (MetronomeState.isPlaying) {
                MetronomeService.stop(this)
            } else {
                startMetronomeWithNotifCheck()
            }
        }
    }

    private fun startMetronomeWithNotifCheck() {
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted && !prefs.hasAskedNotificationPermission()) {
            prefs.markNotificationPermissionAsked()
            pendingStartAfterPerm = true
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQ_POST_NOTIFICATIONS
            )
        } else {
            MetronomeService.start(this)
        }
    }

    private fun stepBpm(delta: Int) {
        updateBpm(MetronomeState.bpm + delta, persist = true)
    }

    private fun updateBpm(newBpm: Int, persist: Boolean) {
        val clamped = MetronomeDefaults.clampBpm(newBpm)
        MetronomeState.setBpm(clamped)
        if (persist) {
            prefs.saveBpm(clamped)
        }
        if (MetronomeState.isPlaying) {
            NativeMetronome.setBpm(clamped)
        }
    }

    private fun updateSoundSelection(selected: SoundPreset) {
        for ((preset, button) in soundButtons) {
            val isSel = preset == selected
            button.isSelected = isSel
            button.setTextColor(if (isSel) Color.BLACK else getColor(R.color.text_secondary))
        }
    }

    private fun updateMeterSelection(selected: MeterPreset) {
        for ((preset, button) in meterButtons) {
            val isSel = preset == selected
            button.isSelected = isSel
            button.setTextColor(if (isSel) Color.BLACK else getColor(R.color.text_secondary))
        }
    }

    private fun updateActiveBeatDot(newActiveIndex: Int, meter: MeterPreset) {
        val count = meter.beatsPerMeasure
        if (renderedDotCount != count) {
            for (i in beatDots.indices) {
                beatDots[i].visibility = if (i < count) View.VISIBLE else View.GONE
                beatDots[i].setBackgroundResource(R.drawable.bg_beat_dot_inactive)
            }
            renderedDotCount = count
            activeDotIndex = -1
        }

        val prev = activeDotIndex
        if (prev in 0 until count && prev != newActiveIndex) {
            beatDots[prev].setBackgroundResource(R.drawable.bg_beat_dot_inactive)
        }
        if (newActiveIndex in 0 until count) {
            val resId = if (count > 1 && newActiveIndex == 0) {
                R.drawable.bg_beat_dot_accent
            } else {
                R.drawable.bg_beat_dot_normal
            }
            beatDots[newActiveIndex].setBackgroundResource(resId)
        }
        activeDotIndex = if (newActiveIndex in 0 until count) newActiveIndex else -1
    }

    private fun showBpmInputDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_bpm_input, null)
        val input = view.findViewById<EditText>(R.id.edtBpmInput)
        val txtError = view.findViewById<TextView>(R.id.txtBpmError)
        val btnCancel = view.findViewById<Button>(R.id.btnDialogCancel)
        val btnOk = view.findViewById<Button>(R.id.btnDialogOk)

        input.setText(MetronomeState.bpm.toString())

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)

        val commitBpm = {
            val parsed = input.text.toString().trim().toIntOrNull()
            if (parsed == null || parsed !in MetronomeDefaults.MIN_BPM..MetronomeDefaults.MAX_BPM) {
                txtError.visibility = View.VISIBLE
            } else {
                updateBpm(parsed, persist = true)
                dialog.dismiss()
            }
        }

        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                commitBpm()
                true
            } else {
                false
            }
        }
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnOk.setOnClickListener { commitBpm() }

        dialog.setOnShowListener {
            input.requestFocus()
            input.selectAll()
        }
        dialog.show()
    }

    private companion object {
        const val REQ_POST_NOTIFICATIONS = 101
    }
}
