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
import java.util.Collections
import java.util.concurrent.CompletionStage

/**
 * Pluggable authentication scheme handler registered with the
 * [org.dexpace.sdk.core.http.pipeline.plugins.Auth] plugin (SD-56, AUTH-1, AUTH-39).
 *
 * Each authenticator identifies itself by its OpenAPI/API-description [scheme] name, declares the
 * secret header names ([secretHeaders]) and query parameter names ([secretQueryParameters]) it
 * writes so the pipeline secret check and redactors protect them, and applies credentials to
 * outgoing requests via [authenticate] (or optionally non-blocking [authenticateAsync]).
 *
 * ## Non-blocking authentication
 * Override [authenticateAsync] ONLY when the implementation never blocks the calling thread on
 * that path (delivering any failure through the returned [CompletionStage]). The Auth slot invokes
 * [authenticateAsync] first and awaits any non-null stage without holding a thread; when
 * [authenticateAsync] returns `null` (the default), the slot runs [authenticate] inside a blocking
 * region of the [Call].
 *
 * ## Challenge handling
 * Override [onChallenge] (or optionally non-blocking [onChallengeAsync]) to react to a
 * `401 Unauthorized` response carrying a `WWW-Authenticate` header on a trusted request (for
 * example, to evict a rejected bearer token and re-stamp with a fresh one). The Auth slot invokes
 * [onChallengeAsync] first and awaits any non-null stage without holding a thread; when
 * [onChallengeAsync] returns `null` (the default), the slot runs [onChallenge] inside a blocking
 * region of the [Call]. Returning `null` (or completing [onChallengeAsync] with `null`) leaves the
 * `401` unchanged for the caller.
 *
 * ## Redaction and thread-safety
 * Implementations MUST be safe for concurrent calls across requests (XCUT-11). [toString] MUST
 * name the scheme and placement without ever printing a key, password, or token (AUTH-41).
 */
public interface Authenticator {
    /** Security scheme name matched against [SecurityRequirement] alternatives (AUTH-1). */
    public val scheme: String

    /**
     * Header names this authenticator writes as secrets so the pipeline secret check strips them
     * cross-origin and logs/events redact them (TRUST-2, AUTH-39). Defaults to `Authorization`.
     */
    public val secretHeaders: Set<HttpHeaderName>
        get() = defaultSecretHeaders

    /**
     * Query-parameter names this authenticator writes as secrets so the pipeline secret check
     * strips them cross-origin and logs/events redact them (TRUST-2, AUTH-39). Defaults to empty.
     */
    public val secretQueryParameters: Set<String>
        get() = emptySet()

    /**
     * Returns [request] with this scheme's credentials applied for [call] and the required
     * [scopes] (AUTH-39). May block when invoked outside [authenticateAsync].
     *
     * @throws IOException if fetching or computing credentials fails with an I/O, cancellation, or
     *   deadline error.
     */
    @Throws(IOException::class)
    public fun authenticate(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): Request

    /**
     * Optional non-blocking credential application path (AUTH-39).
     *
     * Return a non-null [CompletionStage] ONLY when this path never blocks the calling thread; any
     * failure must be delivered through the returned stage. Returning `null` (the default) directs
     * the Auth slot to invoke [authenticate] inside a blocking region instead.
     *
     * A request sent here with [Call.detachedSideSender]'s `sendAsync` runs on the pipeline's executor, which
     * calls waiting for it may already fill: pass `sendAsync` an executor of your own.
     */
    public fun authenticateAsync(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): CompletionStage<Request>? = null

    /**
     * Optional `401 Unauthorized` challenge handler invoked when a trusted request receives a `401`
     * carrying at least one `WWW-Authenticate` header (AUTH-30, AUTH-39).
     *
     * Return a replacement [Request] to trigger a single replay (gated on trusted origin, HTTPS,
     * and body replayability), or `null` (the default) to decline and return the `401` unchanged.
     * The authenticators registered after this one run again on the replacement, so a signature
     * covers the credential sent.
     *
     * @param rejected the request as this authenticator left it for the attempt that produced [response].
     * @param response the open `401` response; do not close it (the Auth slot owns closing it).
     * @param call the active pipeline call.
     * @param scopes the scopes from the selected [SecurityRequirement] alternative.
     * @throws IOException if refreshing credentials for the challenge fails.
     */
    @Throws(IOException::class)
    public fun onChallenge(
        rejected: Request,
        response: Response,
        call: Call,
        scopes: List<String>,
    ): Request? = null

    /**
     * Optional non-blocking `401 Unauthorized` challenge handler (AUTH-30, AUTH-39).
     *
     * Return a non-null [CompletionStage] ONLY when this path never blocks the calling thread; any
     * failure must be delivered through the returned stage, and completing the stage with `null`
     * declines the challenge (identical to returning `null` from [onChallenge]). Returning `null`
     * (the default) directs the Auth slot to invoke [onChallenge] inside a blocking region instead.
     *
     * @param rejected the request as this authenticator left it for the attempt that produced [response].
     * @param response the open `401` response; do not close it (the Auth slot owns closing it).
     * @param call the active pipeline call.
     * @param scopes the scopes from the selected [SecurityRequirement] alternative.
     */
    public fun onChallengeAsync(
        rejected: Request,
        response: Response,
        call: Call,
        scopes: List<String>,
    ): CompletionStage<Request?>? = null
}

private val defaultSecretHeaders: Set<HttpHeaderName> =
    Collections.singleton(HttpHeaderName.AUTHORIZATION)
