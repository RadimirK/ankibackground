package com.ankibackground.data

enum class VolumeKeyGesture(val label: String) {
    UP_PRESS("Press volume up"),
    DOWN_PRESS("Press volume down"),
    UP_HOLD("Hold volume up"),
    DOWN_HOLD("Hold volume down")
}

enum class VolumeKeyAction(val label: String) {
    ADVANCE("Advance (resume, reveal, Good)"),
    REVEAL("Reveal answer"),
    GOOD("Good"),
    AGAIN("Again"),
    HARD("Hard"),
    EASY("Easy"),
    REPLAY("Replay audio"),
    PAUSE("Pause"),
    RESUME("Resume"),
    NONE("No action")
}

@kotlinx.serialization.Serializable
data class VolumeKeyBindings(
    val upPress: VolumeKeyAction = VolumeKeyAction.ADVANCE,
    val downPress: VolumeKeyAction = VolumeKeyAction.AGAIN,
    val upHold: VolumeKeyAction = VolumeKeyAction.REPLAY,
    val downHold: VolumeKeyAction = VolumeKeyAction.REPLAY
) {
    operator fun get(gesture: VolumeKeyGesture): VolumeKeyAction = when (gesture) {
        VolumeKeyGesture.UP_PRESS -> upPress
        VolumeKeyGesture.DOWN_PRESS -> downPress
        VolumeKeyGesture.UP_HOLD -> upHold
        VolumeKeyGesture.DOWN_HOLD -> downHold
    }
}
