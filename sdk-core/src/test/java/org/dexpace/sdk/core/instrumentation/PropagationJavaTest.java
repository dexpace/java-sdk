/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.dexpace.sdk.core.client.Call;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.pipeline.Position;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.request.RequestOptions;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java 8 ergonomics for {@link ContextPropagator}, {@link ContextSnapshot},
 * {@link ContextScope} (try-with-resources with no checked exception), and {@link CapturedContext}.
 */
final class PropagationJavaTest {
    @Test
    void contextScopeClosesInTryWithResourcesWithoutCheckedException() {
        try (ContextScope scope = Call.NONE.getContext().restore()) {
            // Compiles cleanly with no `throws Exception` or catch block (SD-47).
            assertEquals(0L, Call.NONE.getId());
        }
    }

    @Test
    void customPropagatorLambdasWorkFromJava() throws Exception {
        ThreadLocal<String> local = new ThreadLocal<>();
        ContextPropagator propagator =
                () -> {
                    String captured = local.get();
                    return () -> {
                        String previous = local.get();
                        if (captured == null) {
                            local.remove();
                        } else {
                            local.set(captured);
                        }
                        return () -> {
                            if (previous == null) {
                                local.remove();
                            } else {
                                local.set(previous);
                            }
                        };
                    };
                };

        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .build();

        AtomicReference<String> seen = new AtomicReference<>();
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .addContextPropagator(propagator)
                        .onRequest(
                                Position.CALL,
                                (req, call) -> {
                                    seen.set(local.get());
                                    return req;
                                })
                        .build();

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            local.set("java-caller");
            Request request = Request.builder().method(Method.GET).url(new URL("https://api.example/java-prop")).build();
            try (Response response = pipeline.sendAsync(request, RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS)) {
                assertEquals(Status.OK, response.getStatus());
            }
            assertEquals("java-caller", seen.get());
        } finally {
            local.remove();
            pool.shutdownNow();
        }
    }
}
