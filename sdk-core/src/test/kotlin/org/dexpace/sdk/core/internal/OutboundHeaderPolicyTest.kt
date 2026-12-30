/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.slf4j.event.Level
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [OutboundHeaderPolicy] (SD-105, TRANSPORT-10..13, TRANSPORT-26, XCUT-14).
 */
class OutboundHeaderPolicyTest {
    private fun policy(
        logging: DroppedHeaderLogging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER,
        restricted: Set<String> = setOf("content-length", "host", "transfer-encoding"),
    ): OutboundHeaderPolicy = OutboundHeaderPolicy(restricted, logging)

    @Test
    fun `WARN_ALWAYS warns on every drop`() {
        val p = policy(DroppedHeaderLogging.WARN_ALWAYS)
        assertTrue(p.shouldWarnForDroppedHeader("X-Foo"))
        assertTrue(p.shouldWarnForDroppedHeader("X-Foo"), "every drop of the same header still warns")
        assertTrue(p.shouldWarnForDroppedHeader("X-Bar"))
    }

    @Test
    fun `WARN_ONCE_PER_HEADER warns on the first drop per name then goes DEBUG, case-insensitively`() {
        val p = policy(DroppedHeaderLogging.WARN_ONCE_PER_HEADER)
        assertTrue(p.shouldWarnForDroppedHeader("X-Foo"), "first drop of a header warns")
        assertFalse(p.shouldWarnForDroppedHeader("X-Foo"), "repeat drop of the same header is DEBUG")
        assertFalse(p.shouldWarnForDroppedHeader("x-foo"), "dedup is case-insensitive")
        assertTrue(p.shouldWarnForDroppedHeader("X-Bar"), "a different header still warns once")
        assertFalse(p.shouldWarnForDroppedHeader("X-Bar"))
    }

    @Test
    fun `DEBUG_ONLY never warns`() {
        val p = policy(DroppedHeaderLogging.DEBUG_ONLY)
        assertFalse(p.shouldWarnForDroppedHeader("X-Foo"))
        assertFalse(p.shouldWarnForDroppedHeader("X-Foo"))
    }

    @Test
    fun `the default policy is WARN_ONCE_PER_HEADER`() {
        val p = OutboundHeaderPolicy(emptySet())
        assertTrue(p.shouldWarnForDroppedHeader("X-Foo"), "first drop warns under the default")
        assertFalse(p.shouldWarnForDroppedHeader("X-Foo"), "default dedups after the first warn")
    }

    @Test
    fun `WARN_ONCE_PER_HEADER dedup set is bounded at MAX_WARNED_DROPPED_HEADERS`() {
        val p = policy(DroppedHeaderLogging.WARN_ONCE_PER_HEADER)
        for (i in 0 until OutboundHeaderPolicy.MAX_WARNED_DROPPED_HEADERS) {
            assertTrue(p.shouldWarnForDroppedHeader("X-Header-$i"))
        }
        assertFalse(
            p.shouldWarnForDroppedHeader("X-Header-Overflow"),
            "past the cap, new distinct header names must not grow the dedup set",
        )
    }

    @Test
    fun `WARN_ONCE_PER_HEADER concurrent burst never overshoots MAX_WARNED_DROPPED_HEADERS`() {
        val p = policy(DroppedHeaderLogging.WARN_ONCE_PER_HEADER)
        val threads = 16
        val perThread = 256
        val barrier = java.util.concurrent.CyclicBarrier(threads)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        val warnedCount = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            val futures =
                (0 until threads).map { t ->
                    pool.submit {
                        barrier.await(10, java.util.concurrent.TimeUnit.SECONDS)
                        for (i in 0 until perThread) {
                            if (p.shouldWarnForDroppedHeader("X-Burst-$t-$i")) {
                                warnedCount.incrementAndGet()
                            }
                        }
                    }
                }
            futures.forEach { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(
                OutboundHeaderPolicy.MAX_WARNED_DROPPED_HEADERS,
                warnedCount.get(),
                "concurrent burst of distinct names must warn for exactly MAX_WARNED_DROPPED_HEADERS names",
            )
            assertFalse(p.shouldWarnForDroppedHeader("X-Burst-After"))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a drop logged while WARN is off leaves the once-per-header warning unspent`() {
        // WARN_ONCE_PER_HEADER records a name when it warns: copyHeaders asks only when WARN can log, so
        // a drop while WARN is off does not consume the one warning that name gets.
        val p = policy(logging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER)
        val warnOff = ClientLogger.forTesting(RecordingSlf4jLogger(threshold = Level.ERROR))
        val headers = Headers.Builder().add("X-Bad", "reject-me").build()

        p.copyHeaders(headers, warnOff, "test.dropped", "test.rejected", "rejected") { _, _ ->
            throw IllegalArgumentException("bad header")
        }

        assertTrue(p.shouldWarnForDroppedHeader("X-Bad"), "the first WARN-level drop of X-Bad still warns")
    }

    @Test
    fun `isRestricted matches restricted names ASCII case-insensitively`() {
        val p = policy(restricted = setOf("Content-Length", "Host"))
        assertTrue(p.isRestricted("content-length"))
        assertTrue(p.isRestricted("HOST"))
        assertFalse(p.isRestricted("X-Custom"))
    }

    @Test
    fun `copyHeaders skips restricted headers and drops native-rejected headers individually`() {
        val p = policy(restricted = setOf("host", "content-length"))
        val headers =
            Headers.Builder()
                .add("Host", "evil.example")
                .add("X-Keep", "v1")
                .add("X-Keep", "v2")
                .add("X-Bad", "reject-me")
                .add("X-After", "survived")
                .build()
        val copied = mutableListOf<Pair<String, String>>()
        val logger = ClientLogger("test.OutboundHeaderPolicyTest")

        p.copyHeaders(
            headers = headers,
            logger = logger,
            droppedEvent = "test.dropped",
            rejectedEvent = "test.rejected",
            rejectedMessage = "rejected",
        ) { name, value ->
            require(!name.equals("X-Bad", ignoreCase = true)) { "bad header" }
            copied.add(name.lowercase() to value)
        }

        assertEquals(
            listOf("x-keep" to "v1", "x-keep" to "v2", "x-after" to "survived"),
            copied,
        )
    }

    @Test
    fun `resolveContentType and fallbackBodyContentType let explicit Content-Type win over body media type`() {
        val json = MediaType.parse("application/json")
        assertEquals(
            "application/vnd.custom+json",
            OutboundHeaderPolicy.resolveContentType("application/vnd.custom+json", json),
        )
        assertEquals("application/json", OutboundHeaderPolicy.resolveContentType(null, json))
        assertNull(OutboundHeaderPolicy.resolveContentType(null, null))

        val body = RequestBody.create("{}", json)
        val explicitReq =
            Request.builder()
                .method(Method.POST)
                .url(URL("https://example.test/items"))
                .addHeader("content-type", "application/vnd.custom+json")
                .body(body)
                .build()
        assertNull(OutboundHeaderPolicy.fallbackBodyContentType(explicitReq))

        val implicitReq =
            Request.builder()
                .method(Method.POST)
                .url(URL("https://example.test/items"))
                .body(body)
                .build()
        assertEquals("application/json", OutboundHeaderPolicy.fallbackBodyContentType(implicitReq))
    }

    @Test
    fun `requiresEmptyBodyWhenAbsent holds for POST, PUT, and PATCH only`() {
        assertTrue(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.POST))
        assertTrue(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.PUT))
        assertTrue(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.PATCH))
        assertFalse(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.GET))
        assertFalse(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.HEAD))
        assertFalse(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.DELETE))
        assertFalse(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.OPTIONS))
        assertFalse(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.TRACE))
        assertFalse(OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(Method.CONNECT))
    }
}
