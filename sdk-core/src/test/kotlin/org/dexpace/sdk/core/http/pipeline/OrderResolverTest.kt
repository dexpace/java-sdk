/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OrderResolverTest {
    @Test
    fun `SD-38 deciding input 1 resolves A(after C), B, C as B, C, A using Kahn smallest-key tie-break`() {
        val nodes =
            listOf(
                OrderResolver.Node(
                    "A",
                    "p.a",
                    "p.a",
                    entryIndex = 0,
                    regSeq = 0,
                    beforeIds = emptySet(),
                    afterIds = setOf("p.c"),
                ),
                OrderResolver.Node(
                    "B",
                    "p.b",
                    "p.b",
                    entryIndex = 1,
                    regSeq = 0,
                    beforeIds = emptySet(),
                    afterIds = emptySet(),
                ),
                OrderResolver.Node(
                    "C",
                    "p.c",
                    "p.c",
                    entryIndex = 2,
                    regSeq = 0,
                    beforeIds = emptySet(),
                    afterIds = emptySet(),
                ),
            )
        val res = OrderResolver.resolve(nodes)
        assertTrue(res.cycleMembers.isEmpty())
        assertTrue(res.unmatched.isEmpty())
        assertEquals(listOf("B", "C", "A"), res.ordered.map { it.item })
        assertEquals("entry order", res.ordered[0].reason)
        assertEquals("entry order", res.ordered[1].reason)
        assertEquals("constraint after p.c", res.ordered[2].reason)
    }

    @Test
    fun `ties break by entryIndex then regSeq, unmatched constraints succeed, and cycles are reported`() {
        val tied =
            listOf(
                OrderResolver.Node(
                    "second",
                    "p.1",
                    "p.1#2",
                    entryIndex = 0,
                    regSeq = 1,
                    beforeIds = emptySet(),
                    afterIds = emptySet(),
                ),
                OrderResolver.Node(
                    "first",
                    "p.1",
                    "p.1#1",
                    entryIndex = 0,
                    regSeq = 0,
                    beforeIds = emptySet(),
                    afterIds = emptySet(),
                ),
                OrderResolver.Node(
                    "third",
                    "p.2",
                    "p.2#1",
                    entryIndex = 1,
                    regSeq = 0,
                    beforeIds = emptySet(),
                    afterIds = setOf("absent"),
                ),
            )
        val tiedRes = OrderResolver.resolve(tied)
        assertEquals(listOf("first", "second", "third"), tiedRes.ordered.map { it.item })
        assertEquals(1, tiedRes.unmatched.size)
        assertEquals("p.2#1 after absent", tiedRes.unmatched[0].describe())

        val cyclic =
            listOf(
                OrderResolver.Node("A", "p.a", "p.a", 0, 0, beforeIds = setOf("p.b"), afterIds = emptySet()),
                OrderResolver.Node("B", "p.b", "p.b", 1, 0, beforeIds = setOf("p.a"), afterIds = emptySet()),
            )
        val cycleRes = OrderResolver.resolve(cyclic)
        assertEquals(listOf("p.a", "p.b"), cycleRes.cycleMembers)
    }

    @Test
    fun `unmatched constraints on anonymous handlers build cleanly and appear in describe`() {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .onRequest(Position.CALL, Order.after("acme.missing").andBefore("acme.alsoMissing")) { req, _ -> req }
                .build()

        val desc = pipeline.describe()
        assertTrue(desc.contains("unmatched constraints:"), "describe must list unmatched constraints:\n$desc")
        assertTrue(desc.contains("after acme.missing"), "describe missing after target:\n$desc")
        assertTrue(desc.contains("before acme.alsoMissing"), "describe missing before target:\n$desc")

        val req = Request.builder().method(Method.GET).url(URL("https://api.example/o")).build()
        pipeline.send(req).use { assertEquals(Status.OK, it.status) }
    }

    @Test
    fun `Order rejects blank plugin ids and preserves value equality`() {
        assertFailsWith<IllegalArgumentException> { Order.before(" ") }
        assertFailsWith<IllegalArgumentException> { Order.after("") }
        assertEquals(Order.before("a").andAfter("b"), Order.after("b").andBefore("a"))
        assertEquals(Order.NONE, Order.before())
    }
}
