package org.graphiks.dawn4k

import kotlinx.coroutines.runBlocking
import org.graphiks.dawn4k.native.WGPUFeatureName_BufferMapExtendedUsages
import org.graphiks.dawn4k.native.WGPUFeatureName_DawnAllowUndefinedLoadStoreOp
import org.graphiks.dawn4k.native.WGPUFeatureName_DawnLoadResolveTexture
import org.graphiks.dawn4k.native.WGPUFeatureName_DawnPartialLoadResolveTexture
import org.graphiks.dawn4k.native.WGPUFeatureName_DawnTexelCopyBufferRowAlignment
import org.graphiks.dawn4k.native.WGPUFeatureName_FramebufferFetch
import org.graphiks.dawn4k.native.WGPUFeatureName_ImplicitDeviceSynchronization
import org.graphiks.dawn4k.native.WGPUFeatureName_MSAARenderToSingleSampled
import org.graphiks.dawn4k.native.WGPUFeatureName_RenderPassRenderArea
import org.graphiks.dawn4k.native.WGPUFeatureName_TransientAttachments
import org.graphiks.dawn4k.native.WGPUFeatureName_Unorm16TextureFormats
import org.graphiks.dawn4k.testing.gpuTestEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Dawn-extended vocabulary mirrors the generated `webgpu.h` constants for the shipped
 * Dawn build: each entry's code is anchored against the native constant, and a real adapter
 * reports at least one extended name through the raw vocabulary.
 */
class DawnFeatureVocabularyTest {
    @Test fun codesMatchTheGeneratedWebgpuHConstants() {
        assertEquals(WGPUFeatureName_ImplicitDeviceSynchronization, DawnFeatureName.ImplicitDeviceSynchronization.code)
        assertEquals(WGPUFeatureName_TransientAttachments, DawnFeatureName.TransientAttachments.code)
        assertEquals(WGPUFeatureName_MSAARenderToSingleSampled, DawnFeatureName.MsaaRenderToSingleSampled.code)
        assertEquals(WGPUFeatureName_Unorm16TextureFormats, DawnFeatureName.Unorm16TextureFormats.code)
        assertEquals(WGPUFeatureName_FramebufferFetch, DawnFeatureName.FramebufferFetch.code)
        assertEquals(WGPUFeatureName_BufferMapExtendedUsages, DawnFeatureName.BufferMapExtendedUsages.code)
        assertEquals(WGPUFeatureName_DawnLoadResolveTexture, DawnFeatureName.DawnLoadResolveTexture.code)
        assertEquals(WGPUFeatureName_DawnPartialLoadResolveTexture, DawnFeatureName.DawnPartialLoadResolveTexture.code)
        assertEquals(WGPUFeatureName_DawnTexelCopyBufferRowAlignment, DawnFeatureName.DawnTexelCopyBufferRowAlignment.code)
        assertEquals(WGPUFeatureName_RenderPassRenderArea, DawnFeatureName.RenderPassRenderArea.code)
        assertEquals(WGPUFeatureName_DawnAllowUndefinedLoadStoreOp, DawnFeatureName.DawnAllowUndefinedLoadStoreOp.code)
    }
    @Test fun ofResolvesKnownCodesAndRejectsUnknownOnes() {
        assertEquals(DawnFeatureName.MsaaRenderToSingleSampled, DawnFeatureName.of(327687u))
        assertEquals(null, DawnFeatureName.of(0x60001u))
    }
    @Test fun realAdapterReportsExtendedNamesThroughTheRawVocabulary() = runBlocking {
        if (!gpuTestEnvironment("DawnFeatureVocabularyTest.realAdapterReportsExtendedNamesThroughTheRawVocabulary")) return@runBlocking
        DawnContext.create().useWithProgress { context ->
            val adapter = context.requestAdapter().getOrThrow()
            adapter.use {
                val extended = (adapter as DawnAdapter).dawnFeatures
                assertTrue(extended.isNotEmpty(), "a real adapter reports no Dawn-extended feature")
            }
        }
    }
}
