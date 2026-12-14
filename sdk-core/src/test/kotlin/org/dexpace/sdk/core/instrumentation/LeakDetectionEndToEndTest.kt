/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.sse.SseStream
import org.dexpace.sdk.core.instrumentation.LeakTesting.awaitUntil
import org.dexpace.sdk.core.instrumentation.LeakTesting.leakWarnings
import org.dexpace.sdk.core.instrumentation.LeakTesting.recordingSettings
import org.dexpace.sdk.core.instrumentation.LeakTesting.resourceOf
import org.dexpace.sdk.core.instrumentation.LeakTesting.withLeakDetection
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import java.lang.ref.WeakReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * End-to-end wiring of the leak detector into [ResponseBody.create] and [SseStream]. Each test
 * enables detection process-wide through the internal settings seam. It creates resources only
 * on the test thread inside that window, so every tracked resource reports to this test's fake
 * logger.
 */
class LeakDetectionEndToEndTest {
    @BeforeTest
    fun installProvider() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `an unclosed ResponseBody that is dropped produces exactly one WARN`() {
        val (fake, settings) = recordingSettings()
        val baseline = LeakDetector.liveCount()

        withLeakDetection(settings) { createBody(close = false) }

        awaitUntil("the ResponseBody leak report") { leakWarnings(fake).isNotEmpty() }
        assertEquals(listOf<Any?>("ResponseBody"), leakWarnings(fake).map(LeakTesting::resourceOf))
        // Deregistered by the reaper, so no second report can follow.
        assertEquals(baseline, LeakDetector.liveCount())
    }

    @Test
    fun `a closed ResponseBody produces no WARN`() {
        val (fake, settings) = recordingSettings()
        val baseline = LeakDetector.liveCount()

        val closed = withLeakDetection(settings) { createBody(close = true) }
        assertEquals(baseline, LeakDetector.liveCount(), "close() must deregister the body")
        awaitUntil("the closed body to be collected") { closed.get() == null }

        // An unclosed control body proves reports were flowing while the closed one was collected.
        withLeakDetection(settings) { createBody(close = false) }
        awaitUntil("the control leak report") { leakWarnings(fake).isNotEmpty() }

        assertEquals(1, leakWarnings(fake).size, "only the unclosed control body may be reported")
        assertEquals(baseline, LeakDetector.liveCount())
    }

    @Test
    fun `bodies created while detection is disabled are not tracked`() {
        val baseline = LeakDetector.liveCount()
        withLeakDetection(null) { createBody(close = false) }
        assertEquals(baseline, LeakDetector.liveCount())
    }

    @Test
    fun `an SseStream dropped without close is reported along with its body`() {
        val (fake, settings) = recordingSettings()

        withLeakDetection(settings) { openStream(consume = false) }

        awaitUntil("both leak reports") { leakWarnings(fake).size >= 2 }
        assertEquals(setOf<Any?>("SseStream", "ResponseBody"), leakWarnings(fake).map(LeakTesting::resourceOf).toSet())
        assertEquals(2, leakWarnings(fake).size)
    }

    @Test
    fun `an SseStream released at end of stream deregisters itself and its body`() {
        val (fake, settings) = recordingSettings()
        val baseline = LeakDetector.liveCount()

        withLeakDetection(settings) { openStream(consume = true) }

        assertEquals(baseline, LeakDetector.liveCount())
        assertNull(leakWarnings(fake).firstOrNull())
    }

    @Test
    fun `an explicitly closed SseStream deregisters itself and its body`() {
        val (_, settings) = recordingSettings()
        val baseline = LeakDetector.liveCount()

        withLeakDetection(settings) {
            val body = ResponseBody.create(Io.provider.source("data: a\n\n".toByteArray()))
            SseStream.from(body.source(), body).close()
        }

        assertEquals(baseline, LeakDetector.liveCount())
    }

    /** Creates a body through the public factory, optionally closes it, and returns only a weak sentinel. */
    private fun createBody(close: Boolean): WeakReference<ResponseBody> {
        val body = ResponseBody.create(Io.provider.source("payload".toByteArray()), null, 7L)
        if (close) {
            body.close()
        }
        return WeakReference(body)
    }

    /** Opens a stream over a fresh body; when [consume] is set, iterates it to its end-of-stream release. */
    private fun openStream(consume: Boolean) {
        val body = ResponseBody.create(Io.provider.source("data: a\n\n".toByteArray()))
        val stream = SseStream.from(body.source(), body)
        if (consume) {
            assertEquals(listOf("a"), stream.single().data)
        }
    }
}
