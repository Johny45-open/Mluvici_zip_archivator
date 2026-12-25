package com.example.mluvici_zip_archivator

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class ZipEngineTest {
    private fun workDir(): File = File(System.getProperty("java.io.tmpdir"), "work").apply { mkdirs() }

    @Test
    fun createZipBasic() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val input = File.createTempFile("tmp", ".txt"); input.writeText("hello")
        val out = File(work, "out.zip")
        val entries = listOf(ZipEntryInput("a.txt", input.length(), { input.inputStream() }))
        val ok = kotlinx.coroutines.runBlocking { engine.createZip(entries, out, null) }
        assertTrue(ok); assertTrue(out.exists()); assertTrue(engine.verifyZip(out))
        val zf = net.lingala.zip4j.ZipFile(out)
        val h = zf.fileHeaders[0]
        val content = zf.getInputStream(h).bufferedReader().readText()
        assertTrue(content == "hello")
    }

    @Test
    fun addToExistingPreserves() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val input = File.createTempFile("tmp", ".txt"); input.writeText("first")
        val out = File(work, "out2.zip")
        kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("a.txt", input.length(), { input.inputStream() })), out, null) }
        val input2 = File.createTempFile("tmp", ".txt"); input2.writeText("second")
        val out2 = File(work, "out3.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.addToExisting(out, listOf(ZipEntryInput("b.txt", input2.length(), { input2.inputStream() })), out2, null) }
        assertTrue(ok)
        val zf = net.lingala.zip4j.ZipFile(out2)
        assertTrue(zf.fileHeaders.size == 2)
    }

    @Test
    fun unicodeNames() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val input = File.createTempFile("tmp", ".txt"); input.writeText("český")
        val out = File(work, "unicode.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("složka/žluťoučký.txt", input.length(), { input.inputStream() })), out, null) }
        assertTrue(ok)
        val zf = net.lingala.zip4j.ZipFile(out)
        assertTrue(zf.fileHeaders[0].fileName == "složka/žluťoučký.txt")
        assertTrue(engine.verifyZip(out))
    }

    @Test
    fun corruptDetection() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val input = File.createTempFile("tmp", ".txt"); input.writeText("data")
        val out = File(work, "corrupt.zip")
        kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("a.txt", input.length(), { input.inputStream() })), out, null) }
        // corrupt
        val bytes = out.readBytes()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5] + 1).toByte()
        val corrupted = File(work, "corrupted.zip"); corrupted.writeBytes(bytes)
        assertFalse(engine.verifyZip(corrupted))
    }

    @Test
    fun cancelAndCleanup() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val big = File.createTempFile("big", ".bin"); big.writeBytes(ByteArray(1024 * 1024))
        val out = File(work, "cancel.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("big.bin", big.length(), { big.inputStream().also { engine.cancel() } })), out, null) }
        assertFalse(ok)
        // original not created
    }

    @Test
    fun streamError() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val out = File(work, "err.zip")
        val entries = listOf(ZipEntryInput("x.txt", 5, { throw java.io.IOException("boom") }))
        val ok = kotlinx.coroutines.runBlocking { engine.createZip(entries, out, null) }
        assertFalse(ok)
        assertFalse(out.exists())
    }
    @Test
    fun addExistingConflictSkip() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val input = File.createTempFile("orig", ".txt"); input.writeText("Puvodni obsah")
        val out = File(work, "skip.zip")
        kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("dokument.txt", input.length(), { input.inputStream() })), out, null) }
        val newFile = File.createTempFile("new", ".txt"); newFile.writeText("Novy obsah")
        val out2 = File(work, "skip2.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.addToExisting(out, listOf(ZipEntryInput("dokument.txt", newFile.length(), { newFile.inputStream() })), out2, null) { ConflictResolution.Skip } }
        assertTrue(ok)
        val zf = net.lingala.zip4j.ZipFile(out2)
        assertTrue(engine.verifyZip(out2))
        val h = zf.fileHeaders[0]
        val content = zf.getInputStream(h).bufferedReader().readText()
        assertTrue(content == "Puvodni obsah")
    }
    @Test
    fun addExistingConflictOverwrite() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val input = File.createTempFile("orig", ".txt"); input.writeText("Puvodni obsah")
        val out = File(work, "ow.zip")
        kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("dokument.txt", input.length(), { input.inputStream() })), out, null) }
        val newFile = File.createTempFile("new", ".txt"); newFile.writeText("Novy obsah")
        val out2 = File(work, "ow2.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.addToExisting(out, listOf(ZipEntryInput("dokument.txt", newFile.length(), { newFile.inputStream() })), out2, null) { ConflictResolution.Overwrite } }
        assertTrue(ok)
        val zf = net.lingala.zip4j.ZipFile(out2)
        assertTrue(engine.verifyZip(out2))
        assertTrue(zf.fileHeaders.size == 1)
        val h = zf.fileHeaders[0]
        val content = zf.getInputStream(h).bufferedReader().readText()
        assertTrue(content == "Novy obsah")
    }
    @Test
    fun addExistingConflictRename() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val input = File.createTempFile("orig", ".txt"); input.writeText("Puvodni obsah")
        val out = File(work, "ren.zip")
        kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("dokument.txt", input.length(), { input.inputStream() })), out, null) }
        val newFile = File.createTempFile("new", ".txt"); newFile.writeText("Novy obsah")
        val out2 = File(work, "ren2.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.addToExisting(out, listOf(ZipEntryInput("dokument.txt", newFile.length(), { newFile.inputStream() })), out2, null) { ConflictResolution.Rename("dokument (1).txt") } }
        assertTrue(ok)
        val zf = net.lingala.zip4j.ZipFile(out2)
        assertTrue(engine.verifyZip(out2))
        assertTrue(zf.fileHeaders.size == 2)
        val content1 = zf.getInputStream(zf.fileHeaders[0]).bufferedReader().readText()
        val content2 = zf.getInputStream(zf.fileHeaders[1]).bufferedReader().readText()
        assertTrue(content1 == "Puvodni obsah" || content2 == "Puvodni obsah")
        assertTrue(content1 == "Novy obsah" || content2 == "Novy obsah")
    }
    @Test
    fun createZipDuplicateSkip() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val a = File.createTempFile("tmp", ".txt"); a.writeText("A")
        val b = File.createTempFile("tmp2", ".txt"); b.writeText("B")
        val out = File(work, "dup.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("x.txt", a.length(), { a.inputStream() }), ZipEntryInput("x.txt", b.length(), { b.inputStream() })), out, null) { ConflictResolution.Skip } }
        assertTrue(ok)
        assertTrue(engine.verifyZip(out))
        val zf = net.lingala.zip4j.ZipFile(out)
        assertTrue(zf.fileHeaders.size == 1)
    }
    @Test
    fun createZipDuplicateOverwrite() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val a = File.createTempFile("tmp1", ".txt"); a.writeText("Puvodni obsah")
        val b = File.createTempFile("tmp2", ".txt"); b.writeText("Novy obsah")
        val out = File(work, "dupow.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("x.txt", a.length(), { a.inputStream() }), ZipEntryInput("x.txt", b.length(), { b.inputStream() })), out, null) { ConflictResolution.Overwrite } }
        assertTrue(ok)
        assertTrue(engine.verifyZip(out))
        val zf = net.lingala.zip4j.ZipFile(out)
        assertTrue(zf.fileHeaders.size == 1)
        val content = zf.getInputStream(zf.fileHeaders[0]).bufferedReader().readText()
        assertTrue(content == "Novy obsah")
    }

    @Test
    fun createZipDuplicateRename() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val a = File.createTempFile("tmp1", ".txt"); a.writeText("Puvodni obsah")
        val b = File.createTempFile("tmp2", ".txt"); b.writeText("Novy obsah")
        val out = File(work, "duprn.zip")
        val ok = kotlinx.coroutines.runBlocking { engine.createZip(listOf(ZipEntryInput("x.txt", a.length(), { a.inputStream() }), ZipEntryInput("x.txt", b.length(), { b.inputStream() })), out, null) { ConflictResolution.Rename("x (1).txt") } }
        assertTrue(ok)
        assertTrue(engine.verifyZip(out))
        val zf = net.lingala.zip4j.ZipFile(out)
        assertTrue(zf.fileHeaders.size == 2)
        val contents = zf.fileHeaders.map { zf.getInputStream(it).bufferedReader().readText() }.toSet()
        assertTrue(contents.contains("Puvodni obsah"))
        assertTrue(contents.contains("Novy obsah"))
    }

    @Test
    fun createZipMultipleConflicts() {
        val work = workDir()
        val engine = ZipEngine(work, object : FileMover { override fun move(src: File, dst: File): Boolean = src.renameTo(dst) })
        val a = File.createTempFile("tmp1", ".txt"); a.writeText("A1")
        val b = File.createTempFile("tmp2", ".txt"); b.writeText("A2")
        val c = File.createTempFile("tmp3", ".txt"); c.writeText("B1")
        val d = File.createTempFile("tmp4", ".txt"); d.writeText("B2")
        val out = File(work, "dupmc.zip")
        val calls = mutableListOf<String>()
        val ok = kotlinx.coroutines.runBlocking {
            engine.createZip(
                listOf(
                    ZipEntryInput("x.txt", a.length(), { a.inputStream() }),
                    ZipEntryInput("x.txt", b.length(), { b.inputStream() }),
                    ZipEntryInput("y.txt", c.length(), { c.inputStream() }),
                    ZipEntryInput("y.txt", d.length(), { d.inputStream() })
                ), out, null) { res -> calls.add("${res.existingPath}->${res.newPath}"); ConflictResolution.Rename("${res.newPath} (1).txt") }
        }
        assertTrue(ok)
        assertTrue(engine.verifyZip(out))
        assertTrue(calls.size == 2)
        val zf = net.lingala.zip4j.ZipFile(out)
        assertTrue(zf.fileHeaders.size == 4)
    }
}









