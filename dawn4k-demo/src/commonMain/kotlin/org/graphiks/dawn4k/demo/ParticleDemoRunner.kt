package org.graphiks.dawn4k.demo

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.coroutines.coroutineContext
import org.graphiks.dawn4k.DawnBackend
import org.graphiks.dawn4k.DawnConfig
import org.graphiks.dawn4k.webgpu.toolkit.*
import org.graphiks.dawn4k.webgpu.toolkit.surface.*
import org.graphiks.webgpu.GPUTextureFormat
import org.graphiks.webgpu.suite.demos.particles.ParticleScene
import org.graphiks.webgpu.suite.demos.particles.initialParticles
import org.graphiks.webgpu.suite.demos.particles.maxParticleCount
import org.graphiks.webgpu.toolkit.Session
import org.graphiks.webgpu.toolkit.SessionState

/** Borrows its caller-owned native host until all presentation leases retire. */
internal suspend fun runParticleDemo(host: SurfaceHost, controls: ParticleControls) {
    val lease = DesktopSurfaceLease(1, host)
    var failure: Throwable? = null
    try {
        // An explicit extension is the context the session runs on: the backend is configured there.
        val extension = Dawn4kWebGpuToolkitExtension(dawnConfig = DawnConfig(host.backend))
        withDawnSurface(lease.target, DawnSessionOptions(), demoPresentationOptions(), extension) { session, presentation ->
            val info = extension.dawnAdapter(session).info
            println("[demo] adapter: ${info.vendor} / ${info.device} (${info.description}, architecture=${info.architecture})")
            controls.initialize(maxParticleCount(session.device.limits))
            renderLoop(session, presentation, lease, controls)
        }
    } catch (caught: Throwable) { failure = caught; throw caught }
    finally { demoCleanup(failure, { lease.awaitRetirement() }) }
}

/** One opened surface attempt: the session plus what the caller must record about its lease. */
private class OpenedPresentation(
    val session: DawnPresentedSession,
    val extension: Dawn4kWebGpuToolkitExtension,
    val backend: DawnBackend,
    val generation: Long,
)

/** Tracks the live particle scene against the controls state: replaces it when the requested
 *  particle count changes and resets it when a new reset generation arrives. */
private class ParticleSceneBook(
    private val session: Session,
    val format: GPUTextureFormat,
    count: Int,
    initialResetGeneration: Long = 0L,
) {
    var scene: ParticleScene = ParticleScene.create(session.device, format, initialParticles(count)); private set
    var resetGeneration: Long = initialResetGeneration; private set

    /** Reconciles the scene with [requested] and returns the scene to render. */
    suspend fun reconcile(requested: ParticleControlState): ParticleScene {
        if (requested.count != scene.count) {
            session.queue.onSubmittedWorkDone().getOrThrow()
            val replacement = ParticleScene.create(session.device, format, initialParticles(requested.count))
            val previous = scene
            scene = replacement
            previous.close()
            println("[demo] scene changed (${scene.count} particles)")
        }
        if (requested.resetGeneration != resetGeneration) {
            scene.reset(initialParticles(scene.count))
            resetGeneration = requested.resetGeneration
            println("[demo] scene reset (${scene.count} particles)")
        }
        return scene
    }

    fun close() = scene.close()
}

/** One submitted frame's outcome: whether it was presented, and at which extent. */
private class RenderedFrame(val presented: Boolean, val extent: PixelExtent)

/** Encodes, submits and presents one frame of [scene]; null when no frame slot was acquired.
 *  [shouldPresent] runs after submission and decides whether the frame may still present. */
private suspend fun renderFrame(
    session: Session,
    presentation: DawnPresentation,
    scene: ParticleScene,
    delta: Float,
    shouldPresent: suspend () -> Boolean,
): RenderedFrame? {
    var outcome: RenderedFrame? = null
    val rendered = presentation.withFrame { frame ->
        session.device.createCommandEncoder().use { encoder ->
            scene.encodeFrame(encoder, frame.view, frame.extent.width, frame.extent.height, delta)
            encoder.finish().use { session.queue.submit(listOf(it)) }
        }
        val presented = shouldPresent()
        if (presented) frame.present()
        outcome = RenderedFrame(presented, PixelExtent(frame.extent.width, frame.extent.height))
    }
    return if (rendered) outcome else null
}

/** One admitted application lifetime keeps particle resources alive through device-loss cleanup. */
internal suspend fun runParticleDemo(controller: DemoSessionController, sessionId: Long) {
    val clock = controller.frameClock
    var presented: DawnPresentedSession? = null
    var extension: Dawn4kWebGpuToolkitExtension? = null
    var backend: DawnBackend? = null
    var generation = -1L
    var surfaceCreations = 0L
    var failure: Throwable? = null

    fun registerRetirement(active: DawnPresentedSession) {
        controller.releasePresentation = {
            // The frame lock already excludes rendering. Bypass application admission so
            // target retirement cannot wait behind the long-lived simulation block. The queue
            // and the target belong to the session's execution owner, so the release runs there.
            onGpuOwner(active) {
                active.session.run {
                    try { active.session.queue.onSubmittedWorkDone().getOrThrow() }
                    finally { active.presentation.detachTarget(generation); clock.suspend() }
                }
            }
        }
    }

    try {
        while (presented == null) {
            openPresentedSession(controller) { opened ->
                presented = opened.session
                extension = opened.extension
                backend = opened.backend
                generation = opened.generation
                surfaceCreations++
                registerRetirement(opened.session)
            }
        }
        val active = checkNotNull(presented)
        val bound = checkNotNull(extension)
        val session = active.session
        val presentation = active.presentation
        // Dawn drives the session from its execution owner: the pump, the frames and the
        // device's own work all run there. The admitted application runs there too, exactly
        // like a `withDawnSurface` block — see [onGpuOwner].
        onGpuOwner(active) {
            session.run {
                val info = bound.dawnAdapter(session).info
                println("[demo] adapter: ${info.vendor} / ${info.device} (${info.description}, architecture=${info.architecture})")
                var book: ParticleSceneBook? = null
                var frameCount = 0L
                var lastExtent: PixelExtent? = null
                var applicationFailure: Throwable? = null
                try {
                    while (coroutineContext.isActive) {
                        requireDemoReady(session)
                        controller.withSurface { lease ->
                            if (lease == null || !lease.valid || !controller.state.value.lifecycleActive) {
                                clock.suspend(); return@withSurface
                            }
                            val extent = lease.pixelExtent()
                            if (extent.width <= 0 || extent.height <= 0) { clock.suspend(); return@withSurface }
                            if (generation != lease.generation) {
                                check(lease.backend == backend) { "replacement viewport requires a different backend" }
                                presentation.replaceTarget(lease.target, demoPresentationOptions(book?.format))
                                generation = lease.generation
                                surfaceCreations++
                                registerRetirement(active)
                                lastExtent = null
                            }
                            val selected = presentation.configuration.value ?: return@withSurface
                            var sceneBook = book
                            check(sceneBook == null || sceneBook.format == selected.format) {
                                "replacement surface cannot preserve the simulation texture format"
                            }
                            if (sceneBook == null) {
                                controller.controls.initialize(maxParticleCount(session.device.limits), sessionId)
                                sceneBook = ParticleSceneBook(session, selected.format, controller.controls.state.value.count)
                                book = sceneBook
                                controller.ready(sessionId)
                            }
                            val requested = controller.controls.state.value
                            val current = checkNotNull(sceneBook).reconcile(requested)
                            val delta = clock.advance(requested, controller.nowNanos())
                            if (lastExtent != extent) {
                                println("[demo] configuring surface ${extent.width}x${extent.height}")
                                lastExtent = extent
                            }
                            if (!lease.valid) { clock.suspend(); return@withSurface }
                            val frame = renderFrame(session, presentation, current, delta) { lease.valid }
                            if (frame == null || !lease.valid) { clock.suspend(); return@withSurface }
                            frameCount++
                            if (frameCount == 1L || frameCount % 120L == 0L)
                                println("[demo] frame $frameCount rendered (${frame.extent.width}x${frame.extent.height}, particles=${current.count}, paused=${requested.paused}, delta=${delta}s)")
                            val fingerprint = if (controller.evidence.wantsFingerprint) particleFingerprint(session.device, current) else null
                            controller.evidence.publish(DemoEvidenceSnapshot(
                                sessionId = sessionId, phase = controller.state.value.phase,
                                backend = checkNotNull(backend).name, adapter = info.description,
                                count = current.count, paused = requested.paused, resetGeneration = sceneBook.resetGeneration,
                                physicalExtent = frame.extent, surfaceGeneration = generation,
                                frameCount = frameCount, simulationFingerprint = fingerprint,
                                deviceCreations = 1, surfaceCreations = surfaceCreations,
                            ))
                        }
                        delay(1)
                    }
                } catch (caught: Throwable) { applicationFailure = caught; throw caught }
                finally {
                    demoCleanup(applicationFailure, {
                        controller.withSurface {
                            demoCleanup(null,
                                { controller.releasePresentation?.invoke() },
                                { controller.releasePresentation = null; book?.close() },
                            )
                        }
                    })
                }
            }
        }
    } catch (caught: Throwable) { failure = caught; throw caught }
    finally {
        // Shutdown begins after application admission and scene cleanup have ended.
        demoCleanup(failure,
            { presented?.shutdown() },
            { presented?.session?.let(controller::sessionClosed) },
        )
    }
}

/** Tries once, under the frame lock, to open the presented surface for the current lease;
 *  [onOpened] records the session where retirement must be registered before any queued
 *  command can observe it. A vanished view leaves the result unset so the caller retries. */
private suspend fun openPresentedSession(
    controller: DemoSessionController,
    onOpened: (OpenedPresentation) -> Unit,
) {
    controller.surface.first { it?.valid == true }
    controller.withSurface { lease ->
        if (lease == null || !lease.valid) return@withSurface
        lease.pixelExtent()
        try {
            val extension = Dawn4kWebGpuToolkitExtension(dawnConfig = DawnConfig(lease.backend))
            val opened = openDawnSurface(lease.target, DawnSessionOptions(), demoPresentationOptions(), extension)
            controller.sessionOpened(opened.session)
            onOpened(OpenedPresentation(opened, extension, lease.backend, lease.generation))
        } catch (caught: Throwable) {
            // A disappearing view is normal; its rollback still owns any retained target.
            if (lease.valid || caught is CancellationException) throw caught
        }
    }
}

private suspend fun renderLoop(session: Session, presentation: DawnPresentation,
    lease: DemoSurfaceLease, controls: ParticleControls) {
    val format = checkNotNull(presentation.configuration.value).format
    val book = ParticleSceneBook(session, format, controls.state.value.count, controls.state.value.resetGeneration)
    println("[demo] scene ready — starting render loop")
    val clock = ParticleFrameClock()
    var frameCount = 0L
    var previousExtent: PixelExtent? = null
    var failure: Throwable? = null
    try {
        while (coroutineContext.isActive) {
            requireDemoReady(session)
            val requested = controls.state.value
            val scene = book.reconcile(requested)
            val extent = lease.pixelExtent()
            if (extent.width <= 0 || extent.height <= 0) { clock.suspend(); delay(16); continue }
            val delta = clock.advance(requested, demoMonotonicNanos())
            if (previousExtent != extent) {
                println("[demo] configuring surface ${extent.width}x${extent.height}")
                previousExtent = extent
            }
            val frame = renderFrame(session, presentation, scene, delta) { coroutineContext.ensureActive(); true }
            if (frame == null) { clock.suspend(); delay(16); continue }
            frameCount++
            if (frameCount == 1L || frameCount % 120L == 0L)
                println("[demo] frame $frameCount rendered (${extent.width}x${extent.height}, particles=${scene.count}, paused=${requested.paused}, delta=${delta}s)")
            delay(1)
        }
    } catch (caught: Throwable) { failure = caught; throw caught }
    finally { demoCleanup(failure, { session.queue.onSubmittedWorkDone().getOrThrow() }, { book.close() }) }
}

private fun demoPresentationOptions(format: GPUTextureFormat? = null) =
    DawnPresentationOptions(requiredFormat = format, requiredPresentMode = DawnPresentMode.Fifo)

private fun requireDemoReady(session: Session) {
    when (session.state.value) {
        SessionState.Ready -> Unit
        SessionState.Lost -> error("device lost; the admitted work carries the reason")
        SessionState.Failed -> error("GPU session failed; see the session log")
        else -> error("GPU session is no longer ready: ${session.state.value}")
    }
}

/**
 * Runs [block] on the session's execution owner, the thread Dawn is driven from. Every call
 * that touches the device, the queue or the surface belongs there: issued from another thread
 * while the owner encodes, it races Dawn's own work — on Metal that race aborted a test run
 * inside `Buffer::Initialize`, for a buffer created from a worker-thread coroutine.
 */
private suspend fun <T> onGpuOwner(presented: DawnPresentedSession, block: suspend () -> T): T =
    withContext(checkNotNull(presented.session.executionOwner) { "the session pins no execution owner" }) { block() }

private suspend fun demoCleanup(primary: Throwable?, vararg actions: suspend () -> Unit) = withContext(NonCancellable) {
    var first = primary
    for (action in actions) {
        try { action() }
        catch (failure: Throwable) {
            if (first == null) first = failure else if (failure !== first) first.addSuppressed(failure)
        }
    }
    if (primary == null) first?.let { throw it }
}
