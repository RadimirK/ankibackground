package com.ankibackground.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import com.ankibackground.App
import com.ankibackground.session.SessionSnapshot

/**
 * Optional adapter for physical volume keys. It filters key events only while a session is active
 * and never requests window content. When no session is running, events are passed to the system.
 */
class VolumeKeyAccessibilityService : AccessibilityService() {
    private data class PendingHold(val downTime: Long, val target: SessionSnapshot, val callback: Runnable)

    private val holdTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
    private val gate = VolumeKeyGate(holdTimeoutMs)
    private val handler = Handler(Looper.getMainLooper())
    private val pendingHolds = mutableMapOf<Int, PendingHold>()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        gate.cancelPending()
        pendingHolds.values.forEach { handler.removeCallbacks(it.callback) }
        pendingHolds.clear()
    }

    override fun onDestroy() {
        onInterrupt()
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val engine = (application as? App)?.graph?.engine ?: return false
        val keyCode = event.keyCode
        val downTime = event.downTime
        val target = engine.hardwareKeyTarget()
        val result = gate.onKeyEvent(
            keyCode = keyCode,
            action = event.action,
            repeatCount = event.repeatCount,
            downTime = downTime,
            eventTime = event.eventTime,
            sessionActive = target != null,
            canceled = event.isCanceled
        )
        val pending = pendingHolds[keyCode]
        val released = event.action == KeyEvent.ACTION_UP && pending?.downTime == downTime
        val replaced = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            pending?.downTime != downTime
        if (pending != null && (released || replaced)) {
            pendingHolds.remove(keyCode)
            handler.removeCallbacks(pending.callback)
        }
        when (result) {
            VolumeKeyGate.Result.Tracking -> {
                checkNotNull(target)
                val callback = Runnable {
                    val held = gate.onHold(
                        keyCode, downTime, SystemClock.uptimeMillis(), engine.acceptsHardwareKeys()
                    )
                    if (held is VolumeKeyGate.Result.Command) engine.onHardwareKey(held.gesture, target)
                }
                pendingHolds[keyCode] = PendingHold(downTime, target, callback)
                handler.postAtTime(callback, downTime + holdTimeoutMs)
            }
            is VolumeKeyGate.Result.Command -> if (released && pending != null) {
                engine.onHardwareKey(result.gesture, pending.target)
            }
            VolumeKeyGate.Result.Consumed, VolumeKeyGate.Result.Pass -> Unit
        }
        return result != VolumeKeyGate.Result.Pass
    }
}
