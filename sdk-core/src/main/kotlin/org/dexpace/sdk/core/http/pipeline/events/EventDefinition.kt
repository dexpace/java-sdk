/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.events

import org.dexpace.sdk.core.client.Call

/**
 * Identity-keyed typed definition for an observable pipeline event (SD-70, EVT-1).
 *
 * Two definitions created with the same [name] and [payloadType] are distinct: equality and
 * hashing use object identity so independent plugins choosing the same diagnostic name never
 * collide.
 *
 * ## Thread-safety
 * Instances are immutable and safe to share as static constants across threads.
 *
 * @param T the non-null payload type delivered for this event.
 * @property name non-blank diagnostic name for this event.
 * @property payloadType runtime class token of the payload type [T].
 */
public class EventDefinition<T : Any> private constructor(
    public val name: String,
    public val payloadType: Class<T>,
) {
    override fun toString(): String = "EventDefinition($name, ${payloadType.simpleName})"

    public companion object {
        /**
         * Creates a new distinct [EventDefinition] with the given [name] and [payloadType].
         *
         * @throws IllegalArgumentException if [name] is blank.
         */
        @JvmStatic
        public fun <T : Any> of(
            name: String,
            payloadType: Class<T>,
        ): EventDefinition<T> {
            require(name.isNotBlank()) { "EventDefinition name must not be blank" }
            return EventDefinition(name, payloadType)
        }
    }
}

/**
 * Low-level receiver of pipeline events registered on `HttpPipeline.Builder.addEventSink` (SD-70,
 * EVT-2, EVT-3, EVT-14).
 *
 * The runtime asks [observes] before constructing a payload and again before delivering to each
 * sink, so a sink receives only definitions it currently observes even when subscriptions change
 * dynamically at run time. Implementations MUST be thread-safe and SHOULD NOT throw; any
 * non-fatal exception thrown by a raw sink is caught and logged at `WARN` so the call continues.
 */
public interface EventSink {
    /**
     * Returns `true` if this sink currently wants to receive events for [definition].
     */
    public fun observes(definition: EventDefinition<*>): Boolean

    /**
     * Delivers [payload] for [definition] raised during the call identified by [callId].
     */
    public fun <T : Any> accept(
        definition: EventDefinition<T>,
        payload: T,
        callId: Long,
    )
}

/**
 * Internal marker implemented by sinks (such as `Monitor`'s sink) that can report cheaply whether
 * any subscriber is currently registered, letting the engine skip async continuation frames when
 * every installed sink is idle (NFR-18, EVT-2).
 */
internal interface IdleAwareEventSink {
    val isActive: Boolean
}

/**
 * Lifecycle phase where a cancellation or call-deadline expiry found the call (SD-70, §6.9).
 */
public enum class CallPhase {
    /** Before the engine first runs an asynchronous call on its executor. */
    QUEUED,

    /** Inside a hook, interceptor, authenticator, or built-in slot's own code. */
    HANDLER,

    /** Awaiting response headers from the underlying transport. */
    TRANSPORT,

    /** Inside a backoff wait, `Call.sleep`, `Call.await`, `Call.awaitCondition`, or an awaited fork. */
    WAIT,
}

/**
 * Single guarded emission helper used by all core runtime and transport emission sites (SD-70,
 * EVT-2, SD-73).
 *
 * Evaluates [build] only when [Call.isObserved] returns `true` for [definition], ensuring an
 * unobserved event allocates no payload object.
 */
@JvmSynthetic
internal inline fun <T : Any> Call.emitIfObserved(
    definition: EventDefinition<T>,
    build: () -> T,
) {
    if (isObserved(definition)) {
        emit(definition, build())
    }
}
