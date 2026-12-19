/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.auth.SecurityRequirement
import java.net.URL
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RequestOptionsTest {
    @Test
    fun `EMPTY carries no overrides`() {
        val empty = RequestOptions.EMPTY
        val key = AttributeKey.of("k", String::class.java)
        assertNull(empty.timeout)
        assertNull(empty.attemptTimeout)
        assertNull(empty.maxRetries)
        assertNull(empty.security)
        assertNull(empty.operationName)
        assertNull(empty.attribute(key))
        assertTrue(empty.tags.isEmpty())
    }

    @Test
    fun `builder sets every field`() {
        val key = AttributeKey.of("region", String::class.java)
        val security = SecurityRequirement.of("oauth", "read")
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(5))
                .attemptTimeout(Duration.ofSeconds(2))
                .maxRetries(0)
                .security(security)
                .operationName("orders.create")
                .attribute(key, "us-east-1")
                .tag("route", "checkout")
                .tag("attempt", 3)
                .build()

        assertEquals(Duration.ofSeconds(5), options.timeout)
        assertEquals(Duration.ofSeconds(2), options.attemptTimeout)
        assertEquals(0, options.maxRetries)
        assertEquals(security, options.security)
        assertEquals("orders.create", options.operationName)
        assertEquals("us-east-1", options.attribute(key))
        assertEquals(mapOf<String, Any>("route" to "checkout", "attempt" to 3), options.tags)
    }

    @Test
    fun `timeout and attemptTimeout reject zero and negative durations and accept maximal values`() {
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().timeout(Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().timeout(Duration.ofMillis(-1)) }
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().attemptTimeout(Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().attemptTimeout(Duration.ofNanos(-1)) }

        val maxDuration = Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L)
        val options =
            RequestOptions.builder()
                .timeout(maxDuration)
                .attemptTimeout(Duration.ofNanos(1))
                .maxRetries(Int.MAX_VALUE)
                .build()
        assertEquals(maxDuration, options.timeout)
        assertEquals(Duration.ofNanos(1), options.attemptTimeout)
        assertEquals(Int.MAX_VALUE, options.maxRetries)
    }

    @Test
    fun `maxRetries rejects negative values and accepts zero`() {
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().maxRetries(-1) }
        assertEquals(0, RequestOptions.builder().maxRetries(0).build().maxRetries)
    }

    @Test
    fun `null clears previously set scalar fields`() {
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(3))
                .attemptTimeout(Duration.ofSeconds(1))
                .maxRetries(2)
                .security(SecurityRequirement.ANONYMOUS)
                .operationName("op")
                .timeout(null)
                .attemptTimeout(null)
                .maxRetries(null)
                .security(null)
                .operationName(null)
                .build()

        assertNull(options.timeout)
        assertNull(options.attemptTimeout)
        assertNull(options.maxRetries)
        assertNull(options.security)
        assertNull(options.operationName)
    }

    @Test
    fun `attribute keys compare by identity even with identical names`() {
        val keyA = AttributeKey.of("trace", String::class.java)
        val keyB = AttributeKey.of("trace", String::class.java)
        assertNotEquals(keyA, keyB)
        assertEquals("trace", keyA.name)
        assertEquals(String::class.java, keyA.type)
        assertTrue(keyA.toString().contains("trace"))

        val options =
            RequestOptions.builder()
                .attribute(keyA, "from-a")
                .attribute(keyB, "from-b")
                .build()

        assertEquals("from-a", options.attribute(keyA))
        assertEquals("from-b", options.attribute(keyB))
    }

    @Test
    fun `AttributeKey rejects blank name`() {
        assertFailsWith<IllegalArgumentException> { AttributeKey.of("", String::class.java) }
        assertFailsWith<IllegalArgumentException> { AttributeKey.of("   ", String::class.java) }
    }

    @Test
    fun `per-field merge keeps unset fields from defaults and merges attributes per key`() {
        // SD-16 deciding input: defaults timeout=10s, maxRetries=5; call maxRetries=0 -> timeout=10s, maxRetries=0.
        val keyA = AttributeKey.of("a", String::class.java)
        val keyB = AttributeKey.of("b", Int::class.javaObjectType)
        val keyC = AttributeKey.of("c", String::class.java)
        val defaults =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(10))
                .attemptTimeout(Duration.ofSeconds(3))
                .maxRetries(5)
                .security(SecurityRequirement.of("apiKey"))
                .operationName("default.op")
                .attribute(keyA, "default-a")
                .attribute(keyB, 1)
                .tag("t1", "v1")
                .trustAnchor(URL("https://ignored-default.example/"))
                .build()
        val callOptions =
            RequestOptions.builder()
                .maxRetries(0)
                .attribute(keyB, 2)
                .attribute(keyC, "call-c")
                .tag("t2", "v2")
                .trustAnchor(URL("https://call-anchor.example/"))
                .build()

        val merged = defaults.merge(callOptions)

        assertEquals(Duration.ofSeconds(10), merged.timeout)
        assertEquals(Duration.ofSeconds(3), merged.attemptTimeout)
        assertEquals(0, merged.maxRetries)
        assertEquals(SecurityRequirement.of("apiKey"), merged.security)
        assertEquals("default.op", merged.operationName)
        assertEquals("default-a", merged.attribute(keyA))
        assertEquals(2, merged.attribute(keyB))
        assertEquals("call-c", merged.attribute(keyC))
        assertEquals(mapOf<String, Any>("t1" to "v1", "t2" to "v2"), merged.tags)
        assertEquals(URL("https://call-anchor.example/"), merged.trustAnchor)
    }

    @Test
    fun `merge with EMPTY returns the non-empty side without allocating`() {
        val options = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
        assertSame(options, options.merge(RequestOptions.EMPTY))
        assertSame(options, RequestOptions.EMPTY.merge(options))
        assertSame(RequestOptions.EMPTY, RequestOptions.EMPTY.merge(RequestOptions.EMPTY))
    }

    @Test
    fun `build with no tags shares the empty map`() {
        val a = RequestOptions.builder().maxRetries(2).build()
        val b = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
        assertTrue(a.tags.isEmpty())
        assertSame(a.tags, b.tags)
    }

    @Test
    fun `tag insertion order is preserved and later tag replaces earlier value`() {
        val options =
            RequestOptions.builder()
                .tag("a", 1)
                .tag("b", 2)
                .tag("c", 3)
                .tag("b", 20)
                .build()

        assertEquals(listOf("a", "b", "c"), options.tags.keys.toList())
        assertEquals(20, options.tags["b"])
    }

    @Test
    fun `built options snapshot is decoupled from later builder mutations`() {
        val key1 = AttributeKey.of("k1", String::class.java)
        val key2 = AttributeKey.of("k2", String::class.java)
        val builder = RequestOptions.builder().attribute(key1, "v1").tag("t1", "v1")
        val built = builder.build()

        builder.attribute(key2, "v2").tag("t2", "v2").timeout(Duration.ofSeconds(9))

        assertEquals("v1", built.attribute(key1))
        assertNull(built.attribute(key2))
        assertEquals(setOf("t1"), built.tags.keys)
        assertNull(built.timeout)
    }

    @Test
    fun `newBuilder round-trips all fields including trustAnchor`() {
        val key = AttributeKey.of("k", String::class.java)
        val anchor = URL("https://anchor.example/")
        val original =
            RequestOptions.builder()
                .timeout(Duration.ofMillis(750))
                .attemptTimeout(Duration.ofMillis(250))
                .maxRetries(4)
                .security(SecurityRequirement.of("bearer", "write"))
                .operationName("items.list")
                .attribute(key, "val")
                .tag("x", "y")
                .trustAnchor(anchor)
                .build()

        val copy = original.newBuilder().build()

        assertEquals(original, copy)
        assertEquals(original.hashCode(), copy.hashCode())
        assertEquals(anchor, copy.trustAnchor)
        assertNotSame(original, copy)
    }

    @Test
    fun `equals and hashCode compare every public field`() {
        val key = AttributeKey.of("k", String::class.java)
        val base =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(2))
                .attemptTimeout(Duration.ofSeconds(1))
                .maxRetries(1)
                .security(SecurityRequirement.of("oauth"))
                .operationName("op1")
                .attribute(key, "v1")
                .build()

        assertEquals(base, base.newBuilder().build())
        assertEquals(base.hashCode(), base.newBuilder().build().hashCode())
        assertFalse(base == base.newBuilder().timeout(Duration.ofSeconds(3)).build())
        assertFalse(base == base.newBuilder().attemptTimeout(Duration.ofMillis(500)).build())
        assertFalse(base == base.newBuilder().maxRetries(2).build())
        assertFalse(base == base.newBuilder().security(SecurityRequirement.ANONYMOUS).build())
        assertFalse(base == base.newBuilder().operationName("op2").build())
        assertFalse(base == base.newBuilder().attribute(key, "v2").build())
        assertFalse(base == base.newBuilder().tag("t", "v").build())
        assertEquals(RequestOptions.EMPTY, RequestOptions.builder().build())
    }

    @Test
    fun `SecurityRequirement builds, combines with or, round-trips, and validates`() {
        assertEquals(listOf(emptyMap<String, List<String>>()), SecurityRequirement.ANONYMOUS.alternatives)

        val oauth = SecurityRequirement.of("oauth", "read", "write")
        val apiKey = SecurityRequirement.of("apiKey")
        val combined = oauth.or(apiKey).or(SecurityRequirement.ANONYMOUS)
        assertEquals(
            listOf(
                mapOf("oauth" to listOf("read", "write")),
                mapOf("apiKey" to emptyList()),
                emptyMap(),
            ),
            combined.alternatives,
        )

        val multi =
            SecurityRequirement.builder()
                .alternative(mapOf("apiKey" to emptyList(), "hmac" to listOf("sign")))
                .alternative(emptyMap())
                .build()
        val copy = multi.newBuilder().build()
        assertEquals(multi, copy)
        assertEquals(multi.hashCode(), copy.hashCode())
        assertTrue(multi.toString().contains("hmac"))

        assertFailsWith<IllegalArgumentException> { SecurityRequirement.of("  ") }
        assertFailsWith<IllegalArgumentException> {
            SecurityRequirement.builder().alternative(mapOf("" to emptyList()))
        }

        // SD-75 / HTTP-5: returned alternatives, inner maps, and scope lists are unmodifiable copies
        val callerScopes = mutableListOf("read")
        val callerAlt = mutableMapOf<String, List<String>>("oauth" to callerScopes)
        val built = SecurityRequirement.builder().alternative(callerAlt).build()
        callerScopes.add("admin")
        callerAlt["injected"] = listOf("all")
        assertEquals(listOf(mapOf("oauth" to listOf("read"))), built.alternatives)

        assertFailsWith<UnsupportedOperationException> {
            @Suppress("UNCHECKED_CAST")
            (built.alternatives as MutableList<Map<String, List<String>>>).add(emptyMap())
        }
        assertFailsWith<UnsupportedOperationException> {
            @Suppress("UNCHECKED_CAST")
            (built.alternatives[0] as MutableMap<String, List<String>>)["x"] = emptyList()
        }
        assertFailsWith<UnsupportedOperationException> {
            @Suppress("UNCHECKED_CAST")
            (built.alternatives[0]["oauth"] as MutableList<String>).add("write")
        }
    }
}
