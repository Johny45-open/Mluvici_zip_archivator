package com.example.mluvici_zip_archivator

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.LinkedList

class TtsManager(private val context: Context) {
    enum class Status { INITIALIZING, READY, CZECH_UNAVAILABLE, ERROR, STOPPED }

    private var tts: TextToSpeech? = null
    private var initialized = false
    private var initError = false
    private var czechAvailable = false
    private var mode: String = "auto"
    private val queue = LinkedList<String>()
    private var speaking = false
    private var currentUtteranceId: String? = null
    private val listeners = mutableListOf<(Status) -> Unit>()

    fun addStatusListener(l: (Status) -> Unit) { listeners.add(l) }

    private fun notify(status: Status) { listeners.forEach { it(status) } }

    fun initialize(onDone: (Status) -> Unit) {
        if (initialized) { onDone(currentStatus()); return }
        tts = TextToSpeech(context) { status ->
            if (status != TextToSpeech.SUCCESS) { initError = true; notify(Status.ERROR); onDone(Status.ERROR); return@TextToSpeech }
            val engine = tts ?: return@TextToSpeech
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { speaking = true }
                override fun onDone(utteranceId: String?) { speaking = false; currentUtteranceId = null; processQueue() }
                override fun onError(utteranceId: String?) { speaking = false; currentUtteranceId = null; notify(Status.ERROR); processQueue() }
            })
            val locale = Locale("cs", "CZ")
            val avail = engine.isLanguageAvailable(locale)
            czechAvailable = avail >= TextToSpeech.LANG_AVAILABLE
            val setRes = engine.setLanguage(locale)
            if (!czechAvailable || setRes == TextToSpeech.LANG_MISSING_DATA || setRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                czechAvailable = false
            }
            initialized = true
            val st = if (czechAvailable) Status.READY else Status.CZECH_UNAVAILABLE
            notify(st)
            onDone(st)
        }
    }

    fun currentStatus(): Status = when {
        initError -> Status.ERROR
        !initialized -> Status.INITIALIZING
        czechAvailable -> Status.READY
        else -> Status.CZECH_UNAVAILABLE
    }

    fun setLanguage(localeTag: String): Status {
        val engine = tts ?: return Status.ERROR
        val parts = localeTag.split("-")
        val loc = if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(parts[0])
        val avail = engine.isLanguageAvailable(loc)
        czechAvailable = avail >= TextToSpeech.LANG_AVAILABLE
        val setRes = engine.setLanguage(loc)
        if (setRes == TextToSpeech.LANG_MISSING_DATA || setRes == TextToSpeech.LANG_NOT_SUPPORTED) czechAvailable = false
        val st = if (czechAvailable) Status.READY else Status.CZECH_UNAVAILABLE
        notify(st)
        return st
    }

    fun setMode(m: String) { mode = m }

    fun speak(text: String, priority: Int = 0, interrupt: Boolean = false) {
        val engine = tts ?: return
        if (!initialized || !czechAvailable) return
        if (interrupt) { engine.stop(); queue.clear(); speaking = false }
        if (priority > 0) queue.addFirst(text) else queue.addLast(text)
        processQueue()
    }

    private fun processQueue() {
        val engine = tts ?: return
        if (speaking) return
        val next = queue.poll() ?: return
        speaking = true
        currentUtteranceId = "utt_${System.currentTimeMillis()}"
        engine.speak(next, TextToSpeech.QUEUE_FLUSH, null, currentUtteranceId)
    }

    fun stop() {
        tts?.stop()
        queue.clear()
        speaking = false
        currentUtteranceId = null
        notify(Status.STOPPED)
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        initialized = false
        queue.clear()
    }

    fun getStatusMap(): Map<String, Any> = mapOf(
        "initializing" to (!initialized && !initError),
        "ready" to (initialized && czechAvailable && !initError),
        "czechAvailable" to czechAvailable,
        "failed" to initError,
        "stopped" to (!speaking)
    )
}
