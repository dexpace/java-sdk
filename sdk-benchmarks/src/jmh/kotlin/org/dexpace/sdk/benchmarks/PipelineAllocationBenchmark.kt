/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.benchmarks

import org.dexpace.sdk.core.auth.KeyCredential
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.legacy.steps.DefaultInstrumentationStep
import org.dexpace.sdk.core.http.pipeline.legacy.steps.DefaultRedirectStep
import org.dexpace.sdk.core.http.pipeline.legacy.steps.DefaultRetryStep
import org.dexpace.sdk.core.http.pipeline.legacy.steps.HttpInstrumentationOptions
import org.dexpace.sdk.core.http.pipeline.legacy.steps.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.legacy.steps.KeyCredentialAuthStep
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import java.time.Duration
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.dexpace.sdk.core.http.pipeline.legacy.HttpPipeline as LegacyHttpPipeline
import org.dexpace.sdk.core.http.pipeline.legacy.HttpPipelineBuilder as LegacyHttpPipelineBuilder

/**
 * Per-call allocation benchmarks over the SDK's pipeline call paths.
 *
 * Each `@Benchmark` method name is the scenario id recorded in `allocation-baseline.properties`.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public open class PipelineAllocationBenchmark {
    private lateinit var request: Request
    private lateinit var timeoutOptions: RequestOptions
    private lateinit var transport: ZeroAllocHttpTransport
    private lateinit var emptySender: Sender
    private lateinit var oneHookPipeline: HttpPipeline
    private lateinit var directExecutor: Executor
    private lateinit var legacyTransport: ZeroAllocHttpClient
    private lateinit var redirectRetryPipeline: LegacyHttpPipeline
    private lateinit var standardPipeline: LegacyHttpPipeline
    private lateinit var apiKeyPipeline: LegacyHttpPipeline
    private lateinit var logHeadersPipeline: LegacyHttpPipeline

    /**
     * Initializes the shared zero-allocation request, response, transport, and pipeline instances.
     */
    @Setup(Level.Trial)
    public open fun setUp() {
        request =
            Request.builder()
                .method(Method.GET)
                .url("https://api.example.com/v1/items")
                .build()
        timeoutOptions =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                .build()
        val response =
            Response.builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(ZeroAllocResponseBody)
                .build()

        transport = ZeroAllocHttpTransport(response)
        emptySender = Sender.of(transport)
        oneHookPipeline =
            HttpPipeline.builder(transport)
                .remove(Redirect.ID)
                .remove(Retry.ID)
                .onRequest(Position.ATTEMPT) { req, _ -> req }
                .build()
        directExecutor = Executor { runnable -> runnable.run() }

        legacyTransport = ZeroAllocHttpClient(response)
        redirectRetryPipeline =
            LegacyHttpPipelineBuilder(legacyTransport)
                .append(DefaultRedirectStep())
                .append(DefaultRetryStep())
                .build()
        standardPipeline = LegacyHttpPipeline.standard(legacyTransport)
        apiKeyPipeline =
            LegacyHttpPipelineBuilder(legacyTransport)
                .append(DefaultRedirectStep())
                .append(DefaultRetryStep())
                .append(KeyCredentialAuthStep(KeyCredential("bench-secret")))
                .build()
        logHeadersPipeline =
            LegacyHttpPipelineBuilder(legacyTransport)
                .append(DefaultRedirectStep())
                .append(DefaultRetryStep())
                .append(
                    DefaultInstrumentationStep(
                        HttpInstrumentationOptions(logLevel = HttpLogLevel.HEADERS),
                    ),
                )
                .build()
    }

    /** Executes directly against the zero-allocation transport with no pipeline. */
    @Benchmark
    public open fun bare(): Response = transport.execute(request)

    /** Executes through a pipeline with no handlers or slots installed. */
    @Benchmark
    public open fun empty(): Response = emptySender.send(request)

    /** Executes through a pipeline with default redirect and retry steps. */
    @Benchmark
    public open fun redirectRetry(): Response = redirectRetryPipeline.execute(request)

    /** Executes through the SDK's standard pipeline. */
    @Benchmark
    public open fun standard(): Response = standardPipeline.execute(request)

    /** Executes through redirect, retry, and API-key authentication steps. */
    @Benchmark
    public open fun apiKey(): Response = apiKeyPipeline.execute(request)

    /** Executes through redirect, retry, and headers-level HTTP logging. */
    @Benchmark
    public open fun logHeaders(): Response = logHeadersPipeline.execute(request)

    /** Executes through a pipeline with a single ATTEMPT pass-through request hook. */
    @Benchmark
    public open fun oneHook(): Response = oneHookPipeline.send(request)

    /** Executes through an empty pipeline with a per-call timeout option. */
    @Benchmark
    public open fun timeout(): Response = emptySender.send(request, timeoutOptions)

    /** Executes asynchronously through an empty pipeline on a direct executor. */
    @Benchmark
    public open fun async(): Response = emptySender.sendAsync(request, RequestOptions.EMPTY, directExecutor).join()

    private companion object {
        private const val TIMEOUT_SECONDS: Long = 30L
    }
}
