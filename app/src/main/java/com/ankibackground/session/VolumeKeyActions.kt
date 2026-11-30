package com.ankibackground.session

import com.ankibackground.data.VolumeKeyAction
import com.ankibackground.data.VolumeKeyBindings
import com.ankibackground.data.VolumeKeyGesture

internal fun VolumeKeyAction.forPhase(phase: Phase, fourRatingsEnabled: Boolean): VolumeKeyAction {
    val playing = phase == Phase.QUESTION || phase == Phase.ANSWER
    return when (this) {
        VolumeKeyAction.ADVANCE -> when (phase) {
            Phase.PAUSED -> VolumeKeyAction.RESUME
            Phase.QUESTION -> VolumeKeyAction.REVEAL
            Phase.ANSWER -> VolumeKeyAction.GOOD
            else -> VolumeKeyAction.NONE
        }
        VolumeKeyAction.REVEAL -> if (phase == Phase.QUESTION) this else VolumeKeyAction.NONE
        VolumeKeyAction.GOOD, VolumeKeyAction.AGAIN ->
            if (phase == Phase.ANSWER) this else VolumeKeyAction.NONE
        VolumeKeyAction.HARD, VolumeKeyAction.EASY ->
            if (phase == Phase.ANSWER && fourRatingsEnabled) this else VolumeKeyAction.NONE
        VolumeKeyAction.PAUSE, VolumeKeyAction.REPLAY ->
            if (playing) this else VolumeKeyAction.NONE
        VolumeKeyAction.RESUME -> if (phase == Phase.PAUSED) this else VolumeKeyAction.NONE
        VolumeKeyAction.NONE -> this
    }
}

internal fun VolumeKeyBindings.hintsFor(phase: Phase, fourRatingsEnabled: Boolean): List<String> =
    VolumeKeyGesture.entries.mapNotNull { gesture ->
        val action = this[gesture].forPhase(phase, fourRatingsEnabled)
        if (action == VolumeKeyAction.NONE) null else "${gesture.label} · ${action.label}"
    }
