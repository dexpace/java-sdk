/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.CALL_DEADLINE_EXCEEDED
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.ClaimableFutureTask
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.callUserCode
import org.dexpace.sdk.core.client.isCancellationIo
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.client.wireFailure
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.requireValidHeaderValues
import org.dexpace.sdk.core.http.pipeline.FetchBoundSender
import org.dexpace.sdk.core.http.pipeline.asNullable
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.CredentialRefreshed
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.reportFatal
import org.dexpace.sdk.core.internal.withLockYielding
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Single-flight, bounded approximate-LRU bearer token cache backing [HttpBearerAuthenticator]
 * (SD-57, AUTH-34..37, AUTH-42..44, CALL-15, XCUT-12, XCUT-14).
 *
 * Lock ordering invariant (deadlock-free by construction):
 * - Hot-path reads of valid tokens take ZERO locks (`ConcurrentHashMap.get` + volatile fields).
 * - [cacheLock] guards map inserts, drain-to-cap LRU eviction, and `entry.inFlight` swaps.
 * - `InFlightFetch.lock` guards per-fetch state, runner thread, and waiter counts.
 * - `WaiterState.stateLock` is a leaf lock guarding a single waiter's mode, current fetch pointer,
 *   and terminal outcome; it never acquires [cacheLock] or `InFlightFetch.lock` (nor is it ever
 *   acquired while holding either), and is never held across header construction, `Clock` reads,
 *   `InFlightFetch.removeWaiter()`, or `InFlightFetch.failureForWaiter()`.
 * - [cacheLock] may call `InFlightFetch.tryAddWaiter()`, `markDoneLocked()`, and
 *   `markSubmissionFailedLocked()` (acquiring `fetch.lock`), NEVER the reverse; no lock is ever
 *   held across user code, network I/O, or future completion.
 */
internal class BearerTokenCache(
    @get:JvmSynthetic
    internal val scheme: String,
    @get:JvmSynthetic
    internal val credential: TokenCredential,
    private val refreshAhead: Duration,
) {
    private val proactiveRefreshPauseDuration: Duration = refreshAhead.dividedBy(PROACTIVE_REFRESH_PAUSE_DIVISOR)
    private val entries: ConcurrentHashMap<TokenRequest, CacheEntry> = ConcurrentHashMap()
    private val useCounter: AtomicLong = AtomicLong(0L)
    private val cacheLock: ReentrantLock = ReentrantLock()

    @Volatile
    private var hasMultipleEntries: Boolean = false

    /** Blocking authentication entry point (AUTH-37, AUTH-45). */
    @Throws(IOException::class)
    @JvmSynthetic
    internal fun authenticateBlocking(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): Request {
        val key = TokenRequest.of(scopes)
        val now = call.clock.now()
        val existing = readEntryLockFree(key)
        val cached = existing?.cached
        if (cached != null && !isExpiredWithRefreshAhead(cached.token, now)) {
            return stampBearer(request, cached.headerValue)
        }
        if (cached != null && !cached.token.isExpiredAt(now)) {
            return handleProactiveRefreshBlocking(key, existing, cached, request, call, now)
        }
        return awaitFetchBlocking(key, request, call, now)
    }

    /** Non-blocking authentication entry point (AUTH-37, AUTH-45). Never blocks the caller. */
    @JvmSynthetic
    internal fun authenticateAsync(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): CompletionStage<Request> =
        try {
            authenticateAsyncInternal(request, call, scopes)
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (t: Throwable) {
            Futures.failed(t)
        }

    private fun authenticateAsyncInternal(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): CompletionStage<Request> {
        val key = TokenRequest.of(scopes)
        val now = call.clock.now()
        val existing = readEntryLockFree(key)
        val cached = existing?.cached
        if (cached != null && !isExpiredWithRefreshAhead(cached.token, now)) {
            return CompletableFuture.completedFuture(stampBearer(request, cached.headerValue))
        }
        if (cached != null && !cached.token.isExpiredAt(now)) {
            return handleProactiveRefreshAsync(key, existing, cached, request, call, now)
        }
        return createWaiterFuture(key, request, call, now)
    }

    /**
     * Direct blocking single-flight wait for [authenticateBlocking], avoiding [WaiterState] /
     * [BearerWaiterFuture] (`ClaimableFutureTask`) and `whenComplete` allocations while preserving CALL-15
     * inline-claim, cancellation, deadline, and retry-on-caller-bound-failure semantics.
     */
    @Throws(IOException::class)
    private fun awaitFetchBlocking(
        key: TokenRequest,
        request: Request,
        call: Call,
        initialNow: Instant,
    ): Request {
        var now = initialNow
        while (true) {
            TransportFailures.checkBeforeSend(call)
            val acquired = acquireOrJoinFetch(key, call, now)
            val cachedToken = acquired.cachedToken
            if (cachedToken != null) {
                return stampBearer(request, cachedToken.headerValue)
            }
            val active = checkNotNull(acquired.fetch)
            val outcome: FetchOutcome
            var claimedInline = false
            try {
                claimedInline = active.tryClaimAndRunInline(call)
                outcome = call.await(active.sharedOutcome)
            } finally {
                active.removeWaiter()
            }
            when (outcome) {
                is FetchOutcome.Success -> return stampBearer(request, outcome.cachedToken.headerValue)
                is FetchOutcome.Failure -> {
                    if (shouldRetrySyncWaiter(call, claimedInline, outcome)) {
                        now = call.clock.now()
                        continue
                    }
                    throw active.failureForWaiter(outcome.error)
                }
            }
        }
    }

    /** Evicts the cached token for [scopes] iff its stamped header matches [rejectedHeader]. */
    @JvmSynthetic
    internal fun evictIfMatches(
        scopes: List<String>,
        rejectedHeader: String,
    ) {
        val key = TokenRequest.of(scopes)
        cacheLock.withLockYielding {
            val entry = entries[key] ?: return
            val current = entry.cached ?: return
            if (current.headerValue == rejectedHeader) {
                entry.cached = null
            }
        }
    }

    // Deliberate white-box test seams backing HttpBearerAuthenticator's deterministic cache-cap
    // (XCUT-14), single-flight waiter synchronization (CALL-15), and ahead-of-expiry refresh
    // (AUTH-44) tests without reflection or timing sleeps.
    @JvmSynthetic
    internal fun size(): Int = entries.size

    @JvmSynthetic
    internal fun activeWaiterCount(scopes: List<String>): Int =
        entries[TokenRequest.of(scopes)]?.inFlight?.waiterCount() ?: 0

    @JvmSynthetic
    internal fun hasInFlight(scopes: List<String>): Boolean = entries[TokenRequest.of(scopes)]?.inFlight != null

    private fun readEntryLockFree(key: TokenRequest): CacheEntry? {
        val entry = entries[key] ?: return null
        // Skip atomic useCounter increments while at most one key is cached (LRU order is unique).
        if (hasMultipleEntries) {
            entry.lastUsed = useCounter.incrementAndGet()
        }
        return entry
    }

    private fun isExpiredWithRefreshAhead(
        token: BearerToken,
        now: Instant,
    ): Boolean {
        val expiresAt = token.expiresAt ?: return false
        if (refreshAhead.isZero) {
            return now.isAfter(expiresAt)
        }
        if (wouldOverflowInstantMax(now, refreshAhead)) {
            return true
        }
        return now.plus(refreshAhead).isAfter(expiresAt)
    }

    @Throws(IOException::class)
    private fun handleProactiveRefreshBlocking(
        key: TokenRequest,
        entry: CacheEntry,
        stillValid: CachedToken,
        request: Request,
        call: Call,
        now: Instant,
    ): Request {
        val executor = resolveExecutor(call)
        if (executor != null) {
            maybeStartDetachedProactiveRefresh(key, entry, call, executor, now)
            return stampBearer(request, stillValid.headerValue)
        }
        val refreshed = runInlineProactiveRefresh(key, entry, call, now)
        return stampBearer(request, (refreshed ?: stillValid).headerValue)
    }

    private fun handleProactiveRefreshAsync(
        key: TokenRequest,
        entry: CacheEntry,
        stillValid: CachedToken,
        request: Request,
        call: Call,
        now: Instant,
    ): CompletionStage<Request> {
        val executor = resolveExecutor(call)
        if (executor != null) {
            maybeStartDetachedProactiveRefresh(key, entry, call, executor, now)
            return CompletableFuture.completedFuture(stampBearer(request, stillValid.headerValue))
        }
        if (isProactiveRefreshPausedOrInFlight(entry, now)) {
            return CompletableFuture.completedFuture(stampBearer(request, stillValid.headerValue))
        }
        return ClaimableFutureTask(
            task =
                Callable {
                    val refreshed = runInlineProactiveRefresh(key, entry, call, call.clock.now())
                    stampBearer(request, (refreshed ?: stillValid).headerValue)
                },
            claimable = true,
        )
    }

    private fun isProactiveRefreshPausedOrInFlight(
        entry: CacheEntry,
        now: Instant,
    ): Boolean {
        val pausedUntil = entry.proactiveRefreshPausedUntil
        return (pausedUntil != null && now.isBefore(pausedUntil)) || entry.inFlight != null
    }

    private fun maybeStartDetachedProactiveRefresh(
        key: TokenRequest,
        entry: CacheEntry,
        call: Call,
        executor: Executor,
        now: Instant,
    ) {
        if (isProactiveRefreshPausedOrInFlight(entry, now)) {
            return
        }
        // Detached, so no call waits on it yet, which is no reason to cancel it (CALL-15).
        claimProactiveRefresh(key, entry, call, now, initialWaiters = 0)?.let { submitFetchToExecutor(executor, it) }
    }

    /**
     * Installs a new ahead-of-expiry [InFlightFetch] as [entry]'s in-flight fetch under [cacheLock]
     * and returns it, or returns `null` when [entry]'s ahead refresh is paused or already in flight.
     */
    private fun claimProactiveRefresh(
        key: TokenRequest,
        entry: CacheEntry,
        call: Call,
        now: Instant,
        initialWaiters: Int,
    ): InFlightFetch? =
        cacheLock.withLockYielding {
            if (isProactiveRefreshPausedOrInFlight(entry, now)) {
                null
            } else {
                val fetch =
                    InFlightFetch(
                        key = key,
                        entry = entry,
                        starterCall = call,
                        isProactive = true,
                        initialWaiters = initialWaiters,
                        cache = this,
                    )
                entry.inFlight = fetch
                fetch
            }
        }

    @Throws(IOException::class)
    private fun runInlineProactiveRefresh(
        key: TokenRequest,
        entry: CacheEntry,
        call: Call,
        now: Instant,
    ): CachedToken? {
        val fetch = claimProactiveRefresh(key, entry, call, now, initialWaiters = 1) ?: return null
        val outcome =
            try {
                fetch.tryClaimAndRunInline(call)
                call.await(fetch.sharedOutcome)
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (t: Throwable) {
                rethrowIfFatalOrCallerBound(t, call)
                return null
            } finally {
                fetch.removeWaiter()
            }
        return when (outcome) {
            is FetchOutcome.Success -> outcome.cachedToken
            is FetchOutcome.Failure -> {
                rethrowIfFatalOrCallerBound(outcome.error, call)
                null
            }
        }
    }

    private fun rethrowIfFatalOrCallerBound(
        error: Throwable,
        call: Call,
    ) {
        if (error is VirtualMachineError || isCallerBoundFailure(error, call)) {
            throw error
        }
    }

    private fun createWaiterFuture(
        key: TokenRequest,
        request: Request,
        call: Call,
        now: Instant,
    ): CompletableFuture<Request> {
        if (call !== Call.NONE) {
            TransportFailures.checkBeforeSend(call)
        }
        val acquired = acquireOrJoinFetch(key, call, now)
        val cachedToken = acquired.cachedToken
        if (cachedToken != null) {
            return CompletableFuture.completedFuture(stampBearer(request, cachedToken.headerValue))
        }
        val fetch = checkNotNull(acquired.fetch)
        val state = WaiterState(this, key, request, call, fetch)
        return BearerWaiterFuture(state)
    }

    @JvmSynthetic
    internal fun acquireOrJoinFetch(
        key: TokenRequest,
        call: Call,
        now: Instant,
    ): TokenLookupResult {
        var fetchToSubmit: InFlightFetch? = null
        val result =
            cacheLock.withLockYielding {
                val entry = getOrInsertBoundedLocked(key)
                val cached = entry.cached
                if (cached != null && !cached.token.isExpiredAt(now)) {
                    return@withLockYielding TokenLookupResult(cachedToken = cached, fetch = null)
                }
                val existing = entry.inFlight
                if (existing != null && existing.tryAddWaiter()) {
                    return@withLockYielding TokenLookupResult(cachedToken = null, fetch = existing)
                }
                val created =
                    InFlightFetch(
                        key = key,
                        entry = entry,
                        starterCall = call,
                        isProactive = false,
                        initialWaiters = 1,
                        cache = this,
                    )
                entry.inFlight = created
                fetchToSubmit = created
                TokenLookupResult(cachedToken = null, fetch = created)
            }
        val toSubmit = fetchToSubmit
        if (toSubmit != null) {
            val executor = resolveExecutor(call)
            if (executor != null) {
                submitFetchToExecutor(executor, toSubmit)
            }
        }
        return result
    }

    private fun getOrInsertBoundedLocked(key: TokenRequest): CacheEntry {
        val existing = entries[key]
        if (existing != null) {
            existing.lastUsed = useCounter.incrementAndGet()
            return existing
        }
        val created = CacheEntry(lastUsed = useCounter.incrementAndGet())
        if (entries.isNotEmpty()) {
            hasMultipleEntries = true
        }
        entries[key] = created
        drainToCapLocked(protectedKey = key)
        return created
    }

    /** Hard-cap drain loop required by XCUT-14, evicting the oldest-stamped approximate LRU entry. */
    private fun drainToCapLocked(protectedKey: TokenRequest) {
        while (entries.size > MAX_CACHE_ENTRIES) {
            var victimKey: TokenRequest? = null
            var oldestStamp = Long.MAX_VALUE
            for ((candidateKey, candidateEntry) in entries) {
                if (candidateKey == protectedKey) {
                    continue
                }
                val stamp = candidateEntry.lastUsed
                if (victimKey == null || stamp < oldestStamp) {
                    victimKey = candidateKey
                    oldestStamp = stamp
                }
            }
            if (victimKey == null) {
                break
            }
            entries.remove(victimKey)
        }
    }

    private fun submitFetchToExecutor(
        executor: Executor,
        fetch: InFlightFetch,
    ) {
        try {
            executor.execute(fetch)
        } catch (vm: VirtualMachineError) {
            fetch.failSubmission(vm)
            throw vm
        } catch (t: Throwable) {
            fetch.failSubmission(t)
        }
    }

    @JvmSynthetic
    internal fun commitFetchSuccess(
        fetch: InFlightFetch,
        cachedToken: CachedToken,
    ): Boolean =
        cacheLock.withLockYielding {
            if (!fetch.markDoneLocked()) {
                false
            } else {
                val entry = fetch.entry
                entry.cached = cachedToken
                entry.lastUsed = useCounter.incrementAndGet()
                entry.proactiveRefreshPausedUntil = null
                entry.proactiveRefreshFailureLogged = false
                if (entry.inFlight === fetch) {
                    entry.inFlight = null
                }
                true
            }
        }

    @JvmSynthetic
    internal fun emitCredentialRefreshed(
        fetch: InFlightFetch,
        eventCall: Call,
    ) {
        eventCall.emitIfObserved(CoreEvents.CREDENTIAL_REFRESHED) {
            CredentialRefreshed(
                callId = eventCall.id,
                scheme = scheme,
                isProactive = fetch.isProactive,
            )
        }
    }

    @JvmSynthetic
    internal fun onFetchFailure(
        fetch: InFlightFetch,
        error: Throwable,
        retryableByOtherWaiters: Boolean,
        now: Instant?,
    ): Boolean {
        var shouldLogAheadFailure = false
        val won =
            cacheLock.withLockYielding {
                if (!fetch.markDoneLocked()) {
                    false
                } else {
                    recordFailureLocked(fetch, retryableByOtherWaiters, now) {
                        shouldLogAheadFailure = true
                    }
                    true
                }
            }
        if (won && shouldLogAheadFailure) {
            BearerCacheLogger.logProactiveRefreshFailure(scheme, error)
        }
        return won
    }

    @JvmSynthetic
    internal fun onFetchSubmissionFailure(
        fetch: InFlightFetch,
        error: Throwable,
        now: Instant?,
    ): Boolean {
        var shouldLogAheadFailure = false
        val won =
            cacheLock.withLockYielding {
                if (!fetch.markSubmissionFailedLocked()) {
                    false
                } else {
                    recordFailureLocked(fetch, retryableByOtherWaiters = false, now = now) {
                        shouldLogAheadFailure = true
                    }
                    true
                }
            }
        if (won && shouldLogAheadFailure) {
            BearerCacheLogger.logProactiveRefreshFailure(scheme, error)
        }
        return won
    }

    private inline fun recordFailureLocked(
        fetch: InFlightFetch,
        retryableByOtherWaiters: Boolean,
        now: Instant?,
        onFirstAheadFailure: () -> Unit,
    ) {
        val entry = fetch.entry
        if (entry.inFlight === fetch) {
            entry.inFlight = null
        }
        if (fetch.isProactive && !retryableByOtherWaiters) {
            if (now != null) {
                entry.proactiveRefreshPausedUntil = saturatingPlus(now, proactiveRefreshPauseDuration)
            }
            if (!entry.proactiveRefreshFailureLogged) {
                entry.proactiveRefreshFailureLogged = true
                onFirstAheadFailure()
            }
        }
    }

    @JvmSynthetic
    internal fun forceClearOnError(fetch: InFlightFetch): Boolean =
        cacheLock.withLockYielding {
            val won = fetch.markDoneLocked()
            if (fetch.entry.inFlight === fetch) {
                fetch.entry.inFlight = null
            }
            won
        }

    @JvmSynthetic
    internal fun clearInFlightIfSame(fetch: InFlightFetch) {
        cacheLock.withLockYielding {
            if (fetch.entry.inFlight === fetch) {
                fetch.entry.inFlight = null
            }
        }
    }

    @JvmSynthetic
    internal fun resolveExecutor(call: Call): Executor? = call.callExecutor ?: call.plan?.executor

    internal class CachedToken(
        val token: BearerToken,
        val headerValue: String,
    )

    internal class TokenLookupResult(
        val cachedToken: CachedToken?,
        val fetch: InFlightFetch?,
    )

    internal class CacheEntry(
        @Volatile var lastUsed: Long,
        @Volatile var cached: CachedToken? = null,
        @Volatile var inFlight: InFlightFetch? = null,
        @Volatile var proactiveRefreshPausedUntil: Instant? = null,
        @Volatile var proactiveRefreshFailureLogged: Boolean = false,
    )

    internal sealed class FetchOutcome {
        internal class Success(
            val cachedToken: CachedToken,
        ) : FetchOutcome()

        internal class Failure(
            val error: Throwable,
            val retryableByOtherWaiters: Boolean,
        ) : FetchOutcome()
    }

    internal class InFlightFetch(
        val key: TokenRequest,
        val entry: CacheEntry,
        val starterCall: Call,
        val isProactive: Boolean,
        initialWaiters: Int,
        private val cache: BearerTokenCache,
    ) : Runnable {
        private val lock = ReentrantLock()
        private var state: Int = STATE_NEW
        private var activeWaiters: Int = initialWaiters
        private var totalWaiters: Int = initialWaiters
        private var inlineRunnerCall: Call? = null
        private var runnerThread: Thread? = null
        private var deliveredInterrupt: Boolean = false
        private var fetchSender: FetchBoundSender? = null

        @get:JvmSynthetic
        internal val sharedOutcome: CompletableFuture<FetchOutcome> = CompletableFuture()

        override fun run() {
            val sender =
                lock.withLockYielding {
                    if (state != STATE_NEW) {
                        return
                    }
                    state = STATE_RUNNING_DETACHED
                    runnerThread = Thread.currentThread()
                    FetchBoundSender.create(starterCall, boundCall = null).also { fetchSender = it }
                }
            // The executor's thread has no call's context, unlike the caller an inline fetch runs on: the
            // starting call's makes the fetch's logs and spans show the call that needed it (CALL-15).
            starterCall.context.restore().use { executeFetch(sender, runnerCall = null) }
        }

        @JvmSynthetic
        internal fun tryClaimAndRunInline(runnerCall: Call): Boolean {
            val sender =
                lock.withLockYielding {
                    if (state != STATE_NEW) {
                        return false
                    }
                    state = STATE_RUNNING_INLINE
                    inlineRunnerCall = runnerCall
                    runnerThread = Thread.currentThread()
                    FetchBoundSender.create(starterCall, boundCall = runnerCall).also { fetchSender = it }
                }
            executeFetch(sender, runnerCall = runnerCall)
            return true
        }

        @JvmSynthetic
        internal fun waiterCount(): Int = lock.withLockYielding { activeWaiters }

        @JvmSynthetic
        internal fun tryAddWaiter(): Boolean =
            lock.withLockYielding {
                if (state == STATE_CANCELLED || state == STATE_DONE) {
                    false
                } else {
                    activeWaiters += 1
                    totalWaiters += 1
                    true
                }
            }

        /**
         * Counts one waiter out, and cancels the fetch when it was the last (CALL-15), so a fetch
         * that never answers does not keep later calls joining it. A refresh ahead of expiry that no
         * call has joined has no waiter to leave it.
         */
        @JvmSynthetic
        internal fun removeWaiter() {
            var senderToCancel: FetchBoundSender? = null
            var shouldCompleteCancelled = false
            val currentThread = Thread.currentThread()
            lock.withLockYielding {
                if (activeWaiters > 0) {
                    activeWaiters -= 1
                }
                val canCancel = activeWaiters == 0 && state != STATE_DONE && state != STATE_CANCELLED
                if (canCancel) {
                    val wasDetached = state == STATE_RUNNING_DETACHED
                    state = STATE_CANCELLED
                    senderToCancel = fetchSender
                    shouldCompleteCancelled = true
                    if (wasDetached) {
                        val t = runnerThread
                        if (t != null && t !== currentThread && !t.isInterrupted) {
                            t.interrupt()
                            deliveredInterrupt = true
                        }
                    }
                }
            }
            if (shouldCompleteCancelled) {
                cache.clearInFlightIfSame(this)
                senderToCancel?.cancelAll()
                sharedOutcome.complete(
                    FetchOutcome.Failure(
                        error = InterruptedIOException("Token fetch cancelled"),
                        retryableByOtherWaiters = true,
                    ),
                )
            }
        }

        /**
         * Returns what one waiter of this ended fetch fails with: [error] itself when no other call waited
         * on the fetch, else [error] rebuilt for that waiter ([rebuildFailure]). A call's Retry attaches
         * the call's own earlier failures to the exception it surfaces (RETRY-34); on one instance several
         * calls share, those would link the failures of unrelated calls together, without bound while the
         * token endpoint is down. A credential that throws one instance from fetch after fetch still
         * collects them on it, which [TokenCredential] asks implementations not to do.
         */
        @JvmSynthetic
        internal fun failureForWaiter(error: Throwable): Throwable {
            val isShared = lock.withLockYielding { totalWaiters > 1 }
            return if (isShared) rebuildFailure(error) else error
        }

        @JvmSynthetic
        internal fun markDoneLocked(): Boolean =
            lock.withLockYielding {
                if (state == STATE_CANCELLED || state == STATE_DONE) {
                    false
                } else {
                    state = STATE_DONE
                    true
                }
            }

        @JvmSynthetic
        internal fun markSubmissionFailedLocked(): Boolean =
            lock.withLockYielding {
                if (state == STATE_NEW) {
                    state = STATE_DONE
                    true
                } else {
                    false
                }
            }

        @JvmSynthetic
        internal fun failSubmission(error: Throwable) {
            try {
                val now = if (isProactive) readNowForProactiveRefreshPause(starterCall, error) else null
                if (cache.onFetchSubmissionFailure(this, error, now)) {
                    sharedOutcome.complete(FetchOutcome.Failure(error, retryableByOtherWaiters = false))
                }
            } catch (vm: VirtualMachineError) {
                forceFailFetch(error, secondary = vm, retryableByOtherWaiters = false)
                throw vm
            } catch (t: Throwable) {
                forceFailFetch(error, secondary = t, retryableByOtherWaiters = false)
            }
        }

        private fun executeFetch(
            sender: FetchBoundSender,
            runnerCall: Call?,
        ) {
            val credential = cache.credential
            val asyncStage =
                try {
                    callUserCode { credential.getTokenAsync(key, sender) }
                } catch (vm: VirtualMachineError) {
                    releaseRunnerThread()
                    finishWithError(vm, runnerCall)
                    throw vm
                } catch (t: Throwable) {
                    // No region of this fetch covers getTokenAsync, so this reads true only inside an
                    // outer region of the call, whose exit clears the cancel's interrupt anyway. It
                    // keeps the restore off the flag until then, while finishWithError runs other
                    // waiters inline, and both fetch sites on one rule.
                    val cancelDelivered = isInterruptFromCancel(t, runnerCall)
                    val cacheInterrupted = releaseRunnerThread()
                    finishWithError(asCallerInterrupt(t, cacheInterrupted, cancelDelivered), runnerCall)
                    return
                }
            if (asyncStage != null) {
                releaseRunnerThread()
                attachAsyncTokenStage(asyncStage, runnerCall)
                return
            }
            runBlockingFetch(credential, sender, runnerCall)
        }

        private fun attachAsyncTokenStage(
            asyncStage: CompletionStage<BearerToken>,
            runnerCall: Call?,
        ) {
            try {
                asyncStage.whenComplete { token, error ->
                    try {
                        if (error != null) {
                            val unwrapped = Futures.unwrap(error)
                            finishWithError(unwrapped.wireFailure() ?: unwrapped, runnerCall)
                        } else {
                            validateAndFinish(token, runnerCall)
                        }
                    } catch (vm: VirtualMachineError) {
                        forceFailFetch(vm, secondary = null, retryableByOtherWaiters = false)
                        reportFatal(vm)
                    } catch (t: Throwable) {
                        forceFailFetch(t, secondary = null, retryableByOtherWaiters = false)
                    }
                }
            } catch (vm: VirtualMachineError) {
                finishWithError(vm, runnerCall)
                throw vm
            } catch (t: Throwable) {
                finishWithError(t, runnerCall)
            }
        }

        private fun runBlockingFetch(
            credential: TokenCredential,
            sender: FetchBoundSender,
            runnerCall: Call?,
        ) {
            var token: BearerToken? = null
            var failure: Throwable? = null
            var cancelDelivered = false
            var cacheInterrupted = false
            try {
                token =
                    if (runnerCall != null && runnerCall !== Call.NONE) {
                        BlockingRegions.run(runnerCall) {
                            try {
                                invokeGetTokenNullSafe(credential, key, sender)
                            } catch (t: Throwable) {
                                cancelDelivered = isInterruptFromCancel(t, runnerCall)
                                throw t
                            }
                        }
                    } else {
                        invokeGetTokenNullSafe(credential, key, sender)
                    }
            } catch (t: Throwable) {
                failure = t
            } finally {
                cacheInterrupted = releaseRunnerThread()
            }
            if (failure != null) {
                failure = asCallerInterrupt(failure, cacheInterrupted, cancelDelivered)
                finishWithError(failure, runnerCall)
                if (failure is VirtualMachineError) {
                    throw failure
                }
            } else {
                validateAndFinish(token, runnerCall)
            }
        }

        /** Returns `true` when it cleared an interrupt this fetch delivered to stop its runner. */
        private fun releaseRunnerThread(): Boolean {
            var clearInterrupt = false
            lock.withLockYielding {
                runnerThread = null
                clearInterrupt = deliveredInterrupt
            }
            if (clearInterrupt) {
                Thread.interrupted()
            }
            return clearInterrupt
        }

        /**
         * Whether [failure] is an [InterruptedException] for an interrupt [runnerCall]'s cancel
         * delivered, read inside the call's blocking region before leaving it clears that
         * interrupt (ASYNC-4).
         */
        private fun isInterruptFromCancel(
            failure: Throwable,
            runnerCall: Call?,
        ): Boolean =
            failure is InterruptedException &&
                runnerCall != null &&
                BlockingRegions.isInterruptDeliveredByCancel(runnerCall)

        /**
         * A credential that sleeps or waits throws [InterruptedException] with the flag already
         * cleared. Unless this fetch ([cacheInterrupted]) or the runner call's cancel
         * ([cancelDelivered]) delivered that interrupt, it was the caller's: restore the flag and
         * surface it as the interrupted-I/O error XCUT-1 asks for, which [isCallerBoundFailure]
         * then reads as the caller's, so the call ends instead of fetching again with the
         * interrupt lost. A cancel's interrupt stays cleared, so a pooled thread is not left
         * interrupted, while one the thread already had when the cancel came survives (ASYNC-4).
         */
        private fun asCallerInterrupt(
            failure: Throwable,
            cacheInterrupted: Boolean,
            cancelDelivered: Boolean,
        ): Throwable {
            if (failure !is InterruptedException) {
                return failure
            }
            if (!cacheInterrupted && !cancelDelivered) {
                Thread.currentThread().interrupt()
            }
            return InterruptedIOException("Token fetch interrupted").apply { initCause(failure) }
        }

        private fun validateAndFinish(
            token: BearerToken?,
            runnerCall: Call?,
        ) {
            val effectiveCall = runnerCall ?: starterCall
            val cachedToken =
                try {
                    validateToken(token, effectiveCall)
                } catch (vm: VirtualMachineError) {
                    finishWithError(vm, runnerCall)
                    throw vm
                } catch (t: Throwable) {
                    finishWithError(t, runnerCall)
                    return
                }
            if (cache.commitFetchSuccess(this, cachedToken)) {
                try {
                    cache.emitCredentialRefreshed(this, effectiveCall)
                } finally {
                    sharedOutcome.complete(FetchOutcome.Success(cachedToken))
                }
            }
        }

        private fun validateToken(
            token: BearerToken?,
            effectiveCall: Call,
        ): CachedToken {
            val resolved =
                checkNotNull(token) {
                    "TokenCredential returned null for scheme '${cache.scheme}'"
                }
            val now = effectiveCall.clock.now()
            check(!resolved.isExpiredAt(now)) {
                "TokenCredential returned an already-expired token for scheme '${cache.scheme}'"
            }
            val headerValue = bearerHeaderValue(resolved.token)
            // A token no header can carry (a line break, any other control character but a tab, a
            // non-ASCII character) fails the fetch rather than enter the cache: stamping it would
            // throw where an async waiter learns of it, inside this fetch's completion, and leave
            // that waiter's future pending (PIPE-57).
            requireValidHeaderValues(
                HttpHeaderName.AUTHORIZATION.canonicalName,
                listOf(headerValue),
            )
            return CachedToken(resolved, headerValue)
        }

        private fun finishWithError(
            error: Throwable,
            runnerCall: Call?,
        ) {
            val effectiveCall = runnerCall ?: starterCall
            try {
                val retryable = runnerCall != null && isCallerBoundFailure(error, runnerCall)
                val now = if (isProactive && !retryable) readNowForProactiveRefreshPause(effectiveCall, error) else null
                if (cache.onFetchFailure(this, error, retryable, now)) {
                    sharedOutcome.complete(FetchOutcome.Failure(error, retryable))
                }
            } catch (vm: VirtualMachineError) {
                forceFailFetch(error, secondary = vm, retryableByOtherWaiters = false)
                throw vm
            } catch (t: Throwable) {
                forceFailFetch(error, secondary = t, retryableByOtherWaiters = false)
            }
        }

        private fun readNowForProactiveRefreshPause(
            call: Call,
            primaryError: Throwable,
        ): Instant? =
            try {
                call.clock.now()
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (t: Throwable) {
                primaryError.addSuppressed(t)
                null
            }

        private fun forceFailFetch(
            primary: Throwable,
            secondary: Throwable?,
            retryableByOtherWaiters: Boolean,
        ) {
            val outcomeError =
                when {
                    secondary == null -> primary
                    secondary is VirtualMachineError -> secondary
                    else -> {
                        primary.addSuppressed(secondary)
                        primary
                    }
                }
            val won =
                try {
                    cache.forceClearOnError(this)
                } catch (vm: VirtualMachineError) {
                    val toDeliver =
                        if (outcomeError is VirtualMachineError) {
                            outcomeError
                        } else {
                            vm.addSuppressed(outcomeError)
                            vm
                        }
                    if (!sharedOutcome.isDone) {
                        sharedOutcome.complete(FetchOutcome.Failure(toDeliver, retryableByOtherWaiters))
                    }
                    throw vm
                } catch (_: Throwable) {
                    markDoneLocked()
                }
            if (won || !sharedOutcome.isDone) {
                sharedOutcome.complete(FetchOutcome.Failure(outcomeError, retryableByOtherWaiters))
            }
        }

        @Suppress("RedundantNullableReturnType")
        @Throws(IOException::class)
        private fun invokeGetTokenNullSafe(
            credential: TokenCredential,
            request: TokenRequest,
            sender: FetchBoundSender,
        ): BearerToken? = callUserCode { asNullable(credential.getToken(request, sender)) }

        private companion object {
            private const val STATE_NEW = 0
            private const val STATE_RUNNING_DETACHED = 1
            private const val STATE_RUNNING_INLINE = 2
            private const val STATE_DONE = 3
            private const val STATE_CANCELLED = 4
        }
    }

    /**
     * Mutable per-waiter state shared between [BearerWaiterFuture]'s [ClaimableFutureTask] claimable body and
     * its asynchronous completion listeners (CALL-15, SD-57).
     */
    private class WaiterState(
        private val cache: BearerTokenCache,
        private val key: TokenRequest,
        private val request: Request,
        private val waiterCall: Call,
        initialFetch: InFlightFetch,
    ) {
        private val stateLock = ReentrantLock()
        private var mode: Int = MODE_ASYNC
        private var currentFetch: InFlightFetch? = initialFetch
        private var terminalStamped: Request? = null
        private var terminalError: Throwable? = null
        private val futureRef = AtomicReference<BearerWaiterFuture?>(null)

        fun bind(future: BearerWaiterFuture) {
            futureRef.set(future)
            if (waiterCall !== Call.NONE) {
                waiterCall.onAbort {
                    detachOnExternalStop()
                }
            }
            val initial = stateLock.withLockYielding { currentFetch }
            if (initial != null) {
                attachAsyncListener(initial)
            }
        }

        @Throws(IOException::class)
        fun runSyncWaiter(): Request {
            val preResolved = claimSyncModeOrReturnTerminal()
            if (preResolved != null) {
                return preResolved
            }
            return try {
                runSyncLoop()
            } finally {
                val leftover =
                    stateLock.withLockYielding {
                        mode = MODE_STOPPED
                        currentFetch.also { currentFetch = null }
                    }
                leftover?.removeWaiter()
            }
        }

        @Throws(IOException::class)
        private fun claimSyncModeOrReturnTerminal(): Request? {
            var alreadyStamped: Request? = null
            var alreadyError: Throwable? = null
            var canClaim = false
            stateLock.withLockYielding {
                when (mode) {
                    MODE_ASYNC -> {
                        mode = MODE_SYNC_CLAIMED
                        canClaim = true
                    }
                    MODE_STOPPED -> {
                        alreadyStamped = terminalStamped
                        alreadyError = terminalError
                    }
                }
            }
            if (canClaim) {
                return null
            }
            val stamped = alreadyStamped
            if (stamped != null) {
                return stamped
            }
            throw alreadyError ?: InterruptedIOException("Token wait cancelled")
        }

        @Throws(IOException::class)
        private fun runSyncLoop(): Request {
            while (true) {
                TransportFailures.checkBeforeSend(waiterCall)
                val fetch = nextSyncFetch()
                val cachedToken = fetch.cachedToken
                if (cachedToken != null) {
                    return stampBearer(request, cachedToken.headerValue)
                }
                val active = checkNotNull(fetch.fetch)
                val claimedInline = active.tryClaimAndRunInline(waiterCall)
                when (val outcome = awaitOutcome(active)) {
                    is FetchOutcome.Success -> return stampBearer(request, outcome.cachedToken.headerValue)
                    is FetchOutcome.Failure -> {
                        if (shouldRetrySyncWaiter(waiterCall, claimedInline, outcome)) {
                            continue
                        }
                        throw active.failureForWaiter(outcome.error)
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun nextSyncFetch(): TokenLookupResult {
            val existing =
                stateLock.withLockYielding {
                    checkSyncClaimedLocked()
                    currentFetch
                }
            if (existing != null) {
                return TokenLookupResult(cachedToken = null, fetch = existing)
            }
            val acquired = cache.acquireOrJoinFetch(key, waiterCall, waiterCall.clock.now())
            val next = acquired.fetch
            if (next == null) {
                stateLock.withLockYielding { checkSyncClaimedLocked() }
                return acquired
            }
            val installed =
                stateLock.withLockYielding {
                    if (mode == MODE_SYNC_CLAIMED) {
                        currentFetch = next
                        true
                    } else {
                        false
                    }
                }
            if (!installed) {
                next.removeWaiter()
                throw InterruptedIOException("Token wait cancelled")
            }
            return acquired
        }

        @Throws(IOException::class)
        private fun checkSyncClaimedLocked() {
            if (mode != MODE_SYNC_CLAIMED) {
                throw InterruptedIOException("Token wait cancelled")
            }
        }

        @Throws(IOException::class)
        private fun awaitOutcome(fetch: InFlightFetch): FetchOutcome =
            try {
                waiterCall.await(fetch.sharedOutcome)
            } finally {
                detachFetchIfSame(fetch)
            }

        fun detachOnExternalStop() {
            var prevMode = MODE_STOPPED
            var toDetach: InFlightFetch? = null
            stateLock.withLockYielding {
                prevMode = mode
                mode = MODE_STOPPED
                toDetach = currentFetch
                currentFetch = null
            }
            try {
                toDetach?.removeWaiter()
            } finally {
                if (prevMode == MODE_ASYNC) {
                    futureRef.get()?.cancelAsyncOnly()
                }
            }
        }

        private fun attachAsyncListener(fetch: InFlightFetch) {
            try {
                fetch.sharedOutcome.whenComplete { outcome, error ->
                    try {
                        if (error != null || outcome == null) {
                            failAsync(error ?: IllegalStateException("Token fetch ended without outcome"))
                        } else {
                            handleAsyncOutcome(fetch, outcome)
                        }
                    } catch (vm: VirtualMachineError) {
                        // A failing clock, stamping, or retry submission leaves no fetch for this
                        // waiter to follow; fail here rather than stay pending (PIPE-57).
                        // CompletableFuture swallows any rethrow from whenComplete, so report the
                        // fatal error to the thread's uncaught-exception handler (#602).
                        failAsync(vm)
                        reportFatal(vm)
                    } catch (t: Throwable) {
                        failAsync(t)
                    }
                }
            } catch (vm: VirtualMachineError) {
                failAsync(vm)
                throw vm
            } catch (t: Throwable) {
                failAsync(t)
            }
        }

        private fun handleAsyncOutcome(
            fetch: InFlightFetch,
            outcome: FetchOutcome,
        ) {
            if (!isExpectingAsync(fetch)) {
                return
            }
            when (outcome) {
                is FetchOutcome.Success -> finishAsyncSuccess(fetch, outcome)
                is FetchOutcome.Failure -> finishAsyncFailure(fetch, outcome)
            }
        }

        private fun isExpectingAsync(fetch: InFlightFetch): Boolean =
            stateLock.withLockYielding { mode == MODE_ASYNC && currentFetch === fetch }

        private fun finishAsyncSuccess(
            fetch: InFlightFetch,
            outcome: FetchOutcome.Success,
        ) {
            val stamped = stampBearer(request, outcome.cachedToken.headerValue)
            val detached =
                stateLock.withLockYielding {
                    if (mode != MODE_ASYNC || currentFetch !== fetch) {
                        false
                    } else {
                        currentFetch = null
                        terminalStamped = stamped
                        mode = MODE_STOPPED
                        true
                    }
                }
            if (detached) {
                try {
                    fetch.removeWaiter()
                } finally {
                    futureRef.get()?.completeFromAsync(stamped)
                }
            }
        }

        private fun finishAsyncFailure(
            fetch: InFlightFetch,
            outcome: FetchOutcome.Failure,
        ) {
            val retry = outcome.retryableByOtherWaiters && canAsyncWaiterRetry(waiterCall)
            val resolvedError =
                if (retry) {
                    null
                } else {
                    val own =
                        if (outcome.retryableByOtherWaiters) {
                            checkCallerTermination(waiterCall, isBlocking = false)
                        } else {
                            null
                        }
                    own ?: fetch.failureForWaiter(outcome.error)
                }
            val detached =
                stateLock.withLockYielding {
                    if (mode != MODE_ASYNC || currentFetch !== fetch) {
                        false
                    } else {
                        currentFetch = null
                        if (resolvedError != null) {
                            terminalError = resolvedError
                            mode = MODE_STOPPED
                        }
                        true
                    }
                }
            if (detached) {
                try {
                    fetch.removeWaiter()
                } finally {
                    if (resolvedError != null) {
                        futureRef.get()?.failFromAsync(resolvedError)
                    }
                }
                if (resolvedError == null) {
                    retryAsyncWaiter()
                }
            }
        }

        private fun retryAsyncWaiter() {
            if (stateLock.withLockYielding { mode != MODE_ASYNC }) {
                return
            }
            val acquired = cache.acquireOrJoinFetch(key, waiterCall, waiterCall.clock.now())
            val cachedToken = acquired.cachedToken
            if (cachedToken != null) {
                completeAsync(stampBearer(request, cachedToken.headerValue))
                return
            }
            val next = checkNotNull(acquired.fetch)
            val installed =
                stateLock.withLockYielding {
                    if (mode == MODE_ASYNC) {
                        currentFetch = next
                        true
                    } else {
                        false
                    }
                }
            if (!installed) {
                next.removeWaiter()
                return
            }
            attachAsyncListener(next)
        }

        private fun completeAsync(stamped: Request) {
            var won = false
            var leftover: InFlightFetch? = null
            stateLock.withLockYielding {
                if (mode == MODE_ASYNC) {
                    terminalStamped = stamped
                    mode = MODE_STOPPED
                    leftover = currentFetch
                    currentFetch = null
                    won = true
                }
            }
            try {
                leftover?.removeWaiter()
            } finally {
                if (won) {
                    futureRef.get()?.completeFromAsync(stamped)
                }
            }
        }

        private fun failAsync(error: Throwable) {
            var won = false
            var leftover: InFlightFetch? = null
            stateLock.withLockYielding {
                if (mode == MODE_ASYNC) {
                    terminalError = error
                    mode = MODE_STOPPED
                    leftover = currentFetch
                    currentFetch = null
                    won = true
                }
            }
            try {
                leftover?.removeWaiter()
            } finally {
                if (won) {
                    futureRef.get()?.failFromAsync(error)
                }
            }
        }

        private fun detachFetchIfSame(fetch: InFlightFetch) {
            val detached =
                stateLock.withLockYielding {
                    if (currentFetch === fetch) {
                        currentFetch = null
                        true
                    } else {
                        false
                    }
                }
            if (detached) {
                fetch.removeWaiter()
            }
        }

        private companion object {
            private const val MODE_ASYNC = 0
            private const val MODE_SYNC_CLAIMED = 1
            private const val MODE_STOPPED = 2
        }
    }

    /**
     * Per-waiter dependent handle (CALL-15, SD-57). Extends [ClaimableFutureTask] with `claimable = true` so
     * blocking callers (`Suspensions.awaitStage`, `Call.await`, `get`, `join`) claim an unstarted
     * fetch inline bound to the waiter's call, while non-blocking async callers suspend without
     * holding a thread.
     */
    private class BearerWaiterFuture(
        private val state: WaiterState,
    ) : ClaimableFutureTask<Request>(
            task = Callable { state.runSyncWaiter() },
            claimable = true,
        ) {
        init {
            state.bind(this)
        }

        fun completeFromAsync(value: Request) {
            completeInternal(value)
        }

        fun failFromAsync(error: Throwable) {
            completeExceptionallyInternal(error)
        }

        fun cancelAsyncOnly() {
            super.cancel(false)
        }

        override fun onExternalCompletion() {
            super.onExternalCompletion()
            state.detachOnExternalStop()
        }
    }

    internal companion object {
        internal const val MAX_CACHE_ENTRIES: Int = 64
        private const val PROACTIVE_REFRESH_PAUSE_DIVISOR: Long = 10L
        private const val NANOS_PER_SECOND: Int = 1_000_000_000

        @JvmSynthetic
        internal fun bearerHeaderValue(token: String): String = "Bearer $token"

        @JvmSynthetic
        internal fun stampBearer(
            request: Request,
            headerValue: String,
        ): Request =
            request.newBuilder().setHeader(
                HttpHeaderName.AUTHORIZATION,
                headerValue,
            ).build()

        @JvmSynthetic
        internal fun wouldOverflowInstantMax(
            instant: Instant,
            duration: Duration,
        ): Boolean {
            val maxStartSecond = Instant.MAX.epochSecond - duration.seconds
            return when {
                instant.epochSecond > maxStartSecond -> true
                instant.epochSecond < maxStartSecond -> false
                else -> instant.nano + duration.nano >= NANOS_PER_SECOND
            }
        }

        @JvmSynthetic
        internal fun saturatingPlus(
            instant: Instant,
            duration: Duration,
        ): Instant {
            if (duration.isZero) {
                return instant
            }
            return if (wouldOverflowInstantMax(instant, duration)) {
                Instant.MAX
            } else {
                instant.plus(duration)
            }
        }

        @JvmSynthetic
        internal fun isCallerBoundFailure(
            error: Throwable,
            runnerCall: Call,
        ): Boolean =
            when {
                runnerCall === Call.NONE -> isCancellationIo(error) && Thread.currentThread().isInterrupted
                // The end of the call cancelled the fetch's requests, also when only its attempt ran out of time.
                runnerCall.isSelfOrAncestorAborted() || runnerCall.isDone() -> true
                error is DeadlineExceededException ->
                    runnerCall.isCallDeadlineFlagSet() || runnerCall.isCallDeadlineExceededNow()
                isCancellationIo(error) ->
                    runnerCall.isCancelled || (!runnerCall.isAsync && Thread.currentThread().isInterrupted)
                error is NetworkException ->
                    runnerCall.isAttemptDeadlineExceededNow()
                else -> false
            }

        @JvmSynthetic
        internal fun canAsyncWaiterRetry(call: Call): Boolean {
            if (call === Call.NONE) {
                return true
            }
            return !call.isSelfOrAncestorAborted() &&
                !call.isCallDeadlineExceededNow() &&
                !call.isAttemptDeadlineExceededNow()
        }

        @JvmSynthetic
        internal fun canSyncWaiterRetry(call: Call): Boolean =
            (call.isAsync || !Thread.currentThread().isInterrupted) && canAsyncWaiterRetry(call)

        @Throws(IOException::class)
        @JvmSynthetic
        internal fun shouldRetrySyncWaiter(
            call: Call,
            claimedInline: Boolean,
            outcome: FetchOutcome.Failure,
        ): Boolean {
            if (!claimedInline && outcome.retryableByOtherWaiters) {
                if (canSyncWaiterRetry(call)) {
                    return true
                }
                checkCallerTermination(call, isBlocking = true)?.let { throw it }
            }
            return false
        }

        /**
         * Returns the abort, deadline or interrupt that keeps [call] from fetching again once the call that
         * ran its fetch was stopped, or `null` if nothing does. [call] fails with it, as the other call's end
         * is not its own (CALL-5).
         */
        @JvmSynthetic
        internal fun checkCallerTermination(
            call: Call,
            isBlocking: Boolean,
        ): IOException? {
            if (call.isSelfOrAncestorAborted()) {
                return call.selfOrAncestorAbortException()
            }
            return try {
                if (isBlocking) call.checkFlagsAndDeadlines() else call.checkFlagsAndDeadlinesAsync()
                null
            } catch (own: IOException) {
                own
            }
        }
    }
}

private object BearerCacheLogger {
    private val logger: ClientLogger = ClientLogger(HttpBearerAuthenticator::class.java)

    fun logProactiveRefreshFailure(
        scheme: String,
        error: Throwable,
    ) {
        logger.atWarn()
            .event("http.auth.ahead_refresh_failed")
            .field("auth.scheme", scheme)
            .cause(error)
            .log("Ahead-of-expiry bearer token refresh failed; continuing with still-valid cached token")
    }
}

/**
 * How [rebuildFailure] makes another exception of each type it knows, from the message: the network
 * failures of the SDK and the JDK that hold nothing but what the constructor and [rebuildFailure] copy.
 */
private val failureConstructors: Map<Class<out Throwable>, (String?) -> Throwable> =
    mapOf(
        IOException::class.java to { message -> IOException(message) },
        EOFException::class.java to { message -> EOFException(message) },
        InterruptedIOException::class.java to { message -> InterruptedIOException(message) },
        SocketTimeoutException::class.java to { message -> SocketTimeoutException(message) },
        SocketException::class.java to { message -> SocketException(message) },
        ConnectException::class.java to { message -> ConnectException(message) },
        NoRouteToHostException::class.java to { message -> NoRouteToHostException(message) },
        UnknownHostException::class.java to { message -> UnknownHostException(message) },
        SSLException::class.java to { message -> SSLException(message) },
        SSLHandshakeException::class.java to { message -> SSLHandshakeException(message) },
        SSLPeerUnverifiedException::class.java to { message -> SSLPeerUnverifiedException(message) },
    )

/**
 * Returns an exception of [failure]'s own type and message with [failure] as its cause, or [failure]
 * itself when its type is not listed here, such as an `HttpException`: rebuilding one could lose what it
 * carries, so the calls then share it and the earlier failures each attaches to it.
 */
private fun rebuildFailure(failure: Throwable): Throwable {
    val rebuilt =
        when (failure.javaClass) {
            NetworkException::class.java -> {
                val net = failure as NetworkException
                return NetworkException(
                    message = net.message,
                    cause = net,
                    isRetryable = net.isRetryable,
                    mayHaveReachedServer = net.mayHaveReachedServer,
                )
            }
            DeadlineExceededException::class.java ->
                return DeadlineExceededException(failure.message ?: CALL_DEADLINE_EXCEEDED, failure)
            else -> failureConstructors[failure.javaClass]?.invoke(failure.message) ?: return failure
        }
    if (rebuilt is InterruptedIOException && failure is InterruptedIOException) {
        rebuilt.bytesTransferred = failure.bytesTransferred
    }
    return rebuilt.initCause(failure)
}
