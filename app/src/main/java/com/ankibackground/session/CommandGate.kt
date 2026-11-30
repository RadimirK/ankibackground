package com.ankibackground.session

/**
 * Pure admission checks for commands that carry the presentation id they were created for.
 *
 * A command is accepted only while the session is on the expected side and the id still matches
 * the currently presented card. Once a grade advances the session, every retry of the previous
 * command (notification tap, delayed PendingIntent, duplicate headset event) is rejected here and
 * cannot create a second review. Kept Android-free so the rule is unit tested.
 */
internal object CommandGate {
    fun acceptsReveal(presentationId: String?, snapshot: SessionSnapshot): Boolean =
        snapshot.active &&
            snapshot.phase == Phase.QUESTION &&
            snapshot.presentationId != null &&
            presentationId == snapshot.presentationId

    fun acceptsGrade(presentationId: String?, snapshot: SessionSnapshot): Boolean =
        snapshot.active &&
            snapshot.phase == Phase.ANSWER &&
            snapshot.presentationId != null &&
            presentationId == snapshot.presentationId
}
