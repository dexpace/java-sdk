/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.benchmarks

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.NoopSpan
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.TearDown
import org.openjdk.jmh.annotations.Warmup
import java.time.Duration
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * Per-call allocation benchmarks over the SDK's pipeline call paths.
 *
 * Each `@Benchmark` method name is the scenario id recorded in `allocation-baseline.properties`.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 1, time = 200, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 2, time = 200, timeUnit = TimeUnit.MILLISECONDS)
public open class PipelineAllocationBenchmark {
    /** Trial state that enables [BenchmarkSlf4jProvider] for enabled-logging scenarios only. */
    @State(Scope.Thread)
    public open class EnabledLoggingState {
        /** Enables silent INFO/WARN logging for the duration of the trial. */
        @Setup(Level.Trial)
        public open fun enable() {
            BenchmarkSlf4jProvider.enabled = true
        }

        /** Restores disabled logging when the trial ends. */
        @TearDown(Level.Trial)
        public open fun disable() {
            BenchmarkSlf4jProvider.enabled = false
        }
    }

    private lateinit var request: Request
    private lateinit var logHeadersRequest: Request
    private lateinit var eventPathRequest: Request
    private lateinit var timeoutOptions: RequestOptions
    private lateinit var transport: ZeroAllocHttpTransport
    private lateinit var emptySender: Sender
    private lateinit var oneHookPipeline: HttpPipeline
    private lateinit var directExecutor: Executor
    private lateinit var redirectRetryPipeline: HttpPipeline
    private lateinit var standardPipeline: HttpPipeline
    private lateinit var apiKeyPipeline: HttpPipeline
    private lateinit var logHeadersPipeline: HttpPipeline
    private lateinit var tracingPipeline: HttpPipeline
    private lateinit var tracingLogNonePipeline: HttpPipeline
    private lateinit var tracingLogHeadersPipeline: HttpPipeline
    private lateinit var logHeadersDisabledPipeline: HttpPipeline
    private lateinit var transportDoneSender: Sender
    private lateinit var transportDoneMonitorIdlePipeline: HttpPipeline
    private lateinit var monitorIdlePipeline: HttpPipeline
    private lateinit var eventPathPipeline: HttpPipeline
    private lateinit var eventPathMonitorIdlePipeline: HttpPipeline

    /**
     * Initializes the shared zero-allocation requests, responses, transports, and pipelines.
     */
    @Setup(Level.Trial)
    public open fun setUp() {
        request =
            Request.builder()
                .method(Method.GET)
                .url(PRIMARY_URL)
                .build()
        logHeadersRequest =
            Request.builder()
                .method(Method.GET)
                .url(LOG_HEADERS_URL)
                .setHeader(HttpHeaderName.AUTHORIZATION, "Bearer bench-token")
                .setHeader(HttpHeaderName.CONTENT_TYPE, "application/json")
                .build()
        eventPathRequest =
            Request.builder()
                .method(Method.GET)
                .url(PRIMARY_URL)
                .setHeader(HttpHeaderName.COOKIE, "session=bench-cookie")
                .build()
        timeoutOptions =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                .build()
        val okResponse = buildResponse(request, Status.OK)
        val logHeadersResponse =
            buildResponse(logHeadersRequest, Status.OK, HttpHeaderName.CONTENT_TYPE, "application/json")
        val redirectResponse =
            buildResponse(request, Status.FOUND, HttpHeaderName.LOCATION, CROSS_ORIGIN_URL)
        val retryResponse =
            buildResponse(request, Status.SERVICE_UNAVAILABLE, HttpHeaderName.RETRY_AFTER, "0")

        transport = ZeroAllocHttpTransport(okResponse)
        emptySender = Sender.of(transport)
        oneHookPipeline =
            HttpPipeline.builder(transport)
                .remove(Redirect.ID)
                .remove(Retry.ID)
                .onRequest(Position.ATTEMPT) { req, _ -> req }
                .build()
        directExecutor = Executor { runnable -> runnable.run() }

        initSlotAndEventPipelines(okResponse, logHeadersResponse, redirectResponse, retryResponse)
    }

    private fun initSlotAndEventPipelines(
        okResponse: Response,
        logHeadersResponse: Response,
        redirectResponse: Response,
        retryResponse: Response,
    ) {
        redirectRetryPipeline = HttpPipeline.builder(transport).build()
        standardPipeline =
            HttpPipeline.builder(transport)
                .install(Logging.builder().level(HttpLogLevel.NONE).build())
                .build()
        apiKeyPipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(
                            ApiKeyAuthenticator.header(API_KEY_SCHEME, HttpHeaderName.AUTHORIZATION, "bench-secret"),
                        )
                        .defaultSecurity(SecurityRequirement.of(API_KEY_SCHEME))
                        .build(),
                )
                .build()
        logHeadersPipeline =
            HttpPipeline.builder(ZeroAllocHttpTransport(logHeadersResponse))
                .install(Logging.builder().level(HttpLogLevel.HEADERS).build())
                .build()
        val benchTracer =
            object : Tracer {
                override fun startSpan(
                    name: String,
                    attributes: Map<String, Any>,
                ): Span = NoopSpan
            }
        tracingPipeline =
            HttpPipeline.builder(transport)
                .install(Tracing.create(benchTracer))
                .build()
        tracingLogNonePipeline =
            HttpPipeline.builder(transport)
                .install(Tracing.create(benchTracer))
                .install(Logging.builder().level(HttpLogLevel.NONE).build())
                .build()
        tracingLogHeadersPipeline =
            HttpPipeline.builder(ZeroAllocHttpTransport(logHeadersResponse))
                .install(Tracing.create(benchTracer))
                .install(Logging.builder().level(HttpLogLevel.HEADERS).build())
                .build()
        logHeadersDisabledPipeline =
            HttpPipeline.builder(transport)
                .install(Logging.builder().level(HttpLogLevel.HEADERS).build())
                .build()
        transportDoneSender = Sender.of(ZeroAllocCompletedAsyncTransport(okResponse))
        transportDoneMonitorIdlePipeline =
            HttpPipeline.builder(ZeroAllocCompletedAsyncTransport(okResponse))
                .remove(Redirect.ID)
                .remove(Retry.ID)
                .install(Monitor.create())
                .build()
        monitorIdlePipeline =
            HttpPipeline.builder(transport)
                .install(Monitor.create())
                .build()
        eventPathPipeline =
            HttpPipeline.builder(ScriptedEventPathTransport(redirectResponse, retryResponse, okResponse))
                .build()
        eventPathMonitorIdlePipeline =
            HttpPipeline.builder(ScriptedEventPathTransport(redirectResponse, retryResponse, okResponse))
                .install(Monitor.create())
                .build()
    }

    /** Executes directly against the zero-allocation transport with no pipeline. */
    @Benchmark
    public open fun bare(): Response = transport.execute(request)

    /** Executes through a pipeline with no handlers or slots installed. */
    @Benchmark
    public open fun empty(): Response = emptySender.send(request)

    /** Executes through the default pipeline with Redirect and Retry installed. */
    @Benchmark
    public open fun redirectRetry(): Response = redirectRetryPipeline.send(request)

    /** Executes through the default pipeline with Logging installed at NONE and Tracing absent. */
    @Benchmark
    public open fun standard(): Response = standardPipeline.send(request)

    /** Executes through the default pipeline with header-placed API-key Auth installed. */
    @Benchmark
    public open fun apiKey(): Response = apiKeyPipeline.send(request)

    /** Executes through the default pipeline with Logging at HEADERS and an enabled silent logger. */
    @Benchmark
    public open fun logHeaders(
        @Suppress("UNUSED_PARAMETER") loggingState: EnabledLoggingState,
    ): Response = logHeadersPipeline.send(logHeadersRequest)

    /** Executes through the default pipeline with Tracing (NOOP span) and Logging absent. */
    @Benchmark
    public open fun tracing(): Response = tracingPipeline.send(request)

    /** Executes the tracing scenario with an idle Logging at NONE (must allocate nothing more). */
    @Benchmark
    public open fun tracingLogNone(): Response = tracingLogNonePipeline.send(request)

    /** Executes through the default pipeline with Tracing (NOOP span) and Logging at HEADERS. */
    @Benchmark
    public open fun tracingLogHeaders(
        @Suppress("UNUSED_PARAMETER") loggingState: EnabledLoggingState,
    ): Response = tracingLogHeadersPipeline.send(logHeadersRequest)

    /** Executes through the default pipeline with Logging at HEADERS and a disabled backend logger. */
    @Benchmark
    public open fun logHeadersDisabled(): Response = logHeadersDisabledPipeline.send(request)

    /** Executes through a pipeline with a single ATTEMPT pass-through request hook. */
    @Benchmark
    public open fun oneHook(): Response = oneHookPipeline.send(request)

    /** Executes through an empty pipeline with a per-call timeout option. */
    @Benchmark
    public open fun timeout(): Response = emptySender.send(request, timeoutOptions)

    /** Executes asynchronously through an empty pipeline on a direct executor. */
    @Benchmark
    public open fun async(): Response = emptySender.sendAsync(request, RequestOptions.EMPTY, directExecutor).join()

    /** Executes async over a transport returning an already-done stage (must allocate nothing more). */
    @Benchmark
    public open fun transportDone(): Response =
        transportDoneSender.sendAsync(request, RequestOptions.EMPTY, directExecutor).join()

    /** Executes transportDone with an idle Monitor installed (must allocate no extra frame). */
    @Benchmark
    public open fun transportDoneMonitorIdle(): Response =
        transportDoneMonitorIdlePipeline.sendAsync(request, RequestOptions.EMPTY, directExecutor).join()

    /** Executes through the default pipeline with an idle Monitor installed. */
    @Benchmark
    public open fun monitorIdle(): Response = monitorIdlePipeline.send(request)

    /** Executes a cross-origin 302 -> 503 (`Retry-After: 0`) -> 200 path with no event sink. */
    @Benchmark
    @Warmup(iterations = 2, time = 500, timeUnit = TimeUnit.MILLISECONDS)
    @Measurement(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
    public open fun eventPath(): Response = eventPathPipeline.send(eventPathRequest)

    /** Executes the eventPath scenario with an idle Monitor installed. */
    @Benchmark
    @Warmup(iterations = 2, time = 500, timeUnit = TimeUnit.MILLISECONDS)
    @Measurement(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
    public open fun eventPathMonitorIdle(): Response = eventPathMonitorIdlePipeline.send(eventPathRequest)

    private fun buildResponse(
        req: Request,
        status: Status,
        headerName: HttpHeaderName? = null,
        headerValue: String? = null,
    ): Response {
        val builder =
            Response.builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .status(status)
                .body(ZeroAllocResponseBody)
        if (headerName != null && headerValue != null) {
            builder.addHeader(headerName.rawName, headerValue)
        }
        return builder.build()
    }

    private companion object {
        private const val PRIMARY_URL: String = "https://api.example.com/v1/items"
        private const val LOG_HEADERS_URL: String =
            "https://api.example.com/v1/items?api-version=2026-01&token=bench-secret"
        private const val CROSS_ORIGIN_URL: String = "https://other.example.com/v1/items"
        private const val API_KEY_SCHEME: String = "apiKey"
        private const val TIMEOUT_SECONDS: Long = 30L
    }
}
