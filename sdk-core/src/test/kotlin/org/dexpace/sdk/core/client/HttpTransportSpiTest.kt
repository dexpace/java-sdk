/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.LegacyAsyncTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.lang.reflect.Modifier
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HttpTransportSpiTest {
    @Test
    fun `lambda HttpTransport defaults forward Call NONE, return null executeAsync, true canSend, and no-op close`() {
        var seenCall: Call? = null
        val transport =
            HttpTransport { req, call ->
                seenCall = call
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val req = Request.builder().method(Method.GET).url(URL("https://api.example/items")).build()

        val resp = transport.execute(req)
        assertEquals(Status.OK, resp.status)
        assertSame(Call.NONE, seenCall, "execute(request) must delegate with Call.NONE")
        assertNull(transport.executeAsync(req, Call.NONE), "default executeAsync must return null")
        assertTrue(transport.canSend(req.url), "default canSend must return true")

        // close() is an idempotent no-op
        transport.close()
        transport.close()
    }

    @Test
    fun `default canSend refuses an http or https URL with no authority and allows the rest`() {
        // TRANSPORT-38: every transport refuses an http(s) URL with no host (RFC 9110 section
        // 4.2.1), so the SPI's default answers false for one, as such a transport's execute refuses.
        val transport = HttpTransport { _, _ -> error("not sent") }
        assertFalse(transport.canSend(URL("http:/a.example/p")))
        assertFalse(transport.canSend(URL("https:/a.example/p")))
        assertTrue(transport.canSend(URL("http://a.example/p")))
        assertTrue(transport.canSend(URL("ftp:/a.example/p")))
    }

    @Test
    fun `delegating HttpTransport forwards the exact Call object unchanged`() {
        var innerCall: Call? = null
        val delegate =
            HttpTransport { req, call ->
                innerCall = call
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val wrapper = HttpTransport { req, call -> delegate.execute(req, call) }
        val req = Request.builder().method(Method.GET).url(URL("https://api.example/items")).build()
        val liveCall = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())

        wrapper.execute(req, liveCall)
        assertSame(liveCall, innerCall)
    }

    @Test
    fun `HttpPipeline asTransport answers canSend identically to its underlying transport`() {
        val selective =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = Response.builder().request(request).status(Status.OK).protocol(Protocol.HTTP_1_1).build()

                override fun canSend(url: URL): Boolean = url.protocol == "https" && url.host == "allowed.example"
            }
        val asTransport = HttpPipeline.builder(selective).build().asTransport()

        assertTrue(asTransport.canSend(URL("https://allowed.example/ok")))
        assertFalse(asTransport.canSend(URL("http://allowed.example/plain")))
        assertFalse(asTransport.canSend(URL("https://other.example/no")))
    }

    @Test
    fun `isNonBlocking is false for a transport that only implements execute`() {
        // TRANSPORT-34: Kotlin's default -jvm-default mode gives such a class an executeAsync bridge of its own.
        val executeAsync = executeAsyncOf(ExecuteOnly())
        assertEquals(ExecuteOnly::class.java, executeAsync.declaringClass)
        assertTrue(executeAsync.isBridge)

        assertFalse(ExecuteOnly().isNonBlocking())
        assertFalse(ExecuteOnlySubclass().isNonBlocking())
        assertEquals(
            ExecuteOnlyThroughInterface::class.java,
            executeAsyncOf(ExecuteOnlyThroughInterface()).declaringClass,
        )
        assertFalse(ExecuteOnlyThroughInterface().isNonBlocking())
        assertFalse(ExecuteOnlyBesideOtherMethods().isNonBlocking())
        assertFalse(ExecuteOnlyBelowOtherMethods().isNonBlocking())
        assertFalse(HttpTransport { _, _ -> error("not sent") }.isNonBlocking())

        val pipeline = HttpPipeline.builder(ExecuteOnly()).build()
        assertTrue("ExecuteOnly (blocking)" in pipeline.describe(), pipeline.describe())
        assertFalse(pipeline.asTransport().isNonBlocking())
    }

    @Test
    fun `isNonBlocking is true for a transport with an executeAsync of its own or an inherited one`() {
        assertTrue(Async().isNonBlocking())
        assertTrue(CovariantAsync().isNonBlocking())
        assertTrue(AsyncSubclass().isNonBlocking())

        // A bridge again, but to an override rather than to HttpTransport's default.
        assertTrue(executeAsyncOf(AsyncThroughInterface()).isBridge)
        assertTrue(AsyncThroughInterface().isNonBlocking())
    }

    @Test
    fun `isNonBlocking is true for an override inherited from an interface compiled without JVM defaults`() {
        val declared =
            LegacyAsyncTransport::class.java.getMethod("executeAsync", Request::class.java, Call::class.java)
        assertTrue(Modifier.isAbstract(declared.modifiers))
        assertTrue(executeAsyncOf(AsyncThroughLegacyInterface()).isBridge)

        assertTrue(AsyncThroughLegacyInterface().isNonBlocking())
    }

    @Test
    fun `isNonBlocking survives a supertype that names a class missing at run time`() {
        // Such as a library's base class with a method for an optional dependency. The bridge may lead there,
        // so it counts as an override, and building a pipeline over the transport must not fail.
        // A class loader reports the missing class by ClassNotFoundException, or by an exception of its own.
        for (failure in listOf(ClassNotFoundException("missing"), IllegalStateException("missing"))) {
            val own = listOf(Bindable::class.java, ExecuteOnlyBindable::class.java)
            val loader = HidingClassLoader(MissingDependency::class.java, failure, own)
            val type = loader.loadClass(ExecuteOnlyBindable::class.java.name)
            assertFails { type.superclass.methods }

            val transport = type.getDeclaredConstructor().newInstance() as HttpTransport
            assertTrue(transport.isNonBlocking(), "$failure")
            HttpPipeline.builder(transport).build()
        }
    }

    @Test
    fun `isNonBlocking stays false where an interface beside a blocking superclass cannot be read`() {
        // No bridge here, so nothing hints at an override. Only JDK 8 gets as far as asking: getMethod there
        // stops at the superclass, where a later JDK reads the interface too and throws.
        assumeTrue(System.getProperty("java.specification.version") == "1.8")
        for (failure in listOf(ClassNotFoundException("missing"), IllegalStateException("missing"))) {
            val own =
                listOf(BlockingBase::class.java, BindableInterface::class.java, BlockingBindable::class.java)
            val loader = HidingClassLoader(MissingDependency::class.java, failure, own)
            val type = loader.loadClass(BlockingBindable::class.java.name)
            assertFails { type.methods }

            val constructor = type.getDeclaredConstructor().apply { isAccessible = true }
            assertFalse((constructor.newInstance() as HttpTransport).isNonBlocking(), "$failure")
        }
    }

    /** Loads the [own] classes itself, and throws [failure] for [hidden]. */
    private class HidingClassLoader(
        private val hidden: Class<*>,
        private val failure: Exception,
        private val own: List<Class<*>>,
    ) : ClassLoader(hidden.classLoader) {
        override fun loadClass(
            name: String,
            resolve: Boolean,
        ): Class<*> {
            if (name == hidden.name) {
                throw failure
            }
            val source = own.find { it.name == name } ?: return super.loadClass(name, resolve)
            return findLoadedClass(name) ?: define(source)
        }

        private fun define(source: Class<*>): Class<*> {
            val path = source.name.replace('.', '/') + ".class"
            val bytes = checkNotNull(parent.getResourceAsStream(path)).use { it.readBytes() }
            return defineClass(source.name, bytes, 0, bytes.size)
        }
    }

    private fun executeAsyncOf(transport: HttpTransport): java.lang.reflect.Method =
        transport.javaClass.getMethod("executeAsync", Request::class.java, Call::class.java)

    private open class ExecuteOnly : HttpTransport {
        override fun execute(
            request: Request,
            call: Call,
        ): Response = error("not sent")
    }

    private class ExecuteOnlySubclass : ExecuteOnly()

    private interface TransportWithoutOverride : HttpTransport

    private class ExecuteOnlyThroughInterface : TransportWithoutOverride {
        override fun execute(
            request: Request,
            call: Call,
        ): Response = error("not sent")
    }

    /** Has a static and an overloaded `executeAsync`, neither of which a pipeline calls. */
    private class ExecuteOnlyBesideOtherMethods : HttpTransportJavaTest.StaticExecuteAsync(), HttpTransport {
        override fun execute(
            request: Request,
            call: Call,
        ): Response = error("not sent")

        @Suppress("unused")
        fun executeAsync(
            request: Any,
            call: Call,
        ): String = "$request $call"
    }

    /** Each method differs from `executeAsync` in one way that rules it out as what a bridge calls. */
    @Suppress("unused")
    open class OtherMethods {
        fun oneParameter(request: Request): CompletionStage<Response>? = error("$request")

        fun otherRequest(
            request: String,
            call: Call,
        ): CompletionStage<Response>? = error("$request $call")

        fun otherCall(
            request: Request,
            call: String,
        ): CompletionStage<Response>? = error("$request $call")

        fun otherResult(
            request: Request,
            call: Call,
        ): String = "$request $call"
    }

    private class ExecuteOnlyBelowOtherMethods : OtherMethods(), HttpTransport {
        override fun execute(
            request: Request,
            call: Call,
        ): Response = error("not sent")
    }

    private open class Async : ExecuteOnly() {
        override fun executeAsync(
            request: Request,
            call: Call,
        ): CompletionStage<Response>? = CompletableFuture()
    }

    private class AsyncSubclass : Async()

    private class CovariantAsync : ExecuteOnly() {
        override fun executeAsync(
            request: Request,
            call: Call,
        ): CompletableFuture<Response> = CompletableFuture()
    }

    private interface AsyncTransport : HttpTransport {
        override fun executeAsync(
            request: Request,
            call: Call,
        ): CompletionStage<Response>? = CompletableFuture()
    }

    private class AsyncThroughInterface : AsyncTransport {
        override fun execute(
            request: Request,
            call: Call,
        ): Response = error("not sent")
    }

    private class AsyncThroughLegacyInterface : LegacyAsyncTransport {
        override fun execute(
            request: Request,
            call: Call,
        ): Response = error("not sent")
    }
}

// Top-level, as a class loader of its own cannot load a nested class apart from the one around it.

/** Stands for a class of an optional dependency. */
internal class MissingDependency

internal open class Bindable {
    @Suppress("unused", "UNUSED_PARAMETER")
    fun bindTo(dependency: MissingDependency) {
        // Never called: only its signature matters.
    }
}

internal class ExecuteOnlyBindable : Bindable(), HttpTransport {
    override fun execute(
        request: Request,
        call: Call,
    ): Response = error("not sent")
}
