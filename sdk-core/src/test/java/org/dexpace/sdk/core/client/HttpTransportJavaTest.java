/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.junit.jupiter.api.Test;

/** Verifies how {@link HttpTransport#isNonBlocking()} classifies transports javac compiled (TRANSPORT-34). */
final class HttpTransportJavaTest {
    static class HiddenBlocking implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new IllegalStateException("not sent");
        }
    }

    static class HiddenAsync extends HiddenBlocking {
        @Override
        public CompletionStage<Response> executeAsync(Request request, Call call) {
            return new CompletableFuture<>();
        }
    }

    public static final class ExposedBlocking extends HiddenBlocking {}

    public static final class ExposedAsync extends HiddenAsync {}

    @Test
    void executeOnlyTransportIsBlocking() {
        assertFalse(new HiddenBlocking().isNonBlocking());
        assertFalse(new ExposedBlocking().isNonBlocking());
    }

    /** javac gives a public class a bridge to each public method of a superclass that is not public. */
    @Test
    void overrideReachedThroughAVisibilityBridgeIsNonBlocking() throws Exception {
        assertTrue(
                ExposedAsync.class
                        .getMethod("executeAsync", Request.class, Call.class)
                        .isBridge());
        assertTrue(new HiddenAsync().isNonBlocking());
        assertTrue(new ExposedAsync().isNonBlocking());
    }
}
