/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.internal.immutableList
import java.time.Duration
import java.util.Objects

/**
 * A single Server-Sent Event parsed from a stream, per the WHATWG SSE spec
 * (https://html.spec.whatwg.org/multipage/server-sent-events.html).
 *
 * The [data] field is a list because the spec allows multiple `data:` lines per event;
 * [joinedData] provides them joined with `\n`, while exposing the lines verbatim lets callers
 * reconstruct, count, or transform them as needed.
 *
 * [comment] holds the most recent comment line (lines starting with `:`) seen in this
 * event block. The spec does not require comments to be exposed, but doing so lets
 * callers detect server-side keep-alives.
 *
 * [retry] is the reconnect interval the server advised. Reconnect logic itself is the
 * caller's concern — this SDK only surfaces the value.
 *
 * The type keeps value semantics ([equals]/[hashCode]/[toString]) with an unmodifiable defensive
 * copy of [data] taken at construction.
 *
 * @property id Last `id:` field seen in this event block, or `null` if absent. Per WHATWG
 *   SSE §9.2.6, an `id:` field whose value contains a U+0000 NULL byte is ignored entirely,
 *   so it never appears here and never updates the last event ID.
 * @property type Last `event:` field seen in this event block, or `null` if absent.
 * @property data All `data:` field values seen in this event block, in order. This is an
 *   unmodifiable defensive copy taken at construction: the caller's list (and any later
 *   mutation of it) cannot reach inside the event, and mutating the returned list throws
 *   [UnsupportedOperationException]. Participates in value semantics like any other property.
 * @property comment Most recent comment line, or `null` if none was seen.
 * @property retry Reconnect interval advised by the server, or `null` if not advised.
 */
public class ServerSentEvent
    @JvmOverloads
    constructor(
        public val id: String? = null,
        public val type: String? = null,
        data: List<String> = emptyList(),
        public val comment: String? = null,
        public val retry: Duration? = null,
    ) {
        public val data: List<String> = immutableList(data)

        /**
         * All [data] lines joined with `\n`, or `""` when [data] is empty.
         *
         * Keep-alive comments and bare `id:` events have an empty [data] list (and therefore an
         * empty `joinedData`). When consuming unmapped events (such as `response.events()`, a
         * Reactor `Flux`, or a coroutines `Flow`), skip events where `data.isEmpty()` before
         * decoding `joinedData`.
         */
        public val joinedData: String
            get() = if (data.isEmpty()) "" else data.joinToString("\n")

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ServerSentEvent) return false
            return id == other.id &&
                type == other.type &&
                data == other.data &&
                comment == other.comment &&
                retry == other.retry
        }

        override fun hashCode(): Int = Objects.hash(id, type, data, comment, retry)

        override fun toString(): String =
            "ServerSentEvent(id=$id, type=$type, data=$data, comment=$comment, retry=$retry)"
    }
