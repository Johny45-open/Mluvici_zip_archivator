package com.example.mluvici_zip_archivator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeProvider : AccessibilityServiceProvider {
    var enabled = true
    var count = 1
    override fun isEnabled(): Boolean = enabled
    override fun getSpokenServiceCount(): Int = count
}

class AccessibilityDetectorTest {
    @Test fun spokenServiceDetected() {
        val detector = AccessibilityDetector(FakeProvider())
        assertTrue(detector.hasSpokenService())
    }

    @Test fun noSpokenService() {
        val detector = AccessibilityDetector(FakeProvider().apply { count = 0 })
        assertFalse(detector.hasSpokenService())
    }

    @Test fun accessibilityDisabledMeansNoService() {
        val detector = AccessibilityDetector(FakeProvider().apply { enabled = false; count = 3 })
        assertFalse(detector.hasSpokenService())
    }

    @Test fun refreshNotifiesListeners() {
        val provider = FakeProvider()
        val detector = AccessibilityDetector(provider)
        var notified = false
        detector.addStateListener { notified = true }
        detector.refresh()
        assertTrue(notified)
        assertTrue(detector.refresh())
    }

    @Test fun startAndStopWithoutContextIsSafe() {
        val detector = AccessibilityDetector(FakeProvider())
        detector.start()
        detector.stop()
    }

    @Test fun refreshNotifiesListenerWithCurrentState() {
        val provider = FakeProvider().apply { count = 0 }
        val detector = AccessibilityDetector(provider)
        var lastState: Boolean? = null
        detector.addStateListener { lastState = it }
        detector.refresh()
        assertEquals(false, lastState)

        provider.count = 2
        detector.refresh()
        assertEquals(true, lastState)
    }

    @Test fun removeStateListenerStopsNotifications() {
        val provider = FakeProvider()
        val detector = AccessibilityDetector(provider)
        var notified = false
        val listener: (Boolean) -> Unit = { notified = true }
        detector.addStateListener(listener)
        detector.removeStateListener(listener)
        detector.refresh()
        assertFalse(notified)
    }
}
