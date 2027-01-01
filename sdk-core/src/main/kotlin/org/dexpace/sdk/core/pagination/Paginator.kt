/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import java.io.IOException
import java.io.InterruptedIOException
import java.util.stream.Stream

/**
 * Generic, strategy-driven paginator over a [Sender].
 *
 * A `Paginator` executes [initialRequest] through [sender], delegates response parsing to
 * [strategy], and exposes results either as items — implementing [Iterable]`<T>` directly and
 * providing [stream] — or as whole pages via [pages] and [pagesFrom]. Pagination state (cursor,
 * page number, link URL, POST body cursor) is derived from each response by [strategy]; the
 * paginator itself stays stateless.
 *
 * ## Options and trust anchor
 *
 * Every page is sent with [initialRequest]'s [Request.options] layered underneath the page
 * request's own options (including the starting request of [pagesFrom]), so an operation's
 * security requirement, retry budget, timeouts, and attributes apply to every page even when a
 * strategy builds the next request from a bare link or from a persisted bookmark. Every page is
 * also anchored to [initialRequest]'s URL as the call's internal trust anchor (SD-44, TRUST-9,
 * PAGE-37): a cross-origin next page is untrusted by the pipeline, built-in secret headers
 * (`Authorization`, `Proxy-Authorization`, `Cookie`) and URL userinfo are stripped before
 * dispatch, and non-`http(s)` targets or targets refused by a pipeline transport's `canSend` end
 * the stream (or fail [pagesFrom] with [IllegalArgumentException]).
 *
 * ## Laziness and termination
 *
 * Iteration is page-lazy: a new page is fetched only when the consumer pulls past the current
 * page. The walk terminates cleanly when:
 * - [strategy] returns a page whose [Page.nextRequest] is `null`,
 * - [maxPages] pages have been fetched, or
 * - the next request equals the request just sent, the walk's starting request, or
 *   [initialRequest] on a page with no items.
 *
 * If a page **with items** leads back to the request just sent, the walk's starting request, or
 * [initialRequest], that page is delivered first and pulling the next page throws a
 * [org.dexpace.sdk.core.errors.TransportException] naming the page number so a repeating cursor
 * never loops forever.
 *
 * ## Response lifecycle and errors
 *
 * Each [Page] is a plain value holding no connection: the walk closes each response immediately
 * after [PaginationStrategy.parse] returns (and on any parse failure), so breaking out of a loop
 * early never leaks a connection. Before fetching each page the iterator checks
 * `Thread.currentThread().isInterrupted` and throws
 * [org.dexpace.sdk.core.errors.CallCancelledException] (preserving the interrupt flag) if set.
 * Any wire or stream [IOException] surfaces as an [org.dexpace.sdk.core.errors.SdkException].
 *
 * ## Thread-safety
 *
 * `Paginator` holds only immutable fields and is safe to share. Each call to [iterator], [pages],
 * [pagesFrom], or [stream] creates an independent walk; a single iterator is not thread-safe.
 *
 * @param T Element type yielded by the paginator.
 * @param P Concrete [Page] type yielded by [pages] and [pagesFrom].
 * @property sender Sender used to execute each page request.
 * @property initialRequest Seed request for page 1, template passed to [strategy], and origin
 *   trust anchor. Must not carry a one-shot body.
 * @property strategy Strategy that parses each response into [P].
 * @property maxPages Safety cap on total pages fetched. Defaults to `Long.MAX_VALUE`. Must be
 *   positive.
 * @property options Per-call overrides applied to every page fetch (layered above request
 *   options). Defaults to [RequestOptions.EMPTY].
 */
public class Paginator<T, P : Page<T>>
    @JvmOverloads
    constructor(
        private val sender: Sender,
        private val initialRequest: Request,
        private val strategy: PaginationStrategy<P>,
        private val maxPages: Long = Long.MAX_VALUE,
        private val options: RequestOptions = RequestOptions.EMPTY,
    ) : Iterable<T> {
        private val pageOptions: RequestOptions = anchoredOptions(options, initialRequest)

        init {
            requirePositiveMaxPages(maxPages)
            requireReplayableBody(initialRequest)
        }

        /** Lazy iterator over all items across all pages. Each call restarts pagination. */
        override fun iterator(): Iterator<T> =
            iterator {
                for (page in pages()) {
                    yieldAll(page.items)
                }
            }

        /**
         * Lazy, re-iterable view of whole pages. Each [Page] is already detached from its HTTP
         * response before it is yielded, so no closing is required.
         */
        public fun pages(): Iterable<P> = Iterable { pageIterator(initialRequest) }

        /**
         * Resumes pagination at a [Page.nextRequest] saved from an earlier walk of this paginator,
         * anchored to [initialRequest]'s origin trust rules and carrying [initialRequest]'s
         * [Request.options].
         *
         * @throws IllegalArgumentException if [request] carries a one-shot body or targets a URL
         *   refused by the origin/scheme rules or the pipeline transport's `canSend`.
         */
        public fun pagesFrom(request: Request): Iterable<P> {
            val start = prepareResumeRequest(request, initialRequest, sender)
            return Iterable { pageIterator(start) }
        }

        /** Sequential, ordered, unknown-size [Stream] over all items. */
        public fun stream(): Stream<T> = orderedStream(iterator())

        private fun pageIterator(start: Request): Iterator<P> {
            val walk = PageWalk(initialRequest, strategy, maxPages, sender, start)
            return iterator {
                while (true) {
                    walk.failure?.let { throw it.toSdkException(defaultReached = false) }
                    val next = walk.nextRequest ?: break
                    if (Thread.currentThread().isInterrupted) {
                        throw InterruptedIOException("Page walk interrupted").toSdkException(defaultReached = false)
                    }
                    yield(fetchPage(walk, next))
                }
            }
        }

        private fun fetchPage(
            walk: PageWalk<P>,
            next: Request,
        ): P =
            try {
                val response = sender.send(walk.prepareOutgoing(next), pageOptions)
                walk.receive(next, response)
            } catch (io: IOException) {
                throw io.toSdkException()
            }
    }
