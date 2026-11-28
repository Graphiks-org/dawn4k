package org.graphiks.dawn4k

import kotlinx.coroutines.runBlocking
import org.graphiks.dawn4k.internal.DawnRequestDeviceException
import org.graphiks.dawn4k.testing.gpuTestEnvironment
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A device request naming Dawn-extended features must negotiate the ones the adapter supports
 * and fail cleanly — with a naming error, never a silent drop — on the others.
 */
class DawnFeatureRequestGpuTest {
    @Test fun extendedFeaturesNegotiateAndUnsupportedOnesFailCleanly() = runBlocking {
        if (!gpuTestEnvironment("DawnFeatureRequestGpuTest.extendedFeaturesNegotiateAndUnsupportedOnesFailCleanly")) return@runBlocking
        DawnContext.create().useWithProgress { context ->
            val adapter = context.requestAdapter().getOrThrow()
            adapter.use {
                val supported = (adapter as DawnAdapter).dawnFeatures
                assertTrue(supported.isNotEmpty(), "the vocabulary test guarantees extended names here")
                // Negotiate one supported extended feature and find it on the device.
                val picked = supported.first()
                adapter.use {
                    val device = (adapter as DawnAdapter).requestDevice(dawnFeatures = listOf(picked)).getOrThrow() as DawnDevice
                    device.use {
                        assertTrue(picked in device.dawnFeatures,
                            "negotiated $picked missing from the device: ${device.dawnFeatures}")
                    }
                }
                // An unsupported extended name must fail the request with a naming error.
                val unsupported = DawnFeatureName.entries.first { it !in supported }
                val failure = (adapter as DawnAdapter).requestDevice(dawnFeatures = listOf(unsupported)).exceptionOrNull()
                assertIs<DawnRequestDeviceException>(failure)
                assertTrue(failure.message?.contains(unsupported.name) == true ||
                    failure.message?.contains("Invalid feature") == true,
                    "the error should name the rejected feature: ${failure.message}")
            }
        }
    }
}
