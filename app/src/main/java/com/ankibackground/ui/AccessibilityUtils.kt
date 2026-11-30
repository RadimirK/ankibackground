package com.ankibackground.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import com.ankibackground.accessibility.VolumeKeyAccessibilityService

fun isVolumeKeyServiceEnabled(context: Context): Boolean {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    val expected = VolumeKeyAccessibilityService::class.java.name
    return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo
            serviceInfo?.name == expected && serviceInfo.packageName == context.packageName
        }
}
