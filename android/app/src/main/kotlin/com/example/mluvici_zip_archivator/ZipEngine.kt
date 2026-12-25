package com.example.mluvici_zip_archivator

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.CompressionMethod
import java.io.File
import java.io.InputStream

data class ZipEntryInput(val name: String, val size: Long, val open: () -> InputStream, val isDir: Boolean = false)

sealed class ConflictResolution { data object Overwrite : ConflictResolution(); data class Rename(val newName: String) : ConflictResolution(); data object Skip : ConflictResolution() }

data class ZipConflict(val existingPath: String, val newPath: String, val isDir: Boolean)

interface FileMover { fun move(src: File, dst: File): Boolean }

class ZipEngine(internal val workDir: File, private val mover: FileMover = object : FileMover { override fun move(src: File, dst: File): Boolean = try { android.system.Os.rename(src.absolutePath, dst.absolutePath); true } catch (e: Exception) { false } }) {
    @Volatile private var cancelled = false
    fun cancel() { cancelled = true }
    fun reset() { cancelled = false }
    fun cancelledCheck(): Boolean = cancelled

    interface ProgressCallback { fun onProgress(percent: Int) }

    private class CountingInputStream(private val delegate: InputStream, private val tick: (Long) -> Unit) : InputStream() {
        private var total = 0L
        override fun read(): Int { if (cancelledCheck()) throw InterruptedException("cancelled"); val b = delegate.read(); if (b >= 0) { total++; tick(total) }; return b }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (cancelledCheck()) throw InterruptedException("cancelled")
            val n = delegate.read(b, off, len); if (n > 0) { total += n; tick(total) }; return n
        }
        override fun close() = delegate.close()
        private fun cancelledCheck(): Boolean = false
    }

    // cancellation handled via outer flag check through closure
    suspend fun createZip(entries: List<ZipEntryInput>, output: File, progress: ProgressCallback?, conflictResolver: (suspend (ZipConflict) -> ConflictResolution)? = null): Boolean = withContext(Dispatchers.IO) {
        cancelled = false
        var pending = entries.toList()
        if (conflictResolver != null) {
            val processed = mutableListOf<ZipEntryInput>()
            for (entry in entries) {
                var cur = entry
                var skip = false
                var attempts = 0
                while (processed.any { it.name == cur.name } && attempts < 10) {
                    val res = conflictResolver(ZipConflict(existingPath = cur.name, newPath = cur.name, isDir = cur.isDir))
                    when (res) {
                        is ConflictResolution.Skip -> { skip = true; break }
                        is ConflictResolution.Rename -> {
                            val cand = res.newName
                            if (cand.isBlank() || cand.contains("..") || cand.startsWith("/") || processed.any { it.name == cand }) { attempts++ } else { cur = cur.copy(name = cand); break }
                        }
                        is ConflictResolution.Overwrite -> { val j = processed.indexOfFirst { it.name == cur.name }; processed.removeAt(j) }
                    }
                    attempts++
                }
                if (!skip) processed.add(cur)
            }
            pending = processed
        }
        workDir.mkdirs()
        val tmp = File(workDir, "work_${System.currentTimeMillis()}.zip")
        try {
            val zipFile = ZipFile(tmp)
            val params = ZipParameters().apply { compressionMethod = CompressionMethod.DEFLATE }
            val totalSize = pending.filter { !it.isDir }.sumOf { if (it.size > 0) it.size else 1L }.coerceAtLeast(1L)
            var processed = 0L
            for (entry in pending) {
                if (cancelled) throw InterruptedException("cancelled")
                if (entry.isDir) {
                    val p = ZipParameters().apply { fileNameInZip = entry.name.trimEnd('/') + "/" }
                    // create empty dir entry by adding a zero-byte stream with trailing slash
                    val empty = java.io.ByteArrayInputStream(ByteArray(0))
                    zipFile.addStream(empty, p)
                    empty.close()
                } else {
                    val stream = entry.open()
                    val counting = object : InputStream() {
                        private var t = 0L
                        override fun read(): Int {
                            if (cancelled) { try { stream.close() } catch (_: Exception) {}; throw InterruptedException("cancelled") }
                            val b = stream.read(); if (b >= 0) { t++; processed++; progress?.onProgress(((processed * 100) / totalSize).toInt().coerceIn(0, 99)) }; return b
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (cancelled) { try { stream.close() } catch (_: Exception) {}; throw InterruptedException("cancelled") }
                            val n = stream.read(b, off, len); if (n > 0) { t += n; processed += n; progress?.onProgress(((processed * 100) / totalSize).toInt().coerceIn(0, 99)) }; return n
                        }
                        override fun close() = stream.close()
                    }
                    try {
                        zipFile.addStream(counting, params.apply { fileNameInZip = entry.name })
                    } finally {
                        try { counting.close() } catch (_: Exception) {}
                    }
                }
            }
            if (cancelled) { tmp.delete(); return@withContext false }
            // verify
            ZipFile(tmp).use { it.fileHeaders }
            output.parentFile?.mkdirs()
            if (output.exists()) output.delete()
            if (!mover.move(tmp, output)) { tmp.delete(); return@withContext false }
            progress?.onProgress(100)
            true
        } catch (e: InterruptedException) {
            tmp.delete()
            false
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    suspend fun addToExisting(existing: File, entries: List<ZipEntryInput>, output: File, progress: ProgressCallback?, conflictResolver: (suspend (ZipConflict) -> ConflictResolution)? = null): Boolean = withContext(Dispatchers.IO) {
        // copy existing to work, then append
        cancelled = false
        workDir.mkdirs()
        val tmp = File(workDir, "work_${System.currentTimeMillis()}.zip")
        try {
            if (existing.exists()) existing.copyTo(tmp, overwrite = true)
            val zipFile = ZipFile(tmp)
            val params = ZipParameters().apply { compressionMethod = CompressionMethod.DEFLATE }
            val totalSize = entries.filter { !it.isDir }.sumOf { if (it.size > 0) it.size else 1L }.coerceAtLeast(1L)
            var processed = 0L
            for (entry in entries) {
                if (cancelled) throw InterruptedException("cancelled")
                var entryName = entry.name
                var conflict = zipFile.fileHeaders.any { it.fileName == entryName }
                var skipEntry = false
                while (conflict && conflictResolver != null) {
                    val res = conflictResolver(ZipConflict(existingPath = entryName, newPath = entryName, isDir = entry.isDir))
                    when (res) {
                        is ConflictResolution.Overwrite -> { try { zipFile.removeFile(entryName) } catch (_: Exception) {} ; conflict = false }
                        is ConflictResolution.Rename -> {
                            val cand = res.newName
                            if (cand.isBlank() || cand.contains("..") || cand.startsWith("/") || zipFile.fileHeaders.any { it.fileName == cand }) {
                                // keep conflict
                            } else { entryName = cand ; conflict = false }
                        }
                        is ConflictResolution.Skip -> { skipEntry = true ; conflict = false }
                    }
                }
                if (skipEntry) continue
                if (entry.isDir) {
                    val p = ZipParameters().apply { fileNameInZip = entry.name.trimEnd('/') + "/" }
                    zipFile.addStream(java.io.ByteArrayInputStream(ByteArray(0)), p)
                } else {
                    val stream = entry.open()
                    val counting = object : InputStream() {
                        override fun read(): Int {
                            if (cancelled) { try { stream.close() } catch (_: Exception) {}; throw InterruptedException("cancelled") }
                            val b = stream.read(); if (b >= 0) { processed++; progress?.onProgress(((processed * 100) / totalSize).toInt().coerceIn(0, 99)) }; return b
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (cancelled) { try { stream.close() } catch (_: Exception) {}; throw InterruptedException("cancelled") }
                            val n = stream.read(b, off, len); if (n > 0) { processed += n; progress?.onProgress(((processed * 100) / totalSize).toInt().coerceIn(0, 99)) }; return n
                        }
                        override fun close() = stream.close()
                    }
                    try { zipFile.addStream(counting, params.apply { fileNameInZip = entryName }) } finally { try { counting.close() } catch (_: Exception) {} }
                }
            }
            if (cancelled) { tmp.delete(); return@withContext false }
            ZipFile(tmp).use { it.fileHeaders }
            output.parentFile?.mkdirs()
            if (output.exists()) output.delete()
            if (!mover.move(tmp, output)) { tmp.delete(); return@withContext false }
            progress?.onProgress(100)
            true
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }
    fun verifyZip(file: File): Boolean {
        return try {
            ZipFile(file).use { zf ->
                for (h in zf.fileHeaders) {
                    if (h.isDirectory) continue
                    zf.getInputStream(h).use { ins ->
                        val buf = ByteArray(8192)
                        while (true) { val n = ins.read(buf); if (n < 0) break }
                    }
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }
}












