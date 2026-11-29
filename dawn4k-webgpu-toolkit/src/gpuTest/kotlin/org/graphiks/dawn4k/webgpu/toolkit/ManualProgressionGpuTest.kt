package org.graphiks.dawn4k.webgpu.toolkit

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.graphiks.dawn4k.DawnConfig
import org.graphiks.dawn4k.webgpu.toolkit.testing.ToolkitGpuEnvironment
import org.graphiks.webgpu.GPUBufferDescriptor
import org.graphiks.webgpu.GPUBufferUsage
import org.graphiks.webgpu.toolkit.SessionConfig
import org.graphiks.webgpu.toolkit.SessionState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Manual progression end-to-end on the real backend: a `Manual` session must open (the
 * instance's cooperative bootstrap pump settles the adapter and device requests), arm
 * [Session.manualProgress], answer GPU work driven by the caller's driver, and release
 * completely when the driver stops and the session shuts down — no startup timeout, no
 * `ShutdownTimedOut`, no leaked handles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ManualProgressionGpuTest {

    private val ownerDispatcher = newSingleThreadContext("dawn4k-manual-gpu-owner")

    @AfterTest
    fun tearDown() {
        ownerDispatcher.close()
    }

    @Test
    fun `manual session opens then runs gpu work and releases completely`() = runBlocking {
        val owner = DawnExecutionOwner.borrow(ownerDispatcher)
        val extension = Dawn4kWebGpuToolkitExtension(
            dawnConfig = DawnConfig(implicitDeviceSynchronization = true),
            execution = DawnExecutionMode.Manual(owner),
        )
        val opened = openDawnSession(extension, ToolkitGpuEnvironment.config)
        try {
            assertEquals(SessionState.Ready, opened.state.value, "a Manual session must reach Ready")
            val manualProgress = assertNotNull(opened.manualProgress, "a Manual session must arm manualProgress")

            // the instance's cooperative pump settled the bootstrap: GPU work is already usable
            val device = assertNotNull(extension.dawnDevice(opened), "the session device must be published")
            val buffer = device.createBuffer(object : GPUBufferDescriptor {
                override val size: ULong = 16uL
                override val usage: GPUBufferUsage = GPUBufferUsage.CopyDst or GPUBufferUsage.CopySrc
                override val mappedAtCreation: Boolean = false
                override val label: String = "manual-progression-probe"
            })
            assertNotNull(buffer, "buffer creation must succeed on a Manual session")
            buffer.close()

            // the caller's driver: a few bounded progression iterations, off the owner thread
            // (pumpEvents marshals to the owner)
            repeat(5) { manualProgress.processEvents() }

            // stopping the driver releases the hand-over; shutdown must then complete — the
            // instance's cooperative pump services the release waits
            manualProgress.stop()
        } finally {
            opened.shutdown()
        }
        assertEquals(SessionState.Closed, opened.state.value, "a Manual session must release completely on shutdown")
    }

    @Test
    fun `manual session reaches ready with the gpu environment timeouts`() = runBlocking {
        val owner = DawnExecutionOwner.borrow(ownerDispatcher)
        val extension = Dawn4kWebGpuToolkitExtension(
            dawnConfig = DawnConfig(ToolkitGpuEnvironment.backend, implicitDeviceSynchronization = true),
            execution = DawnExecutionMode.Manual(owner),
        )
        val opened = openDawnSession(extension, ToolkitGpuEnvironment.config)
        try {
            assertEquals(SessionState.Ready, opened.state.value, "the Manual session must reach Ready")
            val manualProgress = assertNotNull(opened.manualProgress, "manualProgress must be armed on a Manual session")
            // the documented protocol: a Manual session rejects shutdown while its driver is
            // running — the caller stops the hand-over first
            manualProgress.stop()
        } finally {
            opened.shutdown()
        }
        assertEquals(SessionState.Closed, opened.state.value, "a Manual session must shut down completely")
    }
}
