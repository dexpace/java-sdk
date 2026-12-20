/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.config.Configuration
import org.slf4j.MDC
import java.lang.ref.PhantomReference
import java.lang.ref.ReferenceQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Supplier
import kotlin.concurrent.withLock

/**
 * Opt-in, log-only detector for SDK resources that are garbage-collected without being closed.
 *
 * [org.dexpace.sdk.core.http.response.ResponseBody.create] and
 * [org.dexpace.sdk.core.http.sse.SseStream] call [track] when they are constructed and
 * [Tracker.closed] from inside their idempotent close paths. When a tracked resource becomes
 * phantom-reachable while still registered, it was dropped without `close()`, and the detector
 * logs one `WARN` (event `resource.leak`) through the SLF4J logger [LOGGER_NAME]. It **never closes
 * anything**: closing a caller-owned resource from a GC callback would run on an arbitrary thread
 * at an arbitrary time, so the detector only reports. Program behaviour is the same with
 * detection on or off, apart from the report itself and, rarely, a truly fatal runtime error
 * raised while starting the reaper (see Failures below), which only an enabled detector can hit.
 *
 * ## Enablement
 *
 * Detection is off by default. It is resolved **once**, when this class initialises (on the first
 * response body or SSE stream the process creates), from the global [Configuration]:
 * [Configuration.DEXPACE_LEAK_DETECTION] turns it on, and
 * [Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK] additionally records each resource's creation
 * stack (an allocation per tracked resource, so it is a separate flag). Changing the configuration
 * afterwards has no effect. When detection is off, [track] is a single static read that returns
 * `null`: it allocates nothing and touches no logger.
 *
 * ## Failures
 *
 * Resolving the settings never throws: any failure there, even a [VirtualMachineError], leaves
 * detection off (see [resolve] for why). A non-fatal failure to start the reaper thread, including
 * the runtime's `OutOfMemoryError` for a thread it cannot create, also turns detection off without
 * failing resource creation, and is logged once; later creations then take the same single-read
 * path as a detector that was never enabled. Only another [VirtualMachineError] from that start
 * propagates to the registering caller, and it disables nothing: the next registration retries.
 *
 * ## Mechanism
 *
 * Each tracked resource gets a [PhantomReference] ([Tracker]) registered on one shared
 * [ReferenceQueue]. This works on every JDK from 8 up and needs no `java.lang.ref.Cleaner`. A
 * single daemon reaper thread ([THREAD_NAME]) drains the queue. It starts lazily on the first
 * registration, at most once per loaded copy of this class (in practice once per process; an
 * application that loads `sdk-core` through several class loaders gets one per loader). Like the
 * JDK's own `Cleaner` thread, it is never shut down and nothing it encounters stops it: it
 * swallows interrupts, logger failures and any other error. The live set keeps each [Tracker]
 * strongly reachable until the resource is closed or reported. Removing the tracker from that set
 * decides the outcome: whichever of [Tracker.closed] and the reaper removes it first wins. So a
 * resource is reported at most once, and never after `close()` has completed.
 *
 * ## Caveats
 *
 * Reports depend on the garbage collector. A leak is reported only after a GC finds the resource
 * unreachable, which can be late or never on a quiet heap. A resource that something else still
 * reaches is not reported until that reference is gone. Only resources created through the two
 * wired factories are tracked: a custom `ResponseBody` subclass is not. A stream is tracked on its
 * own, so an [org.dexpace.sdk.core.http.sse.SseStream] dropped without its own `close()` is
 * reported even when the response it wraps was closed directly.
 */
internal object LeakDetector {
    /** Name of the shared reaper daemon thread. */
    const val THREAD_NAME: String = "dexpace-leak-detector"

    /** Structured event name of every leak report. */
    const val LEAK_EVENT: String = "resource.leak"

    /** Structured event name of the one-time report that the reaper could not be started. */
    const val REAPER_FAILED_EVENT: String = "resource.leak.reaper_failed"

    /**
     * SLF4J logger name of every report. A literal rather than the class name, so the documented
     * category survives R8/ProGuard renaming this internal class.
     */
    const val LOGGER_NAME: String = "org.dexpace.sdk.core.instrumentation.LeakDetector"

    /**
     * How long the reaper pauses after an unexpected failure outside its reports, so a failure that
     * keeps recurring costs a trickle of CPU instead of a spinning core. Ten milliseconds.
     */
    private const val FAILURE_BACKOFF_NANOS: Long = 10_000_000L

    /** Appended to a report that has no creation stack, telling the reader how to get one. */
    private const val CAPTURE_STACK_HINT: String =
        " Set " + Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK + "=true to record where it was created."

    /**
     * Reporting policy for newly tracked resources, or `null` while detection is disabled.
     * Resolved once from the global configuration by [resolveGlobal], which never throws, so this
     * class initialiser cannot fail. Changed afterwards only by [stopTracking], when the reaper
     * cannot be started, and by the [swapSettings] test seam.
     */
    @Volatile
    private var settings: Settings? = resolveGlobal()

    /** The shared registry: one queue, one live set, and at most one reaper thread. */
    private val registry = Registry(onStartFailed = ::stopTracking, newThread = ::newReaperThread)

    /**
     * Begins tracking [resource] when detection is enabled; returns `null` (no allocation, one
     * static read) when it is disabled. The owner calls [Tracker.closed] from its close path.
     * The detector holds no strong reference to [resource], so tracking never extends its life.
     *
     * @param description non-blank label naming the resource in the report, e.g. `"ResponseBody"`.
     */
    @JvmStatic
    fun track(
        resource: Any,
        description: String,
    ): Tracker? {
        val active = settings ?: return null
        return registry.register(resource, description, active)
    }

    /**
     * Registers [resource] under [active] on the shared registry, regardless of whether detection
     * is globally enabled. Returns `null` only when the reaper thread cannot be started.
     */
    @JvmSynthetic
    internal fun register(
        resource: Any,
        description: String,
        active: Settings,
    ): Tracker? = registry.register(resource, description, active)

    /**
     * Resolves the detector settings from [config]: `null` unless [Configuration.DEXPACE_LEAK_DETECTION]
     * is `true` (strict boolean). Never throws. Any failure, whether a `SecurityException` from the
     * environment seam, a `LinkageError` because `slf4j-api` is absent at runtime, or a
     * [VirtualMachineError] such as a `StackOverflowError`, leaves detection disabled.
     *
     * Containing even a [VirtualMachineError] departs from the SDK's usual rethrow-fatal rule on
     * purpose. The one-time resolution runs inside this class's initialiser, and a throw there marks
     * the class unusable for the life of the process: every later access fails with
     * `NoClassDefFoundError`, so one transient error during the first body creation would make every
     * later `ResponseBody.create` and `SseStream` fail, even with detection off.
     */
    @JvmSynthetic
    internal fun resolve(config: Configuration): Settings? = resolveContained { config }

    /** Resolves the settings from the environment and system properties, as class initialisation does. Never throws. */
    @JvmSynthetic
    internal fun resolveGlobal(): Settings? = resolveContained { LeakDetectorConfig.supplier.get() }

    /** Test seam: installs [replacement] (or `null` to disable) and returns the previous settings. */
    @JvmSynthetic
    internal fun swapSettings(replacement: Settings?): Settings? {
        val previous = settings
        settings = replacement
        return previous
    }

    /** Test seam: the number of resources registered under [settings] not yet closed or reported. */
    @JvmSynthetic
    internal fun liveCount(settings: Settings): Int = registry.liveCount(settings)

    /** Test seam: the reaper thread, or `null` before the first registration. */
    @JvmSynthetic
    internal fun reaperThread(): Thread? = registry.reaperThread()

    private inline fun resolveContained(config: () -> Configuration): Settings? =
        try {
            val source = config()
            if (source.getBoolean(Configuration.DEXPACE_LEAK_DETECTION, false)) {
                Settings(
                    captureStack = source.getBoolean(Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK, false),
                    logger = ClientLogger(LOGGER_NAME),
                )
            } else {
                null
            }
        } catch (_: Throwable) {
            // Every throwable, fatal ones included: see resolve() for why class initialisation must
            // never fail.
            null
        }

    private fun newReaperThread(task: Runnable): Thread = Thread(task, THREAD_NAME)

    /**
     * Turns detection off once the shared reaper has failed to start. The registry already tracks
     * nothing from then on; clearing the settings also returns [track] to its single-read path.
     */
    private fun stopTracking() {
        settings = null
    }

    /**
     * Reporting policy captured by each tracker at registration.
     *
     * @property captureStack whether a creation-site stack trace is recorded per resource.
     * @property logger where leak reports go.
     */
    internal class Settings(
        val captureStack: Boolean,
        val logger: ClientLogger,
    )

    /**
     * One [ReferenceQueue], the live set of trackers registered on it, and the daemon reaper that
     * drains it. The detector uses a single shared instance; tests build their own through
     * [newThread] to observe how, and how often, the reaper is started.
     *
     * @param onStartFailed runs once, on the registering caller's thread, when a contained failure
     *   to start the reaper has turned this registry off. Not run for a propagated
     *   [VirtualMachineError], which turns nothing off.
     * @param newThread creates (but does not start) the reaper thread for the given task. The
     *   registry marks it a daemon, points its context class loader at the SDK's own, and starts it.
     */
    internal class Registry(
        private val onStartFailed: () -> Unit = {},
        private val newThread: (Runnable) -> Thread,
    ) {
        private val queue = ReferenceQueue<Any>()

        /** Strongly holds every registered tracker: a phantom reference that is itself unreachable is never enqueued. */
        private val live: MutableSet<Tracker> = ConcurrentHashMap.newKeySet()

        private val reaperLock = ReentrantLock()

        @Volatile
        private var reaper: Thread? = null

        @Volatile
        private var reaperFailed = false

        /**
         * Registers [resource] under [active]. Returns `null`, tracking nothing, when the reaper
         * cannot be started: a phantom reference nobody drains would only pin trackers.
         */
        fun register(
            resource: Any,
            description: String,
            active: Settings,
        ): Tracker? {
            require(description.isNotBlank()) { "description must not be blank" }
            if (!ensureReaperStarted(active)) return null
            val creationSite = if (active.captureStack) Throwable("$description was created here") else null
            val tracker = Tracker(resource, queue, this, description, creationSite, active)
            live.add(tracker)
            return tracker
        }

        /** Removes [tracker] from the live set; `true` only for the call that removed it. */
        fun deregister(tracker: Tracker): Boolean = live.remove(tracker)

        fun liveCount(): Int = live.size

        fun liveCount(settings: Settings): Int = live.count { it.settings === settings }

        fun reaperThread(): Thread? = reaper

        /**
         * Starts the reaper on first use, at most once. Returns whether a reaper is running. A
         * contained start failure is not retried: it turns this registry off, runs [onStartFailed],
         * and is logged once, through the settings of the registration that attempted it. A
         * propagated [VirtualMachineError] leaves the registry as it was, so the next registration
         * retries.
         */
        private fun ensureReaperStarted(active: Settings): Boolean {
            if (reaper != null) return true
            if (reaperFailed) return false
            var failure: Throwable? = null
            reaperLock.withLock {
                if (reaper == null && !reaperFailed) {
                    failure = startReaper()
                }
            }
            failure?.let {
                onStartFailed()
                reportReaperFailure(active, it)
            }
            return reaper != null
        }

        /**
         * Creates and starts the reaper thread. Returns a contained failure instead of throwing it,
         * and marks the registry failed so the start is never retried.
         */
        private fun startReaper(): Throwable? =
            try {
                val thread = newThread(Runnable { reap() })
                thread.isDaemon = true
                useOwnContextClassLoader(thread)
                thread.start()
                reaper = thread
                null
            } catch (noThread: OutOfMemoryError) {
                // "unable to create native thread" is the usual way a thread start fails, so it is
                // contained like any other failure: a diagnostic must never fail the resource
                // constructor.
                markReaperFailed(noThread)
            } catch (fatal: VirtualMachineError) {
                // Any other VM error is fatal and propagates, as elsewhere in the SDK. It runs on the
                // registering caller's stack, not in class initialisation, and marks nothing failed,
                // so it cannot disable resource creation beyond this one call.
                throw fatal
            } catch (failure: Throwable) {
                markReaperFailed(failure)
            }

        /**
         * Points [thread]'s context class loader at the SDK's own. A new thread inherits the
         * creating thread's, which is whichever caller registers first (often an application or
         * web-app loader), and a reaper that is never shut down would pin that loader for the life
         * of the process. The SDK's loader is already reachable from the reaper's task.
         *
         * This resets only the context class loader; [reap] separately clears the inherited MDC,
         * and the registry sets the daemon flag itself. Other state a Java 8 thread copies from its
         * creator stays: the creator's thread group (or the security manager's choice of one), its
         * priority, its inheritable thread-locals and, on runtimes that still record one, its
         * access-control context.
         */
        private fun useOwnContextClassLoader(thread: Thread) {
            try {
                thread.contextClassLoader = Registry::class.java.classLoader
            } catch (_: SecurityException) {
                // A security manager forbids it: keep the inherited loader rather than lose detection.
                // Untested: exercising it would mean installing a JVM-wide security manager mid-suite.
            }
        }

        private fun markReaperFailed(failure: Throwable): Throwable {
            reaperFailed = true
            return failure
        }

        private fun reap() {
            clearInheritedMdc()
            while (true) {
                try {
                    val tracker = queue.remove() as Tracker
                    // Release the referent now: on JDK 8 a phantom referent stays allocated until its
                    // reference is cleared, which would otherwise wait for the next dequeue.
                    tracker.clear()
                    if (live.remove(tracker)) {
                        tracker.report()
                    }
                } catch (_: InterruptedException) {
                    // SDK-owned daemon that nothing ever shuts down: an interrupt is not a cancellation
                    // request here, so keep draining (as java.lang.ref.Cleaner's thread does). The
                    // interrupt status was cleared by the throw, so the next remove() blocks normally.
                } catch (_: Throwable) {
                    // report() already contains logger failures; this guards everything else. A dead
                    // reaper would let registrations pile up with nothing to drain them, so nothing but
                    // the VM's own death may end this loop. Pause briefly so a failure that keeps
                    // recurring (say, a persistent OutOfMemoryError) cannot spin a core; parkNanos
                    // neither throws nor consumes an interrupt, which the next remove() handles.
                    LockSupport.parkNanos(FAILURE_BACKOFF_NANOS)
                }
            }
        }

        /**
         * The reaper is created on whichever thread registers first, so an MDC adapter backed by an
         * `InheritableThreadLocal` copies that caller's MDC (a trace id, say) onto every later report.
         */
        private fun clearInheritedMdc() {
            try {
                MDC.clear()
            } catch (_: Throwable) {
                // No usable SLF4J MDC: nothing was inherited that a report could carry.
            }
        }

        private fun reportReaperFailure(
            active: Settings,
            failure: Throwable,
        ) {
            try {
                active.logger.atWarning()
                    .event(REAPER_FAILED_EVENT)
                    .cause(failure)
                    .log("Leak detection is off: the $THREAD_NAME reaper thread could not be started.")
            } catch (_: Throwable) {
                // Logging is best-effort; it must not fail the resource constructor either.
            }
        }
    }

    /**
     * Phantom reference to one tracked resource. It carries what the report needs and never
     * dereferences the resource, which is already collected by the time it is reported.
     *
     * @property settings the policy the resource was registered under; reports go to its logger.
     */
    internal class Tracker(
        referent: Any,
        queue: ReferenceQueue<Any>,
        private val registry: Registry,
        private val description: String,
        private val creationSite: Throwable?,
        val settings: Settings,
    ) : PhantomReference<Any>(referent, queue) {
        /**
         * Marks the resource cleanly closed so it is never reported. Idempotent and thread-safe.
         * Owners call it from inside their once-only close guard, before releasing the underlying
         * handle.
         */
        fun closed() {
            if (registry.deregister(this)) {
                clear()
            }
        }

        /** Emits the leak `WARN`. A throwing logger is contained so it can never kill the reaper. */
        fun report() {
            try {
                val hint = if (creationSite == null) CAPTURE_STACK_HINT else ""
                settings.logger.atWarning()
                    .event(LEAK_EVENT)
                    .field("resource", description)
                    .cause(creationSite)
                    .log(
                        "$description was garbage-collected without being closed. Close it (Kotlin `use`, " +
                            "Java try-with-resources) so the resources it holds are released.$hint",
                    )
            } catch (_: Throwable) {
                // Logging is best-effort; the reaper must keep running for every later leak.
            }
        }
    }
}

/**
 * Internal supplier read once by [LeakDetector] during class initialisation, defaulting to a
 * [Configuration] with no overrides (environment variables and JVM system properties only; OBS-41).
 * Kept in its own holder class so isolated-classloader tests can substitute a throwing supplier
 * before [LeakDetector]'s static initialiser runs without exposing any global slot on [Configuration].
 */
internal object LeakDetectorConfig {
    @JvmField
    @Volatile
    var supplier: Supplier<Configuration> = Supplier { Configuration(emptyMap()) }
}
