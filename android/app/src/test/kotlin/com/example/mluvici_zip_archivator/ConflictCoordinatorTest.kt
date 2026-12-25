package com.example.mluvici_zip_archivator

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class ConflictCoordinatorTest {
    @Test
    fun conflictLifecycle() {
        val c = ConflictCoordinator()
        val id = c.newConflictId("op1")
        assertTrue(c.hasPending(id))
        assertTrue(c.resolve(id, "skip", null))
        assertFalse(c.hasPending(id))
    }

    @Test
    fun awaitThenResolve() = runBlocking {
        val c = ConflictCoordinator()
        val id = c.newConflictId("op1")
        val d = CompletableDeferred<ConflictResolution>()
        val job = launch { c.await(id) }
        delay(10)
        c.resolve(id, "rename", "a.txt")
        job.join()
        assertTrue(job.isCompleted)
    }

    @Test
    fun duplicateRejected() {
        val c = ConflictCoordinator()
        val id = c.newConflictId("op1")
        assertTrue(c.resolve(id, "skip", null))
        assertFalse(c.resolve(id, "skip", null))
    }

    @Test
    fun cancelAll() {
        val c = ConflictCoordinator()
        val id = c.newConflictId("op1")
        c.newConflictId("op2")
        c.cancelAll("op1")
        assertFalse(c.hasPending(id))
    }
}

