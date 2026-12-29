/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.benchmarks

import org.slf4j.ILoggerFactory
import org.slf4j.IMarkerFactory
import org.slf4j.Marker
import org.slf4j.event.Level
import org.slf4j.helpers.AbstractLogger
import org.slf4j.helpers.BasicMarkerFactory
import org.slf4j.helpers.NOPMDCAdapter
import org.slf4j.spi.LoggingEventBuilder
import org.slf4j.spi.MDCAdapter
import org.slf4j.spi.NOPLoggingEventBuilder
import org.slf4j.spi.SLF4JServiceProvider

/**
 * Minimal SLF4J 2.x provider for allocation benchmarks.
 *
 * Controlled by [enabled] (off by default, toggled in JMH `@Setup(Level.Trial)`): when `true`,
 * `INFO`/`WARN`/`ERROR` report enabled while flushing through [NOPLoggingEventBuilder.singleton],
 * so `logHeaders` and `tracingLogHeaders` exercise URL redaction, header redaction, and
 * `LoggingEvent` construction without measuring a logging backend's formatting allocations; when
 * `false`, all levels report disabled so `logHeadersDisabled` exercises the disabled-backend fast
 * path (PIPE-56, NFR-18).
 */
public class BenchmarkSlf4jProvider : SLF4JServiceProvider {
    private val loggerFactory: ILoggerFactory = ILoggerFactory { DynamicBenchmarkLogger }
    private val markerFactory: IMarkerFactory = BasicMarkerFactory()
    private val mdcAdapter: MDCAdapter = NOPMDCAdapter()

    override fun getLoggerFactory(): ILoggerFactory = loggerFactory

    override fun getMarkerFactory(): IMarkerFactory = markerFactory

    override fun getMDCAdapter(): MDCAdapter = mdcAdapter

    override fun getRequestedApiVersion(): String = REQUESTED_API_VERSION

    override fun initialize() {
        // Stateless provider; nothing to initialize.
    }

    public companion object {
        /** Controls whether [DynamicBenchmarkLogger] reports INFO/WARN/ERROR as enabled. */
        @Volatile
        public var enabled: Boolean = false

        private const val REQUESTED_API_VERSION: String = "2.0.99"
    }
}

private object DynamicBenchmarkLogger : AbstractLogger() {
    init {
        name = "org.dexpace.sdk.benchmarks"
    }

    override fun isTraceEnabled(): Boolean = false

    override fun isTraceEnabled(marker: Marker?): Boolean = false

    override fun isDebugEnabled(): Boolean = false

    override fun isDebugEnabled(marker: Marker?): Boolean = false

    override fun isInfoEnabled(): Boolean = BenchmarkSlf4jProvider.enabled

    override fun isInfoEnabled(marker: Marker?): Boolean = BenchmarkSlf4jProvider.enabled

    override fun isWarnEnabled(): Boolean = BenchmarkSlf4jProvider.enabled

    override fun isWarnEnabled(marker: Marker?): Boolean = BenchmarkSlf4jProvider.enabled

    override fun isErrorEnabled(): Boolean = BenchmarkSlf4jProvider.enabled

    override fun isErrorEnabled(marker: Marker?): Boolean = BenchmarkSlf4jProvider.enabled

    override fun makeLoggingEventBuilder(level: Level): LoggingEventBuilder = NOPLoggingEventBuilder.singleton()

    override fun getFullyQualifiedCallerName(): String? = null

    override fun handleNormalizedLoggingCall(
        level: Level,
        marker: Marker?,
        messagePattern: String?,
        arguments: Array<out Any?>?,
        throwable: Throwable?,
    ) {
        // Silent sink for allocation benchmarks.
    }
}
