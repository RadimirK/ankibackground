package com.ankibackground.session

import io.github.openspacedrepetition.Rating

internal enum class SessionControl(val label: String, val rating: Rating? = null) {
    REVEAL("Reveal"),
    GOOD("Good", Rating.GOOD),
    AGAIN("Again", Rating.AGAIN),
    PAUSE("Pause"),
    RESUME("Resume"),
    FINISH("Finish"),
    UNDO("Undo last grade");

    val intentAction: String get() = "com.ankibackground.action.$name"

    companion object {
        fun fromIntentAction(action: String): SessionControl? =
            entries.firstOrNull { it.intentAction == action }
    }
}
