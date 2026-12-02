package org.graphiks.dawn4k.webgpu.toolkit

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.graphiks.dawn4k.webgpu.toolkit.internal.Dawn4kToolkitInstance
import org.graphiks.dawn4k.webgpu.toolkit.testing.ToolkitGpuEnvironment
import org.graphiks.webgpu.toolkit.Progression
import org.graphiks.webgpu.toolkit.Session
import org.graphiks.webgpu.toolkit.SessionState

/**
 * What each progression costs at rest: `Managed` keeps ticking, `Manual` ticks only while
 * Dawn work is in flight — and still settles that work with nobody driving.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnDemandPumpGpuTest {

    private val ownerDispatcher = newSingleThreadContext("dawn4k-on-demand-pump-owner")

    @AfterTest
    fun tearDown() {
        ownerDispatcher.close()
    }

    @Test fun managedPumpTicksWhileIdle() = runBlocking {
        val extension = ToolkitGpuEnvironment.extension()
        val session = openDawnSession(extension, ToolkitGpuEnvironment.config)
        try {
            val instance = assertNotNull(extension.currentInstance())
            assertEquals(Progression.EventLoop, instance.progression)
            val before = instance.pumpTicks.value
            withTimeout(5_000) { while (instance.pumpTicks.value <= before) delay(20) }
        } finally {
            session.shutdown()
        }
        assertEquals(SessionState.Closed, session.state.value)
    }

    @Test fun manualPumpStaysAsleepWithoutWorkInFlight() = runBlocking {
        val session = openManualSession()
        val instance = assertNotNull(manualExtension!!.currentInstance())
        try {
            val idle = settleTicks(instance)
            delay(100)
            assertEquals(idle, instance.pumpTicks.value, "no work in flight, no tick")

            withContext(ownerDispatcher) { session.manualProgress!!.processEvents() }
            delay(50)
            assertEquals(idle, instance.pumpTicks.value, "the application's processEvents() is not a tick and wakes nothing")

            // A wait on a native callback, issued on the owner, with nobody driving.
            val wait = async(start = CoroutineStart.UNDISPATCHED) {
                withContext(ownerDispatcher) { session.queue.onSubmittedWorkDone().getOrThrow() }
            }
            withTimeout(5_000) { wait.await() }
            assertTrue(instance.pumpTicks.value > idle, "work in flight wakes the pump")
            settleTicks(instance)
        } finally {
            manualShutdown(session)
        }
        assertEquals(SessionState.Closed, session.state.value, "teardown settles with the driver stopped")
        val closed = instance.pumpTicks.value
        delay(100)
        assertEquals(closed, instance.pumpTicks.value, "a closed instance pumps nothing")
    }

    @Test fun cancelledWaitStillSettlesItsNativeSide() = runBlocking {
        val session = openManualSession()
        val instance = assertNotNull(manualExtension!!.currentInstance())
        try {
            val idle = settleTicks(instance)
            val wait = async(start = CoroutineStart.UNDISPATCHED) {
                withContext(ownerDispatcher) { session.queue.onSubmittedWorkDone().getOrThrow() }
            }
            // The request is in flight once the pump ticks for it; only then cancel the waiter.
            withTimeout(5_000) { while (instance.pumpTicks.value <= idle) delay(20) }
            wait.cancel()
            val settled = settleTicks(instance)
            assertTrue(settled > idle, "the pump ran until the native callback arrived")
        } finally {
            manualShutdown(session)
        }
        assertEquals(SessionState.Closed, session.state.value)
    }

    private var manualExtension: Dawn4kWebGpuToolkitExtension? = null

    private suspend fun openManualSession(): Session {
        val extension = Dawn4kWebGpuToolkitExtension(execution = DawnExecutionMode.Manual(DawnExecutionOwner.borrow(ownerDispatcher)))
        manualExtension = extension
        return openDawnSession(extension, ToolkitGpuEnvironment.config)
    }

    private suspend fun manualShutdown(session: Session) {
        session.manualProgress?.stop()
        session.shutdown()
    }

    /** The pump's tick count once it stopped changing for 100 ms; fails after 5 s of ticking. */
    private suspend fun settleTicks(instance: Dawn4kToolkitInstance): Long {
        val deadline = TimeSource.Monotonic.markNow() + 5.seconds
        var last = instance.pumpTicks.value
        while (true) {
            delay(100)
            val now = instance.pumpTicks.value
            if (now == last) return now
            assertTrue(deadline.hasPassedNow().not(), "the pump never went quiet")
            last = now
        }
    }
}
