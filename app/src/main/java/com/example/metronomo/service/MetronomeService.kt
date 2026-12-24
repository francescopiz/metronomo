package com.example.metronomo.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.example.metronomo.MainActivity
import com.example.metronomo.R
import com.example.metronomo.audio.NativeMetronome
import com.example.metronomo.model.MeterPreset
import com.example.metronomo.model.MetronomeDefaults
import com.example.metronomo.model.MetronomePrefs
import com.example.metronomo.model.MetronomeState
import com.example.metronomo.model.SoundPreset

class MetronomeService : Service(), MetronomeState.StateListener {

    private lateinit var prefs: MetronomePrefs
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager

    private lateinit var contentPendingIntent: PendingIntent
    private lateinit var dismissPendingIntent: PendingIntent
    private lateinit var minusAction: Notification.Action
    private lateinit var pauseAction: Notification.Action
    private lateinit var playAction: Notification.Action
    private lateinit var plusAction: Notification.Action
    private lateinit var closeAction: Notification.Action

    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var mediaSession: MediaSession? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastNotificationUpdateMs = 0L
    private var hasPendingNotify = false
    private val pendingNotifyRunnable = Runnable {
        hasPendingNotify = false
        if (mediaSession != null) {
            lastNotificationUpdateMs = SystemClock.elapsedRealtime()
            updateMediaSessionState(MetronomeState.isPlaying)
            notificationManager.notify(NOTIFICATION_ID, buildNotification(MetronomeState.isPlaying))
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
            focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            pausePlayback()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = MetronomePrefs(this)
        MetronomeState.initFromPrefs(prefs)
        audioManager = getSystemService(AudioManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        ensureNotificationChannel()
        cacheNotificationComponents()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startPlayback()
            ACTION_PAUSE -> pausePlayback()
            ACTION_STOP, ACTION_DISMISS -> stopAndDismiss()
            ACTION_STEP_BPM -> {
                val delta = intent.getIntExtra(EXTRA_BPM_DELTA, 0)
                if (delta != 0) {
                    applyBpmStep(delta)
                }
            }
            else -> if (!MetronomeState.isPlaying && mediaSession == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!MetronomeState.isPlaying) {
            stopAndDismiss()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        cleanupAllResources()
        super.onDestroy()
    }

    override fun onStateChanged(
        isPlaying: Boolean,
        bpm: Int,
        sound: SoundPreset,
        meter: MeterPreset
    ) {
        if (mediaSession == null) return
        scheduleNotificationRefresh()
    }

    private fun startPlayback() {
        initMediaSessionIfNeeded()
        startForeground(
            NOTIFICATION_ID,
            buildNotification(playing = true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )

        if (MetronomeState.isPlaying) {
            updateMediaSessionState(playing = true)
            return
        }

        if (!requestAudioFocus()) {
            pausePlayback()
            return
        }

        acquireWakeLock()

        val started = NativeMetronome.start(
            MetronomeState.bpm,
            MetronomeState.sound.id,
            MetronomeState.meter.beatsPerMeasure
        )
        if (!started) {
            stopAndDismiss()
            return
        }

        MetronomeState.setPlaying(true)
        MetronomeState.addListener(this)
        updateMediaSessionState(playing = true)
        notificationManager.notify(NOTIFICATION_ID, buildNotification(playing = true))
    }

    /**
     * Pauses audio, releases WakeLock and AudioFocus, and detaches foreground state
     * so CPU/battery impact is zero while keeping the notification and Now Bar ready to resume.
     */
    private fun pausePlayback() {
        mainHandler.removeCallbacks(pendingNotifyRunnable)
        hasPendingNotify = false

        NativeMetronome.stop()
        abandonAudioFocus()
        releaseWakeLock()

        MetronomeState.setPlaying(false)

        if (mediaSession == null) {
            stopAndDismiss()
            return
        }

        updateMediaSessionState(playing = false)
        stopForeground(STOP_FOREGROUND_DETACH)
        notificationManager.notify(NOTIFICATION_ID, buildNotification(playing = false))
    }

    private fun stopAndDismiss() {
        cleanupAllResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
        notificationManager.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private fun cleanupAllResources() {
        mainHandler.removeCallbacks(pendingNotifyRunnable)
        hasPendingNotify = false
        MetronomeState.removeListener(this)
        MetronomeState.setPlaying(false)

        NativeMetronome.stop()
        abandonAudioFocus()
        releaseWakeLock()
        releaseMediaSession()
    }

    private fun applyBpmStep(delta: Int) {
        val nextBpm = MetronomeDefaults.clampBpm(MetronomeState.bpm + delta)
        MetronomeState.setBpm(nextBpm)
        prefs.saveBpm(nextBpm)
        val playing = MetronomeState.isPlaying
        if (playing) {
            NativeMetronome.setBpm(nextBpm)
        }
        if (mediaSession != null) {
            updateMediaSessionState(playing)
            notificationManager.notify(NOTIFICATION_ID, buildNotification(playing))
        }
    }

    private fun initMediaSessionIfNeeded() {
        if (mediaSession != null) return
        val session = MediaSession(this, "MetronomoMediaSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = startPlayback()
                override fun onPause() = pausePlayback()
                override fun onStop() = stopAndDismiss()
                override fun onSkipToPrevious() = applyBpmStep(-1)
                override fun onSkipToNext() = applyBpmStep(+1)
            })
            isActive = true
        }
        mediaSession = session
        updateMediaSessionState(playing = true)
    }

    private fun releaseMediaSession() {
        mediaSession?.let { session ->
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_STOPPED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f)
                    .build()
            )
            session.isActive = false
            session.release()
        }
        mediaSession = null
    }

    private fun updateMediaSessionState(playing: Boolean) {
        val session = mediaSession ?: return
        val title = "${MetronomeState.bpm} BPM"
        val baseSubtitle = "${MetronomeState.meter.label} • ${MetronomeState.sound.label}"
        val subtitle = if (playing) {
            baseSubtitle
        } else {
            "${getString(R.string.notif_paused_prefix)} • $baseSubtitle"
        }

        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
                .build()
        )

        val stateCode = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val transportActions = if (playing) {
            PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SKIP_TO_NEXT
        } else {
            PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SKIP_TO_NEXT
        }

        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(stateCode, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (playing) 1.0f else 0f)
                .setActions(transportActions)
                .build()
        )
    }

    private fun scheduleNotificationRefresh() {
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastNotificationUpdateMs
        if (elapsed >= NOTIFY_COOLDOWN_MS) {
            mainHandler.removeCallbacks(pendingNotifyRunnable)
            hasPendingNotify = false
            lastNotificationUpdateMs = now
            val playing = MetronomeState.isPlaying
            updateMediaSessionState(playing)
            notificationManager.notify(NOTIFICATION_ID, buildNotification(playing))
            return
        }
        if (!hasPendingNotify) {
            hasPendingNotify = true
            mainHandler.postDelayed(pendingNotifyRunnable, NOTIFY_COOLDOWN_MS - elapsed)
        }
    }

    private fun requestAudioFocus(): Boolean {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
            .build()

        audioFocusRequest = request
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        audioFocusRequest = null
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun cacheNotificationComponents() {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        dismissPendingIntent = servicePendingIntent(REQ_DISMISS, ACTION_DISMISS, 0, foreground = false)

        minusAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif_minus),
            getString(R.string.notif_action_minus),
            servicePendingIntent(REQ_MINUS, ACTION_STEP_BPM, -1, foreground = false)
        ).build()

        pauseAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif_pause),
            getString(R.string.notif_action_pause),
            servicePendingIntent(REQ_PAUSE, ACTION_PAUSE, 0, foreground = false)
        ).build()

        playAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif_play),
            getString(R.string.notif_action_play),
            servicePendingIntent(REQ_PLAY, ACTION_START, 0, foreground = true)
        ).build()

        plusAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif_plus),
            getString(R.string.notif_action_plus),
            servicePendingIntent(REQ_PLUS, ACTION_STEP_BPM, +1, foreground = false)
        ).build()

        closeAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif_close),
            getString(R.string.notif_action_close),
            dismissPendingIntent
        ).build()
    }

    private fun buildNotification(playing: Boolean): Notification {
        val style = Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2)
        mediaSession?.let { style.setMediaSession(it.sessionToken) }

        val baseSubtitle = "${MetronomeState.meter.label} • ${MetronomeState.sound.label}"
        val contentText = if (playing) {
            baseSubtitle
        } else {
            "${getString(R.string.notif_paused_prefix)} • $baseSubtitle"
        }

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_metronome)
            .setContentTitle("${MetronomeState.bpm} BPM")
            .setContentText(contentText)
            .setContentIntent(contentPendingIntent)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(minusAction)
            .addAction(if (playing) pauseAction else playAction)
            .addAction(plusAction)
            .setStyle(style)

        if (!playing) {
            builder.addAction(closeAction)
            builder.setDeleteIntent(dismissPendingIntent)
        }

        return builder.build()
    }

    private fun servicePendingIntent(
        requestCode: Int,
        action: String,
        delta: Int,
        foreground: Boolean
    ): PendingIntent {
        val intent = Intent(this, MetronomeService::class.java).apply {
            this.action = action
            if (delta != 0) putExtra(EXTRA_BPM_DELTA, delta)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (foreground) {
            PendingIntent.getForegroundService(this, requestCode, intent, flags)
        } else {
            PendingIntent.getService(this, requestCode, intent, flags)
        }
    }

    companion object {
        private const val CHANNEL_ID = "metronomo_playback"
        private const val NOTIFICATION_ID = 1001
        private const val WAKELOCK_TAG = "Metronomo:AudioWakeLock"
        private const val NOTIFY_COOLDOWN_MS = 120L

        private const val REQ_PAUSE = 1
        private const val REQ_PLAY = 2
        private const val REQ_MINUS = 3
        private const val REQ_PLUS = 4
        private const val REQ_DISMISS = 5

        const val ACTION_START = "com.example.metronomo.action.START"
        const val ACTION_PAUSE = "com.example.metronomo.action.PAUSE"
        const val ACTION_STOP = "com.example.metronomo.action.STOP"
        const val ACTION_DISMISS = "com.example.metronomo.action.DISMISS"
        const val ACTION_STEP_BPM = "com.example.metronomo.action.STEP_BPM"
        const val EXTRA_BPM_DELTA = "extra_bpm_delta"

        fun start(context: Context) {
            context.startForegroundService(
                Intent(context, MetronomeService::class.java).setAction(ACTION_START)
            )
        }

        fun stop(context: Context) {
            if (!MetronomeState.isPlaying) return
            context.startService(
                Intent(context, MetronomeService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
