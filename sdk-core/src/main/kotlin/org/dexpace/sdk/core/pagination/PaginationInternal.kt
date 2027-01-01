/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Origin
import org.dexpace.sdk.core.http.pipeline.OutboundSecretFilter
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlSyntax
import java.net.MalformedURLException
import java.util.Spliterator
import java.util.Spliterators
import java.util.stream.Stream
import java.util.stream.StreamSupport

/*
 * Shared internal helpers for the `pagination` package, factored out so Paginator, AsyncPaginator,
 * PageWalk, and the built-in strategies enforce identical validation, trust-anchor, and cross-origin
 * sanitization rules.
 */

/**
 * Rejects a non-positive [maxPages] eagerly in each paginator constructor so invalid limits fail
 * when the paginator is built rather than lazily on first walk.
 */
@JvmSynthetic
internal fun requirePositiveMaxPages(maxPages: Long) {
    require(maxPages > 0L) { "maxPages must be positive, was $maxPages" }
}

/**
 * Rejects a pagination request carrying a one-shot body eagerly so a second page never fails
 * mid-walk with a consume-once error.
 */
@JvmSynthetic
internal fun requireReplayableBody(request: Request) {
    val body = request.body
    require(body == null || body.isReplayable()) {
        "Pagination request body must be replayable; convert a one-shot body with " +
            "RequestBody.toReplayable(maxBytes)"
    }
}

/** Adapts [iterator] into a sequential, ORDERED, unknown-size [Stream]. */
@JvmSynthetic
internal fun <E> orderedStream(iterator: Iterator<E>): Stream<E> =
    StreamSupport.stream(
        Spliterators.spliteratorUnknownSize(iterator, Spliterator.ORDERED),
        false,
    )

/**
 * Derives per-page [RequestOptions] carrying [initialRequest]'s URL as the internal trust anchor
 * so every page shares the seed request's trust root (SD-44, TRUST-9, PAGE-36, PAGE-37).
 */
@JvmSynthetic
internal fun anchoredOptions(
    options: RequestOptions,
    initialRequest: Request,
): RequestOptions = options.newBuilder().trustAnchor(initialRequest.url).build()

/**
 * Validates and prepares a saved [request] for resuming a walk via [Paginator.pagesFrom] or
 * [AsyncPaginator.forEachPageFromAsync], anchored to [initialRequest]'s origin trust rules.
 *
 * Refuses one-shot bodies and any target refused by [prepareNextPageRequest] (non-`http(s)` or
 * rejected by the pipeline transport's `canSend`), throwing [IllegalArgumentException] rather than
 * silently yielding an empty walk.
 */
@JvmSynthetic
internal fun prepareResumeRequest(
    request: Request,
    initialRequest: Request,
    sender: Sender,
): Request {
    requireReplayableBody(request)
    return requireNotNull(prepareNextPageRequest(request, initialRequest, sender)) {
        "Cannot resume pagination at refused target '${UrlRedactor.origin(request.url)}'"
    }
}

/**
 * Enforces SD-44 / PAGE-19 / PAGE-23 / PAGE-37 / TRUST-9 on a next-page [Request]:
 * - Non-`http`/`https` schemes return `null` (end of stream).
 * - Targets judged same-origin (or scheme-and-raw-authority identical for origin-less URLs)
 *   against [initialRequest] via SD-40's [Origin.isSameOriginOrIdentity] are returned unchanged.
 * - Cross-origin or origin-less targets on another scheme or authority have every header in
 *   [OutboundSecretFilter.builtInHeaders] removed and URL userinfo stripped via SD-41's
 *   [UrlSyntax.stripUserinfo].
 */
@Suppress("ReturnCount")
@JvmSynthetic
internal fun sanitizeNextPageRequest(
    nextRequest: Request,
    initialRequest: Request,
): Request? {
    val targetUrl = nextRequest.url
    if (!UrlSyntax.isHttpScheme(targetUrl.protocol)) {
        return null
    }
    if (Origin.isSameOriginOrIdentity(targetUrl, initialRequest.url)) {
        return nextRequest
    }
    val strippedUrl =
        try {
            UrlSyntax.stripUserinfo(targetUrl)
        } catch (_: MalformedURLException) {
            return null
        }
    val urlChanged = strippedUrl !== targetUrl
    val hasBuiltInSecret = OutboundSecretFilter.builtInHeaders.any { nextRequest.headers.contains(it) }
    if (!urlChanged && !hasBuiltInSecret) {
        return nextRequest
    }
    val builder = nextRequest.newBuilder()
    if (urlChanged) {
        builder.url(strippedUrl)
    }
    if (hasBuiltInSecret) {
        for (header in OutboundSecretFilter.builtInHeaders) {
            if (nextRequest.headers.contains(header)) {
                builder.removeHeader(header)
            }
        }
    }
    return builder.build()
}

/**
 * Prepares a strategy's next-page request for dispatch through [sender]: sanitizes built-in
 * secrets and userinfo via [sanitizeNextPageRequest] and, when [sender] is an [HttpPipeline],
 * consults its transport's `canSend` (SD-59, PAGE-19, TRANSPORT-38) so unaddressable targets end
 * the stream cleanly rather than aborting iteration with a transport argument error.
 */
@Suppress("ReturnCount")
@JvmSynthetic
internal fun prepareNextPageRequest(
    nextRequest: Request?,
    initialRequest: Request,
    sender: Sender,
): Request? {
    val candidate = nextRequest ?: return null
    val sanitized = sanitizeNextPageRequest(candidate, initialRequest) ?: return null
    if (sender is HttpPipeline) {
        val urlForTransport =
            try {
                UrlSyntax.stripUserinfo(sanitized.url)
            } catch (_: MalformedURLException) {
                return null
            }
        if (!sender.plan.transport.canSend(urlForTransport)) {
            return null
        }
    }
    return sanitized
}
