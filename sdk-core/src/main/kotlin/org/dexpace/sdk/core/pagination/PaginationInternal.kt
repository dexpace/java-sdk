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
import org.dexpace.sdk.core.http.pipeline.SecretCheck
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.UrlParts
import java.net.MalformedURLException
import java.util.Objects
import java.util.Spliterator
import java.util.Spliterators
import java.util.stream.Stream
import java.util.stream.StreamSupport

/*
 * Shared internal helpers for the `pagination` package, factored out so the sync and async
 * paginators, the walker, and the page-level view do not each re-implement the same one-liners
 * (and cannot silently diverge on the invariants those one-liners encode).
 */

/**
 * Rejects a non-positive [maxPages] with the message the public paginator wrappers share. Each
 * wrapper checks eagerly in its own `init` so the failure surfaces when the object is built, not
 * lazily on first walk; centralising the message keeps those checks identical.
 */
@JvmSynthetic
internal fun requirePositiveMaxPages(maxPages: Long) {
    require(maxPages > 0L) { "maxPages must be positive, was $maxPages" }
}

/**
 * Adapts [iterator] into a sequential, ORDERED, unknown-size [Stream] — the single home for the
 * iterator→`Stream` boilerplate the pagination views share ([PageWalker.itemStream] and
 * [CloseablePages.stream]). When [onClose] is supplied it is registered as the stream's close
 * handler, so closing the returned `Stream` (try-with-resources / `use { }`) runs it — the seam
 * a page-level view uses to release a page a short-circuiting terminal left held open.
 */
@JvmSynthetic
internal fun <E> orderedStream(
    iterator: Iterator<E>,
    onClose: Runnable? = null,
): Stream<E> {
    val stream: Stream<E> =
        StreamSupport.stream(
            Spliterators.spliteratorUnknownSize(iterator, Spliterator.ORDERED),
            false,
        )
    return if (onClose == null) stream else stream.onClose(onClose)
}

/** A parsed page paired with the sanitized next-page request (`null` at end of stream). */
internal class PreparedPage<T>(
    val page: Page<T>,
    val nextRequest: Request?,
)

/**
 * Parses [response] with this strategy and prepares the next-page request for [sender], closing
 * [response] and rethrowing if `parse` fails, returns `null` from a Java implementation (#477), or
 * [prepareNextPageRequest] (including a user transport's `canSend`) throws before [Page] ownership
 * is established (PAGE-13, PAGE-27).
 */
@JvmSynthetic
internal fun <T> PaginationStrategy<T>.parseAndPrepareOrClose(
    response: Response,
    initialRequest: Request,
    sender: Sender,
): PreparedPage<T> =
    try {
        val info: PageInfo<T> =
            Objects.requireNonNull(parse(response, initialRequest)) {
                "PaginationStrategy ${this.javaClass.name} returned null from parse()"
            }
        val nextRequest = prepareNextPageRequest(info.nextRequest, initialRequest, sender)
        PreparedPage(Page(response, info.items), nextRequest)
    } catch (t: Throwable) {
        // Parse or next-page preparation failed -> this response never becomes a Page; release it
        // now, attaching any close failure as suppressed so it never masks the primary cause.
        try {
            response.close()
        } catch (closeFailure: Throwable) {
            t.addSuppressed(closeFailure)
        }
        throw t
    }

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
 * Enforces SD-44 / PAGE-19 / PAGE-23 / PAGE-37 / TRUST-9 on a next-page [Request]:
 * - Non-`http`/`https` schemes return `null` (end of stream).
 * - Targets judged same-origin (or scheme-and-raw-authority identical for origin-less URLs)
 *   against [initialRequest] via SD-40's [Origin.isSameOriginOrIdentity] are returned unchanged.
 * - Cross-origin or origin-less targets on another scheme or authority have every header in
 *   [SecretCheck.builtInHeaders] removed and URL userinfo stripped via SD-41's
 *   [UrlParts.stripUserinfo].
 */
@Suppress("ReturnCount")
@JvmSynthetic
internal fun sanitizeNextPageRequest(
    nextRequest: Request,
    initialRequest: Request,
): Request? {
    val targetUrl = nextRequest.url
    if (!UrlParts.isHttpScheme(targetUrl.protocol)) {
        return null
    }
    if (Origin.isSameOriginOrIdentity(targetUrl, initialRequest.url)) {
        return nextRequest
    }
    val strippedUrl =
        try {
            UrlParts.stripUserinfo(targetUrl)
        } catch (_: MalformedURLException) {
            return null
        }
    val urlChanged = strippedUrl !== targetUrl
    val hasBuiltInSecret = SecretCheck.builtInHeaders.any { nextRequest.headers.contains(it) }
    if (!urlChanged && !hasBuiltInSecret) {
        return nextRequest
    }
    val builder = nextRequest.newBuilder()
    if (urlChanged) {
        builder.url(strippedUrl)
    }
    if (hasBuiltInSecret) {
        for (header in SecretCheck.builtInHeaders) {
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
                UrlParts.stripUserinfo(sanitized.url)
            } catch (_: MalformedURLException) {
                return null
            }
        if (!sender.plan.transport.canSend(urlForTransport)) {
            return null
        }
    }
    return sanitized
}
