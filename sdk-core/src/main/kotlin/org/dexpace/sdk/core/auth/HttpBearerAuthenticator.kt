/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * Bearer-token [Authenticator] backed by a lock-free-read, bounded single-flight token cache over
 * a [TokenCredential] (SD-57, AUTH-8, AUTH-11, AUTH-34..37, AUTH-41..45, CALL-15, XCUT-12,
 * XCUT-14).
 *
 * ## Token endpoint trust
 * Each fetch hands [TokenCredential] a fetch-bound [org.dexpace.sdk.core.client.Sender] running
 * over the starting call's side pipeline under that call's trusted-origin set (TRUST-8, AUTH-42).
 * If the token endpoint is outside the call's trusted origin set and sends header, query, or
 * userinfo credentials (for example `Authorization: Basic` client credentials), configure
 * `addTrustedOrigin("<token-endpoint-origin>")` on
 * [org.dexpace.sdk.core.http.pipeline.HttpPipeline.Builder] to allow it.
 *
 * ## Caching, expiry, and single-flight
 * - Cache entries are keyed by [TokenRequest] (scope list value equality) and bounded to 64 keys
 *   with approximate least-recently-used eviction.
 * - Hot-path reads of valid tokens take no lock and return a completed stage from
 *   [authenticateAsync].
 * - Three-zone expiry policy (evaluated against the call's pipeline clock): fresh tokens are
 *   stamped directly; tokens within [refreshAhead] of expiry are stamped while one proactive
 *   refresh runs (paused for `refreshAhead / 10` after a failure); expired or missing tokens join
 *   or start a single-flight fetch whose waiters each await their own handle under their own
 *   deadline.
 * - On a `401` whose `WWW-Authenticate` values advertise a `Bearer` challenge, [onChallenge] and
 *   [onChallengeAsync] evict only the exact rejected token and re-stamp with a freshly fetched
 *   token.
 *
 * ## Thread-safety and redaction
 * Safe to share concurrently across calls and derived pipelines. [toString] names [scheme] and the
 * `Authorization` header placement and never prints a token or credential.
 *
 * @property scheme security scheme name matched against [SecurityRequirement] alternatives.
 * @param credential token source invoked on cache miss, refresh, or Bearer challenge eviction.
 * @param refreshAhead proactive refresh window before expiry (default 30 seconds; non-negative).
 * @throws IllegalArgumentException if [scheme] is blank or [refreshAhead] is negative.
 */
public class HttpBearerAuthenticator
    @JvmOverloads
    constructor(
        override val scheme: String,
        credential: TokenCredential,
        refreshAhead: Duration = Duration.ofSeconds(DEFAULT_REFRESH_AHEAD_SECONDS),
    ) : Authenticator {
        private val cache: BearerTokenCache

        init {
            require(scheme.isNotBlank()) { "scheme must not be blank" }
            require(!refreshAhead.isNegative) { "refreshAhead must not be negative" }
            cache = BearerTokenCache(scheme, credential, refreshAhead)
        }

        @Throws(IOException::class)
        override fun authenticate(
            request: Request,
            call: Call,
            scopes: List<String>,
        ): Request = cache.authenticateBlocking(request, call, scopes)

        /**
         * Returns a [CompletionStage] that stamps [request] with a Bearer token for [scopes]
         * without blocking the calling thread (AUTH-37, AUTH-45).
         *
         * - When a fresh token is cached (or a still-valid token is within [refreshAhead] and
         *   [call] has an executor), returns an already-completed stage.
         * - When a fetch or inline ahead-of-expiry refresh is needed and [call] has no executor
         *   (including [Call.NONE]), returns a claimable pending stage (`ClaimableFutureTask`) that runs the
         *   fetch inline only when a caller blocks on it (`toCompletableFuture().get()`, `join()`,
         *   [Call.await], or the synchronous pipeline driver); passive composition alone (such as
         *   `thenApply`) will not start a fetch without a configured executor.
         */
        override fun authenticateAsync(
            request: Request,
            call: Call,
            scopes: List<String>,
        ): CompletionStage<Request> = cache.authenticateAsync(request, call, scopes)

        @Throws(IOException::class)
        override fun onChallenge(
            rejected: Request,
            response: Response,
            call: Call,
            scopes: List<String>,
        ): Request? {
            val rejectedHeader = rejected.headers.get(HttpHeaderName.AUTHORIZATION) ?: return null
            if (!offersBearerChallenge(response)) {
                return null
            }
            cache.evictIfMatches(scopes, rejectedHeader)
            return cache.authenticateBlocking(rejected, call, scopes)
        }

        /**
         * Non-blocking `401` challenge handler (AUTH-36, AUTH-39, AUTH-45).
         *
         * Returns an already-completed `null` stage immediately when [rejected] carried no
         * `Authorization` header or [response] carries no `Bearer` challenge. Otherwise evicts
         * only the exact rejected token and delegates to [authenticateAsync], following the same
         * detached-executor and missing-executor / [Call.NONE] claimable-stage semantics.
         */
        override fun onChallengeAsync(
            rejected: Request,
            response: Response,
            call: Call,
            scopes: List<String>,
        ): CompletionStage<Request?> {
            val rejectedHeader = rejected.headers.get(HttpHeaderName.AUTHORIZATION)
            if (rejectedHeader == null || !offersBearerChallenge(response)) {
                return CompletableFuture.completedFuture(null)
            }
            cache.evictIfMatches(scopes, rejectedHeader)
            @Suppress("UNCHECKED_CAST")
            return cache.authenticateAsync(rejected, call, scopes) as CompletionStage<Request?>
        }

        override fun toString(): String = "HttpBearerAuthenticator(scheme=$scheme, header=Authorization)"

        // Deliberate white-box test seams for deterministic cache-cap (XCUT-14), single-flight
        // waiter synchronization (CALL-15), and ahead-of-expiry refresh state (AUTH-44) tests
        // without reflection or timing sleeps; hidden from Java callers via @JvmSynthetic.
        @JvmSynthetic
        internal fun cacheSize(): Int = cache.size()

        @JvmSynthetic
        internal fun activeWaiterCount(scopes: List<String>): Int = cache.activeWaiterCount(scopes)

        @JvmSynthetic
        internal fun hasInFlight(scopes: List<String>): Boolean = cache.hasInFlight(scopes)

        private fun offersBearerChallenge(response: Response): Boolean =
            response.headers.values(HttpHeaderName.WWW_AUTHENTICATE).any { value ->
                AuthChallengeParser.parse(value).any { it.scheme == BEARER_CHALLENGE_SCHEME }
            }

        private companion object {
            private const val DEFAULT_REFRESH_AHEAD_SECONDS = 30L
            private const val BEARER_CHALLENGE_SCHEME = "bearer"
        }
    }
