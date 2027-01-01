/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException

/**
 * Parses a [Response] into a [Page] (or a typed subclass) and builds the next page's [Request]
 * from [initialRequest].
 *
 * `PaginationStrategy` lets [Paginator] and [AsyncPaginator] support any wire convention —
 * cursor-in-body, page-number-in-query, `Link` headers, POST cursors, token headers, or typed
 * envelope subclasses — without changing the walk engine. Implementations are **stateless**: all
 * per-page state is derived from [response] and re-injected into a request built from
 * [initialRequest].
 *
 * The single-method shape is SAM-friendly for both Kotlin and Java callers, and declares
 * `@Throws(IOException::class)` so Java lambdas can read streams or call `Serde.decode` directly.
 *
 * ## Thread-safety
 *
 * Implementations must be immutable and safe to share across threads. A single strategy instance
 * may back many concurrent paginators.
 *
 * @param P Concrete [Page] type returned by [parse].
 */
public fun interface PaginationStrategy<out P : Page<*>> {
    /**
     * Reads everything needed from [response] and returns the parsed page with its
     * [Page.nextRequest] (`null` at end of stream).
     *
     * Build the next-page request from [initialRequest] — not from `response.request`, which
     * carries the per-call credential and idempotency key stamped by pipeline plugins on that
     * attempt. Read the response body synchronously inside `parse` and do NOT retain [response]
     * or its body: the pagination engine closes [response] immediately after `parse` returns (and
     * on any thrown exception).
     *
     * @param response Response returned for the page just fetched.
     * @param initialRequest Seed request template for the paginator; use it as the scaffold for
     *   subsequent page requests so method, headers, body, and options carry over cleanly.
     * @return The parsed page. Never `null`; a `null` [Page.nextRequest] signals end of stream.
     * @throws IOException if reading or decoding the response body fails.
     */
    @Throws(IOException::class)
    public fun parse(
        response: Response,
        initialRequest: Request,
    ): P
}
