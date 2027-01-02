/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.internal.immutableList

/**
 * A single materialized page of results produced by a [PaginationStrategy].
 *
 * `Page` is a plain value: it holds no live [Response] and no network connection, so callers never
 * close it and breaking out of a page loop early never leaks a connection. The pagination engine
 * closes the underlying [Response] immediately after [PaginationStrategy.parse] returns.
 *
 * This class is `open` so generated code and callers can subclass it to carry typed envelope
 * fields alongside [items] (for example a total count, cursor, or metadata object):
 *
 * ```kotlin
 * class ListPetsPage(
 *     response: Response,
 *     val body: ListPetsResponse,
 *     nextRequest: Request?,
 * ) : Page<Pet>(response, body.data, nextRequest)
 * ```
 *
 * @param T Element type carried in [items].
 * @param response Response this page was parsed from; only [status], [headers], and [request] are
 *   copied out of it, and [response] itself is not retained.
 * @param items Materialized items for this page; stored as an unmodifiable copy.
 * @property nextRequest Request for the next page, or `null` at end of stream. Send a saved
 *   `nextRequest` only through [Paginator.pagesFrom] or [AsyncPaginator.forEachPageFromAsync] so
 *   the initial request's origin trust rules and options apply — sending it directly through a
 *   `Sender` would treat its host as trusted and send the caller's credentials there. To persist
 *   a bookmark across processes, save its URL and body and reconstruct the [Request] when resuming.
 */
public open class Page<T>(
    response: Response,
    items: List<T>,
    public val nextRequest: Request?,
) {
    /** Unmodifiable items on this page, in server-defined order. Never `null`; may be empty. */
    public val items: List<T> = immutableList(items)

    /** HTTP status returned for this page. */
    public val status: Status = response.status

    /** Response headers returned for this page. */
    public val headers: Headers = response.headers

    /**
     * Request as sent for this page.
     *
     * Because this is the wire request after pipeline plugins ran, it carries the per-call
     * credential and idempotency key of that exchange. Always build next-page requests from the
     * strategy's `initialRequest` template rather than from `Page.request` — a server that
     * recognises the prior idempotency key would answer a second `POST` with the first page.
     */
    public val request: Request = response.request
}
