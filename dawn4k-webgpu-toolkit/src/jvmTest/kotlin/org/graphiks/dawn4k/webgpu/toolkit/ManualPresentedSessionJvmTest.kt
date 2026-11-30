package org.graphiks.dawn4k.webgpu.toolkit

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.graphiks.dawn4k.DawnConfig
import org.graphiks.dawn4k.DawnDevice
import org.graphiks.dawn4k.DawnFeatureName
import org.graphiks.dawn4k.webgpu.toolkit.surface.DawnPlatformOwner
import org.graphiks.dawn4k.webgpu.toolkit.surface.DawnSurfaceTarget
import org.graphiks.dawn4k.webgpu.toolkit.surface.DawnSurfaceTargets
import org.graphiks.dawn4k.webgpu.toolkit.surface.DawnTargetState
import org.graphiks.dawn4k.webgpu.toolkit.surface.PixelExtent
import org.graphiks.dawn4k.webgpu.toolkit.surface.metalLayer
import org.graphiks.dawn4k.webgpu.toolkit.surface.openDawnSurface
import org.graphiks.dawn4k.webgpu.toolkit.surface.withDawnSurface
import org.graphiks.kffi.objc.ObjCRuntime
import org.graphiks.webgpu.toolkit.Progression
import org.graphiks.webgpu.toolkit.SessionState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A presented session in `Manual` progression, end to end on the real backend — the shape an
 * embedded renderer uses: the application owns the window's layer and the pinned thread, and
 * dawn4k presents to it. The surface is an offscreen `CAMetalLayer`, the surface source of a
 * view the application keeps owning, so the suite needs no window and runs next to the other
 * JVM suites.
 *
 * macOS is the only JVM host with a Metal layer; elsewhere every check returns at once, the
 * way the other macOS-only suites do — the toolkit coverage gate rejects a skipped suite.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ManualPresentedSessionJvmTest {

    private val ownerDispatcher = newSingleThreadContext("dawn4k-manual-presented-owner")

    @AfterTest
    fun tearDown() {
        ownerDispatcher.close()
    }

    @Test
    fun manualPresentedSessionOpensFromTheSessionOptionsAlone() = runBlocking {
        if (!hostsAMetalLayer()) return@runBlocking
        OffscreenMetalLayer(DawnPlatformOwner.fromDispatcher(ownerDispatcher)).use { layer ->
            // No extension: the session options alone configure the context and the progression.
            val options = DawnSessionOptions(
                config = DawnConfig(implicitDeviceSynchronization = true),
                execution = DawnExecutionMode.Manual(DawnExecutionOwner.borrow(ownerDispatcher)),
            )
            val presented = openDawnSurface(layer.target(), options)
            try {
                assertEquals(SessionState.Ready, presented.session.state.value, "a Manual presented session must open")
                assertNotNull(presented.session.manualProgress, "DawnSessionOptions.execution must select the progression")
                val features = (presented.session.device as DawnDevice).dawnFeatures
                assertTrue(DawnFeatureName.ImplicitDeviceSynchronization in features, "DawnSessionOptions.config must configure the Dawn context")
                withContext(ownerDispatcher) {
                    val frame = assertNotNull(presented.acquireFrame(), "a presented session must acquire a frame")
                    frame.use { it.present() }
                }
            } finally {
                presented.session.manualProgress?.stop()
                presented.shutdown()
            }
            assertEquals(SessionState.Closed, presented.session.state.value, "the session must release completely")
        }
    }

    @Test
    fun withDawnSurfaceHonorsTheSessionExecution(): Unit = runBlocking {
        if (!hostsAMetalLayer()) return@runBlocking
        OffscreenMetalLayer(DawnPlatformOwner.fromDispatcher(ownerDispatcher)).use { layer ->
            withDawnSurface(layer.target(), DawnSessionOptions(execution = DawnExecutionMode.Manual(DawnExecutionOwner.borrow(ownerDispatcher)))) { session, _ ->
                assertNotNull(session.manualProgress, "the scoped entry point must honor DawnSessionOptions.execution")
            }
        }
    }

    @Test
    fun aBorrowedOwnerReopensAPresentedSessionAfterShutdown() = runBlocking {
        if (!hostsAMetalLayer()) return@runBlocking
        // The embedded-renderer lifecycle: the renderer shuts its session down and opens the
        // next one on the same pinned thread, for instance after a device loss or a restart.
        val owner = DawnExecutionOwner.borrow(ownerDispatcher)
        val extension = Dawn4kWebGpuToolkitExtension(execution = DawnExecutionMode.Manual(owner))
        OffscreenMetalLayer(DawnPlatformOwner.fromDispatcher(ownerDispatcher)).use { layer ->
            repeat(2) { round ->
                val presented = openDawnSurface(layer.target(), extension = extension)
                try {
                    assertEquals(SessionState.Ready, presented.session.state.value, "round $round must open")
                    assertEquals(Progression.Manual, extension.instanceOf(presented.session).progression)
                    withContext(ownerDispatcher) {
                        val frame = assertNotNull(presented.acquireFrame(), "round $round must acquire a frame")
                        frame.use { it.present() }
                    }
                } finally {
                    presented.session.manualProgress?.stop()
                    presented.shutdown()
                }
                assertEquals(SessionState.Closed, presented.session.state.value, "round $round must release completely")
            }
        }
    }

    private fun hostsAMetalLayer(): Boolean = System.getProperty("os.name").lowercase().contains("mac")

    /** An offscreen `CAMetalLayer` the test owns for the duration of one presented session. */
    private class OffscreenMetalLayer(private val platformOwner: DawnPlatformOwner) : AutoCloseable {
        private val allocated = ObjCRuntime.msgSend(ValueLayout.ADDRESS, ObjCRuntime.getClass("CAMetalLayer"), ObjCRuntime.sel("alloc")) as MemorySegment
        private val layer = ObjCRuntime.msgSend(ValueLayout.ADDRESS, allocated, ObjCRuntime.sel("init")) as MemorySegment

        init {
            check(layer != MemorySegment.NULL) { "CAMetalLayer initialization failed" }
        }

        /** A target presenting to this layer, retained on the session's own pinned thread. */
        fun target(): DawnSurfaceTarget {
            val states = MutableStateFlow(DawnTargetState.fresh(PixelExtent(320, 240), available = true))
            return DawnSurfaceTargets.metalLayer(layer, platformOwner, states)
        }

        override fun close() {
            ObjCRuntime.msgSend(null, layer, ObjCRuntime.sel("release"))
        }
    }
}
