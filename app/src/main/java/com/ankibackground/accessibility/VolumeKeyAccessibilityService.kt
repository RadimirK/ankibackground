package com.ankibackground.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.ankibackground.App

/**
 * Optional adapter for physical volume keys. It filters key events only while a session is active
 * and never requests window content. When no session is running, events are passed to the system.
 */
class VolumeKeyAccessibilityService : AccessibilityService() {
    private val gate = VolumeKeyGate()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val engine = (application as? App)?.graph?.engine ?: return false
        return when (
            gate.onKeyEvent(
                keyCode = event.keyCode,
                action = event.action,
                repeatCount = event.repeatCount,
                eventTime = event.eventTime,
                sessionActive = engine.acceptsHardwareKeys()
            )
        ) {
            VolumeKeyGate.Result.PASS -> false
            VolumeKeyGate.Result.CONSUMED -> true
            VolumeKeyGate.Result.VOLUME_UP -> {
                engine.onHardwareKey(volumeUp = true)
                true
            }
            VolumeKeyGate.Result.VOLUME_DOWN -> {
                engine.onHardwareKey(volumeUp = false)
                true
            }
        }
    }
}
