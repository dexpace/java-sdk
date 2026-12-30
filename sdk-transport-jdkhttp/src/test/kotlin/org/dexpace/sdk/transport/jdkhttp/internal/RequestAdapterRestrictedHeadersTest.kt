/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.internal.OutboundHeaderPolicy
import java.net.URI
import java.net.http.HttpRequest
import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the JDK transport's [RequestAdapter.RESTRICTED_HEADERS] drop-list against the JDK's actual
 * disallowed-header set so a user-set restricted header is dropped before it can reach
 * `HttpRequest.Builder.header(...)` (where it would throw `IllegalArgumentException` and escape
 * `execute`).
 */
class RequestAdapterRestrictedHeadersTest {
    private val policy = OutboundHeaderPolicy(RequestAdapter.RESTRICTED_HEADERS)

    @Test
    fun `the jdk disallowed headers are all restricted`() {
        // Names empirically rejected by HttpRequest.Builder.header on JDK 11+.
        for (name in listOf("connection", "content-length", "expect", "host", "upgrade")) {
            assertTrue(policy.isRestricted(name), "$name must be restricted")
        }
    }

    @Test
    fun `restriction is case insensitive`() {
        assertTrue(policy.isRestricted("Expect"))
        assertTrue(policy.isRestricted("UPGRADE"))
        assertTrue(policy.isRestricted("Content-Length"))
        assertTrue(policy.isRestricted("CONNECTION"))
    }

    @Test
    fun `ordinary headers are not restricted`() {
        assertFalse(policy.isRestricted("Authorization"))
        assertFalse(policy.isRestricted("X-Custom"))
        assertFalse(policy.isRestricted("Accept"))
    }

    @Test
    fun `every restricted header is actually rejected by the jdk builder`() {
        // Guards against the drop-list drifting away from the JDK's real reject set: each name
        // we claim to restrict must, in fact, be rejected by HttpRequest.Builder.header.
        val builder = HttpRequest.newBuilder(URI.create("http://example.test/"))
        for (name in listOf("Connection", "Content-Length", "Expect", "Host", "Upgrade")) {
            assertTrue(policy.isRestricted(name), "$name must be in the drop-list")
            assertFails("JDK should reject $name on header()") {
                builder.header(name, "value")
            }
        }
    }
}
