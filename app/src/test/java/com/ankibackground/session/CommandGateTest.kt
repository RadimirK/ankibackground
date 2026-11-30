package com.ankibackground.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandGateTest {
    private fun snapshot(
        phase: Phase,
        presentationId: String?,
        active: Boolean = true
    ) = SessionSnapshot(
        phase = phase,
        active = active,
        presentationId = presentationId
    )

    @Test
    fun aCommandCanOnlyBeAppliedToItsOwnPresentation() {
        val question = snapshot(Phase.QUESTION, "p1")
        assertTrue(CommandGate.acceptsReveal("p1", question))
        assertFalse(CommandGate.acceptsReveal("p0", question))

        val answer = snapshot(Phase.ANSWER, "p1")
        assertTrue(CommandGate.acceptsGrade("p1", answer))
        assertFalse(CommandGate.acceptsGrade("p0", answer))
        assertFalse(CommandGate.acceptsGrade(null, answer))
        assertFalse(CommandGate.acceptsReveal("p1", answer))
    }

    @Test
    fun retryingAnOldGradeAfterTheSessionAdvancedCreatesNoSecondReview() {
        var current = snapshot(Phase.ANSWER, "p1")
        val reviews = mutableListOf<String>()

        // The notification was built for p1, so both deliveries carry p1.
        repeat(2) {
            if (CommandGate.acceptsGrade("p1", current)) {
                reviews += "p1"
                current = snapshot(Phase.QUESTION, "p2")
            }
        }

        assertEquals(1, reviews.size)
        assertFalse(CommandGate.acceptsGrade("p1", current.copy(phase = Phase.ANSWER)))
        assertTrue(CommandGate.acceptsGrade("p2", current.copy(phase = Phase.ANSWER)))
    }

    @Test
    fun noCommandsRunAfterTheSessionStops() {
        val stopped = snapshot(Phase.FINISHED, null, active = false)
        assertFalse(CommandGate.acceptsGrade("p1", stopped))
        assertFalse(CommandGate.acceptsReveal("p1", stopped))
    }
}
