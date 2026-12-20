/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpanLoggingExtensionsTest {
    @BeforeTest
    fun installMdcAdapter() {
        // The test runtime uses slf4j-nop whose MDCAdapter is a no-op. MDC.setMDCAdapter
        // is package-private, so we install BasicMDCAdapter (in slf4j-api) via reflection.
        installBasicMdcAdapter()
    }

    @AfterTest
    fun clearMdc() {
        MDC.clear()
    }

    @Test
    fun `makeCurrentWithLoggingContext pushes trace and span ids onto MDC`() {
        val span = recordingTestSpan(traceId = "abc", spanId = "xyz")
        span.makeCurrentWithLoggingContext().use {
            assertEquals("abc", MDC.get("trace.id"))
            assertEquals("xyz", MDC.get("span.id"))
        }
        assertNull(MDC.get("trace.id"))
        assertNull(MDC.get("span.id"))
    }

    @Test
    fun `non-recording span with valid ids still pushes trace and span ids onto MDC`() {
        val span = recordingTestSpan(traceId = "abc", spanId = "xyz", recording = false)
        span.makeCurrentWithLoggingContext().use {
            assertEquals("abc", MDC.get("trace.id"))
            assertEquals("xyz", MDC.get("span.id"))
        }
        assertNull(MDC.get("trace.id"))
        assertNull(MDC.get("span.id"))
    }

    @Test
    fun `all-zero trace or span id skips MDC push and returns exact scope`() {
        val stubScope =
            object : TracingScope {
                override fun close() {}
            }
        val zeroTrace =
            object : Span {
                override val isRecording: Boolean = true
                override val traceId: String = INVALID_TRACE_ID
                override val spanId: String = "00f067aa0ba902b7"

                override fun setAttribute(
                    key: String,
                    value: Any,
                ): Span = this

                override fun setError(errorType: String): Span = this

                override fun makeCurrent(): TracingScope = stubScope

                override fun end() = Unit

                override fun end(throwable: Throwable) = Unit
            }
        val returnedTrace = zeroTrace.makeCurrentWithLoggingContext()
        assertEquals(stubScope, returnedTrace, "expected the stub scope to be returned unwrapped")
        assertNull(MDC.get("trace.id"))
        assertNull(MDC.get("span.id"))

        val zeroSpan =
            object : Span {
                override val isRecording: Boolean = true
                override val traceId: String = "0af7651916cd43dd8448eb211c80319c"
                override val spanId: String = INVALID_SPAN_ID

                override fun setAttribute(
                    key: String,
                    value: Any,
                ): Span = this

                override fun setError(errorType: String): Span = this

                override fun makeCurrent(): TracingScope = stubScope

                override fun end() = Unit

                override fun end(throwable: Throwable) = Unit
            }
        val returnedSpan = zeroSpan.makeCurrentWithLoggingContext()
        assertEquals(stubScope, returnedSpan, "expected the stub scope to be returned unwrapped")
        assertNull(MDC.get("trace.id"))
        assertNull(MDC.get("span.id"))
    }

    @Test
    fun `empty trace or span id and Span_NOOP skip MDC push`() {
        val emptyTrace = recordingTestSpan(traceId = "", spanId = "00f067aa0ba902b7")
        emptyTrace.makeCurrentWithLoggingContext().use {
            assertNull(MDC.get("trace.id"))
            assertNull(MDC.get("span.id"))
        }
        val emptySpan = recordingTestSpan(traceId = "0af7651916cd43dd8448eb211c80319c", spanId = "")
        emptySpan.makeCurrentWithLoggingContext().use {
            assertNull(MDC.get("trace.id"))
            assertNull(MDC.get("span.id"))
        }
        val noopScope = Span.NOOP.makeCurrentWithLoggingContext()
        assertEquals(Span.NOOP.makeCurrent(), noopScope)
        assertNull(MDC.get("trace.id"))
        assertNull(MDC.get("span.id"))
    }

    @Test
    fun `nested scopes restore the outer MDC values on close`() {
        val outer = recordingTestSpan(traceId = "outer-trace", spanId = "outer-span")
        val inner = recordingTestSpan(traceId = "inner-trace", spanId = "inner-span")
        outer.makeCurrentWithLoggingContext().use {
            assertEquals("outer-trace", MDC.get("trace.id"))
            inner.makeCurrentWithLoggingContext().use {
                assertEquals("inner-trace", MDC.get("trace.id"))
            }
            assertEquals("outer-trace", MDC.get("trace.id"))
        }
        assertNull(MDC.get("trace.id"))
    }

    private fun recordingTestSpan(
        traceId: String,
        spanId: String,
        recording: Boolean = true,
    ): Span =
        object : Span {
            override val isRecording: Boolean = recording
            override val traceId: String = traceId
            override val spanId: String = spanId

            override fun setAttribute(
                key: String,
                value: Any,
            ): Span = this

            override fun setError(errorType: String): Span = this

            override fun makeCurrent(): TracingScope = TracingScope { /* no-op */ }

            override fun end() = Unit

            override fun end(throwable: Throwable) = Unit
        }
}

/**
 * Installs [BasicMDCAdapter] as the active SLF4J MDC adapter via reflection.
 *
 * The test runtime uses `slf4j-nop`, which provides a no-op MDC adapter that silently
 * discards all `put` calls. `MDC.setMDCAdapter` is package-private, so reflection is used.
 * `BasicMDCAdapter` ships in `slf4j-api` itself (no extra dependency needed).
 */
internal fun installBasicMdcAdapter() {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
    field.isAccessible = true
    field.set(null, BasicMDCAdapter())
}
