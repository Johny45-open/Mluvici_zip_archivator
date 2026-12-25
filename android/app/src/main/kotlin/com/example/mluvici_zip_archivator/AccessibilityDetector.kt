package com.example.mluvici_zip_archivator

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import java.util.concurrent.CopyOnWriteArrayList

interface AccessibilityServiceProvider {
    fun isEnabled(): Boolean
    fun getSpokenServiceCount(): Int
}

class AndroidAccessibilityServiceProvider(private val context: Context) : AccessibilityServiceProvider {
    private val am: AccessibilityManager =
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager

    override fun isEnabled(): Boolean = am.isEnabled

    override fun getSpokenServiceCount(): Int =
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).size
}

class AccessibilityDetector internal constructor(
    private val provider: AccessibilityServiceProvider,
    private val context: Context? = null,
) {
    internal constructor(context: Context) : this(AndroidAccessibilityServiceProvider(context), context)

    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private var started = false
    private var stateListener: AccessibilityManager.AccessibilityStateChangeListener? = null

    fun hasSpokenService(): Boolean {
        if (!provider.isEnabled()) return false
        val am = context?.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (am != null && !am.isEnabled) return false
        return provider.getSpokenServiceCount() > 0
    }

    fun refresh(): Boolean {
        val state = hasSpokenService()
        postState(state)
        return state
    }

    fun addStateListener(listener: (Boolean) -> Unit) { listeners.add(listener) }

    fun removeStateListener(listener: (Boolean) -> Unit) { listeners.remove(listener) }

    fun start() {
        if (started) return
        val am = context?.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return
        stateListener = object : AccessibilityManager.AccessibilityStateChangeListener {
            override fun onAccessibilityStateChanged(enabled: Boolean) {
                postState(hasSpokenService())
            }
        }
        am.addAccessibilityStateChangeListener(stateListener!!)
        started = true
    }

    fun stop() {
        if (!started) return
        val am = context?.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        stateListener?.let { am?.removeAccessibilityStateChangeListener(it) }
        stateListener = null
        started = false
    }

    private fun postState(active: Boolean) {
        for (listener in listeners.toList()) {
            try { listener(active) } catch (_: Exception) {}
        }
    }
}
