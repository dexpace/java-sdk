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
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.io.OkioIoProvider
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor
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
 * Port of `SetDateStepTest` for the [SetDate] built-in ATTEMPT plugin (SD-67, #379), omitting the
 * removed fallback formatter path. Every behavioural assertion runs through both the blocking
 * (`send`) and asynchronous (`sendAsync`) drivers.
 *
 * Legacy `SetDateStepTest` dispositions (design §10.1 / plan §2.2):
 * - `stage is POST_RETRY` → *changed*: `runs at ATTEMPT and re-stamps fresh Date on each
 *   re-proceed` (verifies `Position.ATTEMPT` placement rather than legacy `Stage.POST_RETRY`).
 * - `adds Date header on a request that has none` → *row*: `adds Date header from pipeline clock
 *   in RFC 1123 format`.
 * - `overwrites existing Date header` → *row*: `overwrites existing Date header with single
 *   value`.
 * - `uses RFC 1123 format` → *row*: `adds Date header from pipeline clock in RFC 1123 format`.
 * - `different Clock instants produce different Date values` → *row*: `different clock instants
 *   produce different Date values`.
 * - `integration with FakeHttpClient sees the Date header on the wire` → *changed*: verified
 *   against `FakeHttpTransport` across all driver rows.
 * - `default constructor uses Clock_SYSTEM` → *changed*: `default pipeline clock emits valid
 *   RFC 1123 Date near now` (reads pipeline clock rather than a constructor parameter).
 * - `fallback formatter path is entered when primary formatter rejects the Instant` → *changed*:
 *   `unrepresentable instant propagates directly without fallback formatter` (fallback removed
 *   by SD-67 / #379).
 * - `substituted request flows downstream rather than the original` → *row*: `runs at ATTEMPT
 *   and re-stamps fresh Date on each re-proceed`.
 */
class SetDateTest {
    private val directExecutor = Executor { command -> command.run() }

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun forEachDriver(block: (send: (HttpPipeline, Request) -> Response, label: String) -> Unit) {
        block({ pipeline, req -> pipeline.send(req) }, "sync")
        block(
            { pipeline, req ->
                try {
                    pipeline.sendAsync(req, RequestOptions.EMPTY, directExecutor).join()
                } catch (e: CompletionException) {
                    throw e.cause ?: e
                }
            },
            "async",
        )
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
            val transport = FakeHttpTransport(asyncMode = true).enqueue { status(200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(FixedClock(instant))
                    .install(SetDate.create())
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
            val transport = FakeHttpTransport(asyncMode = true).enqueue { status(200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(FixedClock(instant))
                    .install(SetDate.create())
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
            val firstTransport = FakeHttpTransport(asyncMode = true).enqueue { status(200) }
            HttpPipeline.builder(firstTransport)
                .clock(FixedClock(firstInstant))
                .install(SetDate.create())
                .build()
                .let { send(it, getRequest()).close() }

            val secondTransport = FakeHttpTransport(asyncMode = true).enqueue { status(200) }
            HttpPipeline.builder(secondTransport)
                .clock(FixedClock(secondInstant))
                .install(SetDate.create())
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
            val transport = FakeHttpTransport(asyncMode = true).enqueue { status(200) }
            val pipeline = HttpPipeline.builder(transport).install(SetDate.create()).build()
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
            val clock = FixedClock(base)
            val transport =
                FakeHttpTransport(asyncMode = true)
                    .enqueue { status(200) }
                    .enqueue { status(200) }
            val seenDownstream = AtomicReference<String?>()
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .install(SetDate.create())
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

                override fun monotonic(): Long = 0L

                override fun sleep(duration: Duration) {
                    // no-op
                }
            }
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(asyncMode = true).enqueue { status(200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(fringeClock)
                    .install(SetDate.create())
                    .build()

            assertFailsWith<DateTimeException>("[$label]") {
                send(pipeline, getRequest())
            }
        }
    }

    @Test
    fun `plugin id is reserved built-in id and create returns singleton`() {
        val plugin = SetDate.create()
        assertEquals("dexpace.set-date", plugin.id)
        assertEquals(SetDate.ID, plugin.id)
        assertSame(plugin, SetDate.create())
    }
}
