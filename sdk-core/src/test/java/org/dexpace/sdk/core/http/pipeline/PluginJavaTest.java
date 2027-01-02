/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.util.Collections;
import java.util.Set;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.instrumentation.NoopSpan;
import org.dexpace.sdk.core.instrumentation.Span;
import org.dexpace.sdk.core.instrumentation.Tracer;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java 8 ergonomics for {@link HttpPlugin} (PLUG-13, PLUG-14): a minimal Java implementer
 * overrides only {@link HttpPlugin#getId()} and {@link HttpPlugin#install(HttpPipeline.Builder)},
 * inheriting Java 8 default methods for {@code version}, {@code requiredPlugins}, and {@code minSdkVersion}.
 */
final class PluginJavaTest {
    private static final String X_TRACE = "X-Trace";

    private static final class MinimalJavaPlugin implements HttpPlugin {
        @Override
        public String getId() {
            return "com.example.minimal";
        }

        @Override
        public void install(HttpPipeline.Builder builder) {
            builder.onRequest(
                    Position.CALL,
                    (req, call) -> req.newBuilder().addHeader(X_TRACE, "minimal").build());
        }
    }

    private static final class DependentJavaPlugin implements HttpPlugin {
        @Override
        public String getId() {
            return "com.example.dependent";
        }

        @Override
        public String getVersion() {
            return "1.0.0";
        }

        @Override
        public Set<String> getRequiredPlugins() {
            return Collections.singleton("com.example.minimal");
        }

        @Override
        public String getMinSdkVersion() {
            return "0.0.1-alpha.1";
        }

        @Override
        public void install(HttpPipeline.Builder builder) {
            builder.onRequest(
                    Position.CALL,
                    Order.after("com.example.minimal"),
                    (req, call) -> req.newBuilder().addHeader(X_TRACE, "dependent").build());
        }
    }

    @Test
    void minimalAndDependentJavaPluginsInstallAndExecute() throws Exception {
        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .addHeader(X_TRACE, String.join(",", req.getHeaders().values(X_TRACE)))
                                .build();

        HttpPlugin minimal = new MinimalJavaPlugin();
        assertEquals(null, minimal.getVersion());
        assertTrue(minimal.getRequiredPlugins().isEmpty());
        assertEquals(null, minimal.getMinSdkVersion());

        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .install(new DependentJavaPlugin())
                        .install(minimal)
                        .build();

        Request request = Request.builder().method(Method.GET).url(new URL("https://api.example/p")).build();
        try (Response resp = pipeline.send(request)) {
            assertEquals(Status.OK, resp.getStatus());
            assertEquals("minimal,dependent", resp.getHeaders().get(X_TRACE));
        }

        HttpPipeline derived = pipeline.newBuilder().remove("com.example.dependent").build();
        try (Response resp = derived.send(request)) {
            assertEquals("minimal", resp.getHeaders().get(X_TRACE));
        }

        assertThrows(
                IllegalStateException.class,
                () -> HttpPipeline.builder(transport).install(new DependentJavaPlugin()).build());
    }

    @Test
    void tracingWithJavaLambdaProducesDeterministicToStringAndDescribe() {
        Tracer lambdaTracer = (name, attrs) -> NoopSpan.INSTANCE;
        assertTrue(lambdaTracer.getClass().getName().contains("$$Lambda"), lambdaTracer.getClass().getName());

        Tracing.Builder builder = Tracing.builder().tracer(lambdaTracer);
        Tracing tracing = builder.build();
        assertEquals("Tracing.Builder(tracer=configured)", builder.toString());
        assertEquals("Tracing(tracer=configured)", tracing.toString());

        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .build();
        String described = HttpPipeline.builder(transport).install(tracing).build().describe();
        assertTrue(described.contains("Tracing: tracer=configured"), described);
        assertFalse(described.contains("$$Lambda"), described);
    }
}
