package com.ankibackground.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes as MediaAudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ankibackground.App
import com.ankibackground.R
import com.ankibackground.audio.ExoAudioPlayer
import com.ankibackground.ui.MainActivity
import io.github.openspacedrepetition.Rating
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@UnstableApi
class SessionService : MediaSessionService() {
    private lateinit var exoPlayer: ExoPlayer
    private lateinit var audioPlayer: ExoAudioPlayer
    private lateinit var mediaSession: MediaSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var stateJob: Job? = null
    private var stopRunnable: Runnable? = null
    private var foreground = false
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private val noisyReceiver = BecomingNoisyReceiver()

    private val graph get() = (application as App).graph
    private val engine get() = graph.engine

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> engine.onAudioInterrupted()
        }
    }

    private val mediaSessionCallback = object : MediaSession.Callback {
        override fun onMediaButtonEvent(
            mediaSession: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent
        ): Boolean {
            @Suppress("DEPRECATION")
            val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
            val keyCode = event?.keyCode ?: return super.onMediaButtonEvent(
                mediaSession,
                controllerInfo,
                intent
            )
            val handledKeys = setOf(
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK
            )
            if (keyCode !in handledKeys) {
                return super.onMediaButtonEvent(mediaSession, controllerInfo, intent)
            }
            // A headset button produces both ACTION_DOWN and ACTION_UP. Handle exactly one.
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) {
                return true
            }
            val snapshot = engine.state.value
            return when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    engine.grade(snapshot.presentationId, Rating.GOOD)
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    engine.grade(snapshot.presentationId, Rating.AGAIN)
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK -> {
                    when (snapshot.phase) {
                        Phase.PAUSED -> engine.resumeSession()
                        Phase.QUESTION -> engine.reveal(snapshot.presentationId)
                        else -> Unit
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    engine.pause()
                    true
                }
                else -> true
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        requestAudioFocus()
        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        exoPlayer = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(
                MediaAudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                false
            )
            setHandleAudioBecomingNoisy(false)
            setWakeMode(C.WAKE_MODE_LOCAL)
        }
        audioPlayer = ExoAudioPlayer(this, exoPlayer)
        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setCallback(mediaSessionCallback)
            .build()
        engine.attachPlayer(audioPlayer)
        engine.onSessionFinished = { scheduleStop() }

        stateJob = scope.launch {
            engine.state.collect { snapshot ->
                when {
                    snapshot.active -> {
                        cancelStop()
                        showForeground(snapshot)
                    }
                    snapshot.phase == Phase.FINISHED -> {
                        showForeground(snapshot)
                        scheduleStop()
                    }
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession =
        mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val action = intent?.action
        if (action == null) {
            return START_NOT_STICKY
        }
        if (action != ACTION_START && action != ACTION_DISMISS) {
            if (engine.state.value.active) {
                cancelStop()
                showForeground(engine.state.value)
            } else {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        when (action) {
            ACTION_START -> {
                cancelStop()
                showForeground(engine.state.value)
                engine.startSession()
            }
            ACTION_RESUME -> engine.resumeSession()
            ACTION_REVEAL -> engine.reveal(intent.getStringExtra(EXTRA_PRESENTATION))
            ACTION_GOOD -> engine.grade(intent.getStringExtra(EXTRA_PRESENTATION), Rating.GOOD)
            ACTION_AGAIN -> engine.grade(intent.getStringExtra(EXTRA_PRESENTATION), Rating.AGAIN)
            ACTION_PAUSE -> engine.pause()
            ACTION_FINISH -> engine.finishSession()
            ACTION_DISMISS -> {
                engine.dismissResult()
                removeForeground()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val snapshot = engine.state.value
        if (snapshot.active) {
            showForeground(snapshot)
        } else if (snapshot.phase == Phase.FINISHED) {
            showForeground(snapshot)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!engine.state.value.active) {
            super.onTaskRemoved(rootIntent)
        }
    }

    override fun onDestroy() {
        stateJob?.cancel()
        scope.cancel()
        cancelStop()
        runCatching { unregisterReceiver(noisyReceiver) }
        engine.onSessionFinished = null
        engine.detachPlayer()
        mediaSession.release()
        exoPlayer.release()
        abandonAudioFocus()
        removeForeground()
        super.onDestroy()
    }

    private fun showForeground(snapshot: SessionSnapshot) {
        val notification = buildNotification(snapshot)
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= 29) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                }
            )
            foreground = true
        } catch (_: Exception) {
            // Notification permission may be missing; the session itself still works.
        }
    }

    private fun removeForeground() {
        if (foreground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foreground = false
        }
        runCatching {
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        }
    }

    private fun scheduleStop() {
        cancelStop()
        stopRunnable = Runnable {
            if (!engine.state.value.active) {
                removeForeground()
                stopSelf()
            }
        }.also { handler.postDelayed(it, STOP_DELAY_MS) }
    }

    private fun cancelStop() {
        stopRunnable?.let { handler.removeCallbacks(it) }
        stopRunnable = null
    }

    private fun buildNotification(snapshot: SessionSnapshot): Notification {
        val title = when (snapshot.phase) {
            Phase.QUESTION, Phase.ANSWER ->
                snapshot.word.takeIf { snapshot.showsWord && it.isNotBlank() } ?: "Study session"
            Phase.PAUSED -> "Session paused"
            Phase.FINISHED -> "Session complete"
            else -> "Anki Background"
        }
        val text = when (snapshot.phase) {
            Phase.QUESTION -> "Question · volume ↑ reveals the answer"
            Phase.ANSWER -> "Answer · volume ↑ = Good, volume ↓ = Again"
            Phase.PAUSED -> snapshot.message ?: "Tap Resume to replay this side"
            Phase.FINISHED -> snapshot.message ?: "Reviewed ${snapshot.reviewed} cards"
            else -> "Preparing session…"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_study)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent())
            .setOngoing(snapshot.active)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (snapshot.active) {
            when (snapshot.phase) {
                Phase.QUESTION -> builder.addAction(
                    R.drawable.ic_stat_study,
                    "Reveal",
                    actionIntent(ACTION_REVEAL, snapshot.presentationId)
                )
                Phase.ANSWER -> {
                    builder.addAction(
                        R.drawable.ic_stat_study,
                        "Good",
                        actionIntent(ACTION_GOOD, snapshot.presentationId)
                    )
                    builder.addAction(
                        R.drawable.ic_stat_study,
                        "Again",
                        actionIntent(ACTION_AGAIN, snapshot.presentationId)
                    )
                }
                Phase.PAUSED -> builder.addAction(
                    R.drawable.ic_stat_study,
                    "Resume",
                    actionIntent(ACTION_RESUME, snapshot.presentationId)
                )
                else -> Unit
            }
            if (snapshot.phase != Phase.PAUSED) {
                builder.addAction(
                    R.drawable.ic_stat_study,
                    "Pause",
                    actionIntent(ACTION_PAUSE, snapshot.presentationId)
                )
            }
            builder.addAction(
                R.drawable.ic_stat_study,
                "Finish",
                actionIntent(ACTION_FINISH, snapshot.presentationId)
            )
        }
        return builder.build()
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun actionIntent(action: String, presentationId: String?): PendingIntent {
        val intent = Intent(this, SessionService::class.java).apply {
            this.action = action
            putExtra(EXTRA_PRESENTATION, presentationId)
        }
        return PendingIntent.getForegroundService(
            this,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Study session",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background study session controls"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun requestAudioFocus() {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        audioManager.requestAudioFocus(focusRequest!!)
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    companion object {
        const val ACTION_START = "com.ankibackground.action.START"
        const val ACTION_RESUME = "com.ankibackground.action.RESUME"
        const val ACTION_REVEAL = "com.ankibackground.action.REVEAL"
        const val ACTION_GOOD = "com.ankibackground.action.GOOD"
        const val ACTION_AGAIN = "com.ankibackground.action.AGAIN"
        const val ACTION_PAUSE = "com.ankibackground.action.PAUSE"
        const val ACTION_FINISH = "com.ankibackground.action.FINISH"
        const val ACTION_DISMISS = "com.ankibackground.action.DISMISS"
        const val EXTRA_PRESENTATION = "presentation_id"

        private const val CHANNEL_ID = "study_session"
        private const val NOTIFICATION_ID = 4101
        private const val STOP_DELAY_MS = 4_000L

        fun start(context: Context) {
            val intent = Intent(context, SessionService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun send(context: Context, action: String, presentationId: String? = null) {
            val intent = Intent(context, SessionService::class.java).apply {
                this.action = action
                putExtra(EXTRA_PRESENTATION, presentationId)
            }
            context.startService(intent)
        }
    }
}
