package com.ankibackground.accessibility

/**
 * Pure key state machine for physical volume keys. One ACTION_DOWN/ACTION_UP pair yields exactly
 * one command; auto-repeat and duplicate downs are swallowed. Kept Android-free for unit tests.
 */
class VolumeKeyGate(private val minIntervalMs: Long = 150L) {
    enum class Result { PASS, CONSUMED, VOLUME_UP, VOLUME_DOWN }

    private var upDown = false
    private var downDown = false
    private var lastCommandAt = 0L

    fun onKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        eventTime: Long,
        sessionActive: Boolean
    ): Result {
        if (keyCode != KEY_VOLUME_UP && keyCode != KEY_VOLUME_DOWN) return Result.PASS
        if (!sessionActive) {
            reset()
            return Result.PASS
        }
        val isUp = keyCode == KEY_VOLUME_UP
        return when (action) {
            ACTION_DOWN -> {
                if (repeatCount > 0) return Result.CONSUMED
                val alreadyDown = if (isUp) upDown else downDown
                if (alreadyDown) return Result.CONSUMED
                if (eventTime - lastCommandAt < minIntervalMs) return Result.CONSUMED
                lastCommandAt = eventTime
                if (isUp) upDown = true else downDown = true
                if (isUp) Result.VOLUME_UP else Result.VOLUME_DOWN
            }
            ACTION_UP -> {
                if (isUp) upDown = false else downDown = false
                Result.CONSUMED
            }
            else -> Result.CONSUMED
        }
    }

    fun reset() {
        upDown = false
        downDown = false
        lastCommandAt = 0L
    }

    companion object {
        const val KEY_VOLUME_UP = 24
        const val KEY_VOLUME_DOWN = 25
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
    }
}
