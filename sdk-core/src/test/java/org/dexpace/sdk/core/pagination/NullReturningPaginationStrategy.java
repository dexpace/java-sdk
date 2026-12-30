/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination;

import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;

/** A Java strategy that breaks the never-null contract of {@link PaginationStrategy#parse} (#477). */
public final class NullReturningPaginationStrategy implements PaginationStrategy<String> {
    @Override
    public PageResult<String> parse(Response response, Request initialRequest) {
        return null;
    }

    /** A Java items extractor that returns null, for the built-in strategies. */
    public static ItemsExtractor<String> nullItems() {
        return response -> null;
    }

    /** A Java cursor extractor that returns null, for the cursor strategy. */
    public static CursorExtractor<String> nullCursorResult() {
        return response -> null;
    }
}
