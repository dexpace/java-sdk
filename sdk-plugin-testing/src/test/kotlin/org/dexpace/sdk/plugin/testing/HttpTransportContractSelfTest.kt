/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import okhttp3.OkHttpClient
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.discovery.DiscoverySelectors.selectMethod
import org.junit.platform.testkit.engine.EngineTestKit
import java.io.IOException
import java.net.ConnectException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Self-tests for [HttpTransportContract]: it compiles, starts and stops its server cleanly, is wired into
 * `:sdk-plugin-testing:test` and the root Kover aggregate, fails a transport whose `executeAsync` alone
 * is broken, and proves every added conformance row rejects a faulty transport that violates it.
 */
class HttpTransportContractSelfTest {
    @Test
    fun contractServerLifecycleStartsAndStopsCleanly() {
        val contract =
            object : HttpTransportContract() {
                override fun managedTransport(readTimeout: Duration?): HttpTransport = FakeHttpTransport()

                override fun unmanagedClientTransport(): HttpTransport = FakeHttpTransport()

                override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport = FakeHttpTransport()

                override fun expectedRequestsOnDroppedConnection(method: Method): Int = 1

                override fun expectedRejectedProbeUrls(port: Int): Set<String> = emptySet()

                fun serverPort(): Int = server.port

                fun droppedGetDeliveries(): Int = expectedRequestsOnDroppedConnection(Method.GET)
            }
        contract.startContractServer()
        try {
            assertTrue(contract.serverPort() > 0)
            assertEquals(1, contract.droppedGetDeliveries())
        } finally {
            contract.stopContractServer()
        }
    }

    @Test
    fun everyCaseOverBothMembersFailsATransportWithABrokenExecuteAsync() {
        val cases =
            listOf(
                "headersHeldPastTheCallTimeoutEndInDeadlineExceeded",
                "callTimeoutEndsAtHeadersAndDoesNotCutBodyRead",
                "callTimeoutDoesNotCutABodySilentForLongerThanIt",
                "callTimeoutOutlastsTheReadTimeoutUntilTheHeadersOnly",
                "attemptTimeoutWithCallTimeLeftSurfacesAsRetryableNetworkException",
                "remainingZeroAtWatchdogArmingStillBoundsHeaders",
                "hostHeaderIsDroppedInFavourOfUrlAuthority",
                "defaultPipelineResolvesRelativeRedirectLocationsPerRfc3986",
                "perCallTimeoutAppliesOnlyToThatCallAndLeavesClientUntouched",
                "nativeRejectedHeaderIsDroppedWhileValidHeadersAndBodyDispatch",
                "closeLeavesUnmanagedClientUsable",
                "singleUseBodyWritesAtMostOnceAndFailedWriteNeverCompletesRequest",
                "bodyWriteRuntimeExceptionPropagatesUnchangedAndIsNotRetried",
                "bodyWriteIoExceptionIsRetriedAtSmallAndLargeSizes",
                "knownLengthMismatchIsNonRetryableAtSmallAndLargeSizes",
                "streamedBodyFailureAfterWritingReportsMayHaveReachedServerAndHonoursFinalCause",
                "connectionRefusedSurfacesAsRetryableNotReachedNetworkException",
                "nonStandardStatusCodesSurfaceFaithfullyWithReadableAndCloseableBody",
                "responseBodyStreamsLazilyAndCloseReleasesConnection",
                "serviceUnavailableWithZeroRetryAfterIsNotNativelyResent",
                "rawSocketUtf8AndFoldedHeadersAgreeAcrossTransports",
                "gzipResponsesStayRawWithoutDecompressionAndInflateWithPlugin",
            )
        val messages = failuresOf(KnownBadAsyncTransportContract::class.java, cases)
        assertEquals(cases.toSet(), messages.keys, "Each case must fail")
        for ((case, message) in messages) {
            assertTrue(message.contains(KnownBadAsyncTransport.FAILURE), "$case failed without executeAsync: $message")
        }
    }

    @Test
    fun aCaseOverExecuteAsyncFailsWhereExecuteRunsInstead() {
        val case = "hostHeaderIsDroppedInFavourOfUrlAuthority"
        val message = failuresOf(KnownBadNullStageTransportContract::class.java, listOf(case))[case].orEmpty()
        assertTrue(message.contains("execute ran where the case exercises executeAsync"), message)
    }

    @Test
    fun everyMissingMustAndParityContractRowRejectsAFaultyTransport() {
        val checks =
            listOf(
                SharedTimeoutFaultContract::class.java to
                    "perCallTimeoutAppliesOnlyToThatCallAndLeavesClientUntouched",
                HeaderRejectionEscapesFaultContract::class.java to
                    "nativeRejectedHeaderIsDroppedWhileValidHeadersAndBodyDispatch",
                CloseDisablesUnmanagedFaultContract::class.java to
                    "closeLeavesUnmanagedClientUsable",
                CloseNotIdempotentFaultContract::class.java to
                    "closeIsIdempotentAndPreservesInterruptFlag",
                CloseClearsInterruptFaultContract::class.java to
                    "closeIsIdempotentAndPreservesInterruptFlag",
                DoubleWriteSingleUseFaultContract::class.java to
                    "singleUseBodyWritesAtMostOnceAndFailedWriteNeverCompletesRequest",
                FailedWriteDispatchesFaultContract::class.java to
                    "singleUseBodyWritesAtMostOnceAndFailedWriteNeverCompletesRequest",
                WrapRuntimeAsNetworkFaultContract::class.java to
                    "bodyWriteRuntimeExceptionPropagatesUnchangedAndIsNotRetried",
                FinalIoBodyFaultContract::class.java to
                    "bodyWriteIoExceptionIsRetriedAtSmallAndLargeSizes",
                RetryableMismatchFaultContract::class.java to
                    "knownLengthMismatchIsNonRetryableAtSmallAndLargeSizes",
                UnwrappedStreamedBodyFaultContract::class.java to
                    "streamedBodyFailureAfterWritingReportsMayHaveReachedServerAndHonoursFinalCause",
                RawConnectExceptionFaultContract::class.java to
                    "connectionRefusedSurfacesAsRetryableNotReachedNetworkException",
                RejectVendorStatusFaultContract::class.java to
                    "nonStandardStatusCodesSurfaceFaithfullyWithReadableAndCloseableBody",
                EagerBufferBodyFaultContract::class.java to
                    "responseBodyStreamsLazilyAndCloseReleasesConnection",
                Native503ResendFaultContract::class.java to
                    "serviceUnavailableWithZeroRetryAfterIsNotNativelyResent",
                CorruptedHeadersFaultContract::class.java to
                    "rawSocketUtf8AndFoldedHeadersAgreeAcrossTransports",
                SilentGzipInflationFaultContract::class.java to
                    "gzipResponsesStayRawWithoutDecompressionAndInflateWithPlugin",
            )
        for ((contractClass, caseName) in checks) {
            val failures = failuresOf(contractClass, listOf(caseName))
            assertTrue(
                caseName in failures,
                "${contractClass.simpleName} must fail $caseName, but passed",
            )
        }
    }

    /** Runs [cases] of [contract] and returns each that failed, with its failure and causes. */
    private fun failuresOf(
        contract: Class<out HttpTransportContract>,
        cases: List<String>,
    ): Map<String, String> =
        cases
            .fold(EngineTestKit.engine("junit-jupiter")) { kit, case -> kit.selectors(selectMethod(contract, case)) }
            .execute()
            .testEvents()
            .failed()
            .list()
            .associate { event ->
                val thrown = event.getRequiredPayload(TestExecutionResult::class.java).throwable.get()
                val causes = generateSequence(thrown) { it.cause }.joinToString()
                event.testDescriptor.displayName.removeSuffix("()") to causes
            }
}

/**
 * Known-bad transport: [execute] works, while [executeAsync] returns [stage], by default a failure no transport
 * may give.
 */
internal class KnownBadAsyncTransport(
    private val delegate: HttpTransport,
    private val stage: CompletionStage<Response>? = Futures.failed(IllegalStateException(FAILURE)),
) : HttpTransport {
    override fun execute(
        request: Request,
        call: Call,
    ): Response = delegate.execute(request, call)

    override fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response>? = stage

    override fun canSend(url: URL): Boolean = delegate.canSend(url)

    override fun close() = delegate.close()

    companion object {
        const val FAILURE: String = "known-bad executeAsync"
    }
}

@Tag("known-bad")
internal open class KnownBadAsyncTransportContract : HttpTransportContract() {
    override val isNonBlockingTransport: Boolean = true

    override fun managedTransport(readTimeout: Duration?): HttpTransport =
        KnownBadAsyncTransport(OkHttpTransport.builder().apply { readTimeout?.let { readTimeout(it) } }.build())

    override fun unmanagedClientTransport(): HttpTransport = managedTransport(null)

    override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport = managedTransport(null)

    override fun expectedRequestsOnDroppedConnection(method: Method): Int = 1

    override fun expectedRejectedProbeUrls(port: Int): Set<String> = emptySet()
}

/** Declares a non-blocking path its transport never offers, so the engine runs `execute` in its place. */
@Tag("known-bad")
internal class KnownBadNullStageTransportContract : KnownBadAsyncTransportContract() {
    override fun managedTransport(readTimeout: Duration?): HttpTransport =
        KnownBadAsyncTransport(OkHttpTransport.builder().build(), stage = null)
}

/** Base helper for targeted faulty-transport self-tests delegating to [OkHttpTransport]. */
@Tag("known-bad")
internal abstract class FaultyTransportContractBase : HttpTransportContract() {
    override fun managedTransport(readTimeout: Duration?): HttpTransport {
        val builder = OkHttpTransport.builder()
        if (readTimeout != null) {
            builder.readTimeout(readTimeout)
        }
        return wrapManaged(builder.build())
    }

    override fun unmanagedClientTransport(): HttpTransport = wrapUnmanaged(OkHttpTransport.create(OkHttpClient()))

    override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport =
        OkHttpTransport.builder().proxy(proxy).build()

    override fun expectedRequestsOnDroppedConnection(method: Method): Int = 1

    override fun expectedRejectedProbeUrls(port: Int): Set<String> = emptySet()

    protected open fun wrapManaged(delegate: HttpTransport): HttpTransport = delegate

    protected open fun wrapUnmanaged(delegate: HttpTransport): HttpTransport = delegate
}

/** Violates TRANSPORT-5 by mutating a shared shortest timeout across calls on one transport. */
@Tag("known-bad")
internal class SharedTimeoutFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport {
        val sharedBound = AtomicReference<Duration?>()
        return object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                val rem = call.remainingTime()
                if (rem != null) {
                    sharedBound.accumulateAndGet(rem) { cur, next ->
                        if (cur == null || (next != null && next < cur)) next else cur
                    }
                }
                val bound = sharedBound.get()
                if (bound != null && rem == null) {
                    throw DeadlineExceededException("leaked shared timeout $bound")
                }
                return delegate.execute(request, call)
            }
        }
    }
}

/** Violates TRANSPORT-12 by letting native-rejected header exceptions escape. */
@Tag("known-bad")
internal class HeaderRejectionEscapesFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                require(request.headers.names().none { it.contains(' ') }) {
                    "native rejected non-token header"
                }
                return delegate.execute(request, call)
            }
        }
}

/** Violates TRANSPORT-15 by shutting down / disabling an unmanaged client on close(). */
@Tag("known-bad")
internal class CloseDisablesUnmanagedFaultContract : FaultyTransportContractBase() {
    override fun wrapUnmanaged(delegate: HttpTransport): HttpTransport {
        val closed = AtomicBoolean(false)
        return object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                if (closed.get()) {
                    throw IOException("unmanaged client was closed")
                }
                return delegate.execute(request, call)
            }

            override fun close() {
                closed.set(true)
                delegate.close()
            }
        }
    }
}

/** Violates TRANSPORT-16 by failing on a second close(). */
@Tag("known-bad")
internal class CloseNotIdempotentFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport {
        val closes = AtomicInteger(0)
        return object : HttpTransport by delegate {
            override fun close() {
                check(closes.incrementAndGet() == 1) { "close() called twice" }
                delegate.close()
            }
        }
    }
}

/** Violates TRANSPORT-16 by clearing the calling thread's interrupt flag in close(). */
@Tag("known-bad")
internal class CloseClearsInterruptFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun close() {
                Thread.interrupted()
                delegate.close()
            }
        }
}

/** Violates TRANSPORT-17 by writing a single-use body twice before dispatch. */
@Tag("known-bad")
internal class DoubleWriteSingleUseFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                val body = request.body
                if (body != null && !body.isReplayable()) {
                    body.writeTo(Io.provider.buffer())
                }
                return delegate.execute(request, call)
            }
        }
}

/** Violates TRANSPORT-17 by letting a failed body write complete a request on the wire before throwing. */
@Tag("known-bad")
internal class FailedWriteDispatchesFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                if (request.url.path == "/t17-fail") {
                    val body = requireNotNull(request.body)
                    val writeFailure =
                        try {
                            body.writeTo(Io.provider.buffer())
                            null
                        } catch (io: IOException) {
                            io
                        }
                    // Dispatch a truncated request as an unshielded close would, then still fail.
                    val truncated = Request.builder().method(Method.POST).url(request.url).build()
                    delegate.execute(truncated, call).close()
                    throw NetworkException("failed after completing truncated request", writeFailure)
                }
                return delegate.execute(request, call)
            }
        }
}

/** Violates TRANSPORT-18 by wrapping a body's IllegalStateException into retryable NetworkException. */
@Tag("known-bad")
internal class WrapRuntimeAsNetworkFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response =
                try {
                    delegate.execute(request, call)
                } catch (e: IllegalStateException) {
                    throw NetworkException("wrapped runtime bug", e, isRetryable = true, mayHaveReachedServer = true)
                }
        }
}

/** Violates TRANSPORT-18 by turning transient body IOExceptions into non-retryable failures. */
@Tag("known-bad")
internal class FinalIoBodyFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response =
                try {
                    delegate.execute(request, call)
                } catch (e: IOException) {
                    throw NetworkException(e.message, e, isRetryable = false, mayHaveReachedServer = true)
                }
        }
}

/** Violates TRANSPORT-18 by marking known-length mismatch errors as retryable. */
@Tag("known-bad")
internal class RetryableMismatchFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response =
                try {
                    delegate.execute(request, call)
                } catch (e: NetworkException) {
                    throw NetworkException(e.message, e, isRetryable = true, mayHaveReachedServer = true)
                }
        }
}

/** Violates TRANSPORT-18 by reporting mayHaveReachedServer=false after a streamed body wrote bytes. */
@Tag("known-bad")
internal class UnwrappedStreamedBodyFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response =
                try {
                    delegate.execute(request, call)
                } catch (e: NetworkException) {
                    throw NetworkException(e.message, e, isRetryable = e.isRetryable, mayHaveReachedServer = false)
                }
        }
}

/** Violates TRANSPORT-20 by letting a raw ConnectException escape without NetworkException classification. */
@Tag("known-bad")
internal class RawConnectExceptionFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response =
                try {
                    delegate.execute(request, call)
                } catch (e: NetworkException) {
                    val connect = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is ConnectException }
                    if (connect != null) throw connect else throw e
                }
        }
}

/** Violates TRANSPORT-24 by rejecting non-standard vendor status codes >= 520. */
@Tag("known-bad")
internal class RejectVendorStatusFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                val resp = delegate.execute(request, call)
                if (resp.status.code >= VENDOR_STATUS_THRESHOLD) {
                    resp.close()
                    throw IOException("unsupported status ${resp.status.code}")
                }
                return resp
            }
        }

    private companion object {
        const val VENDOR_STATUS_THRESHOLD: Int = 520
    }
}

/** Violates TRANSPORT-25 by pre-buffering the whole response body before returning Response. */
@Tag("known-bad")
internal class EagerBufferBodyFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                val raw = delegate.execute(request, call)
                val buffered = raw.use { it.body.bytes() }
                val source = Io.provider.buffer().apply { write(buffered) }
                return Response.builder()
                    .request(raw.request)
                    .protocol(raw.protocol)
                    .status(raw.status)
                    .apply { raw.reasonPhrase?.let(::reasonPhrase) }
                    .headers(raw.headers)
                    .body(ResponseBody.create(source, raw.body.mediaType(), buffered.size.toLong()))
                    .build()
            }
        }
}

/** Violates TRANSPORT-2 by resending natively on a 503 response carrying Retry-After: 0. */
@Tag("known-bad")
internal class Native503ResendFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                val first = delegate.execute(request, call)
                if (first.status.code == HTTP_503 && first.headers.get("Retry-After") == "0") {
                    first.close()
                    return delegate.execute(request, call)
                }
                return first
            }
        }

    private companion object {
        const val HTTP_503: Int = 503
    }
}

/** Violates TRANSPORT-40 by corrupting decoded UTF-8 header values and dropping folded continuations. */
@Tag("known-bad")
internal class CorruptedHeadersFaultContract : FaultyTransportContractBase() {
    override fun wrapManaged(delegate: HttpTransport): HttpTransport =
        object : HttpTransport by delegate {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                val resp = delegate.execute(request, call)
                val headers = Headers.Builder()
                for (name in resp.headers.names()) {
                    for (value in resp.headers.values(name)) {
                        val mangled = if (name.equals("X-Utf8", ignoreCase = true)) "caf\u00C3\u00A9" else value
                        headers.addInbound(name, mangled)
                    }
                }
                return Response.builder()
                    .request(resp.request)
                    .protocol(resp.protocol)
                    .status(resp.status)
                    .apply { resp.reasonPhrase?.let(::reasonPhrase) }
                    .headers(headers.build())
                    .body(resp.body)
                    .build()
            }
        }
}

/** Violates TRANSPORT-39 by letting OkHttp negotiate gzip and silently inflate responses without Decompression. */
@Tag("known-bad")
internal class SilentGzipInflationFaultContract : FaultyTransportContractBase() {
    override fun managedTransport(readTimeout: Duration?): HttpTransport {
        val client = OkHttpClient()
        val delegate = OkHttpTransport.create(client)
        return object : HttpTransport by delegate {
            override fun close() {
                delegate.close()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }
}
