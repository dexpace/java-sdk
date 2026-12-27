/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DigestAlgorithmTest {
    @Test
    fun `enum exposes all four supported algorithms`() {
        val all = DigestAlgorithm.entries.toSet()
        assertEquals(
            setOf(
                DigestAlgorithm.MD5,
                DigestAlgorithm.MD5_SESS,
                DigestAlgorithm.SHA_256,
                DigestAlgorithm.SHA_256_SESS,
            ),
            all,
        )
        assertEquals(4, DigestAlgorithm.entries.size)
    }

    @Test
    fun `values array round-trips with entries`() {
        assertEquals(DigestAlgorithm.entries, DigestAlgorithm.values().toList())
    }

    @Test
    fun `valueOf reverses name for each entry`() {
        for (entry in DigestAlgorithm.entries) {
            assertSame(entry, DigestAlgorithm.valueOf(entry.name))
        }
    }

    @Test
    fun `javaName matches the JCA algorithm name`() {
        assertEquals("MD5", DigestAlgorithm.MD5.jcaAlgorithm)
        assertEquals("MD5", DigestAlgorithm.MD5_SESS.jcaAlgorithm)
        assertEquals("SHA-256", DigestAlgorithm.SHA_256.jcaAlgorithm)
        assertEquals("SHA-256", DigestAlgorithm.SHA_256_SESS.jcaAlgorithm)
    }

    @Test
    fun `headerName matches the RFC 7616 spelling`() {
        assertEquals("MD5", DigestAlgorithm.MD5.wireName)
        assertEquals("MD5-sess", DigestAlgorithm.MD5_SESS.wireName)
        assertEquals("SHA-256", DigestAlgorithm.SHA_256.wireName)
        assertEquals("SHA-256-sess", DigestAlgorithm.SHA_256_SESS.wireName)
    }

    @Test
    fun `sessionVariant flag is set for sess variants only`() {
        assertFalse(DigestAlgorithm.MD5.isSessionVariant)
        assertTrue(DigestAlgorithm.MD5_SESS.isSessionVariant)
        assertFalse(DigestAlgorithm.SHA_256.isSessionVariant)
        assertTrue(DigestAlgorithm.SHA_256_SESS.isSessionVariant)
    }

    @Test
    fun `fromString accepts canonical spelling for each algorithm`() {
        assertSame(DigestAlgorithm.MD5, DigestAlgorithm.parse("MD5"))
        assertSame(DigestAlgorithm.MD5_SESS, DigestAlgorithm.parse("MD5-sess"))
        assertSame(DigestAlgorithm.SHA_256, DigestAlgorithm.parse("SHA-256"))
        assertSame(DigestAlgorithm.SHA_256_SESS, DigestAlgorithm.parse("SHA-256-sess"))
    }

    @Test
    fun `fromString is case-insensitive`() {
        assertSame(DigestAlgorithm.MD5, DigestAlgorithm.parse("md5"))
        assertSame(DigestAlgorithm.MD5_SESS, DigestAlgorithm.parse("md5-SESS"))
        assertSame(DigestAlgorithm.SHA_256, DigestAlgorithm.parse("sha-256"))
        assertSame(DigestAlgorithm.SHA_256_SESS, DigestAlgorithm.parse("sha-256-sess"))
    }

    @Test
    fun `fromString returns null for unsupported algorithm SHA-512-256`() {
        assertNull(DigestAlgorithm.parse("SHA-512-256"))
    }

    @Test
    fun `fromString returns null for unknown garbage input`() {
        assertNull(DigestAlgorithm.parse("not-an-algorithm"))
        assertNull(DigestAlgorithm.parse(""))
    }
}
