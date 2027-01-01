/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.Origin
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger

/**
 * RFC 7616 HTTP Digest [Authenticator] (AUTH-15..22, AUTH-41, AUTH-45, AUTH-47).
 *
 * Supports `SHA-256`, `SHA-256-sess`, `MD5`, and `MD5-sess` (always preferring the strongest
 * usable algorithm offered, with ties broken by header order) with `qop=auth` or legacy
 * RFC 2069 no-`qop` challenges. Challenges offering only `qop=auth-int`, unsupported algorithms
 * (such as `SHA-512-256`), `-sess` algorithms without `qop`, credentials that ISO-8859-1 cannot
 * encode without `charset=UTF-8`, or invalid/oversized challenge fields are declined and never
 * stored as a session.
 *
 * ## Session lifecycle and up-front stamping
 * The first request to an origin goes out unauthenticated and receives a `401` challenge; once a
 * usable challenge is accepted, subsequent requests to that origin send credentials up front with
 * an incrementing per-nonce request counter (`nc`) and a session-scoped 128-bit client nonce
 * (`cnonce`), so one-shot request bodies work from the second call onward while the server still
 * accepts the nonce.
 *
 * ## Documented limits and registration order
 * - **HTTPS only:** the [org.dexpace.sdk.core.http.pipeline.plugins.Auth] slot enforces HTTPS for
 *   trusted authenticated calls (`AUTH-28`), so plain-HTTP devices are not supported.
 * - **One-time nonces (`nextnonce`):** `Authentication-Info: nextnonce=…` is not read, because an
 *   [Authenticator] only observes `401` responses. Against a server issuing one-time nonces, every
 *   call costs one `401` round trip and cannot carry a one-shot request body.
 * - **Multi-node servers and public paths:** a cluster that routes every request (including the
 *   immediate replay) to nodes that do not share nonces defeats Digest itself; enable sticky
 *   sessions on such deployments. A public path on the same origin that ignores the `Authorization`
 *   header and responds `2xx`/`3xx` up front counts as realm acceptance, so a wrong password then
 *   costs one extra replay per call.
 * - **Strict rising `nc` servers:** concurrent requests on one nonce each receive a unique `nc`
 *   value, but may arrive out of order on the wire; limit concurrency toward servers that require
 *   strictly monotonic arrival order.
 * - **Registration order:** register this authenticator *after* any authenticator that modifies the
 *   request URL (such as a query-placed [ApiKeyAuthenticator]), because the Digest `uri` parameter
 *   signs the canonicalized request-target.
 *
 * ## Thread-safety and redaction
 * Safe for concurrent calls across threads and derived pipelines. [toString] names [scheme] and
 * the `Authorization` header placement and never prints [username], [password], or nonces.
 *
 * @property scheme security scheme name matched against [SecurityRequirement] alternatives.
 * @param username Digest username; must not be empty.
 * @param password Digest password; may be empty.
 * @throws IllegalArgumentException if [scheme] is blank or [username] is empty.
 */
public class HttpDigestAuthenticator private constructor(
    override val scheme: String,
    private val username: String,
    private val password: String,
    private val logger: ClientLogger,
) : Authenticator, CredentialOutcome {
    private val sessions: DigestSessions = DigestSessions()

    /**
     * Creates an [HttpDigestAuthenticator] for [scheme] with [username] and [password].
     *
     * @throws IllegalArgumentException if [scheme] is blank or [username] is empty.
     */
    public constructor(
        scheme: String,
        username: String,
        password: String,
    ) : this(scheme, username, password, DEFAULT_LOGGER)

    init {
        require(scheme.isNotBlank()) { "scheme must not be blank" }
        require(username.isNotEmpty()) { "username must not be empty" }
    }

    override fun authenticate(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): Request {
        val origin = Origin.of(request.url) ?: return request
        val session = sessions.current(origin) ?: return request
        return stamp(request, session)
    }

    @Suppress("ReturnCount")
    override fun onChallenge(
        rejected: Request,
        response: Response,
        call: Call,
        scopes: List<String>,
    ): Request? {
        val origin = Origin.of(rejected.url) ?: return null
        val digestChallenges = response.challenges().filter { it.scheme == DIGEST_SCHEME }
        if (digestChallenges.isEmpty()) {
            return null
        }

        var best: DigestChallenge? = null
        var bestIsStale = false
        var firstUnusableReason: String? = null
        for (raw in digestChallenges) {
            when (val result = DigestChallenge.parse(raw, username, password)) {
                is DigestChallenge.ParseResult.Usable -> {
                    val candidate = result.challenge
                    if (best == null || candidate.algorithm.ordinal < best.algorithm.ordinal) {
                        best = candidate
                        bestIsStale = result.isStale
                    }
                }
                is DigestChallenge.ParseResult.Unusable -> {
                    if (firstUnusableReason == null) {
                        firstUnusableReason = result.reason
                    }
                }
            }
        }

        if (best == null) {
            val reason = firstUnusableReason ?: "unusable"
            logFailure(
                origin = origin,
                dedupKey = "unusable:$reason",
                event = EVENT_CHALLENGE_UNUSABLE,
                message = "No usable Digest challenge received; leaving 401 to caller",
                reason = reason,
            )
            return null
        }

        val session = sessions.accept(origin, best, username, password)
        val rejectedRealm = digestRealmOf(rejected)
        if (rejectedRealm == best.realm && !bestIsStale && !sessions.isRealmAccepted(origin, best.realm)) {
            logFailure(
                origin = origin,
                dedupKey = "rejected:${best.realm}",
                event = EVENT_CREDENTIALS_REJECTED,
                message = "Digest credentials were rejected by origin; leaving 401 to caller",
                reason = null,
            )
            return null
        }
        return stamp(rejected, session)
    }

    @JvmSynthetic
    override fun onOutcome(
        sent: Request,
        response: Response,
        isReplay: Boolean,
    ) {
        val realm = digestRealmOf(sent) ?: return
        val origin = Origin.of(sent.url) ?: return
        val status = response.status.code
        if (isReplay) {
            if (status == Status.UNAUTHORIZED.code) {
                sessions.unmarkRealmAccepted(origin, realm)
            } else {
                sessions.markRealmAccepted(origin, realm)
            }
        } else if (status in ACCEPTED_UPFRONT_MIN..ACCEPTED_UPFRONT_MAX) {
            sessions.markRealmAccepted(origin, realm)
        }
    }

    override fun toString(): String = "HttpDigestAuthenticator(scheme=$scheme, header=Authorization)"

    private fun stamp(
        request: Request,
        session: DigestSession,
    ): Request {
        val (canonicalUrl, digestUri) = canonicalizeForDigest(request.url)
        val headerValue = session.buildAuthorizationHeader(request.method, digestUri)
        return request.newBuilder()
            .rewrittenUrl(canonicalUrl)
            .setHeader(HttpHeaderName.AUTHORIZATION, headerValue)
            .build()
    }

    private fun digestRealmOf(request: Request): String? {
        val header = request.headers.get(HttpHeaderName.AUTHORIZATION) ?: return null
        val parsed = AuthChallengeParser.parse(header).firstOrNull() ?: return null
        return if (parsed.scheme == DIGEST_SCHEME) parsed.parameters["realm"] else null
    }

    private fun logFailure(
        origin: Origin,
        dedupKey: String,
        event: String,
        message: String,
        reason: String?,
    ) {
        val builder = if (sessions.shouldWarn(origin, dedupKey)) logger.atWarn() else logger.atDebug()
        builder.event(event).field("origin", origin.toOriginString())
        if (reason != null) {
            builder.field("reason", reason)
        }
        builder.log(message)
    }

    @JvmSynthetic
    internal fun withLoggerForTesting(testLogger: ClientLogger): HttpDigestAuthenticator =
        HttpDigestAuthenticator(scheme, username, password, testLogger)

    private companion object {
        private val DEFAULT_LOGGER = ClientLogger(HttpDigestAuthenticator::class.java)
        private const val DIGEST_SCHEME = "digest"
        private const val EVENT_CHALLENGE_UNUSABLE = "http.auth.digest_challenge_unusable"
        private const val EVENT_CREDENTIALS_REJECTED = "http.auth.digest_credentials_rejected"
        private const val ACCEPTED_UPFRONT_MIN = 200
        private const val ACCEPTED_UPFRONT_MAX = 399
    }
}
