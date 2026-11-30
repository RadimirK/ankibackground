package com.ankibackground.audio

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

interface AudioPlayer {
    fun play(files: List<File>, onEnded: () -> Unit, onError: (String) -> Unit)
    fun stop()
    fun release()
    val isPlaying: Boolean
}

class ExoAudioPlayer(
    context: Context,
    private val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext).build()
) : AudioPlayer {
    init {
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            false
        )
        player.setHandleAudioBecomingNoisy(false)
        player.setWakeMode(C.WAKE_MODE_LOCAL)
    }
    private var onEnded: (() -> Unit)? = null
    private var onError: ((String) -> Unit)? = null
    private var generation = 0

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    val callback = onEnded
                    onEnded = null
                    onError = null
                    callback?.invoke()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val callback = onError
                onEnded = null
                onError = null
                callback?.invoke(error.message ?: "Audio playback failed")
            }
        })
    }

    override fun play(files: List<File>, onEnded: () -> Unit, onError: (String) -> Unit) {
        generation++
        if (files.isEmpty()) {
            onError("No audio file for this side")
            return
        }
        this.onEnded = onEnded
        this.onError = onError
        player.setMediaItems(files.map { MediaItem.fromUri(it.toURI().toString()) })
        player.prepare()
        player.playWhenReady = true
    }

    override fun stop() {
        generation++
        onEnded = null
        onError = null
        player.stop()
        player.clearMediaItems()
    }

    override fun release() {
        stop()
        player.release()
    }

    override val isPlaying: Boolean
        get() = player.isPlaying
}
