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
}
