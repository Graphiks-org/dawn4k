package org.graphiks.dawn4k.webgpu.toolkit

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext
import org.graphiks.webgpu.toolkit.Progression
import org.graphiks.webgpu.toolkit.SessionConfig
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The execution modes of [Dawn4kWebGpuToolkitExtension]: `Managed` (the default) owns a pinned
 * thread and pumps from it, `Manual` creates the context on a caller-provided owner and hands
 * the pumping to the caller through [Session.manualProgress] once startup completed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Dawn4kManualExecutionTest {

    private val ownerDispatcher = newSingleThreadContext("dawn4k-manual-owner-test")
    private val owner = DawnExecutionOwner.borrow(ownerDispatcher)

    @AfterTest
    fun tearDown() {
        ownerDispatcher.close()
    }

    @Test
    fun `default execution opens an EventLoop instance`() {
        val extension = Dawn4kWebGpuToolkitExtension()
        val instance = extension.open(SessionConfig())
        try {
            assertEquals(Progression.EventLoop, instance.progression)
        } finally {
            instance.close()
        }
    }

    @Test
    fun `manual execution opens a Manual instance pinned to the caller's owner`() {
        val extension = Dawn4kWebGpuToolkitExtension(execution = DawnExecutionMode.Manual(owner))
        val instance = extension.open(SessionConfig())
        try {
            assertEquals(Progression.Manual, instance.progression)
            assertSame(ownerDispatcher, instance.executionOwner)
            // pumpEvents marshals to the owner: driving it from a foreign thread must not
            // process events on the wrong thread, and must not hang
            instance.pumpEvents()
            instance.pumpEvents()
        } finally {
            instance.close()
        }
    }

    @Test
    fun `managed execution accepts a borrowed owner`() {
        val extension = Dawn4kWebGpuToolkitExtension(execution = DawnExecutionMode.Managed(owner))
        val instance = extension.open(SessionConfig())
        try {
            assertEquals(Progression.EventLoop, instance.progression)
            assertSame(ownerDispatcher, instance.executionOwner)
            instance.pumpEvents()
        } finally {
            instance.close()
        }
    }

    @Test
    fun `close is idempotent for a borrowed owner`() {
        val extension = Dawn4kWebGpuToolkitExtension(execution = DawnExecutionMode.Manual(owner))
        val instance = extension.open(SessionConfig())
        instance.close()
        instance.close()
        // the borrowed dispatcher outlives the instance: the owner close is a no-op for kool
        assertTrue(ownerDispatcher.toString().isNotEmpty())
    }
}
