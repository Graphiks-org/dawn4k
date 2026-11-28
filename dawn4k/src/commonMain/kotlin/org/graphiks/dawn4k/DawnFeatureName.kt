package org.graphiks.dawn4k

/**
 * The Dawn-extended feature vocabulary of the shipped Dawn build: every `0x50000+` entry of the
 * generated `webgpu.h` constants, outside the standard `GPUFeatureName` set. These names are
 * Dawn-specific: they are negotiated like standard features, but consumers must gate their use
 * on backend and build support.
 *
 * The codes are anchored on the generated constants (`org.graphiks.dawn4k.native.WGPUFeatureName_…`)
 * by `DawnFeatureVocabularyTest`.
 */
enum class DawnFeatureName(val code: UInt) {
    DawnInternalUsages(0x50000u),
    DawnMultiPlanarFormats(0x50001u),
    DawnNative(0x50002u),
    ChromiumExperimentalTimestampQueryInsidePasses(0x50003u),
    ImplicitDeviceSynchronization(0x50004u),
    TransientAttachments(0x50006u),
    MsaaRenderToSingleSampled(0x50007u),
    D3D11MultithreadProtected(0x50008u),
    AngleTextureSharing(0x50009u),
    PixelLocalStorageCoherent(0x5000Au),
    PixelLocalStorageNonCoherent(0x5000Bu),
    Unorm16TextureFormats(0x5000Cu),
    MultiPlanarFormatExtendedUsages(0x5000Du),
    MultiPlanarFormatP010(0x5000Eu),
    HostMappedPointer(0x5000Fu),
    MultiPlanarRenderTargets(0x50010u),
    MultiPlanarFormatNv12a(0x50011u),
    FramebufferFetch(0x50012u),
    BufferMapExtendedUsages(0x50013u),
    AdapterPropertiesMemoryHeaps(0x50014u),
    AdapterPropertiesD3D(0x50015u),
    AdapterPropertiesVk(0x50016u),
    DawnFormatCapabilities(0x50017u),
    DawnDrmFormatCapabilities(0x50018u),
    MultiPlanarFormatNv16(0x50019u),
    MultiPlanarFormatNv24(0x5001Au),
    MultiPlanarFormatP210(0x5001Bu),
    MultiPlanarFormatP410(0x5001Cu),
    SharedTextureMemoryVkDedicatedAllocation(0x5001Du),
    SharedTextureMemoryAHardwareBuffer(0x5001Eu),
    SharedTextureMemoryDmaBuf(0x5001Fu),
    SharedTextureMemoryOpaqueFD(0x50020u),
    SharedTextureMemoryZirconHandle(0x50021u),
    SharedTextureMemoryDXGISharedHandle(0x50022u),
    SharedTextureMemoryD3D11Texture2D(0x50023u),
    SharedTextureMemoryIOSurface(0x50024u),
    SharedTextureMemoryEGLImage(0x50025u),
    SharedFenceVkSemaphoreOpaqueFD(0x50026u),
    SharedFenceSyncFD(0x50027u),
    SharedFenceVkSemaphoreZirconHandle(0x50028u),
    SharedFenceDXGISharedHandle(0x50029u),
    SharedFenceMTLSharedEvent(0x5002Au),
    SharedBufferMemoryD3D12Resource(0x5002Bu),
    StaticSamplers(0x5002Cu),
    YCbCrVulkanSamplers(0x5002Du),
    ShaderModuleCompilationOptions(0x5002Eu),
    DawnLoadResolveTexture(0x5002Fu),
    DawnPartialLoadResolveTexture(0x50030u),
    MultiDrawIndirect(0x50031u),
    DawnTexelCopyBufferRowAlignment(0x50032u),
    FlexibleTextureViews(0x50033u),
    ChromiumExperimentalSubgroupMatrix(0x50034u),
    SharedFenceEGLSync(0x50035u),
    DawnDeviceAllocatorControl(0x50036u),
    AdapterPropertiesWGPU(0x50037u),
    SharedBufferMemoryFromWindowsHandle(0x50038u),
    SharedTextureMemoryD3D12Resource(0x50039u),
    ChromiumExperimentalSamplingResourceTable(0x5003Au),
    AtomicVec2uMinMax(0x5003Bu),
    Unorm16FormatsForExternalTexture(0x5003Cu),
    OpaqueYCbCrAndroidForExternalTexture(0x5003Du),
    Unorm16Filterable(0x5003Eu),
    RenderPassRenderArea(0x5003Fu),
    AdapterPropertiesDrm(0x50040u),
    DawnAllowUndefinedLoadStoreOp(0x50041u),
    BufferMapWriteExtendedUsages(0x50042u),
    SharedBufferMemoryHostPointer(0x50043u),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }

        /** The Dawn-extended feature for this native `WGPUFeatureName` code, null outside the vocabulary. */
        fun of(code: UInt): DawnFeatureName? = byCode[code]
    }
}
