package com.example.mluvici_zip_archivator

import io.flutter.plugin.common.EventChannel
import kotlinx.coroutines.*
import kotlinx.coroutines.CompletableDeferred
import java.io.File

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
        emit(mapOf("operationId" to (operationId ?: ""), "status" to "cancelled"))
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
            emit(mapOf("operationId" to op, "status" to "started"))
            val ok = engine.createZip(entries, output, object : ZipEngine.ProgressCallback {
                override fun onProgress(percent: Int) { emit(mapOf("operationId" to op, "status" to "progress", "progressPercent" to percent)) }
            }, { conflict ->
                val cid = coordinator.newConflictId(op)
                emit(mapOf("status" to "conflict", "operationId" to op, "conflictId" to cid, "path" to conflict.newPath, "existingPath" to conflict.existingPath, "isDir" to conflict.isDir))
                coordinator.await(cid)
            })
            if (ok && engine.verifyZip(output)) emit(mapOf("operationId" to op, "status" to "completed"))
            else if (!ok) emit(mapOf("operationId" to op, "status" to "cancelled"))
            else emit(mapOf("operationId" to op, "status" to "error", "errorMessage" to "verify failed"))
            operationId = null
        }
    }
    fun startAddToExisting(existing: File, entries: List<ZipEntryInput>, output: File) {
        job?.cancel()
        operationId = "op-${System.currentTimeMillis()}"
        val op = operationId!!
        job = scope.launch {
            emit(mapOf("operationId" to op, "status" to "started"))
            val ok = engine.addToExisting(existing, entries, output, object : ZipEngine.ProgressCallback {
                override fun onProgress(percent: Int) { emit(mapOf("operationId" to op, "status" to "progress", "progressPercent" to percent)) }
            }, { conflict ->
                val cid = coordinator.newConflictId(op)
                emit(mapOf("status" to "conflict", "operationId" to op, "conflictId" to cid, "path" to conflict.newPath, "existingPath" to conflict.existingPath, "isDir" to conflict.isDir))
                coordinator.await(cid)
            })
            if (ok && engine.verifyZip(output)) emit(mapOf("operationId" to op, "status" to "completed"))
            else if (!ok) emit(mapOf("operationId" to op, "status" to "cancelled"))
            else emit(mapOf("operationId" to op, "status" to "error", "errorMessage" to "verify failed"))
            operationId = null
        }
    }
    }
