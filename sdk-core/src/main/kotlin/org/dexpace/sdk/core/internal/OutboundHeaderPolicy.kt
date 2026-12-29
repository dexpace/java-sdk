/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.instrumentation.LogLevel
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared outbound header and body-framing rules for reference [org.dexpace.sdk.core.client.HttpTransport]
 * adapters (SD-105).
 *
 * Centralises:
 * - dropping transport-restricted header names (TRANSPORT-11),
 * - catching and logging model-valid headers rejected by a native client's stricter wire grammar
 *   with bounded per-name `WARN` deduplication (TRANSPORT-12, TRANSPORT-13),
 * - keeping an explicit `Content-Type` header authoritative over the body's media type
 *   (TRANSPORT-10), and
 * - determining which HTTP methods require an explicit empty body when none was supplied
 *   (TRANSPORT-26).
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public class OutboundHeaderPolicy(
    restrictedNames: Set<String>,
    private val droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER,
) {
    private val restrictedNamesLower: Set<String> =
        restrictedNames.mapTo(HashSet(restrictedNames.size)) { it.lowercase(Locale.US) }

    // Header names already WARN-logged under WARN_ONCE_PER_HEADER, keyed by lower-cased name so a re-set
    // of the same header (any casing) warns at most once per transport. Thread-safe: an async
    // transport adapts requests on many threads. Capacity is reserved atomically via
    // `warnedDroppedHeaderCount` so concurrent bursts never overshoot MAX_WARNED_DROPPED_HEADERS
    // (XCUT-14).
    private val warnedDroppedHeaders: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val warnedDroppedHeaderCount: AtomicInteger = AtomicInteger(0)

    /** Returns `true` when [name] (ASCII case-insensitively) is in this transport's restricted set. */
    public fun isRestricted(name: String): Boolean = restrictedNamesLower.contains(name.lowercase(Locale.US))

    /**
     * Whether this drop of [rawName] should log at `WARN` (else verbose), per [droppedHeaderLogging].
     *
     * Callers MUST gate this behind `logger.isEnabled(LogLevel.WARN)` (see [copyHeaders]): under
     * [DroppedHeaderLogging.WARN_ONCE_PER_HEADER] the call records [rawName], so spending it while `WARN`
     * is disabled would consume the one-shot without emitting anything. The dedup set is bounded at
     * [MAX_WARNED_DROPPED_HEADERS] entries so unbounded distinct names cannot leak memory.
     */
    @JvmSynthetic
    internal fun shouldWarnForDroppedHeader(rawName: String): Boolean =
        when (droppedHeaderLogging) {
            DroppedHeaderLogging.WARN_ALWAYS -> true
            DroppedHeaderLogging.WARN_ONCE_PER_HEADER -> recordWarnedHeader(rawName)
            DroppedHeaderLogging.DEBUG_ONLY -> false
        }

    private fun recordWarnedHeader(rawName: String): Boolean {
        val lower = rawName.lowercase(Locale.US)
        if (lower in warnedDroppedHeaders) {
            return false
        }
        while (true) {
            val current = warnedDroppedHeaderCount.get()
            if (current >= MAX_WARNED_DROPPED_HEADERS) {
                return false
            }
            if (warnedDroppedHeaderCount.compareAndSet(current, current + 1)) {
                if (warnedDroppedHeaders.add(lower)) {
                    return true
                }
                warnedDroppedHeaderCount.decrementAndGet()
                return false
            }
        }
    }

    /**
     * Copies outbound headers from [headers] to a native request builder via [addHeader].
     *
     * Restricted names are skipped and logged at verbose under [droppedEvent]. Headers that
     * [addHeader] refuses with [IllegalArgumentException] are dropped individually and logged under
     * [rejectedEvent] using [droppedHeaderLogging] so a single rejected header never aborts the
     * exchange.
     */
    public fun copyHeaders(
        headers: Headers,
        logger: ClientLogger,
        droppedEvent: String,
        rejectedEvent: String,
        rejectedMessage: String,
        addHeader: (name: String, value: String) -> Unit,
    ) {
        for ((rawName, values) in headers.entries()) {
            if (isRestricted(rawName)) {
                logger.atDebug()
                    .event(droppedEvent)
                    .field("name", rawName)
                    .log("dropping restricted header before dispatch")
                continue
            }
            for (value in values) {
                try {
                    addHeader(rawName, value)
                } catch (e: IllegalArgumentException) {
                    // Ask only when WARN can log: under WARN_ONCE_PER_HEADER the answer spends the name's
                    // one warning, which a disabled WARN would waste.
                    val warn = logger.isEnabled(LogLevel.WARN) && shouldWarnForDroppedHeader(rawName)
                    val event = if (warn) logger.atWarn() else logger.atDebug()
                    event
                        .event(rejectedEvent)
                        .field("name", rawName)
                        .cause(e)
                        .log(rejectedMessage)
                }
            }
        }
    }

    public companion object {
        /**
         * Upper bound on the [DroppedHeaderLogging.WARN_ONCE_PER_HEADER] dedup set. Past this many
         * distinct names, further first-drops log at verbose rather than growing the set unboundedly.
         */
        public const val MAX_WARNED_DROPPED_HEADERS: Int = 1024

        /**
         * Resolves the effective `Content-Type` string for a request body: an explicit caller
         * [explicitContentType] header always wins over [bodyMediaType] (TRANSPORT-10).
         */
        public fun resolveContentType(
            explicitContentType: String?,
            bodyMediaType: MediaType?,
        ): String? = explicitContentType ?: bodyMediaType?.toString()

        /**
         * Returns the body-derived `Content-Type` header value to attach for [request], or `null`
         * when [request] already carries an explicit `Content-Type` header or has no body media type
         * (TRANSPORT-10).
         */
        public fun fallbackBodyContentType(request: Request): String? {
            if (request.headers.contains("Content-Type")) {
                return null
            }
            return request.body?.mediaType()?.toString()
        }

        /**
         * Returns `true` when [method] requires an explicit zero-length body on the wire when the
         * SDK [Request] carries no body (`POST`, `PUT`, `PATCH`; TRANSPORT-26).
         */
        public fun requiresEmptyBodyWhenAbsent(method: Method): Boolean =
            method == Method.POST || method == Method.PUT || method == Method.PATCH
    }
}
