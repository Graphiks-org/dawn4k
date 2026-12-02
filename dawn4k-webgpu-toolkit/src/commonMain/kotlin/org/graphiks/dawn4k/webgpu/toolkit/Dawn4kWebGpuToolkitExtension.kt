package org.graphiks.dawn4k.webgpu.toolkit

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.sync.Mutex
import org.graphiks.dawn4k.DawnAdapter
import org.graphiks.dawn4k.DawnConfig
import org.graphiks.dawn4k.DawnContext
import org.graphiks.dawn4k.DawnDevice
import org.graphiks.dawn4k.DawnFeatureName
import org.graphiks.dawn4k.DawnQueue
import org.graphiks.dawn4k.DawnTexture
import org.graphiks.dawn4k.webgpu.toolkit.internal.Dawn4kToolkitInstance
import org.graphiks.webgpu.GPUTextureFormat
import org.graphiks.webgpu.GPUTextureUsage
import org.graphiks.webgpu.descriptors.Extent3D
import org.graphiks.webgpu.descriptors.TextureDescriptor
import org.graphiks.webgpu.toolkit.Progression
import org.graphiks.webgpu.toolkit.Session
import org.graphiks.webgpu.toolkit.SessionConfig
import org.graphiks.webgpu.toolkit.ToolkitInstance
import org.graphiks.webgpu.toolkit.WebGpuToolkitExtension
import kotlin.time.Duration

/**
 * Dawn4k implementation of the [WebGpuToolkitExtension] SPI.
 *
 * The extension fronts dawn4k's own Dawn context, so every toolkit session owns one context,
 * its adapters and its device.
 *
 * The progression follows the extension's [execution] mode. `Managed` (the default) creates
 * the Dawn context on a dedicated pinned thread — or on a caller-borrowed owner — and drives
 * its events there: a dawn4k context processes its events on the thread that created it, so
 * the toolkit's `Pumped` loop, which would pump from whatever coroutine it runs on, cannot be
 * used. `Manual` creates the context on a caller-provided pinned owner instead and arms
 * [Session.manualProgress]: the caller then drives `processEvents` from exactly one driver on
 * that same owner, which is what an embedded renderer driving frames from its own loop needs.
 * A `Manual` instance still pumps while Dawn work is in flight — startup requests, any wait on
 * a native callback, teardown — and sleeps otherwise: nothing wakes the owner at rest, and a
 * device lost at rest is observed by the application's next `processEvents()` or its next
 * request.
 *
 * A session opened without an extension runs on the one [DawnSessionOptions] describe; one
 * opened with this extension runs on the configuration given here.
 */
class Dawn4kWebGpuToolkitExtension(
    /**
     * Backend configuration of the Dawn context each session opens. The default picks the
     * platform backend; a test or an application chooses another one here.
     */
    internal val dawnConfig: DawnConfig = DawnConfig(),
    /**
     * Event progression of the sessions this extension opens; see [DawnExecutionMode].
     * The default (`Managed`) keeps the historical behavior: a dedicated owner thread with
     * the extension driving its own pump.
     */
    internal val execution: DawnExecutionMode = DawnExecutionMode.Managed(),
    /**
     * Pause between two iterations of the pump that drives a session's Dawn events. The
     * default keeps the owner responsive to a request between two frames; a longer pause
     * wakes the owner thread less often, at the cost of slower event settlement.
     */
    internal val progressInterval: Duration = DEFAULT_PROGRESS_INTERVAL,
) : WebGpuToolkitExtension {

    init {
        require(progressInterval.isFinite() && progressInterval > Duration.ZERO) { "progressInterval must be positive and finite" }
    }

    override val id: String = "dawn4k"

    /**
     * The instance opened most recently.
     *
     * A toolkit session publishes neither the instance it was opened from nor the Dawn context
     * that instance owns, but a dawn4k caller needs both. The toolkit opens the instance during
     * startup, before it runs the caller's block, so reading this inside that block yields the
     * session's own instance.
     */
    private val opened = SynchronizedObject()
    private var lastOpened: Dawn4kToolkitInstance? = null

    override fun open(config: SessionConfig): ToolkitInstance = when (val execution = execution) {
        is DawnExecutionMode.Managed -> {
            // A dawn4k context advances only when its events are processed, and it must be
            // driven from the thread that created it. The instance therefore owns a pinned
            // thread — dedicated, or borrowed from the caller — creates its context there and
            // pumps from it: `EventLoop` is the progression that says the extension drives its
            // own loop, so the toolkit neither pumps nor hands a driver over.
            val owner = execution.owner ?: DawnExecutionOwner.dedicated("dawn4k-toolkit")
            val context = owner.runBlocking { DawnContext.create(dawnConfig) }
            Dawn4kToolkitInstance(
                context = context,
                owner = owner,
                progression = Progression.EventLoop,
                sessionConfig = config,
                progressInterval = progressInterval,
            ).also {
                it.startPump()
                synchronized(opened) { lastOpened = it }
            }
        }
        is DawnExecutionMode.Manual -> {
            // `Manual` creates the context on the caller-provided pinned owner and arms
            // session.manualProgress: the caller may drive processEvents from exactly one
            // driver on that owner. The instance also keeps a cooperative pump on the owner
            // so bootstrap requests settle and release waits deliver even when the caller's
            // driver is idle — without it, a Manual session cannot progress to Ready nor
            // release (measured: startup timeout, then ShutdownTimedOut with leaked handles).
            val context = execution.owner.runBlocking { DawnContext.create(dawnConfig) }
            Dawn4kToolkitInstance(
                context = context,
                owner = execution.owner,
                progression = Progression.Manual,
                sessionConfig = config,
                progressInterval = progressInterval,
            ).also {
                it.startPump()
                synchronized(opened) { lastOpened = it }
            }
        }
    }

    /**
     * The instance behind the session that is currently starting, or `null` when this extension
     * has not opened one.
     */
    internal fun currentInstance(): Dawn4kToolkitInstance? = synchronized(opened) { lastOpened }

    /**
     * Serializes session startups through [openDawnSession], so the instance an attach records
     * is the one this very startup opened, never a concurrent one's. The instance is captured
     * in the startup's preparation phase; interleaving raw [org.graphiks.webgpu.toolkit.openSession]
     * startups with [openDawnSession] on the same extension is not supported — keep one startup
     * style per extension.
     */
    internal val startupMutex = Mutex()

    /** The sessions this extension bound to the instances they opened. */
    private val sessions = mutableMapOf<Session, Dawn4kToolkitInstance>()

    /** Binds [session] to the instance its startup opened. */
    internal fun attach(session: Session, instance: Dawn4kToolkitInstance) = synchronized(opened) {
        sessions[session] = instance
    }

    /** Releases the binding of a shut-down session, so the map holds only live sessions. */
    internal fun detach(session: Session) = synchronized(opened) {
        sessions.remove(session)
    }

    /** The instance [session] was opened with, or a failure naming the fix. */
    internal fun instanceOf(session: Session): Dawn4kToolkitInstance = synchronized(opened) {
        sessions[session]
    } ?: error("the session was not opened through openDawnSession; the dawn accessors need an attached session")

    /** The dawn context [session]'s instance owns, for retaining additional native surfaces. */
    fun dawnContext(session: Session): DawnContext = instanceOf(session).dawnContext

    /**
     * The adapter [session]'s device was requested from, or a failure before the request.
     */
    fun dawnAdapter(session: Session): DawnAdapter =
        checkNotNull(instanceOf(session).lastAdapter) { "the session has not requested an adapter yet" }

    /** The session's device as the dawn4k type it is. */
    fun dawnDevice(session: Session): DawnDevice {
        instanceOf(session)
        return session.device as DawnDevice
    }

    /** The Dawn-extended features [session]'s device negotiated, unfiltered by the standard set. */
    fun dawnFeatures(session: Session): Set<DawnFeatureName> =
        dawnDevice(session).dawnFeatures

    /** The session's primary queue as the dawn4k type it is. */
    fun dawnQueue(session: Session): DawnQueue {
        instanceOf(session)
        return session.queue as DawnQueue
    }

    /**
     * Creates an offscreen render texture owned by the caller, on [session]'s device.
     *
     * The texture belongs to the caller and must be closed after use; the session does not
     * track it. Rendering into it is the ordinary WebGPU path: encode a render pass with
     * [texture]'s view as the colour attachment, then copy it out if the caller needs the
     * pixels.
     */
    fun createRenderTexture(
        session: Session,
        width: UInt,
        height: UInt,
        format: GPUTextureFormat,
        usage: GPUTextureUsage = GPUTextureUsage.RenderAttachment or GPUTextureUsage.CopySrc,
    ): DawnTexture {
        require(width > 0u && height > 0u) { "render texture dimensions must be positive" }
        val device = session.device as DawnDevice
        return device.createTexture(
            TextureDescriptor(
                size = Extent3D(width, height),
                format = format,
                usage = usage,
            ),
        ) as DawnTexture
    }
}
