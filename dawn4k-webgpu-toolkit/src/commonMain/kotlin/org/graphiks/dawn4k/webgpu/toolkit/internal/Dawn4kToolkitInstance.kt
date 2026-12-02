package org.graphiks.dawn4k.webgpu.toolkit.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.graphiks.dawn4k.DawnAdapter
import org.graphiks.dawn4k.DawnContext
import org.graphiks.dawn4k.DawnDevice
import org.graphiks.dawn4k.webgpu.toolkit.DEFAULT_PROGRESS_INTERVAL
import org.graphiks.dawn4k.webgpu.toolkit.DawnExecutionOwner
import org.graphiks.dawn4k.webgpu.toolkit.target.Dawn4kTargetLease
import org.graphiks.webgpu.GPUAdapter
import org.graphiks.webgpu.GPUFeatureLevel
import org.graphiks.webgpu.GPURequestAdapterOptions
import org.graphiks.webgpu.toolkit.AdapterHints
import org.graphiks.webgpu.toolkit.Progression
import org.graphiks.webgpu.toolkit.SessionConfig
import org.graphiks.webgpu.toolkit.TargetLease
import org.graphiks.webgpu.toolkit.ToolkitInstance
import org.graphiks.webgpu.toolkit.ToolkitSurfaceHandle

/**
 * Dawn4k implementation of [ToolkitInstance].
 * 
 * This instance manages a [DawnContext] and provides WebGPU toolkit functionality.
 * Handles are borrowed from the context and never closed by callers.
 * The instance tracks all adapters it creates and closes them on close().
 */
internal class Dawn4kToolkitInstance(
    private val context: DawnContext,
    /**
     * The pinned thread that created [context] and drives it. A dawn4k context processes its
     * events only on that thread, so every native request and the pump itself come back here.
     */
    private val owner: DawnExecutionOwner,
    override val progression: Progression = Progression.EventLoop,
    /**
     * The session configuration this instance was opened with. A surface handle opens its own
     * dawn4k presentation, so it needs the device descriptor and timeouts to open that
     * presentation the way the session asked for.
     */
    private val sessionConfig: SessionConfig = SessionConfig(),
    /**
     * Pause between two iterations of the pump that drives [context] on [owner].
     */
    private val progressInterval: Duration = DEFAULT_PROGRESS_INTERVAL,
) : ToolkitInstance {
    /** The pinned thread that created [context]; every native call comes back to it. */
    internal val dawnOwner: DawnExecutionOwner get() = owner

    /**
     * The WebGPU adapter options the session was opened with, ahead of the toolkit's
     * [AdapterHints]: the hints describe a power preference and the fallback flag but cannot
     * choose a feature level, which the WebGPU options name. `null` leaves the choice to
     * the hints.
     *
     * Handed over by `openDawnSession` during the startup's preparation, on the caller's
     * thread, and read by the adapter request on the owner: the atomic makes that hand-off
     * explicit.
     */
    private val sessionAdapterOptions = atomic<GPURequestAdapterOptions?>(null)

    /**
     * The dispatcher of the thread this backend is bound to, which the toolkit runs every
     * device-touching operation on: startup requests, device close, loss await and [close].
     */
    override val executionOwner: CoroutineDispatcher get() = owner.dispatcher

    /**
     * The Dawn context this instance owns, which is what a caller needs to retain an additional
     * native surface on the same device.
     */
    internal val dawnContext: DawnContext get() = context

    /**
     * The adapter the session's device was requested from, or `null` before the request.
     *
     * The toolkit asks for exactly one adapter during startup, so the last one recorded is the
     * session's.
     */
    internal val lastAdapter: DawnAdapter?
        get() = synchronized(adaptersLock) { adapters.lastOrNull() }
    
    
    // Guarded by adaptersLock: requestAdapter is suspend and may be called concurrently,
    // while close() iterates and clears the list from a non-suspend context.
    private val adaptersLock = SynchronizedObject()
    private val adapters = mutableListOf<DawnAdapter>()

    override suspend fun requestAdapter(hints: AdapterHints): Result<GPUAdapter> =
        requestAdapterProgressing(adapterRequestOptions(hints))
    
    override suspend fun requestAdapter(
        forTarget: TargetLease,
        hints: AdapterHints,
    ): Result<GPUAdapter> {
        // A dawn4k surface reference belongs to the context that created it, so a target-bound
        // adapter would be bound to a surface this context cannot present to. The surface handle
        // opens its own presentation on the retained target instead, and the adapter is chosen
        // for the device that presentation will use.
        return requestAdapterProgressing(adapterRequestOptions(hints))
    }

    /** The options the session's adapter is requested with: its own, else the ones its hints describe. */
    internal fun adapterRequestOptions(hints: AdapterHints): GPURequestAdapterOptions? =
        sessionAdapterOptions.value ?: hints.toRequestAdapterOptions()

    /** Hands the session's adapter options over, before its adapter request; see [sessionAdapterOptions]. */
    internal fun adoptAdapterOptions(options: GPURequestAdapterOptions) {
        sessionAdapterOptions.value = options
    }

    override fun createSurface(adapter: GPUAdapter, lease: TargetLease): ToolkitSurfaceHandle {
        // Only Dawn4kTargetLease is supported for surface creation
        require(lease is Dawn4kTargetLease) {
            "Only Dawn4kTargetLease is supported for surface creation"
        }
        
        // The handle opens its own dawn4k presentation on the retained target when it acquires
        // its first frame; the configured device is the one the toolkit negotiated.
        val surfaceHandle = Dawn4kSurfaceHandle(
            surfaceTarget = lease.surfaceTarget,
            deviceDescriptor = sessionConfig.deviceDescriptor,
            startupTimeout = sessionConfig.startupTimeout,
            shutdownTimeout = sessionConfig.shutdownTimeout,
        )
        
        return surfaceHandle
    }
    
    override fun pumpEvents() {
        // Delegate to DawnContext.processEvents(), which is thread-affine to the context-
        // creating thread: toolkit-core drives bootstrap pumping (Manual progression) from
        // wherever the session startup runs, so marshal back to the owner.
        if (owner.isOnOwnerThread()) {
            context.processEvents()
        } else {
            owner.runBlocking { context.processEvents() }
        }
    }

    /**
     * Requests an adapter on the owner's thread, where the pump delivers its result.
     *
     * The adapter is handed back as dawn4k produced it: the toolkit asks it for the device on
     * the same thread, and the pump that runs there settles that request too.
     */
    private suspend fun requestAdapterProgressing(options: GPURequestAdapterOptions?): Result<GPUAdapter> =
        progressing { context.requestAdapter(options) }.onSuccess { adapter ->
            if (adapter is DawnAdapter) synchronized(adaptersLock) { adapters.add(adapter) }
        }

    /**
     * Runs one native request to completion on the owner's thread.
     *
     * A dawn4k request settles through a callback that only [DawnContext.processEvents]
     * delivers, and the pump that delivers it runs on the owner. The request therefore goes to
     * that thread too, where the pump's iterations and the request interleave.
     */
    private suspend fun <T> progressing(request: suspend () -> T): T = try {
        owner.run { request() }
    } catch (f: Throwable) {
        throw f
    }

    /**
     * Starts the pump that drives this context for the life of the instance, on the owner's
     * dispatcher — the thread that created the context. Both loops yield between iterations
     * so requests marshalled onto the same thread progress: a tight loop would starve them.
     *
     * `EventLoop` keeps the historical loop, a tick every [progressInterval] for the life of
     * the instance: the extension drives the progression and nothing else pumps. `Manual`
     * pumps on demand instead — only while the context has work in flight: startup requests,
     * any wait on a native callback, teardown. It sleeps otherwise, so nothing wakes the owner
     * at rest, and the application's [pumpEvents] drives the rest.
     */
    internal fun startPump() {
        if (pumpJob != null) return
        if (progression == Progression.Manual) startOnDemandPump() else startContinuousPump()
    }

    private fun startContinuousPump() {
        pumpJob = pumpScope.launch(owner.dispatcher) {
            while (isActive) {
                pumpOnce()
                delay(progressInterval)
            }
        }
    }

    /**
     * The `Manual` loop. The wake counter is read before sleeping, and a signal that arrived
     * in between is still seen: `first` compares against the counter's current value. Once
     * awake, the loop ticks while the context has pending work, then a few quiet ticks for
     * callbacks posted right after the last operation, and goes back to sleep.
     */
    private fun startOnDemandPump() {
        context.setPendingWorkListener { wake.updateAndGet { it + 1 } }
        pumpJob = pumpScope.launch(owner.dispatcher) {
            while (isActive) {
                val seen = wake.value
                if (!context.hasPendingOperations()) wake.first { it > seen }
                var quiet = 0
                while (isActive && (context.hasPendingOperations() || quiet < ON_DEMAND_QUIET_TICKS)) {
                    pumpOnce()
                    quiet = if (context.hasPendingOperations()) 0 else quiet + 1
                    delay(progressInterval)
                }
            }
        }
    }

    private fun pumpOnce() {
        pumpTicks.incrementAndGet()
        runCatching { context.processEvents() }
    }

    /** Stops the pump started by [startPump]. */
    internal fun stopPump() {
        pumpJob?.cancel()
        pumpJob = null
    }

    private companion object {
        /** How long close drains pending native work before giving up. */
        private val CLOSE_DRAIN_BUDGET = 2.seconds

        /** Ticks the on-demand pump keeps taking once no work is in flight, for callbacks posted right after the last operation. */
        private const val ON_DEMAND_QUIET_TICKS = 2
    }

    /** The scope of the pump; cancelled with the instance. */
    private val pumpScope = CoroutineScope(SupervisorJob() + owner.dispatcher)
    private var pumpJob: Job? = null

    /** The context's pending-work signal, for the on-demand pump; the context's listener increments it. */
    private val wake = MutableStateFlow(0L)

    /** One `processEvents()` by the pump, in either loop; tests read it to tell the modes apart. */
    internal val pumpTicks = atomic(0L)

    /** One caller runs the teardown; a second close returns immediately instead of racing it. */
    private val closeGuard = atomic(false)
    
    override fun close() {
        // The teardown must run on the owner's thread: the pump lives there and the context
        // refuses to close while one of its processEvents() iterations is still active. The
        // toolkit core marshals this call onto the execution owner, but the raw extension API
        // does not — marshal here so the contract holds for every caller.
        if (!closeGuard.compareAndSet(false, true)) return
        try {
            if (owner.isOnOwnerThread()) {
                closeOnOwner()
            } else {
                // A dedicated owner is released by close() below, never by the marshalled
                // block: runBlocking re-checks the thread pin after the block returns, and a
                // block that closes the owner itself races that trailing check on loaded
                // runners ("execution owner is closed").
                owner.runBlocking { closeOnOwner() }
            }
        } finally {
            // A dedicated owner thread is released last, and even when the teardown above
            // failed. On Kotlin/Native the worker's close() waits for its queued coroutines,
            // which would deadlock here — this very thread may be the owner. Terminate from
            // another. A borrowed owner is the caller's: it stays open for the next instance
            // opened on it (a retried startup, a reopened window).
            if (owner.isDedicated) CoroutineScope(Dispatchers.Default).launch { owner.close() }
        }
    }

    private fun closeOnOwner() {
        stopPump()
        context.setPendingWorkListener(null)
        val clock = TimeSource.Monotonic
        val deadline = clock.markNow() + CLOSE_DRAIN_BUDGET
        while (context.hasPendingOperations() && clock.markNow() < deadline) {
            runCatching { context.processEvents() }
        }
        // Close all tracked adapters before closing the context
        val tracked = synchronized(adaptersLock) {
            adapters.toList().also { adapters.clear() }
        }
        tracked.forEach { adapter ->
            runCatching { adapter.close() }
        }
        context.close()
    }
}
/**
 * Maps [AdapterHints] to [GPURequestAdapterOptions].
 * Creates an object implementing the GPURequestAdapterOptions interface with
 * the properties from AdapterHints.
 */
private fun AdapterHints.toRequestAdapterOptions(): GPURequestAdapterOptions? {
    if (powerPreference == null && forceFallbackAdapter == null) {
        return null
    }
    return object : GPURequestAdapterOptions {
        override val powerPreference = this@toRequestAdapterOptions.powerPreference
        override val forceFallbackAdapter: Boolean = this@toRequestAdapterOptions.forceFallbackAdapter ?: false
        // Use Core as default feature level when hints don't specify it
        override val featureLevel: GPUFeatureLevel = org.graphiks.webgpu.GPUFeatureLevel.Core
        override val xrCompatible: Boolean = false
    }
}
