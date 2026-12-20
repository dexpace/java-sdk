/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.MdcPropagator
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Opt-in built-in [HttpPlugin] through which applications subscribe to pipeline events at run time
 * (SD-71, SD-72, SD-73, EVT-8..12).
 *
 * Create an instance with [create], install it on an [HttpPipeline.Builder], and register
 * [EventHandler] callbacks at any time through [subscribe]. Pipelines derived from the original
 * via [HttpPipeline.newBuilder] share the same `Monitor` instance so subscriptions observe calls
 * from both pipelines without duplicate delivery (EVT-12).
 *
 * ## Delivery guarantees and re-entrancy
 * Events are delivered synchronously on the raising thread in subscription order with the call's
 * restored diagnostic context present (EVT-9). Any non-fatal exception thrown by a subscriber is
 * caught and logged at `WARNING` so remaining subscribers and the call continue unaffected
 * (EVT-9, OBS-20, XCUT-20).
 *
 * Events raised on a thread while this `Monitor` is already delivering on that same thread are
 * dropped (EVT-11). That re-entrancy guard covers synchronous re-entry only: a subscriber that
 * initiates asynchronous calls (`sendAsync`) through an observed pipeline raises events on
 * executor threads where the guard does not apply and MUST filter its own calls (for example by
 * setting a dedicated `RequestOptions.operationName`) to avoid infinite loops.
 *
 * ## Forward compatibility
 * Asynchronous delivery on an application-supplied executor (EVT-10, SD-72) is intentionally
 * deferred and tracked in #567.
 *
 * ## Thread-safety
 * Safe to share across concurrent calls and derived pipelines (XCUT-11). Subscribing and closing
 * subscriptions during active delivery is thread-safe and never deadlocks or corrupts iteration
 * (EVT-8). When no subscribers are registered, `observes` performs a single volatile check with
 * zero per-call allocation (SD-73, EVT-2).
 */
public class Monitor private constructor(
    private val loggerOverride: Any?,
) : HttpPlugin {
    private val lock: ReentrantLock = ReentrantLock()
    private val subscribersByDefinition: ConcurrentHashMap<EventDefinition<*>, Array<SubscriberEntry<*>>> =
        ConcurrentHashMap()

    @Volatile
    private var activeCount: Int = 0

    // Per-thread delivery re-entrancy guard (SD-71, EVT-11): delivery state owned by Monitor,
    // never per-call state. Cleared via remove() in finally so pooled threads retain nothing.
    private val delivering: ThreadLocal<Boolean> = ThreadLocal()

    private val sink: EventSink = MonitorEventSink()

    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.eventSink(sink)
    }

    /**
     * Subscribes [handler] to receive events matching [definition] and returns a [Subscription]
     * handle whose [Subscription.close] stops delivery (EVT-8, EVT-12).
     *
     * Delivery is synchronous on the raising thread in subscription order with the call's context
     * present (EVT-9). Closing the returned [Subscription] stops delivery of events raised after
     * `close()` returns; an event whose delivery had already begun may still reach [handler]
     * (EVT-12). Calling `close()` more than once is an idempotent no-op.
     *
     * Events raised synchronously on the same thread during delivery are dropped (EVT-11). A
     * subscriber that starts asynchronous calls (`sendAsync`) through an observed pipeline runs
     * those calls on executor threads where nothing drops their events, so such a subscriber MUST
     * filter its own calls (for example by setting a dedicated `RequestOptions.operationName`) or
     * it will loop.
     */
    public fun <T : Any> subscribe(
        definition: EventDefinition<T>,
        handler: EventHandler<T>,
    ): Subscription {
        val entry = SubscriberEntry(definition, handler)
        lock.withLock {
            val current = subscribersByDefinition[definition]
            val updated =
                if (current == null) {
                    arrayOf<SubscriberEntry<*>>(entry)
                } else {
                    Array<SubscriberEntry<*>>(current.size + 1) { i ->
                        if (i < current.size) current[i] else entry
                    }
                }
            subscribersByDefinition[definition] = updated
            activeCount += 1
        }
        return MonitorSubscription(entry)
    }

    override fun toString(): String = "Monitor(subscribers=$activeCount)"

    private fun unsubscribe(entry: SubscriberEntry<*>) {
        if (!entry.markClosed()) {
            return
        }
        lock.withLock {
            val current = subscribersByDefinition[entry.definition] ?: return
            val index = current.indexOfFirst { it === entry }
            if (index < 0) {
                return
            }
            if (current.size == 1) {
                subscribersByDefinition.remove(entry.definition)
            } else {
                val updated =
                    Array<SubscriberEntry<*>>(current.size - 1) { i ->
                        if (i < index) current[i] else current[i + 1]
                    }
                subscribersByDefinition[entry.definition] = updated
            }
            activeCount -= 1
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> invokeSubscriber(
        entry: SubscriberEntry<*>,
        definition: EventDefinition<T>,
        payload: T,
        callId: Long,
    ) {
        try {
            val typedHandler = entry.handler as EventHandler<T>
            typedHandler.handle(payload, callId)
        } catch (vme: VirtualMachineError) {
            throw vme
        } catch (t: Throwable) {
            logSubscriberFailure(definition.name, t)
        }
    }

    private fun logSubscriberFailure(
        eventName: String,
        error: Throwable,
    ) {
        if (!MdcPropagator.isSlf4jAvailable) {
            return
        }
        try {
            MonitorFailureLogger.logSubscriberFailure(loggerOverride, eventName, error)
        } catch (vme: VirtualMachineError) {
            throw vme
        } catch (_: Throwable) {
            // Best-effort diagnostic; secondary logging failures must never fail the call (OBS-20).
        }
    }

    private inner class MonitorEventSink : EventSink {
        override fun observes(definition: EventDefinition<*>): Boolean {
            if (activeCount == 0) {
                return false
            }
            val entries = subscribersByDefinition[definition]
            if (entries == null || entries.isEmpty()) {
                return false
            }
            return delivering.get() != true
        }

        override fun <T : Any> accept(
            definition: EventDefinition<T>,
            payload: T,
            callId: Long,
        ) {
            if (activeCount == 0) {
                return
            }
            val entries = subscribersByDefinition[definition]
            if (entries == null || entries.isEmpty()) {
                return
            }
            if (delivering.get() == true) {
                return
            }
            delivering.set(true)
            try {
                for (i in entries.indices) {
                    val entry = entries[i]
                    if (!entry.isClosed()) {
                        invokeSubscriber(entry, definition, payload, callId)
                    }
                }
            } finally {
                delivering.remove()
            }
        }
    }

    private class SubscriberEntry<T : Any>(
        val definition: EventDefinition<T>,
        val handler: EventHandler<T>,
    ) {
        private val closed: AtomicBoolean = AtomicBoolean(false)

        fun isClosed(): Boolean = closed.get()

        fun markClosed(): Boolean = closed.compareAndSet(false, true)
    }

    private inner class MonitorSubscription(
        private val entry: SubscriberEntry<*>,
    ) : Subscription {
        override fun close() {
            unsubscribe(entry)
        }

        override fun toString(): String = "Subscription(event=${entry.definition.name}, closed=${entry.isClosed()})"
    }

    public companion object {
        /** Reserved built-in plugin id for [Monitor]. */
        public const val ID: String = "dexpace.monitor"

        /** Creates a new [Monitor] plugin instance with no subscribers. */
        @JvmStatic
        public fun create(): Monitor = Monitor(loggerOverride = null)

        @JvmSynthetic
        internal fun createForTesting(logger: ClientLogger): Monitor = Monitor(loggerOverride = logger)
    }
}

/**
 * Callback invoked synchronously by [Monitor] when an observed event is raised (SD-71, SD-75,
 * EVT-8, EVT-9).
 *
 * Implementations MUST be safe for concurrent invocation across calls sharing a pipeline (XCUT-11).
 * Any non-fatal exception thrown by [handle] is caught and logged at `WARNING` so the call and
 * remaining subscribers proceed unaffected.
 *
 * @param T the non-null payload type of the subscribed [EventDefinition].
 */
public fun interface EventHandler<T : Any> {
    /**
     * Handles [payload] for the event raised during the call identified by [callId].
     */
    public fun handle(
        payload: T,
        callId: Long,
    )
}

/**
 * Handle returned by [Monitor.subscribe] representing an active event subscription (SD-71, SD-75,
 * EVT-8, EVT-12).
 *
 * Unlike raw [AutoCloseable], [close] declares no checked exception so Java callers can use
 * `try`-with-resources without a mandatory `catch (Exception)`. Closing a subscription returned by
 * [Monitor] is idempotent and stops delivery of events raised after [close] returns.
 */
public fun interface Subscription : AutoCloseable {
    override fun close()
}

private object MonitorFailureLogger {
    private val defaultLogger: ClientLogger = ClientLogger(Monitor::class.java)

    fun logSubscriberFailure(
        loggerOverride: Any?,
        eventName: String,
        error: Throwable,
    ) {
        val target = (loggerOverride as? ClientLogger) ?: defaultLogger
        target.atWarning()
            .event("http.instrumentation.monitor_subscriber_failed")
            .field("event.name", eventName)
            .cause(error)
            .log("Monitor subscriber threw; continuing delivery and call")
    }
}
