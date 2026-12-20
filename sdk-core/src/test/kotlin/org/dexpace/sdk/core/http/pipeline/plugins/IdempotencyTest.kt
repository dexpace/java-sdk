/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of `IdempotencyKeyStepTest` for the [Idempotency] built-in CALL plugin (SD-65, RECOV-32,
 * SD-75). Every behavioural assertion runs through both the blocking (`send`) and asynchronous
 * (`sendAsync`) drivers.
 *
 * Legacy `IdempotencyKeyStepTest` dispositions (design §10.1 / plan §2.2):
 * - "POST/PUT/PATCH without header gets a UUID-shaped Idempotency-Key" → *row*: `POST PUT PATCH
 *   without header get a UUID-shaped Idempotency-Key`.
 * - "GET pass-through" / "DELETE pass-through under default method set" → *row*: `GET and DELETE
 *   pass through unchanged under default method set`.
 * - "respectExisting=true preserves an existing Idempotency-Key" → *row*: `respectExisting true
 *   preserves caller header and does not invoke keyGenerator`.
 * - "respectExisting=false replaces an existing Idempotency-Key" → *row*: `respectExisting false
 *   replaces caller header with a single generated value`.
 * - "Custom keyStrategy supplies the exact value it returns" → *row*: `custom keyGenerator
 *   supplies exact value once per call`.
 * - "Java Supplier strategy is adapted and used identically to Kotlin lambda" → *changed*:
 *   `SmallPluginsJavaTest.idempotencyAndUserAgentAreErgonomicFromJava` uses the Java-first
 *   `IdempotencyKeyGenerator` `fun interface` instead of `Supplier` (SD-65, PLUG-14).
 * - "Custom header name is written instead of the default" → *row*: `custom header name is
 *   written instead of the default`.
 * - "Custom method set including DELETE injects on DELETE" → *row*: `custom method set including
 *   DELETE injects on DELETE`.
 * - "Default strategy produces a distinct key per invocation" → *row*: `default generator
 *   produces distinct keys across calls`.
 * - "Method comparison is case-insensitive header check" → *row*: `existing header lookup is
 *   case-insensitive`.
 *
 * Cross-slot rows that require `Retry` (a retried POST carrying one key on both attempts) live in
 * join commit J3.
 */
class IdempotencyTest {
    private val directExecutor = Executor { command -> command.run() }

    private val uuidRegex: Regex =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun forEachDriver(block: (send: (HttpPipeline, Request) -> Response, label: String) -> Unit) {
        block({ pipeline, req -> pipeline.send(req) }, "sync")
        block({ pipeline, req -> pipeline.sendAsync(req, RequestOptions.EMPTY, directExecutor).join() }, "async")
    }

    private fun request(
        method: Method,
        headerName: String? = null,
        headerValue: String? = null,
    ): Request {
        val builder =
            Request.builder()
                .url("https://api.example.com/resource")
                .method(method)
        if (headerName != null && headerValue != null) {
            builder.addHeader(headerName, headerValue)
        }
        return builder.build()
    }

    private fun assertUuid(
        value: String?,
        label: String,
    ) {
        val actual = assertNotNull(value, "[$label] Expected an Idempotency-Key header to be present")
        assertTrue(uuidRegex.matches(actual), "[$label] Expected UUID-shaped header value but was: $actual")
        UUID.fromString(actual)
    }

    private fun sendWith(
        plugin: Idempotency,
        req: Request,
        send: (HttpPipeline, Request) -> Response,
    ): Request {
        val transport = FakeHttpTransport(asyncMode = true).enqueue { status(200) }
        val pipeline = HttpPipeline.builder(transport).install(plugin).build()
        send(pipeline, req).close()
        return transport.requests.single()
    }

    @Test
    fun `POST PUT PATCH without header get a UUID-shaped Idempotency-Key`() {
        val plugin = Idempotency.builder().build()
        forEachDriver { send, label ->
            for (method in listOf(Method.POST, Method.PUT, Method.PATCH)) {
                val sent = sendWith(plugin, request(method), send)
                assertUuid(sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "$label/$method")
            }
        }
    }

    @Test
    fun `GET and DELETE pass through unchanged under default method set`() {
        val calls = AtomicInteger(0)
        val plugin =
            Idempotency.builder()
                .keyGenerator {
                    calls.incrementAndGet()
                    "unused-key"
                }
                .build()
        forEachDriver { send, label ->
            for (method in listOf(Method.GET, Method.DELETE)) {
                val sent = sendWith(plugin, request(method), send)
                assertNull(sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "[$label/$method] must not add header")
            }
        }
        assertEquals(0, calls.get(), "keyGenerator must not be invoked for non-matching methods")
    }

    @Test
    fun `respectExisting true preserves caller header and does not invoke keyGenerator`() {
        val callerKey = "caller-supplied-key-xyz"
        val calls = AtomicInteger(0)
        val plugin =
            Idempotency.builder()
                .keyGenerator {
                    calls.incrementAndGet()
                    "generated-key"
                }
                .build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, request(Method.POST, "Idempotency-Key", callerKey), send)
            assertEquals(callerKey, sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "[$label]")
        }
        assertEquals(0, calls.get(), "keyGenerator must not be invoked when existing header is respected")
    }

    @Test
    fun `respectExisting false replaces caller header with a single generated value`() {
        val callerKey = "caller-supplied-key-xyz"
        val plugin = Idempotency.builder().respectExisting(false).build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, request(Method.POST, "Idempotency-Key", callerKey), send)
            val outKey = sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY)
            assertUuid(outKey, label)
            assertNotEquals(callerKey, outKey, "[$label] Existing header should have been overwritten")
            assertEquals(1, sent.headers.values(HttpHeaderName.IDEMPOTENCY_KEY).size, "[$label]")
        }
    }

    @Test
    fun `custom keyGenerator supplies exact value once per call`() {
        val counter = AtomicInteger(0)
        val plugin =
            Idempotency.builder()
                .keyGenerator { "fixed-key-${counter.incrementAndGet()}" }
                .build()
        forEachDriver { send, label ->
            val before = counter.get()
            val sent = sendWith(plugin, request(Method.POST), send)
            assertEquals("fixed-key-${before + 1}", sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "[$label]")
            assertEquals(before + 1, counter.get(), "[$label] keyGenerator must be called once per call")
        }
    }

    @Test
    fun `custom header name is written instead of the default`() {
        val customHeader = HttpHeaderName.fromString("X-Request-Id")
        val plugin =
            Idempotency.builder()
                .header(customHeader)
                .keyGenerator { "req-id-42" }
                .build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, request(Method.POST), send)
            assertEquals("req-id-42", sent.headers.get(customHeader), "[$label]")
            assertNull(sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "[$label]")
        }
    }

    @Test
    fun `custom method set including DELETE injects on DELETE`() {
        val plugin =
            Idempotency.builder()
                .methods(setOf(Method.POST, Method.PUT, Method.PATCH, Method.DELETE))
                .build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, request(Method.DELETE), send)
            assertUuid(sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY), label)
        }
    }

    @Test
    fun `empty method set injects on no method`() {
        val plugin = Idempotency.builder().methods(emptySet()).build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, request(Method.POST), send)
            assertNull(sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "[$label]")
        }
    }

    @Test
    fun `default generator produces distinct keys across calls`() {
        val plugin = Idempotency.builder().build()
        forEachDriver { send, label ->
            val a = sendWith(plugin, request(Method.POST), send).headers.get(HttpHeaderName.IDEMPOTENCY_KEY)
            val b = sendWith(plugin, request(Method.POST), send).headers.get(HttpHeaderName.IDEMPOTENCY_KEY)
            assertNotEquals(a, b, "[$label] Two calls should yield different UUIDs")
        }
    }

    @Test
    fun `existing header lookup is case-insensitive`() {
        val calls = AtomicInteger(0)
        val plugin =
            Idempotency.builder()
                .keyGenerator {
                    calls.incrementAndGet()
                    "should-not-be-used"
                }
                .build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, request(Method.POST, "idempotency-key", "lower-case-key"), send)
            assertEquals("lower-case-key", sent.headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "[$label]")
        }
        assertEquals(0, calls.get())
    }

    @Test
    fun `methods set is defensively copied and DEFAULT_METHODS is unmodifiable per SD-75`() {
        val source = linkedSetOf(Method.POST)
        val plugin = Idempotency.builder().methods(source).build()
        source.add(Method.DELETE)
        forEachDriver { send, label ->
            val postKey = sendWith(plugin, request(Method.POST), send).headers.get(HttpHeaderName.IDEMPOTENCY_KEY)
            val deleteKey = sendWith(plugin, request(Method.DELETE), send).headers.get(HttpHeaderName.IDEMPOTENCY_KEY)
            assertUuid(postKey, label)
            assertNull(deleteKey, label)
        }

        @Suppress("UNCHECKED_CAST")
        val asMutable = Idempotency.DEFAULT_METHODS as MutableSet<Method>
        assertFailsWith<UnsupportedOperationException> {
            asMutable.add(Method.GET)
        }
        assertEquals(setOf(Method.POST, Method.PUT, Method.PATCH), Idempotency.DEFAULT_METHODS)
    }

    @Test
    fun `newBuilder round-trips configuration without mutating original`() {
        val customHeader = HttpHeaderName.fromString("X-Idempotency-Token")
        val original =
            Idempotency.builder()
                .header(customHeader)
                .methods(setOf(Method.POST, Method.DELETE))
                .keyGenerator { "orig-key" }
                .respectExisting(false)
                .build()
        val copy = original.newBuilder().build()
        val derived = original.newBuilder().respectExisting(true).build()
        val existing = request(Method.DELETE, customHeader.caseSensitiveName, "existing-key")

        assertEquals(customHeader, copy.header)
        forEachDriver { send, label ->
            val copyVal = sendWith(copy, existing, send).headers.get(customHeader)
            val origVal = sendWith(original, existing, send).headers.get(customHeader)
            val derivedVal = sendWith(derived, existing, send).headers.get(customHeader)
            assertEquals("orig-key", copyVal, "[$label] copy")
            assertEquals("orig-key", origVal, "[$label] orig")
            assertEquals("existing-key", derivedVal, "[$label] derived")
        }
    }

    @Test
    fun `runs at CALL so ATTEMPT interceptor sees stamped key before proceed`() {
        forEachDriver { send, label ->
            val calls = AtomicInteger(0)
            val seenBeforeProceed = mutableListOf<String?>()
            val plugin = Idempotency.builder().keyGenerator { "k-${calls.incrementAndGet()}" }.build()
            val transport =
                FakeHttpTransport(asyncMode = true)
                    .enqueue { status(200) }
                    .enqueue { status(200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(plugin)
                    .intercept(Position.ATTEMPT) { req, chain ->
                        seenBeforeProceed.add(req.headers.get(HttpHeaderName.IDEMPOTENCY_KEY))
                        chain.proceed(req).close()
                        chain.proceed(req)
                    }
                    .build()

            send(pipeline, request(Method.POST)).close()

            assertEquals(1, calls.get(), "[$label] generator must run once per call")
            assertEquals(listOf<String?>("k-1"), seenBeforeProceed, "[$label]")
            assertEquals(2, transport.requests.size, "[$label]")
            assertEquals("k-1", transport.requests[0].headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "[$label] #1")
            assertEquals("k-1", transport.requests[1].headers.get(HttpHeaderName.IDEMPOTENCY_KEY), "[$label] #2")
        }
    }

    @Test
    fun `retried POST carries one generated Idempotency-Key across every attempt on both drivers`() {
        forEachDriver { send, label ->
            val generated = AtomicInteger(0)
            val plugin =
                Idempotency.builder()
                    .keyGenerator { "idem-key-${generated.incrementAndGet()}" }
                    .build()
            val transport =
                FakeHttpTransport(asyncMode = true)
                    .enqueue { status(503).body("retry-1") }
                    .enqueue { status(503).body("retry-2") }
                    .enqueue { status(200).body("done") }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(plugin)
                    .install(Retry.builder().maxRetries(2).fixedDelay(java.time.Duration.ZERO).build())
                    .build()

            send(pipeline, request(Method.POST)).use { assertEquals(200, it.status.code, "[$label]") }
            assertEquals(1, generated.get(), "[$label] keyGenerator must run once per call, not per attempt")
            assertEquals(3, transport.requests.size, "[$label] expected 3 attempts")
            for (i in transport.requests.indices) {
                assertEquals(
                    "idem-key-1",
                    transport.requests[i].headers.get(HttpHeaderName.IDEMPOTENCY_KEY),
                    "[$label] attempt ${i + 1} must carry the call's single Idempotency-Key",
                )
            }
        }
    }

    @Test
    fun `plugin id is reserved built-in id and toString leaks no secret key`() {
        val secretKey = "SUPER_SECRET_KEY_VALUE_9876"
        val plugin = Idempotency.builder().keyGenerator { secretKey }.build()
        assertEquals("dexpace.idempotency", plugin.id)
        assertEquals(Idempotency.ID, plugin.id)
        assertFalse(plugin.toString().contains(secretKey))
    }
}
