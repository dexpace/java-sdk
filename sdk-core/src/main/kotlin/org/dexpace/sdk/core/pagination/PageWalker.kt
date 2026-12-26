/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import java.io.InterruptedIOException
import java.util.stream.Stream

/**
 * Internal lazy driver shared by [Paginator] and [PagedIterable]. Pulls pages from [source]
 * — which fully encapsulates its own paging state (cursor, next request, link) and returns
 * `null` at end of stream — and stops after [maxPages] pages. Page-lazy: [source] is invoked
 * only when the consumer pulls the next page. Its [itemStream] goes through the shared
 * [orderedStream] adapter (which the page-level [CloseablePages] view also uses), so the
 * iterator→`Stream` boilerplate lives in one place rather than in each public wrapper.
 *
 * Page closing is split by view: [items] eager-closes each page before yielding any of its
 * items (so a partial item-consume never strands a connection), while [pages] yields **live**
 * pages and does NOT close them — the [CloseablePages] view that wraps [pages] owns page-level
 * closing.
 *
 * Each call to [pages] / [items] / [itemStream] consumes [source]; build a fresh walker (with a
 * fresh source) per iteration. A single returned iterator/stream is single-thread-only.
 */
internal class PageWalker<T>(
    private val source: () -> Page<T>?,
    private val maxPages: Long,
) {
    /**
     * Lazy iterator over **live** pages: at most [maxPages], stopping early when [source] returns
     * `null`. Checks `Thread.currentThread().isInterrupted` before each page pull (throwing
     * [InterruptedIOException] with the interrupt flag preserved). Does NOT close pages — the
     * caller (a [CloseablePages] view) owns page-level closing.
     */
    fun pages(): Iterator<Page<T>> =
        iterator {
            var count = 0L
            while (count < maxPages) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Page walk interrupted")
                }
                val page = source() ?: break
                yield(page)
                count++
            }
        }

    /**
     * Lazy iterator over items, flattening [Page.items] across pages. Each page is **eager-closed**
     * before any of its items are yielded (materialized [Page.items] survive close), so abandoning
     * the iteration mid-page never strands the page's response.
     */
    fun items(): Iterator<T> =
        iterator {
            for (page in pages()) {
                val pageItems = page.items // materialized; survives close
                page.close() // close eagerly, before yielding any item
                yieldAll(pageItems)
            }
        }

    /** Sequential, ORDERED, unknown-size [Stream] over [items]. */
    fun itemStream(): Stream<T> = orderedStream(items())
}
