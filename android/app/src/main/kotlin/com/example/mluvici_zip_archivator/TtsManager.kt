package com.example.mluvici_zip_archivator

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.LinkedList
import java.util.concurrent.atomic.AtomicLong

interface TtsEngine {
    fun initialize(onInit: (Int) -> Unit, utteranceListener: UtteranceListener)
    fun speak(text: String, utteranceId: String?): Int
    fun stop(): Int
    fun shutdown()
    fun isLanguageAvailable(locale: Locale): Int
    fun setLanguage(locale: Locale): Int
    fun setOnUtteranceProgressListener(listener: UtteranceListener?)
}

interface UtteranceListener {
    fun onStart(utteranceId: String?)
    fun onDone(utteranceId: String?)
    fun onError(utteranceId: String?)
}

class AndroidTtsEngine(private val context: Context) : TtsEngine {
    private var tts: TextToSpeech? = null
    private var forward: UtteranceListener? = null

    override fun initialize(onInit: (Int) -> Unit, utteranceListener: UtteranceListener) {
        forward = utteranceListener
        if (tts != null) {
            onInit(TextToSpeech.SUCCESS)
            return
        }
        tts = TextToSpeech(context) { status -> onInit(status) }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { forward?.onStart(utteranceId) }
            override fun onDone(utteranceId: String?) { forward?.onDone(utteranceId) }
            override fun onError(utteranceId: String?) { forward?.onError(utteranceId) }
        })
    }

    override fun speak(text: String, utteranceId: String?): Int =
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, utteranceId) ?: TextToSpeech.ERROR

    override fun stop(): Int = tts?.stop() ?: TextToSpeech.ERROR

    override fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    override fun isLanguageAvailable(locale: Locale): Int = tts?.isLanguageAvailable(locale) ?: TextToSpeech.ERROR

    override fun setLanguage(locale: Locale): Int = tts?.setLanguage(locale) ?: TextToSpeech.ERROR

    override fun setOnUtteranceProgressListener(listener: UtteranceListener?) {
        forward = listener
    }
}

class TtsManager internal constructor(private val engine: TtsEngine) {
    internal constructor(context: Context) : this(AndroidTtsEngine(context))

    enum class Status { INITIALIZING, READY, CZECH_UNAVAILABLE, ERROR, STOPPED }

    private val lock = Any()
    private var initialized = false
    private var initializing = false
    private var initError = false
    private var czechAvailable = false
    private var mode = "auto"
    private var screenReaderActive = false
    private val queue = LinkedList<String>()
    private var speaking = false
    private var currentUtteranceId: String? = null
    private val listeners = mutableListOf<(Status) -> Unit>()
    private val initCallbacks = mutableListOf<(Status) -> Unit>()
    private val utteranceCounter = AtomicLong(0)

    private val utteranceListener = object : UtteranceListener {
        override fun onStart(utteranceId: String?) {
            synchronized(lock) { speaking = true }
        }

        override fun onDone(utteranceId: String?) {
            synchronized(lock) {
                if (currentUtteranceId == utteranceId) {
                    speaking = false
                    currentUtteranceId = null
                }
            }
            processQueue()
        }

        override fun onError(utteranceId: String?) {
            synchronized(lock) {
                if (currentUtteranceId == utteranceId) {
                    speaking = false
                    currentUtteranceId = null
                }
                notifyLocked(Status.ERROR)
            }
            processQueue()
        }
    }

    fun addStatusListener(listener: (Status) -> Unit) { listeners.add(listener) }

    private fun notify(status: Status) {
        val snapshot = synchronized(lock) { listeners.toList() }
        snapshot.forEach { listener -> listener(status) }
    }

    private fun notifyLocked(status: Status) { listeners.forEach { it(status) } }

    fun initialize(onDone: (Status) -> Unit) {
        synchronized(lock) {
            if (initialized) { onDone(currentStatusLocked()); return }
            if (initializing) { initCallbacks.add(onDone); return }
            initializing = true
            initCallbacks.add(onDone)
        }
        engine.initialize({ status -> onTtsInitialized(status) }, utteranceListener)
    }

    private fun onTtsInitialized(status: Int) {
        val st: Status
        val callbacks: List<(Status) -> Unit>
        synchronized(lock) {
            initializing = false
            if (status != TextToSpeech.SUCCESS) {
                initError = true
                initialized = true
                st = Status.ERROR
            } else {
                val avail = engine.isLanguageAvailable(Locale("cs", "CZ"))
                czechAvailable = avail >= TextToSpeech.LANG_AVAILABLE
                val setRes = engine.setLanguage(Locale("cs", "CZ"))
                if (setRes != TextToSpeech.SUCCESS) czechAvailable = false
                initialized = true
                initError = false
                st = if (czechAvailable) Status.READY else Status.CZECH_UNAVAILABLE
            }
            callbacks = initCallbacks.toList()
            initCallbacks.clear()
            notify(st)
        }
        callbacks.forEach { it(st) }
    }

    fun currentStatus(): Status = synchronized(lock) { currentStatusLocked() }

    private fun currentStatusLocked(): Status = when {
        initError -> Status.ERROR
        !initialized -> Status.INITIALIZING
        czechAvailable -> Status.READY
        else -> Status.CZECH_UNAVAILABLE
    }

    fun setLanguage(localeTag: String): Status {
        val parts = localeTag.split("-")
        val loc = if (parts.isNotEmpty() && parts[0].isNotEmpty()) {
            if (parts.size >= 2 && parts[1].isNotEmpty()) Locale(parts[0], parts[1]) else Locale(parts[0])
        } else { return Status.ERROR }
        synchronized(lock) {
            if (!initialized) return Status.ERROR
            val avail = engine.isLanguageAvailable(loc)
            czechAvailable = avail >= TextToSpeech.LANG_AVAILABLE
            val setRes = engine.setLanguage(loc)
            if (setRes != TextToSpeech.SUCCESS) czechAvailable = false
            val st = if (czechAvailable) Status.READY else Status.CZECH_UNAVAILABLE
            notify(st)
            return st
        }
    }

    fun setMode(m: String) {
        synchronized(lock) { mode = m }
        if (m == "preferScreenReader" || screenReaderActive) stop()
    }

    fun speak(text: String, priority: Int = 0, interrupt: Boolean = false): Boolean {
        synchronized(lock) {
            if (!initialized || !czechAvailable) return false
            if (mode == "preferScreenReader" || screenReaderActive) return false
            if (interrupt) {
                engine.stop()
                queue.clear()
                speaking = false
            }
            if (priority > 0) queue.addFirst(text) else queue.addLast(text)
            return processQueueLocked()
        }
    }

    private fun processQueueLocked(): Boolean {
        if (speaking) return true
        val next = queue.poll() ?: return false
        speaking = true
        currentUtteranceId = "utt_${utteranceCounter.incrementAndGet()}"
        val id = currentUtteranceId
        val res = engine.speak(next, id)
        if (res != TextToSpeech.SUCCESS) {
            speaking = false
            if (currentUtteranceId == id) currentUtteranceId = null
            notifyLocked(Status.ERROR)
            processQueueLocked()
            return false
        }
        return true
    }

    private fun processQueue() {
        val next: String
        val id: String
        synchronized(lock) {
            if (speaking) return
            val polled = queue.poll() ?: return
            next = polled
            speaking = true
            id = "utt_${utteranceCounter.incrementAndGet()}"
            currentUtteranceId = id
        }
        val res = engine.speak(next, id)
        if (res != TextToSpeech.SUCCESS) {
            synchronized(lock) {
                speaking = false
                if (currentUtteranceId == id) currentUtteranceId = null
            }
            notify(Status.ERROR)
            processQueue()
            return
        }
    }

    fun stop() {
        synchronized(lock) {
            engine.stop()
            queue.clear()
            speaking = false
            currentUtteranceId = null
        }
        notify(Status.STOPPED)
    }

    fun shutdown() {
        stop()
        engine.shutdown()
        synchronized(lock) {
            initialized = false
            initError = false
            czechAvailable = false
            queue.clear()
            initCallbacks.clear()
        }
    }

    fun setScreenReaderActive(active: Boolean) {
        synchronized(lock) {
            if (screenReaderActive == active) return
            screenReaderActive = active
        }
        if (active) stop()
    }

    fun getMode(): String = mode

    fun isScreenReaderActive(): Boolean = screenReaderActive

    fun getStatusMap(): Map<String, Any> = synchronized(lock) {
        mapOf(
            "initializing" to (!initialized && !initError),
            "ready" to (initialized && czechAvailable && !initError),
            "czechAvailable" to czechAvailable,
            "failed" to initError,
            "stopped" to (!speaking),
            "mode" to mode,
            "screenReaderActive" to screenReaderActive,
        )
    }
}
