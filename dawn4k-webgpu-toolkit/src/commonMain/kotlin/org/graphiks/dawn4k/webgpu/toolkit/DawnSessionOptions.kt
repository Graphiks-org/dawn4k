package org.graphiks.dawn4k.webgpu.toolkit

import org.graphiks.dawn4k.DawnConfig
import org.graphiks.webgpu.GPUDeviceDescriptor
import org.graphiks.webgpu.GPURequestAdapterOptions
import org.graphiks.webgpu.toolkit.Session
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The pause between two pump iterations, unless the session options or the extension name one. */
internal val DEFAULT_PROGRESS_INTERVAL: Duration = 1.milliseconds

/** How Dawn events progress once a session runs. */
sealed interface DawnExecutionMode {
    /** Drives event progression for the session; `null` (only [Managed]) makes the session create a dedicated owner. */
    val owner: DawnExecutionOwner?

    /** The toolkit pumps Dawn events on [owner]: borrowed when supplied, a session-owned dedicated dispatcher otherwise. */
    data class Managed(override val owner: DawnExecutionOwner? = null) : DawnExecutionMode

    /**
     * The application drives idle-time progression through [Session.manualProgress], from one
     * driver on [owner]. The toolkit still pumps while Dawn work is in flight — startup
     * requests, any wait on a native callback, teardown — and sleeps otherwise: a device lost
     * at rest is observed by the application's next `processEvents()` or its next request.
     */
    data class Manual(override val owner: DawnExecutionOwner) : DawnExecutionMode
}

/**
 * Options for opening a session. Every timeout bounds one attempt, not the whole
 * operation: a timed-out shutdown keeps its handles for a retry, and a failed
 * startup may additionally wait up to [shutdownTimeout] for rollback.
 *
 * Every option applies to a session opened without an extension, and the per-session
 * ones — the timeouts, the device descriptor and the adapter options — apply to every
 * session. The three that describe the Dawn context and its progression — [config],
 * [execution] and [progressInterval] — are what the entry points build their extension
 * from; a caller that supplies its own [Dawn4kWebGpuToolkitExtension] configured the
 * context there instead, and the extension is what the session runs on.
 */
data class DawnSessionOptions(
    /**
     * Backend configuration used to create the session's Dawn context: the backend, Dawn's
     * implicit device synchronization and the toggle chains. Applies when the session opens
     * without an extension; otherwise the extension's `dawnConfig` is the one in effect.
     */
    val config: DawnConfig = DawnConfig(),
    /**
     * WebGPU options applied when the session requests its adapter: the power preference,
     * the fallback flag and the feature level reach Dawn as written. `null` leaves the
     * choice to the toolkit's default hints.
     */
    val adapterOptions: GPURequestAdapterOptions? = null,
    /** Optional descriptor applied when requesting the session's device. */
    val deviceDescriptor: GPUDeviceDescriptor? = null,
    /**
     * Event progression policy; see [DawnExecutionMode]. Selects the progression when the
     * session opens without an extension; otherwise the extension's execution mode applies.
     */
    val execution: DawnExecutionMode = DawnExecutionMode.Managed(),
    /** Deadline for one startup attempt: context, adapter, device and target attachment. */
    val startupTimeout: Duration = 10.seconds,
    /** Deadline for one shutdown attempt; a timeout leaves handles alive and retryable. */
    val shutdownTimeout: Duration = 10.seconds,
    /**
     * Pause between two iterations of the pump that drives a session's Dawn events. Applies
     * when the session opens without an extension; otherwise the extension's interval applies.
     *
     * A native callback settles on the iteration after it arrives, and a request needs
     * several callbacks: keep the interval far below [startupTimeout] and [shutdownTimeout],
     * or the requests they bound settle slower than the pump that must deliver them.
     */
    val progressInterval: Duration = DEFAULT_PROGRESS_INTERVAL,
) {
    init {
        require(startupTimeout.isFinite() && startupTimeout > Duration.ZERO) { "startupTimeout must be positive and finite" }
        require(shutdownTimeout.isFinite() && shutdownTimeout > Duration.ZERO) { "shutdownTimeout must be positive and finite" }
        require(progressInterval.isFinite() && progressInterval > Duration.ZERO) { "progressInterval must be positive and finite" }
    }
}

/**
 * The extension the dawn4k entry points open when the caller supplies none: the session's
 * [DawnConfig], [DawnExecutionMode] and pump interval come from [DawnSessionOptions], so the
 * options alone describe the Dawn context the session runs on.
 */
internal fun DawnSessionOptions.defaultExtension(): Dawn4kWebGpuToolkitExtension =
    Dawn4kWebGpuToolkitExtension(
        dawnConfig = config,
        execution = execution,
        progressInterval = progressInterval,
    )
