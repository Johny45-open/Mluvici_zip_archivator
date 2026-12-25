package com.example.mluvici_zip_archivator

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class ServiceIntegrationTest {
    private fun workDir(): File = File(System.getProperty("java.io.tmpdir"), "work2").apply { mkdirs() }

    @Test
    fun createZipConflictPauseResolve() = runBlocking {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val a = File.createTempFile("tmp1", ".txt"); a.writeText("A1")
        val b = File.createTempFile("tmp2", ".txt"); b.writeText("A2")
        val out = File(work, "int.zip")
        val c = ConflictCoordinator()
        val id = c.newConflictId("op")
        val job = launch {
            engine.createZip(listOf(ZipEntryInput("x.txt", a.length(), { a.inputStream() }), ZipEntryInput("x.txt", b.length(), { b.inputStream() })), out, null) { conflict ->
                c.await(id)
            }
        }
        delay(50)
        assertTrue(c.hasPending(id))
        assertTrue(c.resolve(id, "rename", "x (1).txt"))
        job.join()
        assertTrue(job.isCompleted)
        assertTrue(engine.verifyZip(out))
    }

    @Test
    fun addToExistingConflictPauseResolve() = runBlocking {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val a = File.createTempFile("tmp1", ".txt"); a.writeText("Puvodni")
        val out = File(work, "base.zip")
        engine.createZip(listOf(ZipEntryInput("x.txt", a.length(), { a.inputStream() })), out, null)
        val b = File.createTempFile("tmp2", ".txt"); b.writeText("Novy")
        val out2 = File(work, "base2.zip")
        val c = ConflictCoordinator()
        val id = c.newConflictId("op")
        val job = launch {
            engine.addToExisting(out, listOf(ZipEntryInput("x.txt", b.length(), { b.inputStream() })), out2, null) { conflict ->
                c.await(id)
            }
        }
        delay(50)
        assertTrue(c.hasPending(id))
        assertTrue(c.resolve(id, "skip", null))
        job.join()
        assertTrue(job.isCompleted)
        assertTrue(engine.verifyZip(out2))
    }

    @Test
    fun delayedResolveRejected() {
        val c = ConflictCoordinator()
        val id = c.newConflictId("op")
        assertTrue(c.resolve(id, "skip", null))
        assertFalse(c.resolve(id, "skip", null))
    }
}

