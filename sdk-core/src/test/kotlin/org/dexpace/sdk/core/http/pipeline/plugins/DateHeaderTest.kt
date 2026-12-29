/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.TestExecutors.forEachDriver
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for the [DateHeader] built-in ATTEMPT plugin (SD-67, #379).
 *
 * Covers RFC 1123 `Date` stamping from the pipeline clock, overwriting existing header values,
 * re-stamping per attempt, and propagating unrepresentable instants directly without a fallback
 * formatter. Every behavioural assertion runs through both the blocking (`send`) and asynchronous
 * (`sendAsync`) drivers.
 */
class DateHeaderTest {
    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun getRequest(url: String = "https://api.example.com/x"): Request =
        Request.builder()
            .method(Method.GET)
            .url(url)
            .build()

    @Test
    fun `adds Date header from pipeline clock in RFC 1123 format`() {
        val instant = Instant.parse("2024-01-01T00:00:00Z")
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(nonBlocking = true).enqueue { status(200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(ManualClock(instant))
                    .install(DateHeader.INSTANCE)
                    .build()

            send(pipeline, getRequest()).close()

            val raw =
                assertNotNull(
                    transport.requests.single().headers.get(HttpHeaderName.DATE),
                    "[$label] Date header missing",
                )
            assertEquals("Mon, 01 Jan 2024 00:00:00 GMT", raw, "[$label]")
            assertEquals(instant, RetryAfter.parseHttpDateInstant(raw, instant), "[$label]")
        }
    }

    @Test
    fun `overwrites existing Date header with single value`() {
        val instant = Instant.parse("2024-01-01T00:00:00Z")
        val stale =
            getRequest().newBuilder()
                .addHeader("Date", "Wed, 01 Jan 1990 00:00:00 GMT")
                .build()
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(nonBlocking = true).enqueue { status(200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(ManualClock(instant))
                    .install(DateHeader.INSTANCE)
                    .build()

            send(pipeline, stale).close()

            val values = transport.requests.single().headers.values(HttpHeaderName.DATE)
            assertEquals(listOf("Mon, 01 Jan 2024 00:00:00 GMT"), values, "[$label]")
        }
    }

    @Test
    fun `different clock instants produce different Date values`() {
        val firstInstant = Instant.parse("2024-01-01T00:00:00Z")
        val secondInstant = Instant.parse("2024-06-15T12:30:45Z")
        forEachDriver { send, label ->
            val firstTransport = FakeHttpTransport(nonBlocking = true).enqueue { status(200) }
            HttpPipeline.builder(firstTransport)
                .clock(ManualClock(firstInstant))
                .install(DateHeader.INSTANCE)
                .build()
                .let { send(it, getRequest()).close() }

            val secondTransport = FakeHttpTransport(nonBlocking = true).enqueue { status(200) }
            HttpPipeline.builder(secondTransport)
                .clock(ManualClock(secondInstant))
                .install(DateHeader.INSTANCE)
                .build()
                .let { send(it, getRequest()).close() }

            val firstDate = firstTransport.requests.single().headers.get(HttpHeaderName.DATE)
            val secondDate = secondTransport.requests.single().headers.get(HttpHeaderName.DATE)
            assertNotEquals(firstDate, secondDate, "[$label]")
            assertEquals("Mon, 01 Jan 2024 00:00:00 GMT", firstDate, "[$label]")
            assertEquals("Sat, 15 Jun 2024 12:30:45 GMT", secondDate, "[$label]")
        }
    }

    @Test
    fun `default pipeline clock emits valid RFC 1123 Date near now`() {
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(nonBlocking = true).enqueue { status(200) }
            val pipeline = HttpPipeline.builder(transport).install(DateHeader.INSTANCE).build()
            val before = Instant.now()
            send(pipeline, getRequest()).close()
            val after = Instant.now()

            val raw =
                assertNotNull(
                    transport.requests.single().headers.get(HttpHeaderName.DATE),
                    "[$label] Date header missing",
                )
            val parsed = assertNotNull(RetryAfter.parseHttpDateInstant(raw, before), "[$label] unparseable Date $raw")
            assertTrue(!parsed.isBefore(before.minusSeconds(1)), "[$label] Date precedes test start")
            assertTrue(!parsed.isAfter(after.plusSeconds(1)), "[$label] Date follows test end")
        }
    }

    @Test
    fun `runs at ATTEMPT and re-stamps fresh Date on each re-proceed`() {
        val base = Instant.parse("2024-02-29T11:22:33Z")
        forEachDriver { send, label ->
            val clock = ManualClock(base)
            val transport =
                FakeHttpTransport(nonBlocking = true)
                    .enqueue { status(200) }
                    .enqueue { status(200) }
            val seenDownstream = AtomicReference<String?>()
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .install(DateHeader.INSTANCE)
                    .intercept(Position.ATTEMPT) { req, chain ->
                        chain.proceed(req).close()
                        clock.advance(Duration.ofSeconds(10))
                        chain.proceed(req)
                    }
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        seenDownstream.set(req.headers.get(HttpHeaderName.DATE))
                        req
                    }
                    .build()

            send(pipeline, getRequest()).close()

            assertEquals(2, transport.requests.size, "[$label]")
            assertEquals("Thu, 29 Feb 2024 11:22:33 GMT", transport.requests[0].headers.get(HttpHeaderName.DATE), label)
            assertEquals("Thu, 29 Feb 2024 11:22:43 GMT", transport.requests[1].headers.get(HttpHeaderName.DATE), label)
            assertEquals("Thu, 29 Feb 2024 11:22:43 GMT", seenDownstream.get(), "[$label]")
        }
    }

    @Test
    fun `unrepresentable instant propagates directly without fallback formatter`() {
        val fringeClock =
            object : Clock {
                override fun now(): Instant = Instant.MIN

                override fun nanoTime(): Long = 0L

                override fun sleep(duration: Duration) {
                    // no-op
                }
            }
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(nonBlocking = true).enqueue { status(200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(fringeClock)
                    .install(DateHeader.INSTANCE)
                    .build()

            assertFailsWith<DateTimeException>("[$label]") {
                send(pipeline, getRequest())
            }
        }
    }

    @Test
    fun `plugin id is reserved built-in id and create returns singleton`() {
        val plugin = DateHeader.INSTANCE
        assertEquals("dexpace.date-header", plugin.id)
        assertEquals(DateHeader.ID, plugin.id)
        assertSame(plugin, DateHeader.INSTANCE)
    }
}
