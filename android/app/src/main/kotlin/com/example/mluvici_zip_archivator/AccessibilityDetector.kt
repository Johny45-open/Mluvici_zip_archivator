package com.example.mluvici_zip_archivator

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager

class AccessibilityDetector(private val context: Context) {
    private val am: AccessibilityManager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager

    fun hasSpokenService(): Boolean {
        val services = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN)
        return services.isNotEmpty()
    }

    fun refresh() = hasSpokenService()
}
