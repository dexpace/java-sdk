/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.pipeline.asNullable
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.net.ProtocolException

/**
 * Shared pagination state machine driven by both [Paginator] and [AsyncPaginator].
 *
 * Owns the page count, the next request, response closing (via [closeSuppressing] on error so a
 * [VirtualMachineError] from `close` is promoted over a parse failure, and [Response.closeBody] on
 * normal exit so a failing close fails the walk), non-advancing cursor detection, and layering of
 * [initialRequest]'s [Request.options] underneath each outgoing page request.
 */
internal class PageWalk<P : Page<*>>(
    private val initialRequest: Request,
    private val strategy: PaginationStrategy<P>,
    private val maxPages: Long,
    private val sender: Sender,
    private val start: Request,
) {
    var nextRequest: Request? = start
        private set

    /**
     * Deferred failure recorded when a non-empty page leads back to a page already read; thrown
     * when the caller asks for the page after this one so the current page is delivered first.
     */
    var failure: IOException? = null
        private set

    private var pages: Long = 0L

    /**
     * Returns [request] with [initialRequest]'s [Request.options] layered underneath [request]'s
     * own options, so a strategy building a fresh request from a link alone — or a saved request
     * resumed via `pagesFrom` — still inherits the initial request's security requirement, retry
     * budget, timeouts, and attributes.
     */
    fun prepareOutgoing(request: Request): Request =
        if (initialRequest.options === RequestOptions.EMPTY || request.options === initialRequest.options) {
            request
        } else {
            request.withOptions(initialRequest.options.merge(request.options))
        }

    /**
     * Parses [response] with [strategy], closes [response] on every path, advances the page count,
     * and decides what follows [sent].
     */
    fun receive(
        sent: Request,
        response: Response,
    ): P {
        val page: P =
            try {
                asNullable(strategy.parse(response, initialRequest))
                    ?: throw NullPointerException(
                        "PaginationStrategy ${strategy.javaClass.name} returned null from parse()",
                    )
            } catch (t: Throwable) {
                throw closeSuppressing(response, t)
            }
        response.closeBody()
        pages++
        nextRequest = if (pages >= maxPages) null else following(page, sent)
        return page
    }

    private fun following(
        page: P,
        sent: Request,
    ): Request? {
        val next = prepareNextPageRequest(page.nextRequest, initialRequest, sender) ?: return null
        if (next != sent && next != start && next != initialRequest) {
            return next
        }
        if (page.items.isNotEmpty()) {
            val message = "Pagination does not advance: page $pages leads back to a page already read"
            failure =
                NetworkException(
                    message = message,
                    cause = ProtocolException(message),
                    isRetryable = false,
                    mayHaveReachedServer = false,
                )
        }
        return null
    }
}
