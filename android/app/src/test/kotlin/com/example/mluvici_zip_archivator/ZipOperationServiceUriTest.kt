package com.example.mluvici_zip_archivator

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.flutter.plugin.common.EventChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ZipOperationServiceUriTest {

    private lateinit var workDir: File
    private lateinit var engine: ZipEngine
    private lateinit var service: ZipOperationService
    private lateinit var resolver: ContentResolver
    private val events = ConcurrentLinkedQueue<Map<String, Any?>>()

    private val sink = object : EventChannel.EventSink {
        override fun error(errorCode: String?, errorMessage: String?, errorDetails: Any?) {}
        override fun success(event: Any?) {
            if (event is Map<*, *>) {
                events.add(event as Map<String, Any?>)
            }
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        workDir = File(context.externalCacheDir, "test_work").apply { mkdirs() }
        engine = ZipEngine(workDir, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        service = ZipOperationService(engine)
        service.setSink(sink)
        resolver = context.contentResolver
        events.clear()
    }

    private fun waitForEvent(timeoutMillis: Long = 5000): Map<String, Any?> {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val event = events.poll()
            if (event != null) return event
            Thread.sleep(50)
        }
        throw AssertionError("timeout waiting for event")
    }

    private fun createTestEntry(name: String, content: String): ZipEntryInput {
        val file = File(workDir, name)
        file.writeText(content)
        return ZipEntryInput(name, file.length(), { file.inputStream() })
    }

    @Test
    fun successfulCreateZipToContentUri() = runBlocking {
        val outputFile = File(workDir, "output.zip")
        val outputUri = Uri.fromFile(outputFile).toString()
        val entry = createTestEntry("test.txt", "hello world")

        service.startCreateToUri(listOf(entry), outputUri, resolver)

        var started = false
        var completed = false
        while (!completed) {
            val event = waitForEvent()
            when (event["status"]) {
                "started" -> started = true
                "completed" -> completed = true
                "error" -> throw AssertionError("unexpected error: ${event["errorMessage"]}")
                "cancelled" -> throw AssertionError("unexpected cancelled")
            }
        }
        assertTrue(started)
        assertTrue(outputFile.exists())
        assertTrue(engine.verifyZip(outputFile))
    }

    @Test
    fun generationErrorEmitsErrorNotCompleted() = runBlocking {
        val outputFile = File(workDir, "error_output.zip")
        val outputUri = Uri.fromFile(outputFile).toString()
        val badEntry = ZipEntryInput("bad.txt", 5, { throw java.io.IOException("boom") })

        service.startCreateToUri(listOf(badEntry), outputUri, resolver)

        var errorSeen = false
        var completedSeen = false
        while (!errorSeen && !completedSeen) {
            val event = waitForEvent()
            when (event["status"]) {
                "error" -> errorSeen = true
                "completed" -> completedSeen = true
            }
        }
        assertTrue(errorSeen)
        assertFalse(completedSeen)
        assertFalse(outputFile.exists())
    }

    @Test
    fun cancelledDuringGenerationEmitsCancelled() = runBlocking {
        val outputFile = File(workDir, "cancel_output.zip")
        val outputUri = Uri.fromFile(outputFile).toString()
        val bigFile = File(workDir, "big.bin")
        bigFile.writeBytes(ByteArray(1024 * 1024))
        val entry = ZipEntryInput("big.bin", bigFile.length(), { bigFile.inputStream().also { engine.cancel() } })

        service.startCreateToUri(listOf(entry), outputUri, resolver)

        var cancelledSeen = false
        var completedSeen = false
        while (!cancelledSeen && !completedSeen) {
            val event = waitForEvent()
            when (event["status"]) {
                "cancelled" -> cancelledSeen = true
                "completed" -> completedSeen = true
            }
        }
        assertTrue(cancelledSeen)
        assertFalse(completedSeen)
    }

    @Test
    fun cancelledDuringCopyEmitsCancelled() = runBlocking {
        val outputFile = File(workDir, "copy_cancel.zip")
        val outputUri = Uri.fromFile(outputFile).toString()
        val entry = createTestEntry("copy_test.txt", "copy test content")

        val job = CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            service.startCreateToUri(listOf(entry), outputUri, resolver)
        }

        Thread.sleep(100)
        service.cancel()
        job.join()

        var cancelledSeen = false
        var completedSeen = false
        while (!cancelledSeen && !completedSeen) {
            val event = waitForEvent()
            when (event["status"]) {
                "cancelled" -> cancelledSeen = true
                "completed" -> completedSeen = true
            }
        }
        assertTrue(cancelledSeen)
        assertFalse(completedSeen)
    }

    @Test
    fun conflictResolutionDuringCreateToUri() = runBlocking {
        val outputFile = File(workDir, "conflict_output.zip")
        val outputUri = Uri.fromFile(outputFile).toString()
        val entry1 = createTestEntry("dup.txt", "first")
        val entry2 = ZipEntryInput("dup.txt", 6, { File(workDir, "dup2.txt").apply { writeText("second") }.inputStream() })

        val eventsList = mutableListOf<Map<String, Any?>>()
        service.startCreateToUri(listOf(entry1, entry2), outputUri, resolver)

        var conflictSeen = false
        var completedSeen = false
        while (!completedSeen) {
            val event = waitForEvent()
            eventsList.add(event)
            when (event["status"]) {
                "conflict" -> {
                    conflictSeen = true
                    val conflictId = event["conflictId"] as? String ?: ""
                    service.resolveConflict(event["operationId"] as? String ?: "", conflictId, "skip", null)
                }
                "completed" -> completedSeen = true
                "error" -> throw AssertionError("unexpected error: ${event["errorMessage"]}")
            }
        }
        assertTrue(conflictSeen)
        assertTrue(completedSeen)
    }

    @Test
    fun operationIdPairing() = runBlocking {
        val outputFile = File(workDir, "pairing.zip")
        val outputUri = Uri.fromFile(outputFile).toString()
        val entry = createTestEntry("pair.txt", "pairing test")

        service.startCreateToUri(listOf(entry), outputUri, resolver)

        val startedEvent = waitForEvent()
        val opId = startedEvent["operationId"] as String

        var completedSeen = false
        while (!completedSeen) {
            val event = waitForEvent()
            if (event["status"] == "completed") {
                assertEquals(opId, event["operationId"])
                completedSeen = true
            }
        }
    }

    @Test
    fun concurrentOperationsProtected() = runBlocking {
        val outputFile1 = File(workDir, "concurrent1.zip")
        val outputFile2 = File(workDir, "concurrent2.zip")
        val entry1 = createTestEntry("conc1.txt", "first op")
        val entry2 = createTestEntry("conc2.txt", "second op")

        service.startCreateToUri(listOf(entry1), Uri.fromFile(outputFile1).toString(), resolver)
        val opId1 = (waitForEvent()["operationId"] as String)

        service.startCreateToUri(listOf(entry2), Uri.fromFile(outputFile2).toString(), resolver)
        val opId2 = (waitForEvent()["operationId"] as String)

        assertFalse(opId1 == opId2)
    }

    @Test
    fun tempFileCleanedUpAfterSuccess() = runBlocking {
        val tempDir = File(workDir, "temp_cleanup").apply { mkdirs() }
        val tempEngine = ZipEngine(tempDir, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val tempService = ZipOperationService(tempEngine)
        tempService.setSink(sink)

        val outputFile = File(workDir, "cleanup_output.zip")
        val outputUri = Uri.fromFile(outputFile).toString()
        val entry = createTestEntry("cleanup.txt", "cleanup test")

        tempService.startCreateToUri(listOf(entry), outputUri, resolver)

        var completedSeen = false
        while (!completedSeen) {
            val event = waitForEvent()
            if (event["status"] == "completed") completedSeen = true
        }

        val tempFiles = tempDir.listFiles()?.filter { it.name.startsWith("work_") }?.toList() ?: emptyList()
        assertTrue("temp files should be cleaned up, found: $tempFiles", tempFiles.isEmpty())
    }

    @Test
    fun emptyEntriesRejected() = runBlocking {
        val outputFile = File(workDir, "empty.zip")
        val outputUri = Uri.fromFile(outputFile).toString()

        service.startCreateToUri(emptyList(), outputUri, resolver)

        var errorSeen = false
        while (!errorSeen) {
            val event = waitForEvent()
            if (event["status"] == "error") errorSeen = true
        }
        assertTrue(errorSeen)
        assertFalse(outputFile.exists())
    }
}
