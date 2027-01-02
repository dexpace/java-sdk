/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URL;
import java.time.Duration;
import java.util.concurrent.Executor;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.client.Sender;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.request.AttributeKey;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.request.RequestOptions;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.ResponseHandler;
import org.dexpace.sdk.core.http.response.Status;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java 8 source and binary ergonomics for {@link Sender}, {@link HttpPipeline},
 * {@link HttpPipeline.Builder}, {@link Order}, {@link Position}, {@link Chain}, and all handler
 * functional interfaces.
 */
final class PipelineJavaCallerTest {
    private static final String X_JAVA = "X-Java-Hook";
    private static final AttributeKey<String> ATTR = AttributeKey.of("java.attr", String.class);

    @Test
    void exercisesEveryPipelineAndSenderOverloadFromJava() throws Exception {
        Executor direct = Runnable::run;
        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .addHeader(X_JAVA, req.getHeaders().get(X_JAVA) != null ? req.getHeaders().get(X_JAVA) : "none")
                                .build();

        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .executor(direct)
                        .defaults(RequestOptions.builder().timeout(Duration.ofSeconds(10)).build())
                        .onRequest(Position.CALL, (req, call) -> req.newBuilder().addHeader(X_JAVA, "yes").build())
                        .onRequest(
                                Position.ATTEMPT,
                                Order.after("acme.missing").andBefore("acme.other"),
                                (req, call) -> req)
                        .onResponse(Position.CALL, (resp, call) -> resp)
                        .onFailure(Position.CALL, (err, call) -> err)
                        .intercept(
                                Position.CALL,
                                Order.NONE,
                                (req, chain) -> {
                                    Chain child = chain.with(ATTR, "scoped");
                                    assertEquals("scoped", child.attribute(ATTR));
                                    return child.proceed(req);
                                })
                        .build();

        Request request = Request.builder().method(Method.GET).url(new URL("https://api.example/java")).build();
        try (Response r = pipeline.send(request)) {
            assertEquals(Status.OK, r.getStatus());
            assertEquals("yes", r.getHeaders().get(X_JAVA));
        }

        ResponseHandler<Integer> statusHandler = resp -> resp.getStatus().getCode();
        assertEquals(200, pipeline.sendAsync(request, statusHandler).get());
        assertEquals(200, pipeline.sendAsync(request, statusHandler, RequestOptions.EMPTY).get());
        assertEquals(200, pipeline.sendAsync(request, statusHandler, RequestOptions.EMPTY, direct).get());

        try (Response r = pipeline.sendAsync(request).get()) {
            assertEquals(Status.OK, r.getStatus());
        }
        try (Response r = pipeline.sendAsync(request, RequestOptions.EMPTY).get()) {
            assertEquals(Status.OK, r.getStatus());
        }
        try (Response r = pipeline.sendAsync(request, RequestOptions.EMPTY, direct).get()) {
            assertEquals(Status.OK, r.getStatus());
        }

        Sender fromTransport = Sender.of(transport);
        try (Response r = fromTransport.send(request)) {
            assertEquals(Status.OK, r.getStatus());
        }

        HttpTransport nested = pipeline.asTransport();
        assertTrue(nested.canSend(request.getUrl()));
        assertNotNull(pipeline.describe());

        // Lambda Sender compiles cleanly against the single abstract send(Request, RequestOptions) method
        Sender lambdaSender = (req, opts) -> fromTransport.send(req, opts);
        try (Response r = lambdaSender.send(request)) {
            assertEquals(Status.OK, r.getStatus());
        }
    }

    @Test
    void verifiesCheckedIOExceptionThrowsOnHooks() {
        RequestHook requestHook =
                (req, call) -> {
                    throw new IOException("checked request");
                };
        ResponseHook responseHook =
                (resp, call) -> {
                    throw new IOException("checked response");
                };
        FailureHook failureHook =
                (error, call) -> {
                    throw new IOException("checked failure");
                };
        Interceptor interceptor =
                (req, chain) -> {
                    throw new IOException("checked interceptor");
                };
        assertNotNull(requestHook);
        assertNotNull(responseHook);
        assertNotNull(failureHook);
        assertNotNull(interceptor);
    }

    @Test
    void exercisesCallForkSendAndSideSenderFromJava() throws Exception {
        Executor direct = Runnable::run;
        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .build();
        Request request = Request.builder().method(Method.GET).url(new URL("https://api.example/j")).build();
        Request sideReq = Request.builder().method(Method.GET).url(new URL("https://api.example/j-side")).build();
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .executor(direct)
                        .intercept(
                                Position.CALL,
                                (req, chain) -> {
                                    String forked = chain.getCall().await(chain.getCall().fork(() -> "ok"));
                                    assertEquals("ok", forked);
                                    assertEquals("joined", chain.getCall().fork(() -> "joined").join());
                                    try (Response side = chain.getCall().sendSubrequest(sideReq)) {
                                        assertEquals(Status.OK, side.getStatus());
                                    }
                                    Sender detachedSideSender = chain.getCall().getDetachedSideSender();
                                    try (Response unbound = detachedSideSender.send(sideReq)) {
                                        assertEquals(Status.OK, unbound.getStatus());
                                    }
                                    return chain.proceed(req);
                                })
                        .build();
        try (Response resp = pipeline.send(request)) {
            assertEquals(Status.OK, resp.getStatus());
        }
    }
}
