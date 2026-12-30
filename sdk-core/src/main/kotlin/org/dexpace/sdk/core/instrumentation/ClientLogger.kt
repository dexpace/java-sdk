/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.InternalDexpaceApi
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Structured-logging facade with a zero-allocation disabled-level fast path.
 *
 * Typical usage:
 * ```
 * logger.atDebug()
 *     .event("http.request")
 *     .field("method", "GET")
 *     .field("status", 200)
 *     .cause(t)
 *     .log("done")
 * ```
 *
 * When the underlying SLF4J level is disabled, every `at*` entry returns
 * [LoggingEvent.NOOP] — a shared singleton whose builder methods all return
 * `this` and whose `log()` is a no-op. No `Map`, `StringBuilder`, or chained
 * event instances are allocated in that path.
 *
 * `globalContext` is attached to every event automatically; the map reference is
 * shared, not copied.
 *
 * ## MDC key allow-list
 *
 * [mdcKeys] controls which SLF4J MDC keys are folded into the structured event. The
 * default is `setOf("trace.id", "span.id")` — only these two keys reach the event as
 * structured fields. Pass `null` to fold every MDC key (backwards-compatible behaviour
 * prior to this allow-list). Pass a custom `Set<String>` to include additional keys
 * (e.g. `setOf("trace.id", "span.id", "x-app-tenant")`).
 *
 * **Behavioural change:** the previous default was to fold all MDC keys. The new default
 * allows only `trace.id` and `span.id` to prevent arbitrary application MDC leaking into
 * SDK-owned log events.
 *
 * ## SLF4J usage
 *
 * `ClientLogger` uses `LoggerFactory.getLogger` directly rather than delegating to a
 * `kotlin-logging`-style wrapper. This is a deliberate deviation from styleguide §6.1:
 * `ClientLogger` is itself a custom SLF4J facade that provides the same lazy /
 * zero-allocation semantics on the disabled-level path (via [LoggingEvent.NOOP]) plus
 * an SDK-specific structured-field API tailored to the SDK's instrumentation needs.
 * Wrapping it in another logging abstraction would add allocation and indirection with
 * no benefit.
 */
public class ClientLogger private constructor(
    internal val slf4j: Logger,
    internal val globalContext: Map<String, Any?>,
    internal val mdcKeys: Set<String>? = DEFAULT_MDC_KEYS,
) {
    init {
        ensureSlf4j2Api()
    }

    /**
     * Creates a logger by SLF4J logger name.
     *
     * @param name the SLF4J logger name; must be non-empty.
     * @param globalContext key-value pairs attached to every event emitted through this logger.
     *   The map reference is retained (not copied); callers should pass an immutable map.
     * @param mdcKeys MDC keys to fold into each event. Default = `setOf("trace.id", "span.id")`.
     *   Pass `null` for unfiltered fold (backwards-compat with pre-allow-list behaviour).
     */
    @JvmOverloads
    public constructor(
        name: String,
        globalContext: Map<String, Any?> = emptyMap(),
        mdcKeys: Set<String>? = DEFAULT_MDC_KEYS,
    ) : this(resolveLogger(requireNonEmpty(name)), globalContext, mdcKeys)

    /** Secondary constructor for the common `new ClientLogger(MyClass.class)` Java form. */
    @JvmOverloads
    public constructor(
        klass: Class<*>,
        globalContext: Map<String, Any?> = emptyMap(),
        mdcKeys: Set<String>? = DEFAULT_MDC_KEYS,
    ) : this(klass.name, globalContext, mdcKeys)

    /** Test-only seam: inject a pre-built [Logger] (e.g. a fake) without going through `LoggerFactory`. */
    public companion object {
        @InternalDexpaceApi
        public fun forTesting(
            slf4j: Logger,
            globalContext: Map<String, Any?> = emptyMap(),
            mdcKeys: Set<String>? = DEFAULT_MDC_KEYS,
        ): ClientLogger = ClientLogger(slf4j, globalContext, mdcKeys)

        /**
         * Default MDC key allow-list: only `trace.id` and `span.id` are folded into
         * structured events. Prevents arbitrary application MDC from leaking into SDK events.
         * Pass `null` to [ClientLogger] for unfiltered fold (backwards-compat behaviour).
         */
        @JvmField
        public val DEFAULT_MDC_KEYS: Set<String> = setOf("trace.id", "span.id")
    }

    /** Returns a [LoggingEvent] at [LogLevel.ERROR] (SLF4J `ERROR`); see the class KDoc for the disabled-level NOOP fast path. */
    public fun atError(): LoggingEvent = LoggingEvent.create(this, LogLevel.ERROR)

    /** Returns a [LoggingEvent] at [LogLevel.WARN] (SLF4J `WARN`); see the class KDoc for the disabled-level NOOP fast path. */
    public fun atWarn(): LoggingEvent = LoggingEvent.create(this, LogLevel.WARN)

    /** Returns a [LoggingEvent] at [LogLevel.INFO] (SLF4J `INFO`); see the class KDoc for the disabled-level NOOP fast path. */
    public fun atInfo(): LoggingEvent = LoggingEvent.create(this, LogLevel.INFO)

    /** Returns a [LoggingEvent] at [LogLevel.DEBUG] (SLF4J `DEBUG`); see the class KDoc for the disabled-level NOOP fast path. */
    public fun atDebug(): LoggingEvent = LoggingEvent.create(this, LogLevel.DEBUG)

    /**
     * Returns `true` when the underlying SLF4J logger has [level] enabled. Useful for guarding
     * field computation that is expensive enough to warrant skipping when the event would be
     * discarded anyway.
     */
    public fun isEnabled(level: LogLevel): Boolean = slf4j.isEnabledForLevel(slf4jLevel(level))

    internal fun slf4jLevel(level: LogLevel): Level =
        when (level) {
            LogLevel.ERROR -> Level.ERROR
            LogLevel.WARN -> Level.WARN
            LogLevel.INFO -> Level.INFO
            LogLevel.DEBUG -> Level.DEBUG
        }

    /**
     * One-shot guard for the [warnDroppedEventFieldOnce] diagnostic. The misuse it flags — a
     * per-event `field("event", …)` colliding with the authoritative `event(name)` tag — is a
     * static call-site error, so a single line per logger surfaces it. State lives here rather
     * than on the single-shot [LoggingEvent] so a hot loop emitting the same misuse can't flood
     * DEBUG.
     */
    private val droppedEventFieldWarned: AtomicBoolean = AtomicBoolean(false)

    /**
     * Emits — at most once per logger — the DEBUG hint that a per-event field named
     * [LoggingEvent.EVENT_KEY] was dropped because `event(name)` owns that key. The
     * [eventNameTag] of the first observed collision is recorded as an example; the fix
     * ("rename the field") is the same regardless of the name.
     *
     * The `isDebugEnabled` check precedes the one-shot CAS so the guard is spent only on an
     * actual emission: if DEBUG is off at the first collision and is enabled later (SLF4J levels
     * can change at runtime), the warning still fires once. When DEBUG is off the call is a single
     * cheap boolean check, which keeps it off the hot path.
     */
    internal fun warnDroppedEventFieldOnce(eventNameTag: String) {
        if (!slf4j.isDebugEnabled) return
        if (!droppedEventFieldWarned.compareAndSet(false, true)) return
        slf4j.debug(
            "LoggingEvent: dropped a field named \"{}\" because event(\"{}\") owns that key; " +
                "rename the field to keep its value. (logged once per logger)",
            LoggingEvent.EVENT_KEY,
            eventNameTag,
        )
    }
}

/**
 * Validates that [name] is non-empty and returns it. Extracted from the companion object
 * because the companion should hold only constants and factories, not private helper logic.
 */
private fun requireNonEmpty(name: String): String {
    require(name.isNotEmpty()) { "name must not be empty" }
    return name
}

@Volatile
private var slf4j2Verified: Boolean = false

private fun resolveLogger(name: String): Logger {
    ensureSlf4j2Api()
    return LoggerFactory.getLogger(name)
}

/**
 * Verifies once that `org.slf4j.Logger` exposes the SLF4J 2.0 fluent logging API (`isEnabledForLevel`
 * and `atLevel`), failing eagerly with an actionable [IllegalStateException] instead of throwing
 * `NoSuchMethodError` on the first log statement when an application pins SLF4J 1.7 (CD-2, M49).
 */
private fun ensureSlf4j2Api() {
    if (slf4j2Verified) return
    val hasSlf4j2 =
        try {
            val levelClass = Class.forName("org.slf4j.event.Level", false, Logger::class.java.classLoader)
            Logger::class.java.getMethod("isEnabledForLevel", levelClass)
            Logger::class.java.getMethod("atLevel", levelClass)
            true
        } catch (_: NoSuchMethodException) {
            false
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }
    check(hasSlf4j2) {
        "dexpace java-sdk requires SLF4J 2.0 or later with a 2.0 binding " +
            "(such as Logback 1.3+ or log4j-slf4j2-impl); found an older org.slf4j.Logger " +
            "without the SLF4J 2.0 fluent logging API."
    }
    slf4j2Verified = true
}
