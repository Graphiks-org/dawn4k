package org.graphiks.dawn4k

/**
 * Runtime creation options.
 *
 * A null [backend] requests the default adapter; a requested backend is carried
 * into the native adapter request options.
 */
data class DawnConfig(
    val backend: DawnBackend? = null,
    /**
     * Opt into Dawn's native synchronization for concurrent non-encoding calls.
     *
     * Off, as in Dawn: the context's adapter, device, queue and every resource created from
     * them are then to be used from one thread at a time. Turn it on when another thread issues non-encoding calls — creating or
     * releasing buffers and textures, mapping, uploading — while one thread encodes: without
     * it such use is a data race inside Dawn, observed on Metal as the
     * `encodeSignalEvent:value: with uncommitted encoder` abort. The device then requests
     * Dawn's `ImplicitDeviceSynchronization` as a required feature; the adapter must support it.
     */
    val implicitDeviceSynchronization: Boolean = false,
    /** Dawn toggles, chained into the instance/adapter/device descriptors. */
    val toggles: DawnToggles = DawnToggles(),
)

/** The native backends Dawn can be asked for explicitly. */
enum class DawnBackend { Metal, Vulkan, D3D12 }
