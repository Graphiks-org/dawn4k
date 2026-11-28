package org.graphiks.dawn4k.mapper

import org.graphiks.dawn4k.DawnFeatureName

import org.graphiks.dawn4k.native.WGPUSupportedFeatures
import org.graphiks.dawn4k.native.wgpuSupportedFeaturesFreeMembers
import org.graphiks.kffi.MemoryAllocator
import org.graphiks.kffi.MemoryBuffer
import org.graphiks.kffi.NativeAddress
import org.graphiks.webgpu.GPUFeatureName
import org.graphiks.webgpu.GPUSupportedFeatures

/**
 * Copies the borrowed native feature list into a Kotlin-owned set. Must run
 * before the caller frees the snapshot's members
 * ([wgpuSupportedFeaturesFreeMembers]) and leaves the borrowed struct
 * untouched.
 */
internal fun copySupportedFeatures(features: WGPUSupportedFeatures): GPUSupportedFeatures {
    val count = features.featureCount
    val base = features.features ?: return emptySet()
    if (count == 0uL) return emptySet()
    if (count > Int.MAX_VALUE.toULong()) {
        throw IllegalStateException("the native feature list count $count is not representable")
    }
    val values = UIntArray(count.toInt())
    MemoryBuffer(base, count * 4uL).readUInts(values)
    // Dawn-internal and experimental names outside the public vocabulary are omitted.
    return values.mapNotNull { GPUFeatureName.of(it) }.toSet()
}

/**
 * The Dawn-extended vocabulary (`DawnFeatureName`), unfiltered: every native name the adapter or
 * device reports that the extended enum knows, ignoring unknown codes like the standard copy does.
 */
internal fun copyDawnFeatures(features: WGPUSupportedFeatures): Set<DawnFeatureName> {
    val count = features.featureCount
    val base = features.features ?: return emptySet()
    if (count == 0uL) return emptySet()
    if (count > Int.MAX_VALUE.toULong()) {
        throw IllegalStateException("the native feature list count $count is not representable")
    }
    val values = UIntArray(count.toInt())
    MemoryBuffer(base, count * 4uL).readUInts(values)
    return values.mapNotNull { DawnFeatureName.of(it) }.toSet()
}

/**
 * Allocates the `requiredFeatures` array of a device request from the
 * contract's names, in order; null when no feature is required (the C default
 * `NULL` + count 0). The array lives in [this] allocator's arena, consumed by
 * the native request call.
 */
internal fun MemoryAllocator.allocateRequiredFeatures(features: List<GPUFeatureName>): NativeAddress? =
    allocateRequiredFeatureCodes(features.map { it.value })

/** Same allocation from raw native codes — the Dawn-extended vocabulary path. */
internal fun MemoryAllocator.allocateRequiredFeatureCodes(codes: List<UInt>): NativeAddress? {
    if (codes.isEmpty()) return null
    val buffer = allocateBuffer(codes.size.toULong() * 4uL)
    buffer.writeUInts(codes.toUIntArray())
    return buffer.handler
}
