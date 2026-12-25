package com.example.mluvici_zip_archivator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

private const val INIT_SUCCESS = 0
private const val INIT_ERROR = -1
private const val SPEAK_SUCCESS = 0
private const val SPEAK_ERROR = -1
private const val LANG_AVAILABLE = 1
private const val LANG_NOT_SUPPORTED = -2

class FakeTtsEngine : TtsEngine {
    var initResult = INIT_SUCCESS
    var availableResult = LANG_AVAILABLE
    var setLanguageResult = SPEAK_SUCCESS
    val speakResults = java.util.ArrayDeque<Int>()
    val spokenTexts = mutableListOf<String>()
    var stopCalled = false
    var shutdownCalled = false
    var managerListener: UtteranceListener? = null
    var listener: UtteranceListener? = null
    var initCalls = 0
    var deferInit = false
    var deferredInit: ((Int) -> Unit)? = null
    var lastLocale: Locale? = null
    var lastUtteranceId: String? = null

    fun queueSpeak(result: Int) { speakResults.addLast(result) }

    fun simulateStart(id: String?) = managerListener?.onStart(id)
    fun simulateDone(id: String?) = managerListener?.onDone(id)
    fun simulateError(id: String?) = managerListener?.onError(id)
    fun completeInit() { deferredInit?.let { it(initResult); deferredInit = null } }

    override fun initialize(onInit: (Int) -> Unit, utteranceListener: UtteranceListener) {
        initCalls++
        managerListener = utteranceListener
        if (deferInit) deferredInit = onInit else onInit(initResult)
    }

    override fun speak(text: String, utteranceId: String?): Int {
        spokenTexts.add(text)
        lastUtteranceId = utteranceId
        listener?.onStart(utteranceId)
        return speakResults.pollFirst() ?: SPEAK_SUCCESS
    }

    override fun stop(): Int { stopCalled = true; return SPEAK_SUCCESS }
    override fun shutdown() { shutdownCalled = true }
    override fun isLanguageAvailable(locale: Locale): Int { lastLocale = locale; return availableResult }
    override fun setLanguage(locale: Locale): Int { lastLocale = locale; return setLanguageResult }
    override fun setOnUtteranceProgressListener(l: UtteranceListener?) { listener = l }
}

class TtsManagerTest {
    private lateinit var engine: FakeTtsEngine
    private lateinit var tm: TtsManager

    @Before fun setUp() {
        engine = FakeTtsEngine()
        tm = TtsManager(engine)
    }

    @Test fun initializationReady() {
        var result: TtsManager.Status? = null
        tm.initialize { result = it }
        assertEquals(TtsManager.Status.READY, result)
        assertEquals(TtsManager.Status.READY, tm.currentStatus())
        assertEquals(1, engine.initCalls)
    }

    @Test fun initializationCzechUnavailable() {
        engine.availableResult = LANG_NOT_SUPPORTED
        tm.initialize { }
        assertEquals(TtsManager.Status.CZECH_UNAVAILABLE, tm.currentStatus())
    }

    @Test fun initializationEngineError() {
        engine.initResult = INIT_ERROR
        var result: TtsManager.Status? = null
        tm.initialize { result = it }
        assertEquals(TtsManager.Status.ERROR, result)
    }

    @Test fun repeatedInitializeCallsEngineOnce() {
        engine.deferInit = true
        var r1: TtsManager.Status? = null
        var r2: TtsManager.Status? = null
        tm.initialize { r1 = it }
        tm.initialize { r2 = it }
        assertEquals(1, engine.initCalls)
        engine.completeInit()
        assertEquals(TtsManager.Status.READY, r1)
        assertEquals(TtsManager.Status.READY, r2)
    }

    @Test fun speakRejectedBeforeInit() {
        assertFalse(tm.speak("text"))
    }

    @Test fun speakRejectedDuringInitialization() {
        engine.deferInit = true
        tm.initialize { }
        assertFalse(tm.speak("text"))
        engine.completeInit()
        assertTrue(tm.speak("text"))
    }

    @Test fun speakAccepted() {
        tm.initialize { }
        assertTrue(tm.speak("Ahoj"))
        assertEquals(listOf("Ahoj"), engine.spokenTexts)
    }

    @Test fun speakRejectedWithoutCzech() {
        engine.availableResult = LANG_NOT_SUPPORTED
        tm.initialize { }
        assertFalse(tm.speak("text"))
        assertTrue(engine.spokenTexts.isEmpty())
    }

    @Test fun speakEngineErrorReturnsFalse() {
        tm.initialize { }
        engine.queueSpeak(SPEAK_ERROR)
        assertFalse(tm.speak("text"))
    }

    @Test fun speakEngineErrorNotifiesAndContinuesQueue() {
        tm.initialize { }
        val statuses = mutableListOf<TtsManager.Status>()
        tm.addStatusListener { statuses.add(it) }
        engine.queueSpeak(SPEAK_ERROR)
        tm.speak("prvni")
        tm.speak("druhy")
        assertTrue(statuses.contains(TtsManager.Status.ERROR))
        assertEquals(listOf("prvni", "druhy"), engine.spokenTexts)
    }

    @Test fun queueOrderAndPriority() {
        tm.initialize { }
        val ids = mutableListOf<String?>()
        engine.listener = object : UtteranceListener {
            override fun onStart(i: String?) { ids.add(i) }
            override fun onDone(i: String?) {}
            override fun onError(i: String?) {}
        }
        tm.speak("a")
        tm.speak("b")
        tm.speak("c", priority = 1)
        engine.simulateDone(engine.lastUtteranceId)
        engine.simulateDone(engine.lastUtteranceId)
        assertEquals(listOf("a", "c", "b"), engine.spokenTexts)
    }

    @Test fun stopClearsQueueAndEngine() {
        tm.initialize { }
        engine.listener = object : UtteranceListener {
            override fun onStart(i: String?) {}
            override fun onDone(i: String?) {}
            override fun onError(i: String?) {}
        }
        tm.speak("a")
        tm.speak("b")
        tm.stop()
        assertTrue(engine.stopCalled)
        assertTrue(tm.speak("c"))
        engine.simulateDone(engine.lastUtteranceId)
        assertEquals(listOf("a", "c"), engine.spokenTexts)
    }

    @Test fun uniqueUtteranceIds() {
        tm.initialize { }
        val ids = mutableListOf<String?>()
        engine.listener = object : UtteranceListener {
            override fun onStart(i: String?) { ids.add(i) }
            override fun onDone(i: String?) {}
            override fun onError(i: String?) {}
        }
        tm.speak("a")
        tm.speak("b")
        val idA = ids.last()
        engine.simulateDone(idA)
        assertEquals(2, ids.size)
        assertNotEquals(ids[0], ids[1])
    }

    @Test fun modesRespected() {
        tm.initialize { }
        assertTrue(tm.speak("auto bez ctecky"))
        tm.setMode("preferScreenReader")
        assertFalse(tm.speak("vypnuto"))
        tm.setMode("auto")
        assertTrue(tm.speak("auto znova"))

        tm.setScreenReaderActive(true)
        assertFalse(tm.speak("auto s cteckou"))
        assertTrue(engine.stopCalled)
        engine.stopCalled = false

        tm.setMode("appTts")
        assertFalse(tm.speak("appTts s cteckou"))

        tm.setScreenReaderActive(false)
        assertTrue(tm.speak("appTts bez ctecky"))
    }

    @Test fun setLanguage() {
        tm.initialize { }
        assertEquals(TtsManager.Status.READY, tm.setLanguage("cs-CZ"))
        assertEquals(Locale("cs", "CZ"), engine.lastLocale)
        engine.setLanguageResult = SPEAK_ERROR
        assertEquals(TtsManager.Status.CZECH_UNAVAILABLE, tm.setLanguage("de-DE"))
    }

    @Test fun shutdownReleasesEngine() {
        tm.initialize { }
        tm.shutdown()
        assertTrue(engine.shutdownCalled)
        assertFalse(tm.speak("po shutdownu"))
    }

    @Test fun speakRejectedWhenScreenReaderActive() {
        tm.initialize { }
        tm.setScreenReaderActive(true)
        assertFalse(tm.speak("text s cteckou"))
        assertTrue(engine.spokenTexts.isEmpty())
    }

    @Test fun setScreenReaderActiveStopsTts() {
        tm.initialize { }
        tm.speak("a")
        tm.speak("b")
        assertFalse(engine.stopCalled)
        tm.setScreenReaderActive(true)
        assertTrue(engine.stopCalled)
    }

    @Test fun setScreenReaderActiveFalseResumesTts() {
        tm.initialize { }
        tm.setScreenReaderActive(true)
        assertFalse(tm.speak("bez ctecky"))
        tm.setScreenReaderActive(false)
        assertTrue(tm.speak("s ctecky vypnuto"))
        assertEquals(listOf("s ctecky vypnuto"), engine.spokenTexts)
    }

    @Test fun statusMapContainsExpectedKeys() {
        tm.initialize { }
        val map = tm.getStatusMap()
        assertTrue(map.containsKey("ready"))
        assertTrue(map.containsKey("czechAvailable"))
        assertTrue(map.containsKey("failed"))
        assertTrue(map.containsKey("stopped"))
        assertTrue(map.containsKey("mode"))
        assertTrue(map.containsKey("screenReaderActive"))
        assertEquals("auto", map["mode"])
    }

    @Test fun reinitializeAfterShutdownWorks() {
        tm.initialize { }
        tm.shutdown()
        assertFalse(tm.speak("po shutdownu"))
        tm.initialize { }
        assertTrue(tm.speak("po reinit"))
    }
}
