package org.graphiks.dawn4k.webgpu.toolkit

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.graphiks.dawn4k.webgpu.toolkit.testing.ToolkitGpuEnvironment
import kotlin.test.assertEquals
import kotlin.test.Test
import kotlin.test.assertTrue

/** The accessor is session-bound and answers the device's negotiated Dawn-extended vocabulary. */
class DawnSessionDawnFeaturesGpuTest {
    @Test fun dawnFeaturesReportsTheSessionDeviceVocabulary() = runBlocking {
        val extension = ToolkitGpuEnvironment.extension()
        ToolkitGpuEnvironment.withGpuSession(extension) { session ->
            session.run {
                withContext(checkNotNull(session.executionOwner) { "the session pins no execution owner" }) {
                    // Without an explicit Dawn device request (toolkit-core's SessionConfig does not
                    // carry the extended vocabulary yet), the negotiated set is empty: the accessor
                    // answers the device's real vocabulary, never an assumed one.
                    assertEquals(emptySet(), extension.dawnFeatures(session),
                        "the default toolkit device request negotiated Dawn-extended features")
                }
            }
        }
    }
}
