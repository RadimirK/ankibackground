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
import android.net.Uri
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
                    engine.onControl(SessionControl.GOOD, snapshot.controlId)
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    engine.onControl(SessionControl.AGAIN, snapshot.controlId)
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK -> {
                    when (snapshot.phase) {
                        Phase.PAUSED -> engine.onControl(SessionControl.RESUME, snapshot.controlId)
                        Phase.QUESTION -> engine.onControl(SessionControl.REVEAL, snapshot.controlId)
                        else -> Unit
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    engine.onControl(SessionControl.PAUSE, snapshot.controlId)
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
        engine.attachPlayer(audioPlayer, ::requestAudioFocus, ::abandonAudioFocus)

        stateJob = scope.launch {
            engine.state.collect { snapshot ->
                if (!foreground && !snapshot.active) return@collect
                when {
                    snapshot.active -> {
                        cancelStop()
                        showForeground(snapshot)
                    }
                    snapshot.phase == Phase.FINISHED -> {
                        showForeground(snapshot)
                        scheduleStop()
                    }
                    snapshot.phase == Phase.IDLE && foreground -> {
                        removeForeground()
                        stopSelf()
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
        val snapshot = engine.state.value
        if (action == ACTION_START) {
            cancelStop()
            showForeground(snapshot)
            engine.startSession()
        } else if (action != null) {
            val control = SessionControl.fromIntentAction(action)
            val controlId = intent?.data?.lastPathSegment
            if (control != null && CommandGate.acceptsControl(controlId, snapshot)) {
                if (!foreground) showForeground(snapshot)
                if (snapshot.phase == Phase.FINISHED) scheduleStop()
                engine.onControl(control, controlId)
            } else if (!snapshot.active && !foreground) {
                stopSelf(startId)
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
        engine.detachPlayer()
        mediaSession.release()
        exoPlayer.release()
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
            Phase.QUESTION -> "Question"
            Phase.ANSWER -> "Answer"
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

        if (snapshot.controlId != null) {
            val controls = when (snapshot.phase) {
                Phase.QUESTION -> listOf(SessionControl.REVEAL, SessionControl.PAUSE, SessionControl.FINISH)
                Phase.ANSWER -> listOf(
                    SessionControl.GOOD, SessionControl.AGAIN, SessionControl.PAUSE, SessionControl.FINISH
                )
                Phase.PAUSED -> listOf(SessionControl.RESUME, SessionControl.FINISH)
                Phase.FINISHED -> if (snapshot.canUndo) listOf(SessionControl.UNDO) else emptyList()
                else -> emptyList()
            }
            controls.forEach { control ->
                builder.addAction(R.drawable.ic_stat_study, control.label, actionIntent(this, control, snapshot))
            }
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

    private fun requestAudioFocus(): Boolean {
        if (focusRequest != null) return true
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                if (focusRequest === request && change in FOCUS_LOSSES) {
                    abandonAudioFocus()
                    engine.onAudioInterrupted()
                }
            }, handler)
            .build()
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focusRequest = request
        return true
    }

    private fun abandonAudioFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        audioManager.abandonAudioFocusRequest(request)
    }

    companion object {
        const val ACTION_START = "com.ankibackground.action.START"
        private const val CHANNEL_ID = "study_session"
        private const val NOTIFICATION_ID = 4101
        private const val STOP_DELAY_MS = 4_000L
        private val FOCUS_LOSSES = setOf(
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
        )

        fun start(context: Context) {
            val intent = Intent(context, SessionService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        internal fun undo(context: Context, snapshot: SessionSnapshot) {
            if (snapshot.canUndo && snapshot.controlId != null) {
                ContextCompat.startForegroundService(context, controlIntent(context, SessionControl.UNDO, snapshot))
            }
        }

        internal fun actionIntent(
            context: Context,
            action: SessionControl,
            snapshot: SessionSnapshot
        ): PendingIntent =
            PendingIntent.getForegroundService(
                context, 0, controlIntent(context, action, snapshot), PendingIntent.FLAG_IMMUTABLE
            )

        private fun controlIntent(context: Context, action: SessionControl, snapshot: SessionSnapshot): Intent {
            // Android's PendingIntent identity includes the action and data URI. Each notification
            // control must keep its original presentation and phase even after a new one is posted.
            val identity = Uri.Builder()
                .scheme("anki-background")
                .authority("session")
                .appendPath(snapshot.presentationId ?: "result")
                .appendPath(checkNotNull(snapshot.controlId))
                .build()
            return Intent(context, SessionService::class.java)
                .setAction(action.intentAction)
                .setData(identity)
        }
    }
}
