/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.junit.jupiter.api.Timeout
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class UrlResolverTest {
    private val base = URL("https://a.example/base/page")

    @Test
    fun `a reference whose first segment holds a colon but no valid scheme is invalid`() {
        // RFC 3986 §4.2: such a segment cannot start a relative-path reference, so the reference is
        // invalid rather than relative: Redirect returns the 3xx unfollowed (REDIR-18) and a Link
        // walk ends (PAGE-19), as main's URI-based resolution did.
        for (reference in listOf("ht!tp://x", "1http://x", "a b:c", ":x", "_x:y/z")) {
            assertNull(UrlResolver.resolveReference(base, reference), reference)
            assertIs<UrlResolver.LinkResolution.Unresolvable>(
                UrlResolver.resolveFollowableLink(base, reference),
                reference,
            )
        }
    }

    @Test
    fun `a colon past the first segment, query or fragment keeps the reference relative`() {
        assertEquals("https://a.example/base/x/a:b", UrlResolver.resolveReference(base, "x/a:b")?.toExternalForm())
        assertEquals("https://a.example/base/a:b", UrlResolver.resolveReference(base, "./a:b")?.toExternalForm())
        assertEquals(
            "https://a.example/base/page?q=a:b",
            UrlResolver.resolveReference(base, "?q=a:b")?.toExternalForm(),
        )
        assertEquals("https://a.example/base/page#a:b", UrlResolver.resolveReference(base, "#a:b")?.toExternalForm())
        assertEquals("https://a.example/a:b", UrlResolver.resolveReference(base, "/a:b")?.toExternalForm())
    }

    @Test
    fun `removeDotSegments follows RFC 3986 section 5_2_4`() {
        val cases =
            mapOf(
                "/a/b/c/./../../g" to "/a/g",
                "mid/content=5/../6" to "mid/6",
                "/./" to "/",
                "/." to "/",
                "/.." to "/",
                "/a/.." to "/",
                "/a/../" to "/",
                "../g" to "g",
                "./g" to "g",
                "." to "",
                ".." to "",
                "/a/b/.." to "/a/",
                "/a/b/." to "/a/b/",
                "/a/./b/../c" to "/a/c",
                "/a/.b/..c/c." to "/a/.b/..c/c.",
                "/a/b/../../../g" to "/g",
                "no-dots" to "no-dots",
            )
        for ((input, expected) in cases) {
            assertEquals(expected, UrlResolver.removeDotSegments(input), input)
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    fun `removeDotSegments is linear in the path length`() {
        // A server controls Location and Link, and a 256 KiB header passes OkHttp's limit. Each
        // step used to copy the rest of the path, so these took tens of seconds each.
        val n = 1 shl 18
        assertEquals("/", UrlResolver.removeDotSegments("/" + "./".repeat(n)))
        assertEquals("/" + "a/".repeat(n), UrlResolver.removeDotSegments("/" + "a/".repeat(n)))
        assertEquals("/", UrlResolver.removeDotSegments("/" + "a/../".repeat(n)))
        assertEquals("/g", UrlResolver.removeDotSegments("/" + "a/".repeat(n) + "../".repeat(n) + "g"))
    }
}
