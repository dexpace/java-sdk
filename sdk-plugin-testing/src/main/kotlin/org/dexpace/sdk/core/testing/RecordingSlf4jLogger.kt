/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.slf4j.Logger
import org.slf4j.Marker
import org.slf4j.event.KeyValuePair
import org.slf4j.event.Level
import org.slf4j.helpers.MessageFormatter
import org.slf4j.spi.LoggingEventBuilder
import org.slf4j.spi.NOPLoggingEventBuilder
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Test double for `org.slf4j.Logger`. Records every event flushed through
 * `atLevel(...).log(...)` so tests can assert on key-value pairs, message, and cause.
 *
 * Returns the real [NOPLoggingEventBuilder] singleton for disabled levels — the same
 * shape SLF4J uses in production — so `ClientLogger`'s no-allocation path is exercised
 * exactly as users will see it.
 */
public class RecordingSlf4jLogger(
    private val loggerName: String = "fake",
    threshold: Level = Level.TRACE,
) : Logger {
    /** One flushed event; [thread] is the thread that emitted it (e.g. the leak detector's reaper). */
    public data class LogRecord(
        public val level: Level,
        public val message: String?,
        public val keyValues: List<KeyValuePair>,
        public val cause: Throwable?,
        public val thread: Thread,
    )

    // Copy-on-write so events emitted from a background thread (e.g. the leak detector's reaper)
    // are safely visible to the asserting test thread.
    public val records: MutableList<LogRecord> = CopyOnWriteArrayList()

    /** A plain (non-structured) message logged via the `Logger.debug(...)` etc. seams. */
    public data class PlainMessage(
        public val level: Level,
        public val message: String?,
    )

    /**
     * Captures plain message-API log calls (e.g. `debug(format, a, b)`) separately from [records]
     * so structured-event assertions using `records.single()` are unaffected by diagnostics.
     */
    public val plainMessages: MutableList<PlainMessage> = CopyOnWriteArrayList()

    private var threshold: Level = threshold
    private var disabled: Boolean = false

    public fun setThreshold(level: Level) {
        threshold = level
        disabled = false
    }

    /** Force every level off. SLF4J's `Level` enum has no OFF value, so we gate manually. */
    public fun disableAll() {
        disabled = true
    }

    /** Returns the SLF4J [Level] of every recorded event whose `"event"` tag equals [eventName]. */
    public fun eventLevels(eventName: String): List<Level> =
        records
            .filter { record -> record.keyValues.any { it.key == "event" && it.value?.toString() == eventName } }
            .map { it.level }

    override fun getName(): String = loggerName

    override fun isEnabledForLevel(level: Level): Boolean {
        if (disabled) return false
        return level.toInt() >= threshold.toInt()
    }

    override fun atLevel(level: Level): LoggingEventBuilder =
        if (isEnabledForLevel(level)) RecordingBuilder(level) else NOPLoggingEventBuilder.singleton()

    // -- Required Logger surface (unused by ClientLogger; provided as no-ops) -------------------

    override fun isTraceEnabled(): Boolean = isEnabledForLevel(Level.TRACE)

    override fun isTraceEnabled(marker: Marker?): Boolean = isTraceEnabled

    override fun isDebugEnabled(): Boolean = isEnabledForLevel(Level.DEBUG)

    override fun isDebugEnabled(marker: Marker?): Boolean = isDebugEnabled

    override fun isInfoEnabled(): Boolean = isEnabledForLevel(Level.INFO)

    override fun isInfoEnabled(marker: Marker?): Boolean = isInfoEnabled

    override fun isWarnEnabled(): Boolean = isEnabledForLevel(Level.WARN)

    override fun isWarnEnabled(marker: Marker?): Boolean = isWarnEnabled

    override fun isErrorEnabled(): Boolean = isEnabledForLevel(Level.ERROR)

    override fun isErrorEnabled(marker: Marker?): Boolean = isErrorEnabled

    override fun trace(msg: String?) {}

    override fun trace(
        format: String?,
        arg: Any?,
    ) {}

    override fun trace(
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun trace(
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun trace(
        msg: String?,
        t: Throwable?,
    ) {}

    override fun trace(
        marker: Marker?,
        msg: String?,
    ) {}

    override fun trace(
        marker: Marker?,
        format: String?,
        arg: Any?,
    ) {}

    override fun trace(
        marker: Marker?,
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun trace(
        marker: Marker?,
        format: String?,
        vararg argArray: Any?,
    ) {}

    override fun trace(
        marker: Marker?,
        msg: String?,
        t: Throwable?,
    ) {}

    override fun debug(msg: String?) {}

    override fun debug(
        format: String?,
        arg: Any?,
    ) {}

    override fun debug(
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {
        if (!isDebugEnabled) return
        plainMessages.add(PlainMessage(Level.DEBUG, MessageFormatter.format(format, arg1, arg2).message))
    }

    override fun debug(
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun debug(
        msg: String?,
        t: Throwable?,
    ) {}

    override fun debug(
        marker: Marker?,
        msg: String?,
    ) {}

    override fun debug(
        marker: Marker?,
        format: String?,
        arg: Any?,
    ) {}

    override fun debug(
        marker: Marker?,
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun debug(
        marker: Marker?,
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun debug(
        marker: Marker?,
        msg: String?,
        t: Throwable?,
    ) {}

    override fun info(msg: String?) {}

    override fun info(
        format: String?,
        arg: Any?,
    ) {}

    override fun info(
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun info(
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun info(
        msg: String?,
        t: Throwable?,
    ) {}

    override fun info(
        marker: Marker?,
        msg: String?,
    ) {}

    override fun info(
        marker: Marker?,
        format: String?,
        arg: Any?,
    ) {}

    override fun info(
        marker: Marker?,
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun info(
        marker: Marker?,
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun info(
        marker: Marker?,
        msg: String?,
        t: Throwable?,
    ) {}

    override fun warn(msg: String?) {}

    override fun warn(
        format: String?,
        arg: Any?,
    ) {}

    override fun warn(
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun warn(
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun warn(
        msg: String?,
        t: Throwable?,
    ) {}

    override fun warn(
        marker: Marker?,
        msg: String?,
    ) {}

    override fun warn(
        marker: Marker?,
        format: String?,
        arg: Any?,
    ) {}

    override fun warn(
        marker: Marker?,
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun warn(
        marker: Marker?,
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun warn(
        marker: Marker?,
        msg: String?,
        t: Throwable?,
    ) {}

    override fun error(msg: String?) {}

    override fun error(
        format: String?,
        arg: Any?,
    ) {}

    override fun error(
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun error(
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun error(
        msg: String?,
        t: Throwable?,
    ) {}

    override fun error(
        marker: Marker?,
        msg: String?,
    ) {}

    override fun error(
        marker: Marker?,
        format: String?,
        arg: Any?,
    ) {}

    override fun error(
        marker: Marker?,
        format: String?,
        arg1: Any?,
        arg2: Any?,
    ) {}

    override fun error(
        marker: Marker?,
        format: String?,
        vararg arguments: Any?,
    ) {}

    override fun error(
        marker: Marker?,
        msg: String?,
        t: Throwable?,
    ) {}

    private inner class RecordingBuilder(private val level: Level) : LoggingEventBuilder {
        private val kvs = mutableListOf<KeyValuePair>()
        private var cause: Throwable? = null
        private var message: String? = null

        override fun setCause(t: Throwable?): LoggingEventBuilder {
            cause = t
            return this
        }

        override fun addMarker(marker: Marker?): LoggingEventBuilder = this

        override fun addArgument(p: Any?): LoggingEventBuilder = this

        override fun addArgument(p: java.util.function.Supplier<*>?): LoggingEventBuilder = this

        override fun addKeyValue(
            key: String,
            value: Any?,
        ): LoggingEventBuilder {
            kvs.add(KeyValuePair(key, value))
            return this
        }

        override fun addKeyValue(
            key: String,
            supplier: java.util.function.Supplier<Any>?,
        ): LoggingEventBuilder {
            kvs.add(KeyValuePair(key, supplier?.get()))
            return this
        }

        override fun setMessage(msg: String?): LoggingEventBuilder {
            message = msg
            return this
        }

        override fun setMessage(supplier: java.util.function.Supplier<String>?): LoggingEventBuilder {
            message = supplier?.get()
            return this
        }

        override fun log() {
            records.add(LogRecord(level, message, kvs.toList(), cause, Thread.currentThread()))
        }

        override fun log(msg: String?) {
            message = msg
            log()
        }

        override fun log(
            msg: String?,
            arg: Any?,
        ) {
            message = msg
            log()
        }

        override fun log(
            msg: String?,
            arg1: Any?,
            arg2: Any?,
        ) {
            message = msg
            log()
        }

        override fun log(
            msg: String?,
            vararg args: Any?,
        ) {
            message = msg
            log()
        }

        override fun log(supplier: java.util.function.Supplier<String>?) {
            message = supplier?.get()
            log()
        }
    }
}

/**
 * Installs a [ClientLogger] backed by a fresh [RecordingSlf4jLogger] onto a transport's internal
 * `requestAdapter.logger` field so transport tests can assert on emitted structured log events
 * without wiring a custom SLF4J backend.
 */
@InternalDexpaceApi
public fun injectTransportLogger(
    transport: Any,
    loggerName: String,
    threshold: Level = Level.TRACE,
): RecordingSlf4jLogger {
    val fake = RecordingSlf4jLogger(loggerName = loggerName, threshold = threshold)
    val clientLogger = ClientLogger.forTesting(fake)
    val adapterField = transport.javaClass.getDeclaredField("requestAdapter")
    adapterField.isAccessible = true
    val adapter = adapterField.get(transport)
    val loggerField = adapter.javaClass.getDeclaredField("logger")
    loggerField.isAccessible = true
    loggerField.set(adapter, clientLogger)
    return fake
}
