package org.graphiks.dawn4k.mapper

import org.graphiks.dawn4k.DawnToggles
import org.graphiks.dawn4k.native.WGPUDawnTogglesDescriptor
import org.graphiks.dawn4k.native.WGPUSType_DawnTogglesDescriptor
import org.graphiks.kffi.MemoryAllocator

/**
 * Allocates the `WGPUDawnTogglesDescriptor` for [names] (`WGPU_DAWN_TOGGLES_DESCRIPTOR_INIT`
 * equivalent): the sType-chained struct plus one string view per toggle name, all inside
 * [this] allocator's arena, consumed by the native creation call.
 */
internal fun MemoryAllocator.allocateDawnTogglesDescriptor(names: List<String>): WGPUDawnTogglesDescriptor {
    val native = WGPUDawnTogglesDescriptor.allocate(this)
    native.chain.next = null
    native.chain.sType = WGPUSType_DawnTogglesDescriptor
    native.enabledToggleCount = names.size.toULong()
    // Dawn reads `const char* const*` (dawn/webgpu.h): a C array of 8-byte pointers to
    // NUL-terminated strings — NOT an array of 16-byte `WGPUStringView` structs (Dawn would
    // read the first slot's `length` field as the second pointer and crash in strlen).
    native.enabledToggles = if (names.isEmpty()) null
    else bufferOfAddresses(names.map { allocateFrom(it).handler }).handler
    native.disabledToggleCount = 0uL
    native.disabledToggles = null
    return native
}

/** The toggles of [config] at the [level]-descriptor level, as the chained descriptor or `null`. */
internal fun MemoryAllocator.allocateDawnTogglesOrNull(config: DawnToggles, level: ToggleLevel): WGPUDawnTogglesDescriptor? {
    val names = when (level) {
        ToggleLevel.INSTANCE -> config.instance
        ToggleLevel.ADAPTER -> config.adapter
        ToggleLevel.DEVICE -> config.device
    }
    return if (names.isEmpty()) null else allocateDawnTogglesDescriptor(names)
}

internal enum class ToggleLevel { INSTANCE, ADAPTER, DEVICE }
