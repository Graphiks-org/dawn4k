package org.graphiks.dawn4k

import kotlinx.coroutines.runBlocking
import org.graphiks.webgpu.GPUFeatureName
import org.graphiks.dawn4k.testing.gpuTestEnvironment
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Toggles reach the native instance/adapter/device descriptors: creation works with them set,
 * and the unsafe-API gate is diagnosable from the consumer side.
 */
class DawnTogglesGpuTest {
    @Test fun togglesReachTheNativeDescriptors() = runBlocking {
        if (!gpuTestEnvironment("DawnTogglesGpuTest.togglesReachTheNativeDescriptors")) return@runBlocking
        val config = DawnConfig(
            toggles = DawnToggles(
                instance = listOf("allow_unsafe_apis"),
                adapter = listOf("allow_unsafe_apis"),
            ),
        )
        DawnContext.create(config).useWithProgress { context ->
            val adapter = context.requestAdapter().getOrThrow()
            adapter.use {
                // Verdict for the DualSourceBlending investigation (testskia A/B, 28/11/2026).
                println("DIAGNOSTIC DualSourceBlending with allow_unsafe_apis: " +
                    (GPUFeatureName.DualSourceBlending in adapter.features))
                println("DIAGNOSTIC extended features with allow_unsafe_apis: " +
                    (adapter as DawnAdapter).dawnFeatures)
                // Device-level toggles ride the request descriptor.
                val device = (adapter as DawnAdapter)
                    .requestDevice(deviceToggles = listOf("disable_robustness")).getOrThrow() as DawnDevice
                device.use {
                    assertTrue(device.features.isNotEmpty(), "the toggled device is unusable")
                }
            }
        }
    }

    /**
     * Regression guard for the toggles array layout: Dawn reads `const char* const*` — a C array
     * of 8-byte pointers — so more than one toggle per descriptor level must reach it intact
     * (the historical bug filled the field with 16-byte `WGPUStringView` structs and Dawn read
     * the first slot's `length` as the second pointer, crashing in strlen).
     */
    @Test fun multipleTogglesPerLevelReachTheDescriptors() = runBlocking {
        if (!gpuTestEnvironment("DawnTogglesGpuTest.multipleTogglesPerLevelReachTheDescriptors")) return@runBlocking
        val config = DawnConfig(
            toggles = DawnToggles(
                instance = listOf("allow_unsafe_apis", "skip_validation"),
                adapter = listOf("allow_unsafe_apis", "disable_robustness"),
            ),
        )
        DawnContext.create(config).useWithProgress { context ->
            val adapter = context.requestAdapter().getOrThrow() as DawnAdapter
            adapter.use {
                assertTrue(adapter.features.isNotEmpty(), "the adapter with 2 instance+adapter toggles is unusable")
                val device = adapter.requestDevice(
                    deviceToggles = listOf("disable_robustness", "skip_validation"),
                ).getOrThrow() as DawnDevice
                device.use {
                    assertTrue(device.features.isNotEmpty(), "the device with 2 toggles is unusable")
                }
            }
        }
    }
}
