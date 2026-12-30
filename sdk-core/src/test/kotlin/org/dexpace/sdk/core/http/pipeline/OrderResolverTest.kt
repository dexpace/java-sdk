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
import kotlin.test.assertNotEquals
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

        // A node ordered after a cycle, a node between two cycles, and a self-constrained node:
        // only nodes on a cycle are members (PLUG-9).
        val downstream =
            listOf(
                OrderResolver.Node("A", "p.a", "p.a", 0, 0, beforeIds = setOf("p.b"), afterIds = emptySet()),
                OrderResolver.Node("B", "p.b", "p.b", 1, 0, beforeIds = setOf("p.a"), afterIds = emptySet()),
                OrderResolver.Node("C", "p.c", "p.c", 2, 0, beforeIds = emptySet(), afterIds = setOf("p.a")),
                OrderResolver.Node("D", "p.d", "p.d", 3, 0, beforeIds = setOf("p.e"), afterIds = setOf("p.c")),
                OrderResolver.Node("E", "p.e", "p.e", 4, 0, beforeIds = setOf("p.f"), afterIds = emptySet()),
                OrderResolver.Node("F", "p.f", "p.f", 5, 0, beforeIds = setOf("p.e"), afterIds = emptySet()),
                OrderResolver.Node("G", "p.g", "p.g", 6, 0, beforeIds = setOf("p.g"), afterIds = emptySet()),
            )
        assertEquals(listOf("p.a", "p.b", "p.e", "p.f", "p.g"), OrderResolver.resolve(downstream).cycleMembers)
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

    @Test
    fun `Order equality tells apart orders that differ only in their after ids`() {
        assertNotEquals(Order.after("a"), Order.after("b"))
        assertNotEquals(Order.before("x").andAfter("a"), Order.before("x"))
    }

    @Test
    fun `SD-38 deciding input 2 orders h1 before h2 when P1 requires P2 despite P2 installing first`() {
        val installLog = ArrayList<String>()
        val executionLog = ArrayList<String>()
        val p1 =
            object : HttpPlugin {
                override val id: String = "acme.p1"
                override val requiredPlugins: Set<String> = setOf("acme.p2")

                override fun install(builder: HttpPipeline.Builder) {
                    installLog.add("P1")
                    builder.onRequest(Position.CALL) { req, _ ->
                        executionLog.add("h1")
                        req
                    }
                }
            }
        val p2 =
            object : HttpPlugin {
                override val id: String = "acme.p2"

                override fun install(builder: HttpPipeline.Builder) {
                    installLog.add("P2")
                    builder.onRequest(Position.CALL) { req, _ ->
                        executionLog.add("h2")
                        req
                    }
                }
            }

        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val pipeline = HttpPipeline.builder(transport).install(p1).install(p2).build()

        // P2 installed first due to requires, yet h1 executes before h2 by (entryIndex, regSeq) key
        assertEquals(listOf("P2", "P1"), installLog)

        val req = Request.builder().method(Method.GET).url(URL("https://api.example/sd38")).build()
        pipeline.send(req).use { assertEquals(Status.OK, it.status) }
        assertEquals(listOf("h1", "h2"), executionLog)
    }

    @Test
    fun `replacing a plugin by id keeps its entry position in execution and describe`() {
        val log = ArrayList<String>()
        val p1Original =
            object : HttpPlugin {
                override val id: String = "acme.first"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ ->
                        log.add("first-v1")
                        req
                    }
                }
            }
        val p1Replacement =
            object : HttpPlugin {
                override val id: String = "acme.first"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ ->
                        log.add("first-v2")
                        req
                    }
                }
            }
        val p2 =
            object : HttpPlugin {
                override val id: String = "acme.second"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ ->
                        log.add("second")
                        req
                    }
                }
            }

        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val beforeReplace =
            HttpPipeline.builder(transport)
                .install(p1Original)
                .onRequest(Position.CALL) { req, _ ->
                    log.add("anon")
                    req
                }
                .install(p2)
                .build()
        val afterReplace =
            HttpPipeline.builder(transport)
                .install(p1Original)
                .onRequest(Position.CALL) { req, _ ->
                    log.add("anon")
                    req
                }
                .install(p2)
                .install(p1Replacement) // replaces p1Original in place at entry 0
                .build()

        assertEquals(beforeReplace.describe(), afterReplace.describe())

        val req = Request.builder().method(Method.GET).url(URL("https://api.example/replace")).build()
        afterReplace.send(req).use { assertEquals(Status.OK, it.status) }
        assertEquals(listOf("first-v2", "anon", "second"), log)
    }

    @Test
    fun `interceptors nest outermost-first while hooks follow resolved order and keep regSeq`() {
        val events = ArrayList<String>()
        val outer =
            object : HttpPlugin {
                override val id: String = "acme.outer"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.intercept(Position.CALL, Order.before("acme.inner")) { req, chain ->
                        events.add("outer.enter")
                        val resp = chain.proceed(req)
                        events.add("outer.exit")
                        resp
                    }
                    builder.onRequest(Position.CALL) { req, _ ->
                        events.add("outer.req1")
                        req
                    }
                    builder.onRequest(Position.CALL) { req, _ ->
                        events.add("outer.req2")
                        req
                    }
                }
            }
        val inner =
            object : HttpPlugin {
                override val id: String = "acme.inner"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.intercept(Position.CALL) { req, chain ->
                        events.add("inner.enter")
                        val resp = chain.proceed(req)
                        events.add("inner.exit")
                        resp
                    }
                }
            }

        val transport =
            FakeHttpTransport().respond { req, _ ->
                events.add("transport")
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val pipeline = HttpPipeline.builder(transport).install(inner).install(outer).build()
        val req = Request.builder().method(Method.GET).url(URL("https://api.example/nest")).build()
        pipeline.send(req).use { assertEquals(Status.OK, it.status) }

        assertEquals(
            listOf(
                "outer.enter",
                "inner.enter",
                "outer.req1",
                "outer.req2",
                "transport",
                "inner.exit",
                "outer.exit",
            ),
            events,
        )
        assertTrue(pipeline.describe().contains("acme.outer#1"))
        assertTrue(pipeline.describe().contains("acme.outer#2"))
    }

    @Test
    fun `single-handler self-constraint is reported as a cycle and reciprocal constraints keep both reasons`() {
        val selfBefore =
            listOf(
                OrderResolver.Node("A", "p.self", "p.self", 0, 0, beforeIds = setOf("p.self"), afterIds = emptySet()),
            )
        assertEquals(listOf("p.self"), OrderResolver.resolve(selfBefore).cycleMembers)

        val selfAfter =
            listOf(
                OrderResolver.Node("A", "p.self", "p.self", 0, 0, beforeIds = emptySet(), afterIds = setOf("p.self")),
            )
        assertEquals(listOf("p.self"), OrderResolver.resolve(selfAfter).cycleMembers)

        val reciprocal =
            listOf(
                OrderResolver.Node("A", "p.a", "p.a", 0, 0, beforeIds = setOf("p.b"), afterIds = emptySet()),
                OrderResolver.Node("B", "p.b", "p.b", 1, 0, beforeIds = emptySet(), afterIds = setOf("p.a")),
            )
        val res = OrderResolver.resolve(reciprocal)
        assertTrue(res.cycleMembers.isEmpty())
        assertEquals(listOf("A", "B"), res.ordered.map { it.item })
        assertTrue(res.ordered[0].reason.contains("constraint before p.b"))
        assertTrue(res.ordered[1].reason.contains("constraint after p.a"))
    }
}
