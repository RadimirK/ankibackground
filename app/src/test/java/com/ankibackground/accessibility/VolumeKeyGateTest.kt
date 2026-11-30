package com.ankibackground.accessibility

import com.ankibackground.accessibility.VolumeKeyGate.Companion.ACTION_DOWN
import com.ankibackground.accessibility.VolumeKeyGate.Companion.ACTION_UP
import com.ankibackground.accessibility.VolumeKeyGate.Companion.KEY_VOLUME_DOWN
import com.ankibackground.accessibility.VolumeKeyGate.Companion.KEY_VOLUME_UP
import com.ankibackground.accessibility.VolumeKeyGate.Result
import com.ankibackground.data.VolumeKeyGesture
import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeKeyGateTest {
    private val gate = VolumeKeyGate(holdTimeoutMs = 500)

    @Test
    fun pressStartedOutsideSessionPassesThroughEvenIfSessionStartsBeforeRelease() {
        assertEquals(Result.Pass, down(KEY_VOLUME_UP, 1000, active = false))
        assertEquals(Result.Pass, repeat(KEY_VOLUME_UP, 1000, 1300))
        assertEquals(Result.Pass, up(KEY_VOLUME_UP, 1000, 1500))
    }

    @Test
    fun shortPressDispatchesOnlyOnRelease() {
        assertEquals(Result.Tracking, down(KEY_VOLUME_UP, 1000))
        assertEquals(Result.Consumed, down(KEY_VOLUME_UP, 1000))
        assertEquals(Result.Consumed, repeat(KEY_VOLUME_UP, 1000, 1100))
        assertEquals(Result.Consumed, gate.onHold(KEY_VOLUME_UP, 1000, 1499, true))
        assertEquals(Result.Command(VolumeKeyGesture.UP_PRESS), up(KEY_VOLUME_UP, 1000, 1499))
        assertEquals(Result.Pass, gate.onHold(KEY_VOLUME_UP, 1000, 1500, true))

        assertEquals(Result.Tracking, down(KEY_VOLUME_DOWN, 1700))
        assertEquals(Result.Command(VolumeKeyGesture.DOWN_PRESS), up(KEY_VOLUME_DOWN, 1700, 1750))
    }

    @Test
    fun holdDispatchesOnceEvenWithRepeatsAndRelease() {
        assertEquals(Result.Tracking, down(KEY_VOLUME_DOWN, 1000))
        assertEquals(Result.Command(VolumeKeyGesture.DOWN_HOLD), gate.onHold(KEY_VOLUME_DOWN, 1000, 1500, true))
        assertEquals(Result.Consumed, repeat(KEY_VOLUME_DOWN, 1000, 1550))
        assertEquals(Result.Consumed, gate.onHold(KEY_VOLUME_DOWN, 1000, 1600, true))
        assertEquals(Result.Consumed, up(KEY_VOLUME_DOWN, 1000, 1750))
    }

    @Test
    fun releaseAfterTimeoutDispatchesHoldIfTimerHasNotRunYet() {
        assertEquals(Result.Tracking, down(KEY_VOLUME_UP, 1000))
        assertEquals(Result.Command(VolumeKeyGesture.UP_HOLD), up(KEY_VOLUME_UP, 1000, 1500))
        assertEquals(Result.Pass, gate.onHold(KEY_VOLUME_UP, 1000, 1500, true))
    }

    @Test
    fun fastSecondGestureIsConsumedWithoutDispatch() {
        assertEquals(Result.Tracking, down(KEY_VOLUME_UP, 1000))
        assertEquals(Result.Command(VolumeKeyGesture.UP_PRESS), up(KEY_VOLUME_UP, 1000, 1020))
        assertEquals(Result.Tracking, down(KEY_VOLUME_DOWN, 1050))
        assertEquals(Result.Consumed, up(KEY_VOLUME_DOWN, 1050, 1100))
    }

    @Test
    fun canceledAndInactivePressesDispatchNothingAndKeepTheirReleaseConsumed() {
        assertEquals(Result.Tracking, down(KEY_VOLUME_UP, 1000))
        assertEquals(Result.Consumed, up(KEY_VOLUME_UP, 1000, 1400, canceled = true))
        assertEquals(Result.Tracking, down(KEY_VOLUME_DOWN, 1500))
        assertEquals(Result.Consumed, gate.onHold(KEY_VOLUME_DOWN, 1500, 2000, false))
        assertEquals(Result.Consumed, up(KEY_VOLUME_DOWN, 1500, 2200, active = false))
        assertEquals(Result.Pass, down(KEY_VOLUME_DOWN, 2500, active = false))
    }

    @Test
    fun lateReleaseAndHoldTimerCannotConsumeANewPress() {
        assertEquals(Result.Tracking, down(KEY_VOLUME_UP, 1000))
        assertEquals(Result.Tracking, down(KEY_VOLUME_UP, 1100))
        assertEquals(Result.Pass, up(KEY_VOLUME_UP, 1000, 1200))
        assertEquals(Result.Consumed, gate.onHold(KEY_VOLUME_UP, 1000, 1500, true))
        assertEquals(Result.Command(VolumeKeyGesture.UP_PRESS), up(KEY_VOLUME_UP, 1100, 1550))
    }

    @Test
    fun interruptedGestureDoesNotDispatchAfterTheServiceResumes() {
        assertEquals(Result.Tracking, down(KEY_VOLUME_UP, 1000))
        gate.cancelPending()
        assertEquals(Result.Consumed, gate.onHold(KEY_VOLUME_UP, 1000, 1500, true))
        assertEquals(Result.Consumed, up(KEY_VOLUME_UP, 1000, 1700))
        assertEquals(Result.Tracking, down(KEY_VOLUME_DOWN, 1800))
        assertEquals(Result.Command(VolumeKeyGesture.DOWN_PRESS), up(KEY_VOLUME_DOWN, 1800, 1900))
    }

    private fun down(keyCode: Int, at: Long, active: Boolean = true): Result =
        gate.onKeyEvent(keyCode, ACTION_DOWN, 0, at, at, active)

    private fun repeat(keyCode: Int, downAt: Long, at: Long): Result =
        gate.onKeyEvent(keyCode, ACTION_DOWN, 1, downAt, at, true)

    private fun up(
        keyCode: Int,
        downAt: Long,
        at: Long,
        active: Boolean = true,
        canceled: Boolean = false
    ): Result = gate.onKeyEvent(keyCode, ACTION_UP, 0, downAt, at, active, canceled)
}
