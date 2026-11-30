package com.ankibackground.session

/** A control ID identifies a particular presentation and phase, including pause/resume cycles. */
internal object CommandGate {
    fun acceptsControl(controlId: String?, snapshot: SessionSnapshot): Boolean =
        controlId != null && controlId == snapshot.controlId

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
