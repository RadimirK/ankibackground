package com.ankibackground.accessibility

import com.ankibackground.data.VolumeKeyGesture

/** Recognizes one gesture per captured press and keeps each down/up pair together. */
class VolumeKeyGate(
    private val holdTimeoutMs: Long,
    private val minIntervalMs: Long = 150L
) {
    sealed interface Result {
        data object Pass : Result
        data object Consumed : Result
        data object Tracking : Result
        data class Command(val gesture: VolumeKeyGesture) : Result
    }

    private sealed interface Press {
        val downTime: Long
        data class PassedThrough(override val downTime: Long) : Press
        data class Captured(override val downTime: Long, var handled: Boolean = false) : Press
    }

    private val presses = mutableMapOf<Int, Press>()
    private var lastCommandAt: Long? = null

    fun onKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        downTime: Long,
        eventTime: Long,
        sessionActive: Boolean,
        canceled: Boolean = false
    ): Result {
        if (keyCode != KEY_VOLUME_UP && keyCode != KEY_VOLUME_DOWN) return Result.Pass
        if (!sessionActive) lastCommandAt = null
        val press = presses[keyCode]?.takeIf { it.downTime == downTime }
        return when (action) {
            ACTION_DOWN -> when {
                press is Press.Captured -> Result.Consumed
                press is Press.PassedThrough || repeatCount > 0 -> Result.Pass
                sessionActive -> {
                    presses[keyCode] = Press.Captured(downTime)
                    Result.Tracking
                }
                else -> {
                    presses[keyCode] = Press.PassedThrough(downTime)
                    Result.Pass
                }
            }
            ACTION_UP -> {
                if (press == null) return Result.Pass
                presses.remove(keyCode)
                when {
                    press !is Press.Captured -> Result.Pass
                    canceled || press.handled || !sessionActive -> Result.Consumed
                    else -> command(keyCode, eventTime, held = eventTime - downTime >= holdTimeoutMs)
                }
            }
            else -> if (press is Press.Captured) Result.Consumed else Result.Pass
        }
    }

    fun onHold(keyCode: Int, downTime: Long, eventTime: Long, sessionActive: Boolean): Result {
        val press = presses[keyCode] as? Press.Captured ?: return Result.Pass
        if (press.downTime != downTime || press.handled || eventTime - downTime < holdTimeoutMs) {
            return Result.Consumed
        }
        press.handled = true
        return if (sessionActive) command(keyCode, eventTime, held = true) else Result.Consumed
    }

    private fun command(keyCode: Int, eventTime: Long, held: Boolean): Result {
        val lastCommand = lastCommandAt
        if (lastCommand != null && eventTime - lastCommand < minIntervalMs) return Result.Consumed
        lastCommandAt = eventTime
        val gesture = when (keyCode) {
            KEY_VOLUME_UP -> if (held) VolumeKeyGesture.UP_HOLD else VolumeKeyGesture.UP_PRESS
            else -> if (held) VolumeKeyGesture.DOWN_HOLD else VolumeKeyGesture.DOWN_PRESS
        }
        return Result.Command(gesture)
    }

    fun cancelPending() {
        presses.values.forEach { if (it is Press.Captured) it.handled = true }
        lastCommandAt = null
    }

    companion object {
        const val KEY_VOLUME_UP = 24
        const val KEY_VOLUME_DOWN = 25
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
    }
}
