package com.ankibackground.accessibility

import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeKeyGateTest {
    @Test
    fun passesKeysThroughWhenNoSessionIsActive() {
        val gate = VolumeKeyGate()
        assertEquals(
            VolumeKeyGate.Result.PASS,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_DOWN, 0, 1000, false)
        )
    }

    @Test
    fun onePressProducesExactlyOneCommand() {
        val gate = VolumeKeyGate()
        assertEquals(
            VolumeKeyGate.Result.VOLUME_UP,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_DOWN, 0, 1000, true)
        )
        assertEquals(
            VolumeKeyGate.Result.CONSUMED,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_DOWN, 1, 1050, true)
        )
        assertEquals(
            VolumeKeyGate.Result.CONSUMED,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_UP, 0, 1100, true)
        )
        assertEquals(
            VolumeKeyGate.Result.VOLUME_UP,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_DOWN, 0, 1300, true)
        )
    }

    @Test
    fun heldKeyAndDuplicateDownDoNotRepeatCommand() {
        val gate = VolumeKeyGate()
        assertEquals(
            VolumeKeyGate.Result.VOLUME_DOWN,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_DOWN, VolumeKeyGate.ACTION_DOWN, 0, 1000, true)
        )
        repeat(10) { repeat ->
            assertEquals(
                VolumeKeyGate.Result.CONSUMED,
                gate.onKeyEvent(
                    VolumeKeyGate.KEY_VOLUME_DOWN,
                    VolumeKeyGate.ACTION_DOWN,
                    repeat + 1,
                    1000 + repeat * 50L,
                    true
                )
            )
        }
    }

    @Test
    fun twoKeysCanBeUsedOneAfterAnother() {
        val gate = VolumeKeyGate()
        assertEquals(
            VolumeKeyGate.Result.VOLUME_UP,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_DOWN, 0, 1000, true)
        )
        gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_UP, 0, 1020, true)
        assertEquals(
            VolumeKeyGate.Result.VOLUME_DOWN,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_DOWN, VolumeKeyGate.ACTION_DOWN, 0, 1200, true)
        )
    }

    @Test
    fun tooFastSecondPressIsIgnoredAndReleaseIsConsumed() {
        val gate = VolumeKeyGate()
        assertEquals(
            VolumeKeyGate.Result.VOLUME_UP,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_DOWN, 0, 1000, true)
        )
        gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_UP, 0, 1020, true)
        assertEquals(
            VolumeKeyGate.Result.CONSUMED,
            gate.onKeyEvent(VolumeKeyGate.KEY_VOLUME_UP, VolumeKeyGate.ACTION_DOWN, 0, 1050, true)
        )
    }
}
