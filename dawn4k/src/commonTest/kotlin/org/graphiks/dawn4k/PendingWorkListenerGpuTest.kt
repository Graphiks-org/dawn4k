package org.graphiks.dawn4k

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.graphiks.dawn4k.testing.gpuTestConfig
import org.graphiks.dawn4k.testing.gpuTestEnvironment

/** The context reports work that only `processEvents()` can settle, for a pump on demand. */
class PendingWorkListenerGpuTest {

    @Test fun listenerFiresOncePerRequestAndStopsWhenRemoved() = runBlocking {
        if (!gpuTestEnvironment("PendingWorkListenerGpuTest.listenerFiresOncePerRequestAndStopsWhenRemoved")) return@runBlocking
        DawnContext.create(gpuTestConfig()).useWithProgress { context ->
            var signals = 0
            context.setPendingWorkListener { signals++ }

            val first = async(start = CoroutineStart.UNDISPATCHED) { context.requestAdapter() }
            assertEquals(1, signals, "a registered request is reported at once")
            first.await().getOrThrow().use { it.close() }

            context.setPendingWorkListener(null)
            val second = async(start = CoroutineStart.UNDISPATCHED) { context.requestAdapter() }
            assertEquals(1, signals, "a removed listener hears nothing")
            second.await().getOrThrow().use { it.close() }
        }
    }
}
