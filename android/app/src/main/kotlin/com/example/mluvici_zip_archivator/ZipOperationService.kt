package com.example.mluvici_zip_archivator

import android.content.ContentResolver
import android.net.Uri
import io.flutter.plugin.common.EventChannel
import kotlinx.coroutines.*
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

class ConflictCoordinator {
    private val pending = LinkedHashMap<String, CompletableDeferred<ConflictResolution>>()
    private val operationOf = LinkedHashMap<String, String>()

    fun newConflictId(operationId: String): String {
        val id = "${operationId}-${pending.size}-${System.nanoTime()}"
        pending[id] = CompletableDeferred<ConflictResolution>()
        operationOf[id] = operationId
        return id
    }

    suspend fun await(conflictId: String): ConflictResolution =
        pending[conflictId]?.await() ?: throw CancellationException("no conflict")

    fun resolve(conflictId: String, choice: String, newName: String?): Boolean {
        val d = pending[conflictId] ?: return false
        val res = when (choice) {
            "overwrite" -> ConflictResolution.Overwrite
            "rename" -> ConflictResolution.Rename(newName ?: return false)
            "skip" -> ConflictResolution.Skip
            else -> return false
        }
        d.complete(res)
        pending.remove(conflictId); operationOf.remove(conflictId)
        return true
    }

    fun cancelAll(operationId: String) {
        pending.entries.filter { operationOf[it.key] == operationId }.forEach { (id, d) ->
            d.cancel(CancellationException("cancelled")); pending.remove(id); operationOf.remove(id)
        }
    }

    fun pendingCount(operationId: String) = pending.values.count { operationOf.containsValue(operationId) }
    fun hasPending(id: String) = pending.containsKey(id)
}

class ZipOperationService(private val engine: ZipEngine) {
    private var sink: EventChannel.EventSink? = null
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val coordinator = ConflictCoordinator()
    private var operationId: String? = null

    fun setSink(s: EventChannel.EventSink?) { sink = s }

    private fun emit(map: Map<String, Any?>) {
        val s = sink ?: return
        CoroutineScope(Dispatchers.Main).launch { try { s.success(map) } catch (_: Exception) {} }
    }

    fun cancel() {
        job?.cancel()
        coordinator.cancelAll(operationId ?: "")
        engine.cancel()
        emit(mapOf<String, Any?>("operationId" to (operationId ?: ""), "status" to "cancelled"))
        operationId = null
    }

    fun resolveConflict(opId: String, conflictId: String, choice: String, newName: String?): Boolean {
        val op = operationId
        if (op == null || opId != op) return false
        if (!coordinator.hasPending(conflictId)) return false
        if (!coordinator.resolve(conflictId, choice, newName)) return false
        if (coordinator.pendingCount(op) == 0) operationId = null
        return true
    }

    fun startCreate(entries: List<ZipEntryInput>, output: File) {
        job?.cancel()
        operationId = "op-${System.currentTimeMillis()}"
        val op = operationId!!
        job = scope.launch {
            emit(mapOf<String, Any?>("operationId" to op, "status" to "started"))
            val ok = engine.createZip(entries, output, object : ZipEngine.ProgressCallback {
                override fun onProgress(percent: Int) { emit(mapOf<String, Any?>("operationId" to op, "status" to "progress", "progressPercent" to percent)) }
            }, { conflict ->
                val cid = coordinator.newConflictId(op)
                emit(mapOf<String, Any?>("status" to "conflict", "operationId" to op, "conflictId" to cid, "path" to conflict.newPath, "existingPath" to conflict.existingPath, "isDir" to conflict.isDir))
                coordinator.await(cid)
            })
            if (ok && engine.verifyZip(output)) emit(mapOf<String, Any?>("operationId" to op, "status" to "completed"))
            else if (!ok) emit(mapOf<String, Any?>("operationId" to op, "status" to "cancelled"))
            else emit(mapOf<String, Any?>("operationId" to op, "status" to "error", "errorMessage" to "verify failed"))
            operationId = null
        }
    }
    fun startAddToExisting(existing: File, entries: List<ZipEntryInput>, output: File) {
        job?.cancel()
        operationId = "op-${System.currentTimeMillis()}"
        val op = operationId!!
        job = scope.launch {
            emit(mapOf<String, Any?>("operationId" to op, "status" to "started"))
            val ok = engine.addToExisting(existing, entries, output, object : ZipEngine.ProgressCallback {
                override fun onProgress(percent: Int) { emit(mapOf<String, Any?>("operationId" to op, "status" to "progress", "progressPercent" to percent)) }
            }, { conflict ->
                val cid = coordinator.newConflictId(op)
                emit(mapOf<String, Any?>("status" to "conflict", "operationId" to op, "conflictId" to cid, "path" to conflict.newPath, "existingPath" to conflict.existingPath, "isDir" to conflict.isDir))
                coordinator.await(cid)
            })
            if (ok && engine.verifyZip(output)) emit(mapOf<String, Any?>("operationId" to op, "status" to "completed"))
            else if (!ok) emit(mapOf<String, Any?>("operationId" to op, "status" to "cancelled"))
            else emit(mapOf<String, Any?>("operationId" to op, "status" to "error", "errorMessage" to "verify failed"))
            operationId = null
        }
    }

    fun startCreateToUri(entries: List<ZipEntryInput>, outputUri: String, contentResolver: ContentResolver) {
        job?.cancel()
        operationId = "op-${System.currentTimeMillis()}"
        val op = operationId!!
        val tempFile = File(engine.workDir, "work_${System.currentTimeMillis()}.zip")
        engine.workDir.mkdirs()

        job = scope.launch {
            var terminalEmitted = false
            fun emitTerminal(map: Map<String, Any?>) {
                if (!terminalEmitted) {
                    terminalEmitted = true
                    emit(map)
                }
            }

            emitTerminal(mapOf<String, Any?>("operationId" to op, "status" to "started"))

            try {
                val ok = engine.createZip(entries, tempFile, object : ZipEngine.ProgressCallback {
                    override fun onProgress(percent: Int) { emit(mapOf<String, Any?>("operationId" to op, "status" to "progress", "progressPercent" to percent)) }
                }, { conflict ->
                    val cid = coordinator.newConflictId(op)
                    emit(mapOf<String, Any?>("status" to "conflict", "operationId" to op, "conflictId" to cid, "path" to conflict.newPath, "existingPath" to conflict.existingPath, "isDir" to conflict.isDir))
                    coordinator.await(cid)
                })

                if (!ok) {
                    if (engine.cancelledCheck()) {
                        emitTerminal(mapOf<String, Any?>("operationId" to op, "status" to "cancelled"))
                    } else {
                        emitTerminal(mapOf<String, Any?>("operationId" to op, "status" to "error", "errorMessage" to "generation failed"))
                    }
                    cleanupTemp(tempFile)
                    operationId = null
                    return@launch
                }

                if (!engine.verifyZip(tempFile)) {
                    emitTerminal(mapOf<String, Any?>("operationId" to op, "status" to "error", "errorMessage" to "verify failed"))
                    cleanupTemp(tempFile)
                    operationId = null
                    return@launch
                }

                val uri = Uri.parse(outputUri)
                var input: FileInputStream? = null
                var output: OutputStream? = null
                try {
                    input = FileInputStream(tempFile)
                    output = contentResolver.openOutputStream(uri, "w") ?: throw Exception("cannot open output stream")
                    val buffer = ByteArray(8192)
                    var totalWritten = 0L
                    val srcSize = tempFile.length()
                    while (true) {
                        if (engine.cancelledCheck()) throw CancellationException("cancelled during copy")
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        totalWritten += n
                        val percent = if (srcSize > 0) ((totalWritten * 100) / srcSize).toInt().coerceIn(0, 100) else 100
                        emit(mapOf<String, Any?>("operationId" to op, "status" to "progress", "progressPercent" to percent))
                    }
                    output.flush()
                } finally {
                    try { input?.close() } catch (_: Exception) {}
                    try { output?.close() } catch (_: Exception) {}
                }

                if (engine.cancelledCheck()) {
                    try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
                    emitTerminal(mapOf<String, Any?>("operationId" to op, "status" to "cancelled"))
                    cleanupTemp(tempFile)
                    operationId = null
                    return@launch
                }

                emitTerminal(mapOf<String, Any?>("operationId" to op, "status" to "completed"))
            } catch (e: CancellationException) {
                if (!terminalEmitted) {
                    emitTerminal(mapOf<String, Any?>("operationId" to op, "status" to "cancelled"))
                }
                try { contentResolver.delete(Uri.parse(outputUri), null, null) } catch (_: Exception) {}
                throw e
            } catch (e: Exception) {
                emitTerminal(mapOf<String, Any?>("operationId" to op, "status" to "error", "errorMessage" to (e.message ?: "unknown error")))
            } finally {
                cleanupTemp(tempFile)
                operationId = null
            }
        }
    }

    private fun cleanupTemp(tempFile: File) {
        try { tempFile.delete() } catch (_: Exception) {}
    }
}
