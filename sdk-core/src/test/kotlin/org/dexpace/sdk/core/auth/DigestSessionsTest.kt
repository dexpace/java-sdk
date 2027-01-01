/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.http.pipeline.Origin
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DigestSessions] LRU isolation, session renewal, and accepted-realm tracking
 * (AUTH-18, AUTH-19, AUTH-47).
 */
class DigestSessionsTest {
    private fun originOf(url: String): Origin = checkNotNull(Origin.of(URL(url)))

    private fun challenge(
        realm: String = "api",
        nonce: String = "n1",
        algorithm: DigestAlgorithm = DigestAlgorithm.SHA_256,
        qopAuth: Boolean = true,
    ): DigestChallenge =
        DigestChallenge(
            realm = realm,
            nonce = nonce,
            opaque = null,
            algorithm = algorithm,
            qopAuth = qopAuth,
            charset = Charsets.UTF_8,
            userhash = false,
        )

    @Test
    fun `active session survives 3000 foreign nonces and keeps its count and cnonce when re-offered`() {
        val sessions = DigestSessions()
        val homeOrigin = originOf("https://home.example")
        val initial = sessions.accept(homeOrigin, challenge(nonce = "home-nonce"), "alice", "secret")
        val initialCnonce = initial.cnonce
        assertEquals(1L, initial.nextCount())
        assertEquals(2L, initial.nextCount())

        // Flood foreign origins with 3,000 nonces while homeOrigin stays in use.
        val foreignCount = 20
        val foreignOrigins = List(foreignCount) { i -> originOf("https://foreign-$i.example") }
        repeat(3_000) { i ->
            val foreign = foreignOrigins[i % foreignCount]
            sessions.accept(foreign, challenge(nonce = "foreign-nonce-$i"), "alice", "secret")
            if (i % 50 == 0) {
                assertNotNull(sessions.current(homeOrigin))
            }
        }

        // Re-offering home-nonce on homeOrigin must reuse the same counter and cnonce.
        val renewed = sessions.accept(homeOrigin, challenge(nonce = "home-nonce"), "alice", "secret")
        assertEquals(initialCnonce, renewed.cnonce, "cnonce must stay constant across nonce reuse")
        assertEquals(3L, renewed.nextCount(), "nonce count must continue from 3, not reset to 1")
    }

    @Test
    fun `foreign nonces on one origin do not push out an idle origin under MAX_ORIGINS`() {
        val sessions = DigestSessions()
        val homeOrigin = originOf("https://home.example")
        val noisyOrigin = originOf("https://noisy.example")

        val homeSession = sessions.accept(homeOrigin, challenge(nonce = "home-nonce"), "alice", "secret")
        assertEquals(1L, homeSession.nextCount())

        // Even with zero access to homeOrigin, 3,000 nonces on noisyOrigin only evict noisyOrigin's queue.
        repeat(3_000) { i ->
            sessions.accept(noisyOrigin, challenge(nonce = "noisy-$i"), "alice", "secret")
        }

        val current = assertNotNull(sessions.current(homeOrigin))
        assertEquals("home-nonce", current.nonce)
        assertEquals(homeSession.cnonce, current.cnonce)
        assertEquals(2L, current.nextCount())
    }

    @Test
    fun `renewedBy shares the exact AtomicLong counter across concurrent callers and re-derives ha1`() {
        val sessions = DigestSessions()
        val origin = originOf("https://api.example")
        val s1 =
            sessions.accept(
                origin,
                challenge(realm = "realm-a", nonce = "shared-nonce", algorithm = DigestAlgorithm.SHA_256_SESS),
                "alice",
                "secret",
            )
        val s2 =
            sessions.accept(
                origin,
                challenge(realm = "realm-b", nonce = "shared-nonce", algorithm = DigestAlgorithm.SHA_256_SESS),
                "alice",
                "secret",
            )

        // Same cnonce, different ha1 because realm changed.
        assertEquals(s1.cnonce, s2.cnonce)
        assertNotEquals(s1.ha1, s2.ha1, "renewedBy must derive ha1 afresh when realm changes")

        // Concurrent increments on s1 and s2 must share the exact same AtomicLong (no duplicate counts).
        val threads = 8
        val perThread = 50
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val counts = ConcurrentLinkedQueue<Long>()
        try {
            repeat(threads) { idx ->
                val target = if (idx % 2 == 0) s1 else s2
                pool.submit {
                    try {
                        start.await()
                        repeat(perThread) {
                            counts.add(target.nextCount())
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        val list = counts.toList()
        assertEquals(threads * perThread, list.size)
        assertEquals(list.size, list.toSet().size, "old and renewed sessions must share one AtomicLong")
        assertEquals((threads * perThread).toLong(), list.max())
    }

    @Test
    fun `acceptedRealms tracks up to MAX_REALMS_PER_ORIGIN realms independently per origin`() {
        val sessions = DigestSessions()
        val origin = originOf("https://api.example")
        val realms = List(DigestSessions.MAX_REALMS_PER_ORIGIN) { "realm-$it" }
        for (r in realms) {
            sessions.markRealmAccepted(origin, r)
        }
        for (r in realms) {
            assertTrue(sessions.isRealmAccepted(origin, r), "expected $r to remain accepted")
        }

        // Unmarking one realm leaves the others intact.
        sessions.unmarkRealmAccepted(origin, "realm-0")
        assertFalse(sessions.isRealmAccepted(origin, "realm-0"))
        assertTrue(sessions.isRealmAccepted(origin, "realm-1"))
    }
}
