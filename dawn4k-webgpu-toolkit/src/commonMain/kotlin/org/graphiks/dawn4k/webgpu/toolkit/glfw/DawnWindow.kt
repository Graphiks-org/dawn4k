package org.graphiks.dawn4k.webgpu.toolkit.glfw

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.graphiks.dawn4k.webgpu.toolkit.*
import org.graphiks.dawn4k.webgpu.toolkit.surface.*
import org.graphiks.dawn4k.webgpu.toolkit.glfw.internal.*
import org.graphiks.webgpu.toolkit.Session

internal interface WindowSession {
    val session: Session
    val presentation: DawnPresentation
    val surfaceTarget: DawnSurfaceTarget
    suspend fun shutdown()
}

private class PresentedWindowSession(private val presented: DawnPresentedSession) : WindowSession {
    override val session get() = presented.session
    override val presentation get() = presented.presentation
    override val surfaceTarget get() = presented.surfaceTarget
    override suspend fun shutdown() = presented.shutdown()
}

class DawnWindow internal constructor(
    private val main: DawnMainThreadLoop,
    private val native: NativeWindowLease,
    private val presented: WindowSession,
) {
    private val closed = atomic(false)
    private val closing = Mutex()
    /** The canonical session this window presents through; GPU work runs under `session.run`. */
    val session: Session get() = presented.session
    val presentation: DawnPresentation get() = presented.presentation
    val extent = native.state.extent
    val events = native.state.events
    /** The surface this window presents to; retain it to draw through another toolkit. */
    val surfaceTarget: DawnSurfaceTarget get() { check(!closed.value); native.requireLive(); return presented.surfaceTarget }
    /** The platform window handle (GLFWwindow*), valid until the window closes. */
    val nativeHandle: Long get() { check(!closed.value); native.requireLive(); return native.handle }

    /** Requests a content size in window coordinates; [extent] reports the resulting framebuffer pixels. */
    suspend fun resize(width: Int, height: Int) {
        require(width > 0 && height > 0) { "window dimensions must be positive" }
        main.owner.onOwner {
            check(!closed.value) { "window is closed" }
            native.requireLive()
            main.backend.resizeWindow(native.handle, width, height)
        }
    }

    suspend fun requestClose() = main.owner.onOwner {
        check(!closed.value) { "window is closed" }
        native.requireLive()
        main.backend.requestClose(native.handle)
        // Sole emitter of the terminal event: the backend only invalidates + sets the
        // should-close flag (see GlfwBackend.requestClose); the close button reaches this
        // same state guard through the backend's window-close callback.
        native.state.event(DawnWindowEvent.CloseRequested)
    }

    suspend fun shutdown() {
        if (closed.value) return
        // Keep the caller's admission marker: the core rejects shutdown from its own GPU block.
        presented.shutdown()
        withContext(NonCancellable) {
            closing.withLock {
                if (!closed.value) main.owner.onOwner {
                    native.retire()
                    closed.value = true
                    main.unregister(this@DawnWindow)
                }
            }
        }
    }
}

internal class WindowSurfaceState(backend: GlfwBackend, handle: Long) {
    private val size = MutableStateFlow(backend.pixelExtent(handle))
    val extent = size.asStateFlow()
    // Native callbacks cannot suspend. Drop old input so the terminal event always enters
    // the buffer; no later event can evict it, and new collectors receive its replay.
    private val notifications = MutableSharedFlow<DawnWindowEvent>(
        replay = 1, extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events = notifications.asSharedFlow()
    private var closeRequested = false

    fun event(event: DawnWindowEvent) {
        if (closeRequested) return
        if (event is DawnWindowEvent.Resized) size.value = event.extent
        if (event == DawnWindowEvent.CloseRequested) closeRequested = true
        notifications.tryEmit(event)
    }
}

internal class NativeWindowLease(
    private val backend: GlfwBackend,
    val handle: Long,
    private val runtime: GlfwRuntime.Lease,
) {
    val state = WindowSurfaceState(backend, handle)
    private val destroyed = atomic(false)
    private var retired = false
    private val mutex = Mutex()

    fun requireLive() { check(!destroyed.value) { "window has been destroyed" } }

    // Inline mutex guard rather than SharedRetirement: this body must keep running inside the
    // caller's platform-owner admission (GlfwBackend entry points stay on the process main
    // thread), and a failed attempt resumes from [destroyed] instead of restarting the body.
    suspend fun retire() = mutex.withLock {
        if (!retired) {
            if (!destroyed.value) {
                backend.awaitTargetRetirement(handle)
                backend.destroyWindow(handle)
                destroyed.value = true
            }
            runtime.retire()
            retired = true
        }
    }
}

/**
 * Opens a GLFW window on [mainThread] presenting through a dawn4k session. Without
 * [extension], the session runs on the one [sessionOptions] describe — its Dawn context
 * configuration, its event progression and its pump interval — exactly like
 * [openDawnSurface]; with one, the extension is the context the session runs on.
 */
suspend fun openDawnWindow(
    windowOptions: DawnWindowOptions = DawnWindowOptions(),
    sessionOptions: DawnSessionOptions = DawnSessionOptions(),
    presentationOptions: DawnPresentationOptions = DawnPresentationOptions(),
    mainThread: DawnMainThreadLoop,
    extension: Dawn4kWebGpuToolkitExtension = sessionOptions.defaultExtension(),
): DawnWindow = openDawnWindow(windowOptions, sessionOptions, presentationOptions, mainThread) { target, sessionOptions, presentationOptions ->
    openDawnSurface(target, sessionOptions, presentationOptions, extension)
}

internal suspend fun openDawnWindow(
    windowOptions: DawnWindowOptions,
    sessionOptions: DawnSessionOptions,
    presentationOptions: DawnPresentationOptions,
    mainThread: DawnMainThreadLoop,
    openSurface: suspend (DawnSurfaceTarget, DawnSessionOptions, DawnPresentationOptions) -> DawnPresentedSession,
): DawnWindow {
    var lease: NativeWindowLease? = null
    var runtime: GlfwRuntime.Lease? = null
    var presented: DawnPresentedSession? = null
    var allocatedHandle = 0L
    var unleasedWindowDestroyed = false
    try {
        mainThread.owner.onOwner {
            runtime = mainThread.runtime.acquire(windowOptions.runtimeOwnership)
            val handle = mainThread.backend.createWindow(windowOptions)
            allocatedHandle = handle
            check(handle != 0L) { "GLFW returned no window" }
            lease = NativeWindowLease(mainThread.backend, handle, checkNotNull(runtime))
        }
        val native = checkNotNull(lease)
        val target = mainThread.owner.onOwner { mainThread.backend.surfaceTarget(native.handle) }
        presented = openSurface(target, sessionOptions, presentationOptions)
        val window = DawnWindow(mainThread, native, PresentedWindowSession(presented))
        mainThread.owner.onOwner {
            mainThread.backend.setEventSink(native.handle, native.state::event)
            mainThread.register(window)
        }
        return window
    } catch (failure: Throwable) {
        withContext(NonCancellable) {
            mainThread.retireFailedStartup {
                presented?.session?.manualProgress?.stop()
                presented?.shutdown()
                val acquired = lease
                if (acquired != null) acquired.retire() else {
                    if (allocatedHandle != 0L && !unleasedWindowDestroyed) {
                        mainThread.backend.awaitTargetRetirement(allocatedHandle)
                        mainThread.backend.destroyWindow(allocatedHandle)
                        unleasedWindowDestroyed = true
                    }
                    runtime?.retire()
                }
            }
        }
        throw failure
    }
}

/**
 * The scoped form of [openDawnWindow]: every exit stops manual progress first and then
 * shuts the window and its session down, so neither outlives [block]. Without [extension],
 * the session runs on the one [sessionOptions] describe, exactly like [openDawnWindow].
 */
suspend fun <T> withDawnWindow(
    windowOptions: DawnWindowOptions = DawnWindowOptions(),
    sessionOptions: DawnSessionOptions = DawnSessionOptions(),
    presentationOptions: DawnPresentationOptions = DawnPresentationOptions(),
    extension: Dawn4kWebGpuToolkitExtension = sessionOptions.defaultExtension(),
    block: suspend CoroutineScope.(Session, DawnWindow, DawnPresentation) -> T,
): T = DawnMainThreadLoop.run { main ->
    val window = openDawnWindow(windowOptions, sessionOptions, presentationOptions, main, extension)
    withToolkitShutdown(
        stopProgress = { window.session.manualProgress?.stop() },
        shutdown = { window.shutdown() },
    ) {
        window.session.run {
            withContext(checkNotNull(window.session.executionOwner) { "the session pins no execution owner" }) {
                coroutineScope { block(window.session, window, window.presentation) }
            }
        }
    }
}
