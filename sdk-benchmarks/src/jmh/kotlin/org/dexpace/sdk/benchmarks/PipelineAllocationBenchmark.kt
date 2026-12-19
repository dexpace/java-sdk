/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.benchmarks

import org.dexpace.sdk.core.auth.KeyCredential
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.legacy.AsyncHttpPipeline
import org.dexpace.sdk.core.http.pipeline.legacy.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.legacy.HttpPipelineBuilder
import org.dexpace.sdk.core.http.pipeline.legacy.HttpStep
import org.dexpace.sdk.core.http.pipeline.legacy.PipelineNext
import org.dexpace.sdk.core.http.pipeline.legacy.Stage
import org.dexpace.sdk.core.http.pipeline.legacy.steps.DefaultInstrumentationStep
import org.dexpace.sdk.core.http.pipeline.legacy.steps.DefaultRedirectStep
import org.dexpace.sdk.core.http.pipeline.legacy.steps.DefaultRetryStep
import org.dexpace.sdk.core.http.pipeline.legacy.steps.HttpInstrumentationOptions
import org.dexpace.sdk.core.http.pipeline.legacy.steps.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.legacy.steps.KeyCredentialAuthStep
import org.dexpace.sdk.core.http.pipeline.legacy.toAsync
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
    private lateinit var transport: ZeroAllocHttpClient
    private lateinit var emptyPipeline: HttpPipeline
    private lateinit var redirectRetryPipeline: HttpPipeline
    private lateinit var standardPipeline: HttpPipeline
    private lateinit var apiKeyPipeline: HttpPipeline
    private lateinit var logHeadersPipeline: HttpPipeline
    private lateinit var oneHookPipeline: HttpPipeline
    private lateinit var asyncPipeline: AsyncHttpPipeline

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

        transport = ZeroAllocHttpClient(response)
        emptyPipeline = HttpPipeline.of(transport)
        redirectRetryPipeline =
            HttpPipelineBuilder(transport)
                .append(DefaultRedirectStep())
                .append(DefaultRetryStep())
                .build()
        standardPipeline = HttpPipeline.standard(transport)
        apiKeyPipeline =
            HttpPipelineBuilder(transport)
                .append(DefaultRedirectStep())
                .append(DefaultRetryStep())
                .append(KeyCredentialAuthStep(KeyCredential("bench-secret")))
                .build()
        logHeadersPipeline =
            HttpPipelineBuilder(transport)
                .append(DefaultRedirectStep())
                .append(DefaultRetryStep())
                .append(
                    DefaultInstrumentationStep(
                        HttpInstrumentationOptions(logLevel = HttpLogLevel.HEADERS),
                    ),
                )
                .build()
        val passThroughStep =
            object : HttpStep {
                override val stage: Stage = Stage.POST_RETRY

                override fun process(
                    request: Request,
                    next: PipelineNext,
                ): Response = next.process(request)
            }
        oneHookPipeline =
            HttpPipelineBuilder(transport)
                .append(passThroughStep)
                .build()
        val directExecutor = Executor { runnable -> runnable.run() }
        asyncPipeline = HttpPipeline.of(transport).toAsync(directExecutor)
    }

    /** Executes directly against the zero-allocation transport with no pipeline. */
    @Benchmark
    public open fun bare(): Response = transport.execute(request)

    /** Executes through a pipeline with no steps installed. */
    @Benchmark
    public open fun empty(): Response = emptyPipeline.execute(request)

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

    /** Executes through a pipeline with a single pass-through step. */
    @Benchmark
    public open fun oneHook(): Response = oneHookPipeline.execute(request)

    /** Executes through an empty pipeline with a per-call timeout option. */
    @Benchmark
    public open fun timeout(): Response = emptyPipeline.execute(request, timeoutOptions)

    /** Executes asynchronously through an empty pipeline on a direct executor. */
    @Benchmark
    public open fun async(): Response = asyncPipeline.sendAsync(request).join()

    private companion object {
        private const val TIMEOUT_SECONDS: Long = 30L
    }
}
