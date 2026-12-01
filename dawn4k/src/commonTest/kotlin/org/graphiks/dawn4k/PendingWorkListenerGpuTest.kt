package org.graphiks.dawn4k

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.graphiks.dawn4k.testing.gpuTestConfig
import org.graphiks.dawn4k.testing.gpuTestEnvironment
import org.graphiks.webgpu.descriptors.DeviceDescriptor
import org.graphiks.webgpu.descriptors.RequiredLimits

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

    @Test fun aThrowingListenerNeitherBlocksRequestsNorTeardown() = runBlocking {
        if (!gpuTestEnvironment("PendingWorkListenerGpuTest.aThrowingListenerNeitherBlocksRequestsNorTeardown")) return@runBlocking
        DawnContext.create(gpuTestConfig()).useWithProgress { context ->
            context.setPendingWorkListener { error("a listener must not take the runtime down") }
            val adapter = context.requestAdapter().getOrThrow()
            val device = adapter.requestDevice().getOrThrow()
            device.close()
            withTimeout(10_000) { device.awaitLost().getOrThrow() }
            adapter.close()
        }
    }

    @Test fun aThrowingListenerDoesNotLeakARejectedDevice() = runBlocking {
        if (!gpuTestEnvironment("PendingWorkListenerGpuTest.aThrowingListenerDoesNotLeakARejectedDevice")) return@runBlocking
        DawnContext.create(gpuTestConfig()).useWithProgress { context ->
            context.setPendingWorkListener { error("a listener must not take the runtime down") }
            val adapter = context.requestAdapter().getOrThrow()
            val impossible = DeviceDescriptor(requiredLimits = RequiredLimits(maxTextureDimension2D = 1_000_000u))
            assertTrue(adapter.requestDevice(impossible).isFailure, "Dawn rejects the limit")
            adapter.close()
        }
    }
}
