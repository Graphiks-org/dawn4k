package org.graphiks.dawn4k.mapper

import org.graphiks.dawn4k.DawnToggles
import org.graphiks.dawn4k.native.WGPUDawnTogglesDescriptor
import org.graphiks.dawn4k.native.WGPUSType_DawnTogglesDescriptor
import org.graphiks.dawn4k.native.WGPUStringView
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
    native.enabledToggles = if (names.isEmpty()) null
    else WGPUStringView.allocateArray(this, names.size.toUInt()) { index, view ->
        view.initFrom(names[index.toInt()], this)
    }.handler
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
