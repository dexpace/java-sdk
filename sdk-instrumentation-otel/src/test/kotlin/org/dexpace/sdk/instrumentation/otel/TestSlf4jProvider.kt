/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.instrumentation.otel

import org.slf4j.ILoggerFactory
import org.slf4j.IMarkerFactory
import org.slf4j.Logger
import org.slf4j.Marker
import org.slf4j.event.Level
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.helpers.BasicMarkerFactory
import org.slf4j.helpers.NOPLogger
import org.slf4j.spi.LoggingEventBuilder
import org.slf4j.spi.MDCAdapter
import org.slf4j.spi.SLF4JServiceProvider

/**
 * Test-only SLF4J 2.x service provider for `sdk-instrumentation-otel` tests.
 *
 * Supplies a real [BasicMDCAdapter] and routes every SLF4J [Logger] lookup to a dynamic delegating
 * logger backed by [delegate] (defaulting to [NOPLogger.NOP_LOGGER] when unset), so tests can
 * observe `Logging` plugin records emitted through public APIs without modifying production code.
 */
class TestSlf4jProvider : SLF4JServiceProvider {
    private val loggerFactory: ILoggerFactory = ILoggerFactory { DelegatingTestLogger }
    private val markerFactory: IMarkerFactory = BasicMarkerFactory()
    private val mdcAdapter: MDCAdapter = BasicMDCAdapter()

    override fun getLoggerFactory(): ILoggerFactory = loggerFactory

    override fun getMarkerFactory(): IMarkerFactory = markerFactory

    override fun getMDCAdapter(): MDCAdapter = mdcAdapter

    override fun getRequestedApiVersion(): String = REQUESTED_API_VERSION

    override fun initialize() {
        // Nothing to initialize.
    }

    companion object {
        @Volatile
        var delegate: Logger? = null

        private const val REQUESTED_API_VERSION: String = "2.0.99"
    }
}

private object DelegatingTestLogger : Logger by NOPLogger.NOP_LOGGER {
    private fun target(): Logger = TestSlf4jProvider.delegate ?: NOPLogger.NOP_LOGGER

    override fun isEnabledForLevel(level: Level): Boolean = target().isEnabledForLevel(level)

    override fun isTraceEnabled(): Boolean = target().isTraceEnabled

    override fun isTraceEnabled(marker: Marker?): Boolean = target().isTraceEnabled(marker)

    override fun isDebugEnabled(): Boolean = target().isDebugEnabled

    override fun isDebugEnabled(marker: Marker?): Boolean = target().isDebugEnabled(marker)

    override fun isInfoEnabled(): Boolean = target().isInfoEnabled

    override fun isInfoEnabled(marker: Marker?): Boolean = target().isInfoEnabled(marker)

    override fun isWarnEnabled(): Boolean = target().isWarnEnabled

    override fun isWarnEnabled(marker: Marker?): Boolean = target().isWarnEnabled(marker)

    override fun isErrorEnabled(): Boolean = target().isErrorEnabled

    override fun isErrorEnabled(marker: Marker?): Boolean = target().isErrorEnabled(marker)

    override fun atLevel(level: Level): LoggingEventBuilder = target().atLevel(level)

    override fun atTrace(): LoggingEventBuilder = target().atTrace()

    override fun atDebug(): LoggingEventBuilder = target().atDebug()

    override fun atInfo(): LoggingEventBuilder = target().atInfo()

    override fun atWarn(): LoggingEventBuilder = target().atWarn()

    override fun atError(): LoggingEventBuilder = target().atError()
}
