/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink

/** Returns an [EventSink] that observes every event definition and appends each payload to [out]. */
public fun recordingEventSink(out: MutableList<Any>): EventSink =
    object : EventSink {
        override fun observes(definition: EventDefinition<*>): Boolean = true

        override fun <T : Any> accept(
            definition: EventDefinition<T>,
            payload: T,
            callId: Long,
        ) {
            out.add(payload)
        }
    }

/** Returns an [EventSink] that observes only [expected] and appends matching payloads to [out]. */
public fun <E : Any> recordingEventSink(
    expected: EventDefinition<E>,
    out: MutableList<in E>,
): EventSink =
    object : EventSink {
        override fun observes(definition: EventDefinition<*>): Boolean = definition === expected

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any> accept(
            definition: EventDefinition<T>,
            payload: T,
            callId: Long,
        ) {
            if (definition === expected) {
                out.add(payload as E)
            }
        }
    }
