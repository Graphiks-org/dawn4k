package org.graphiks.dawn4k.webgpu.toolkit

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import org.graphiks.dawn4k.DawnConfig
import org.graphiks.dawn4k.webgpu.toolkit.internal.Dawn4kToolkitInstance
import org.graphiks.webgpu.GPUFeatureLevel
import org.graphiks.webgpu.GPUPowerPreference
import org.graphiks.webgpu.GPURequestAdapterOptions
import org.graphiks.webgpu.toolkit.AdapterHints
import org.graphiks.webgpu.toolkit.Progression
import org.graphiks.webgpu.toolkit.SessionConfig
import org.graphiks.webgpu.toolkit.SessionState

/**
 * [DawnSessionOptions] reaches the session: the context-level options build the extension the
 * dawn4k entry points open when the caller supplies none, and the adapter options reach the
 * adapter request ahead of the toolkit's hints.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DawnSessionOptionsJvmTest {

    private val ownerDispatcher = newSingleThreadContext("dawn4k-session-options-owner")

    @AfterTest
    fun tearDown() {
        ownerDispatcher.close()
    }

    @Test
    fun theDefaultExtensionDerivesFromTheSessionOptions() {
        val config = DawnConfig(implicitDeviceSynchronization = true)
        val owner = DawnExecutionOwner.borrow(ownerDispatcher)
        val options = DawnSessionOptions(
            config = config,
            execution = DawnExecutionMode.Manual(owner),
            progressInterval = 7.milliseconds,
        )
        val extension = options.defaultExtension()
        assertSame(config, extension.dawnConfig, "DawnSessionOptions.config must build the extension's context configuration")
        assertEquals(DawnExecutionMode.Manual(owner), extension.execution, "DawnSessionOptions.execution must select the progression")
        assertEquals(7.milliseconds, extension.progressInterval, "DawnSessionOptions.progressInterval must reach the pump")
    }

    @Test
    fun theDefaultOptionsBuildTheDefaultExtension() {
        val defaults = DawnSessionOptions().defaultExtension()
        assertEquals(Dawn4kWebGpuToolkitExtension().dawnConfig, defaults.dawnConfig)
        assertEquals(Dawn4kWebGpuToolkitExtension().execution, defaults.execution)
        assertEquals(Dawn4kWebGpuToolkitExtension().progressInterval, defaults.progressInterval)
        assertEquals(1.milliseconds, defaults.progressInterval)
    }

    @Test
    fun theDerivedExtensionOpensAManualInstanceOnTheBorrowedOwner() {
        val owner = DawnExecutionOwner.borrow(ownerDispatcher)
        val extension = DawnSessionOptions(execution = DawnExecutionMode.Manual(owner)).defaultExtension()
        extension.open(SessionConfig()).use {
            assertEquals(Progression.Manual, it.progression)
        }
    }

    @Test
    fun aNonPositiveProgressIntervalIsRejected() {
        for (invalid in listOf(0.milliseconds, (-1).milliseconds, Duration.INFINITE)) {
            assertRejectsProgressInterval { DawnSessionOptions(progressInterval = invalid) }
            assertRejectsProgressInterval { Dawn4kWebGpuToolkitExtension(progressInterval = invalid) }
        }
    }

    @Test
    fun theAdapterOptionsOfTheSessionTakePrecedenceOverTheHints() = runBlocking {
        val options = object : GPURequestAdapterOptions {
            override val featureLevel = GPUFeatureLevel.Core
            override val powerPreference: GPUPowerPreference = GPUPowerPreference.LowPower
            override val forceFallbackAdapter: Boolean = false
            override val xrCompatible: Boolean = false
        }
        val extension = Dawn4kWebGpuToolkitExtension()
        // Without session options the hints describe the request.
        val unconfigured = extension.open(SessionConfig()) as Dawn4kToolkitInstance
        try {
            assertNull(unconfigured.adapterRequestOptions(AdapterHints()), "empty hints describe no request options")
            assertEquals(GPUPowerPreference.LowPower, unconfigured.adapterRequestOptions(AdapterHints(powerPreference = GPUPowerPreference.LowPower))?.powerPreference)
        } finally {
            unconfigured.close()
        }
        // openDawnSession hands the session's adapter options to the instance it opens.
        val session = openDawnSession(extension, SessionConfig(), adapterOptions = options)
        try {
            val instance = extension.instanceOf(session)
            assertSame(options, instance.adapterRequestOptions(AdapterHints()), "the session's adapter options must reach the adapter request")
            assertSame(options, instance.adapterRequestOptions(AdapterHints(forceFallbackAdapter = true)), "ahead of the hints")
        } finally {
            session.manualProgress?.stop()
            session.shutdown()
        }
        assertEquals(SessionState.Closed, session.state.value, "a session opened with adapter options must release completely")
    }

    @Test
    fun hintsAndAdapterOptionsTogetherAreRejectedBeforeAnythingOpens() {
        val extension = Dawn4kWebGpuToolkitExtension()
        val options = object : GPURequestAdapterOptions {
            override val featureLevel = GPUFeatureLevel.Core
            override val powerPreference: GPUPowerPreference? = null
            override val forceFallbackAdapter: Boolean = false
            override val xrCompatible: Boolean = false
        }
        // The options take the request over, so a hint would drop without a word: refuse both.
        val failure = runCatching {
            runBlocking {
                openDawnSession(extension, SessionConfig(), hints = AdapterHints(forceFallbackAdapter = true), adapterOptions = options)
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException, "hints and adapter options together must be rejected: $failure")
        assertTrue("adapterOptions" in (failure.message ?: ""), "the failure must name adapterOptions: ${failure.message}")
        assertNull(extension.currentInstance(), "a rejected startup must open no instance")
        // The empty hints the entry points pass are fine next to adapter options.
        val session = runBlocking { openDawnSession(extension, SessionConfig(), adapterOptions = options) }
        try {
            assertEquals(SessionState.Ready, session.state.value)
        } finally {
            session.manualProgress?.stop()
            runBlocking { session.shutdown() }
        }
    }

    /** The block must fail with an argument error naming the interval it rejected. */
    private fun assertRejectsProgressInterval(block: () -> Unit) {
        val failure = assertFailsWith<IllegalArgumentException> { block() }
        assertTrue("progressInterval" in (failure.message ?: ""), "the failure must name progressInterval: ${failure.message}")
    }
}
