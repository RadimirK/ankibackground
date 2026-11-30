package com.ankibackground.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionNotificationTest {
    @Test
    fun redisplayingTheSameActionDoesNotRewriteItsOldPendingIntent() {
        val context = RuntimeEnvironment.getApplication()
        val firstAnswer = SessionSnapshot(phase = Phase.ANSWER, presentationId = "first", controlId = "first-answer")
        val secondAnswer = firstAnswer.copy(presentationId = "second", controlId = "second-answer")
        val resumedAnswer = firstAnswer.copy(controlId = "resumed-answer")
        val old = SessionService.actionIntent(context, SessionControl.GOOD, firstAnswer)
        val new = SessionService.actionIntent(context, SessionControl.GOOD, secondAnswer)
        val resumed = SessionService.actionIntent(context, SessionControl.GOOD, resumedAnswer)

        assertNotEquals(old, new)
        assertNotEquals(old, resumed)
        assertTrue(old.isImmutable)
        assertEquals(listOf("first", "first-answer"), shadowOf(old).savedIntent.data?.pathSegments)
        assertEquals(listOf("second", "second-answer"), shadowOf(new).savedIntent.data?.pathSegments)
        assertEquals(listOf("first", "resumed-answer"), shadowOf(resumed).savedIntent.data?.pathSegments)
    }
}
