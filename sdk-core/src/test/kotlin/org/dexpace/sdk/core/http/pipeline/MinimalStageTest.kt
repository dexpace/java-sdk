/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer
import kotlin.concurrent.thread
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A transport or authenticator may return any [CompletionStage], such as JDK 9's
 * `minimalCompletionStage()`: a `CompletableFuture` that refuses that class's own methods.
 */
class MinimalStageTest {
    private val sampleReq = TestExecutors.sampleRequest("/minimal-stage")

    /** JDK 9's `CompletableFuture.MinimalStage`, which the JDK 8 these tests run on does not have. */
    private class MinimalStage<T> : CompletableFuture<T>() {
        private val attached = CountDownLatch(1)

        fun awaitAttachment(): Boolean = attached.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)

        override fun toCompletableFuture(): CompletableFuture<T> {
            val copy =
                object : CompletableFuture<T>() {
                    override fun whenComplete(action: BiConsumer<in T, in Throwable>): CompletableFuture<T> {
                        val dependent = super.whenComplete(action)
                        attached.countDown()
                        return dependent
                    }
                }
            whenComplete { value, error ->
                if (error != null) {
                    copy.completeExceptionally(error)
                } else {
                    copy.complete(value)
                }
            }
            return copy
        }

        override fun isDone(): Boolean = throw UnsupportedOperationException()

        override fun isCancelled(): Boolean = throw UnsupportedOperationException()

        override fun isCompletedExceptionally(): Boolean = throw UnsupportedOperationException()

        override fun get(): T = throw UnsupportedOperationException()

        override fun get(
            timeout: Long,
            unit: TimeUnit,
        ): T = throw UnsupportedOperationException()

        override fun getNow(valueIfAbsent: T): T = throw UnsupportedOperationException()

        override fun join(): T = throw UnsupportedOperationException()
    }

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `a transport's minimal stage is awaited, done or still pending`() {
        TestExecutors.forEachDriver { send, driver ->
            for (delivery in Delivery.values()) {
                val pipeline =
                    HttpPipeline.builder(
                        asyncTransport { req ->
                            MinimalStage<Response>().also { stage ->
                                delivery.run(stage) { stage.complete(TestExecutors.okResponse(req)) }
                            }
                        },
                    ).build()
                val response = send(pipeline, sampleReq)
                assertEquals(Status.OK, response.status, "$driver, $delivery")
                response.close()
            }
        }
    }

    @Test
    fun `a transport's minimal stage delivers its failure`() {
        TestExecutors.forEachDriver { send, driver ->
            for (delivery in Delivery.values()) {
                val refused = IOException("refused")
                val pipeline =
                    HttpPipeline.builder(
                        asyncTransport {
                            MinimalStage<Response>().also { stage ->
                                delivery.run(stage) { stage.completeExceptionally(refused) }
                            }
                        },
                    ).remove("dexpace.retry").build()
                val failure = assertFailsWith<NetworkException>("$driver, $delivery") { send(pipeline, sampleReq) }
                assertEquals<Throwable?>(refused, failure.cause, "$driver, $delivery")
            }
        }
    }

    @Test
    fun `an authenticator's minimal stage is awaited`() {
        TestExecutors.forEachDriver { send, driver ->
            for (delivery in Delivery.values()) {
                val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .install(
                            Auth.builder()
                                .authenticator(stampingAuthenticator(delivery))
                                .defaultSecurity(SecurityRequirement.of("stamp"))
                                .build(),
                        ).build()
                send(pipeline, sampleReq).close()
                assertEquals("yes", transport.requests.single().headers.get("X-Stamp"), "$driver, $delivery")
            }
        }
    }

    private enum class Delivery {
        DONE {
            override fun run(
                stage: MinimalStage<*>,
                completion: () -> Unit,
            ) = completion()
        },
        PENDING {
            override fun run(
                stage: MinimalStage<*>,
                completion: () -> Unit,
            ) {
                thread(isDaemon = true) {
                    if (stage.awaitAttachment()) {
                        completion()
                    } else {
                        stage.completeExceptionally(AssertionError("Engine did not attach to MinimalStage in time"))
                    }
                }
            }
        }, ;

        abstract fun run(
            stage: MinimalStage<*>,
            completion: () -> Unit,
        )
    }

    private fun stampingAuthenticator(delivery: Delivery): Authenticator =
        object : Authenticator {
            override val scheme: String = "stamp"

            override fun authenticate(
                request: Request,
                call: Call,
                scopes: List<String>,
            ): Request = error("authenticateAsync answers")

            override fun authenticateAsync(
                request: Request,
                call: Call,
                scopes: List<String>,
            ): CompletionStage<Request> =
                MinimalStage<Request>().also { stage ->
                    delivery.run(stage) { stage.complete(request.newBuilder().addHeader("X-Stamp", "yes").build()) }
                }
        }

    private fun asyncTransport(respond: (Request) -> CompletionStage<Response>): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response = error("executeAsync answers")

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response> = respond(request)
        }

    private companion object {
        const val FAILSAFE_SECONDS: Long = 5L
    }
}
